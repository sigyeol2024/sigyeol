package com.inkcomic;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.IOException;

/** 안드로이드 내장 PdfRenderer 사용 (추가 라이브러리 없음). */
final class PdfSource implements PageSource {
    private final PdfRenderer renderer;

    /** pfd 의 소유권을 넘겨받는다. */
    PdfSource(ParcelFileDescriptor pfd) throws IOException {
        renderer = new PdfRenderer(pfd);
    }

    @Override
    public String note() {
        return null;
    }

    @Override
    public int count() {
        return renderer.getPageCount();
    }

    @Override
    public synchronized int[] size(int index) {
        PdfRenderer.Page p = renderer.openPage(index);
        try {
            return new int[]{Math.max(1, p.getWidth()), Math.max(1, p.getHeight())};
        } finally {
            p.close();
        }
    }

    @Override
    public synchronized Bitmap decode(int index, float scale, int maxPixels) {
        PdfRenderer.Page p = renderer.openPage(index);
        try {
            int pw = Math.max(1, p.getWidth()), ph = Math.max(1, p.getHeight());
            float s = scale;
            if ((double) pw * s * ph * s > maxPixels) s = (float) Math.sqrt(maxPixels / ((double) pw * ph));
            int w = Math.max(1, Math.round(pw * s)), h = Math.max(1, Math.round(ph * s));
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            Matrix m = new Matrix();
            m.setScale(w / (float) pw, h / (float) ph);
            p.render(bm, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return bm;
        } finally {
            p.close();
        }
    }

    @Override
    public synchronized void close() {
        renderer.close();
    }
}
