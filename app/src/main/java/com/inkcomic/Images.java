package com.inkcomic;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class Images {
    private Images() {}

    static int[] bounds(byte[] d) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, 0, d.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("그림 형식을 읽을 수 없습니다");
        return new int[]{o.outWidth, o.outHeight};
    }

    static Bitmap decode(byte[] d, float scale, int maxPixels) throws IOException {
        int[] s = bounds(d);
        int sample = 1;
        if (scale > 0) {
            while (scale * sample * 2 <= 1f) sample *= 2;
        }
        while ((long) (s[0] / sample) * (s[1] / sample) > maxPixels) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
        if (b == null) throw new IOException("그림을 풀 수 없습니다");
        return b;
    }

    /**
     * src 의 region 부분을 정확히 tw×th 로 줄이거나 늘린다.
     * 크게 줄일 때는 먼저 절반씩 줄여서 스크린톤 무늬(모아레)가 덜 생기게 한다.
     */
    static Bitmap scaleRegion(Bitmap src, Rect region, int tw, int th, Bitmap.Config cfg, ColorFilter cf) {
        Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
        Bitmap cur = src;
        Rect r = new Rect(region);
        boolean own = false;
        while (r.width() > tw * 2 && r.height() > th * 2) {
            int nw = Math.max(1, r.width() / 2), nh = Math.max(1, r.height() / 2);
            Bitmap half = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888);
            new Canvas(half).drawBitmap(cur, r, new Rect(0, 0, nw, nh), filter);
            if (own) cur.recycle();
            cur = half;
            own = true;
            r.set(0, 0, nw, nh);
        }
        Bitmap out = Bitmap.createBitmap(tw, th, cfg);
        Canvas c = new Canvas(out);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(cf);
        c.drawBitmap(cur, r, new Rect(0, 0, tw, th), p);
        if (own) cur.recycle();
        return out;
    }

    /**
     * src 의 region 을 tw×th 로 선명하게(Lanczos) 바꾼 ARGB_8888 비트맵.
     * 2배 넘게 줄일 때는 먼저 절반씩 줄여 계산량을 줄인다.
     */
    static Bitmap resampleRegion(Bitmap src, Rect region, int tw, int th) {
        Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
        Bitmap cur = src;
        Rect r = new Rect(region);
        boolean own = false;
        while (r.width() > tw * 2 && r.height() > th * 2) {
            int nw = Math.max(1, r.width() / 2), nh = Math.max(1, r.height() / 2);
            Bitmap half = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(half);
            c.drawColor(Color.WHITE);
            c.drawBitmap(cur, r, new Rect(0, 0, nw, nh), filter);
            if (own) cur.recycle();
            cur = half;
            own = true;
            r.set(0, 0, nw, nh);
        }
        final Bitmap from = cur;
        final int left = r.left, top = r.top, sw = r.width(), sh = r.height();
        final boolean alpha = from.hasAlpha();
        final Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        final int ow = tw;
        Resample.run(new Resample.Rows() {
            @Override
            public void get(int y, int[] dst) {
                from.getPixels(dst, 0, sw, left, top + y, sw, 1);
                if (alpha) { // 투명한 부분은 흰 종이 위에 올린 것으로 본다
                    for (int i = 0; i < sw; i++) {
                        int p = dst[i], a = p >>> 24;
                        if (a == 255) continue;
                        int inv = 255 - a;
                        int rr = (((p >> 16) & 255) * a + 255 * inv) / 255;
                        int gg = (((p >> 8) & 255) * a + 255 * inv) / 255;
                        int bb = ((p & 255) * a + 255 * inv) / 255;
                        dst[i] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
                    }
                }
            }
        }, sw, sh, tw, th, isGray(from, left, top, sw, sh), new Resample.Sink() {
            @Override
            public void put(int y, int[] row) {
                out.setPixels(row, 0, ow, 0, y, ow, 1);
            }
        });
        if (own) cur.recycle();
        return out;
    }

    /** 흑백 그림인지 대충 본다 (흑백이면 리샘플을 한 채널만 계산). */
    private static boolean isGray(Bitmap b, int left, int top, int w, int h) {
        int[] row = new int[w];
        int step = Math.max(1, h / 40);
        for (int y = 0; y < h; y += step) {
            b.getPixels(row, 0, w, left, top + y, w, 1);
            for (int x = 0; x < w; x += 3) {
                int p = row[x];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, bl = p & 255;
                if (Math.abs(r - g) > 12 || Math.abs(g - bl) > 12 || Math.abs(r - bl) > 12) return false;
            }
        }
        return true;
    }

    /** 윤곽 강조: 주변 평균보다 어두운 곳을 더 어둡게 (연한 글자에 효과적). */
    static void localContrast(Bitmap bm, int level) {
        int amt = Enhance.clarityAmount(level);
        if (amt == 0) return;
        int w = bm.getWidth(), h = bm.getHeight();
        int[] lum = new int[w * h], row = new int[w];
        for (int y = 0; y < h; y++) {
            bm.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) lum[y * w + x] = Enhance.luma(row[x]);
        }
        int[] mean = Enhance.boxBlur(lum, w, h, Enhance.clarityRadius(w, h));
        for (int y = 0; y < h; y++) {
            bm.getPixels(row, 0, w, 0, y, w, 1);
            Enhance.clarityRow(row, lum, mean, y * w, w, amt);
            bm.setPixels(row, 0, w, 0, y, w, 1);
        }
    }

    /** ARGB_8888 비트맵을 한 줄씩 보정한다 (위·아래 줄 원본은 따로 보관하므로 제자리 처리 가능). */
    static void enhance(Bitmap bm, int darken, int sharpen, boolean bold) {
        if (!Enhance.active(darken, sharpen, bold)) return;
        int w = bm.getWidth(), h = bm.getHeight();
        int[] lut = Enhance.lut(darken);
        int amt = Enhance.sharpAmount(sharpen);
        int[] prev = new int[w], cur = new int[w], next = new int[w], out = new int[w];
        int[] vr = new int[w], vg = new int[w], vb = new int[w];
        bm.getPixels(cur, 0, w, 0, 0, w, 1);
        System.arraycopy(cur, 0, prev, 0, w);
        for (int y = 0; y < h; y++) {
            if (y + 1 < h) bm.getPixels(next, 0, w, 0, y + 1, w, 1);
            else System.arraycopy(cur, 0, next, 0, w);
            Enhance.row(prev, cur, next, out, w, lut, amt, bold, vr, vg, vb);
            bm.setPixels(out, 0, w, 0, y, w, 1);
            int[] t = prev;
            prev = cur;
            cur = next;
            next = t;
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(1 << 16);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } finally {
            in.close();
        }
    }
}
