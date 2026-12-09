package com.inkcomic;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;

final class ZipSource implements PageSource {
    private final ParcelFileDescriptor pfd;
    @SuppressWarnings("FieldCanBeLocal")
    private final FileInputStream in; // 채널이 살아 있도록 참조 유지 (닫지 않는다)
    private final ZipIndex zip;
    private int cachedIndex = -1;
    private byte[] cachedBytes;

    ZipSource(ParcelFileDescriptor pfd) throws IOException {
        this.pfd = pfd;
        this.in = new FileInputStream(pfd.getFileDescriptor());
        this.zip = new ZipIndex(in.getChannel());
    }

    @Override
    public String note() {
        return zip.recovered
                ? "목차가 손상된 파일이라 복구해서 열었습니다 (" + zip.images.size() + "쪽)"
                : null;
    }

    @Override
    public int count() {
        return zip.images.size();
    }

    private byte[] bytes(int i) throws IOException {
        if (i != cachedIndex) {
            cachedBytes = null;
            cachedBytes = zip.read(zip.images.get(i));
            cachedIndex = i;
        }
        return cachedBytes;
    }

    @Override
    public int[] size(int index) throws IOException {
        return Images.bounds(bytes(index));
    }

    @Override
    public Bitmap decode(int index, float scale, int maxPixels) throws IOException {
        Bitmap b = Images.decode(bytes(index), scale, maxPixels);
        cachedBytes = null;
        cachedIndex = -1;
        return b;
    }

    @Override
    public void close() throws IOException {
        cachedBytes = null;
        pfd.close();
    }
}
