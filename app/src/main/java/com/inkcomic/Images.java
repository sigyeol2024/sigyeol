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
