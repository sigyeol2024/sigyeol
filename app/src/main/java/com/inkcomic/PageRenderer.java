package com.inkcomic;

import android.graphics.Bitmap;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Rect;

/**
 * 한 쪽을 화면용 비트맵으로 만든다: 풀기 → 펼침면 나누기 → 여백 자르기 → 화면 크기로 맞추기 → 대비.
 * 결과는 화면 크기의 RGB_565 비트맵이라 넘길 때는 그냥 복사만 하면 된다.
 */
final class PageRenderer {
    private PageRenderer() {}

    // 대비 단계별 검은점/흰점 (값이 클수록 회색이 진해져 전자잉크에서 또렷하다)
    private static final int[] BLACK = {0, 12, 28, 44};
    private static final int[] WHITE = {255, 250, 242, 234};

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
            ColorFilter cf = contrast(s.contrast());
            Bitmap[] parts = new Bitmap[regions.length];
            for (int i = 0; i < regions.length; i++) {
                Rect r = regions[i];
                if (s.crop()) {
                    Rect c = cropRect(bm, r);
                    if (c != null) r = c;
                }
                parts[i] = fitToScreen(bm, r, vw, vh, s.fitWidth(), cf);
            }
            return new Page(index, parts, null);
        } catch (Throwable t) { // OutOfMemoryError 포함: 한 쪽이 실패해도 앱은 계속
            String why = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            return new Page(index, null, "이 쪽을 열 수 없습니다\n" + why);
        } finally {
            if (bm != null) bm.recycle();
        }
    }

    private static Bitmap fitToScreen(Bitmap bm, Rect r, int vw, int vh, boolean fitWidth, ColorFilter cf) {
        int cw = r.width(), ch = r.height();
        float sc = fitWidth ? vw / (float) cw : Math.min(vw / (float) cw, vh / (float) ch);
        if (fitWidth && ch * sc > vh * 4f) sc = vh * 4f / ch; // 아주 긴 그림은 메모리를 위해 제한
        int ow = Math.min(vw, Math.max(1, Math.round(cw * sc)));
        int oh = Math.max(1, Math.round(ch * sc));
        if (!fitWidth) oh = Math.min(oh, vh);
        return Images.scaleRegion(bm, r, ow, oh, Bitmap.Config.RGB_565, cf);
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

    private static ColorFilter contrast(int level) {
        if (level <= 0 || level >= BLACK.length) return null;
        float b = BLACK[level], k = 255f / (WHITE[level] - b), t = -b * k;
        return new ColorMatrixColorFilter(new ColorMatrix(new float[]{
                k, 0, 0, 0, t,
                0, k, 0, 0, t,
                0, 0, k, 0, t,
                0, 0, 0, 1, 0}));
    }

    private static int maxPixels() {
        long heap = Runtime.getRuntime().maxMemory();
        return (int) Math.max(2_000_000L, Math.min(24_000_000L, heap / 4 / 5));
    }
}
