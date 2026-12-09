package com.inkcomic;

import android.graphics.Bitmap;

/** 화면에 맞게 미리 만들어 둔 한 쪽. 펼침면을 나누면 parts 가 2개. */
final class Page {
    final int index;
    final Bitmap[] parts; // 실패하면 null
    final String error;

    Page(int index, Bitmap[] parts, String error) {
        this.index = index;
        this.parts = parts;
        this.error = error;
    }

    void recycle() {
        if (parts == null) return;
        for (Bitmap b : parts) if (b != null && !b.isRecycled()) b.recycle();
    }
}
