package com.inkcomic;

import android.graphics.Bitmap;

import java.io.Closeable;
import java.io.IOException;

/** 만화 한 권: 쪽 수, 각 쪽의 원래 크기, 원하는 배율로 그림 꺼내기. 렌더 스레드 하나에서만 쓴다. */
interface PageSource extends Closeable {
    int count();

    /** 열 때 사용자에게 알릴 말 (없으면 null). */
    String note();

    /** 원래 크기 {너비, 높이}. PDF 는 포인트 단위. */
    int[] size(int index) throws IOException;

    /** scale 은 원래 크기 대비 원하는 배율. 결과는 그 이상의 해상도(이미지는 2의 거듭제곱 축소)로 온다. */
    Bitmap decode(int index, float scale, int maxPixels) throws IOException;
}
