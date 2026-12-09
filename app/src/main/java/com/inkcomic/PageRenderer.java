package com.inkcomic;

import android.graphics.Bitmap;
import android.graphics.Rect;

/**
 * 한 쪽을 화면용 비트맵으로 만든다: 풀기 → 펼침면 나누기 → 여백 자르기 → 화면 크기로 맞추기 → 화질 보정.
 * 보정(진하게·선명하게·굵게) 후 결과는 화면 크기의 RGB_565 비트맵이라 넘길 때는 그냥 복사만 하면 된다.
 */
final class PageRenderer {
    private PageRenderer() {}

    static Page render(PageSource src, int index, int vw, int vh, Settings s) {
        Bitmap bm = null;
        try {
            int[] sz = src.size(index);
            boolean split = s.split() && vh > vw && sz[0] > sz[1] * 1.1f;
            float unitW = split ? sz[0] / 2f : sz[0];
            float fit = s.fitWidth() ? vw / unitW : Math.min(vw / unitW, vh / (float) sz[1]);
            float scale = fit * (s.crop() ? 1.4f : 1.05f); // 자른 뒤에도 해상도가 남도록 여유

            bm = src.decode(index, scale, maxPixels());
            int w = bm.getWidth(), h = bm.getHeight();
            Rect[] regions;
            if (split) {
                Rect left = new Rect(0, 0, w / 2, h), right = new Rect(w / 2, 0, w, h);
                regions = s.rtl() ? new Rect[]{right, left} : new Rect[]{left, right};
            } else {
                regions = new Rect[]{new Rect(0, 0, w, h)};
            }
            Bitmap[] parts = new Bitmap[regions.length];
            for (int i = 0; i < regions.length; i++) {
                Rect r = regions[i];
                if (s.crop()) {
                    Rect c = cropRect(bm, r);
                    if (c != null) r = c;
                }
                parts[i] = fitToScreen(bm, r, vw, vh, s);
            }
            return new Page(index, parts, null);
        } catch (Throwable t) { // OutOfMemoryError 포함: 한 쪽이 실패해도 앱은 계속
            String why = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            return new Page(index, null, "이 쪽을 열 수 없습니다\n" + why);
        } finally {
            if (bm != null) bm.recycle();
        }
    }

    private static Bitmap fitToScreen(Bitmap bm, Rect r, int vw, int vh, Settings s) {
        boolean fitWidth = s.fitWidth();
        int cw = r.width(), ch = r.height();
        float sc = fitWidth ? vw / (float) cw : Math.min(vw / (float) cw, vh / (float) ch);
        if (fitWidth && ch * sc > vh * 4f) sc = vh * 4f / ch; // 아주 긴 그림은 메모리를 위해 제한
        int ow = Math.min(vw, Math.max(1, Math.round(cw * sc)));
        int oh = Math.max(1, Math.round(ch * sc));
        if (!fitWidth) oh = Math.min(oh, vh);
        boolean enhance = Enhance.active(s.contrast(), s.sharpen(), s.bold()) || s.clarity() > 0;
        if (!s.sharpScaling() && !enhance) {
            return Images.scaleRegion(bm, r, ow, oh, Bitmap.Config.RGB_565, null);
        }
        // 화면 크기로 바꾼 뒤에 보정해야 실제로 보이는 픽셀 기준으로 선명해진다
        Bitmap full = s.sharpScaling()
                ? Images.resampleRegion(bm, r, ow, oh)
                : Images.scaleRegion(bm, r, ow, oh, Bitmap.Config.ARGB_8888, null);
        Images.localContrast(full, s.clarity());
        Images.enhance(full, s.contrast(), s.sharpen(), s.bold());
        Bitmap out = full.copy(Bitmap.Config.RGB_565, false);
        full.recycle();
        if (out == null) throw new IllegalStateException("메모리가 부족합니다");
        return out;
    }

    /** 작게 줄인 흑백 사본으로 여백을 찾고, 원본 좌표로 돌려준다. */
    private static Rect cropRect(Bitmap bm, Rect r) {
        int rw = r.width(), rh = r.height();
        float f = Math.min(1f, Math.min(320f / rw, 640f / rh));
        int sw = Math.max(16, Math.round(rw * f)), sh = Math.max(16, Math.round(rh * f));
        Bitmap small = Images.scaleRegion(bm, r, sw, sh, Bitmap.Config.ARGB_8888, null);
        int[] px = new int[sw * sh];
        small.getPixels(px, 0, sw, 0, 0, sw, sh);
        small.recycle();
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            px[i] = (((c >> 16) & 255) * 77 + ((c >> 8) & 255) * 150 + (c & 255) * 29) >> 8;
        }
        int[] box = AutoCrop.detect(px, sw, sh);
        if (box == null) return null;
        double fx = rw / (double) sw, fy = rh / (double) sh;
        Rect out = new Rect(
                r.left + (int) Math.floor(box[0] * fx),
                r.top + (int) Math.floor(box[1] * fy),
                r.left + (int) Math.ceil(box[2] * fx),
                r.top + (int) Math.ceil(box[3] * fy));
        if (!out.intersect(r) || out.width() < 8 || out.height() < 8) return null;
        return out;
    }

    private static int maxPixels() {
        long heap = Runtime.getRuntime().maxMemory();
        return (int) Math.max(2_000_000L, Math.min(24_000_000L, heap / 4 / 5));
    }
}
