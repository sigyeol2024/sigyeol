package com.inkcomic;

import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.util.ArrayList;

/**
 * CBZ/ZIP 한 권. 안에 그림 대신 ZIP/CBZ 가 들어 있으면(여러 권 묶음) 모두 이어서 한 권처럼 본다.
 * 압축 없이 들어 있는 안쪽 ZIP 은 그 자리에서 바로 읽고, 압축된 것은 한 번만 풀어 캐시에 둔다.
 */
final class ZipSource implements PageSource {
    private final ParcelFileDescriptor pfd;
    @SuppressWarnings("FieldCanBeLocal")
    private final FileInputStream in; // 채널이 살아 있도록 참조 유지 (닫지 않는다)
    private final ArrayList<ZipIndex> owners = new ArrayList<>();
    private final ArrayList<ZipIndex.Entry> pages = new ArrayList<>();
    private final ArrayList<RandomAccessFile> extracted = new ArrayList<>();
    private final boolean recovered;
    private final int volumes;
    private int cachedIndex = -1;
    private byte[] cachedBytes;

    ZipSource(ParcelFileDescriptor pfd, File cacheDir, String key) throws IOException {
        this.pfd = pfd;
        this.in = new FileInputStream(pfd.getFileDescriptor());
        FileChannel ch = in.getChannel();
        ZipIndex top = new ZipIndex(ch);
        boolean rec = top.recovered;
        int vols = 0;

        if (!top.images.isEmpty()) {
            for (ZipIndex.Entry e : top.images) add(top, e);
        } else if (!top.archives.isEmpty()) {
            String tag = Integer.toHexString(key.hashCode());
            File dir = new File(cacheDir, "nested");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("임시 폴더를 만들 수 없습니다");
            File[] old = dir.listFiles();
            if (old != null) { // 다른 책에서 풀어 둔 것은 지운다 (한 권 분량만 보관)
                for (File f : old) if (!f.getName().startsWith(tag + "-")) deleteQuietly(f);
            }
            int i = 0;
            for (ZipIndex.Entry a : top.archives) {
                try {
                    ZipIndex sub;
                    if (a.method == 0) {
                        sub = new ZipIndex(ch, top.absoluteDataStart(a), a.compSize);
                    } else {
                        File f = new File(dir, tag + "-" + i + "-" + a.compSize + ".zip");
                        if (!f.isFile() || f.length() == 0) {
                            File part = new File(dir, f.getName() + ".part");
                            top.extract(a, part);
                            if (!part.renameTo(f)) throw new IOException("임시 파일 오류");
                        }
                        RandomAccessFile raf = new RandomAccessFile(f, "r");
                        extracted.add(raf);
                        sub = new ZipIndex(raf.getChannel());
                    }
                    for (ZipIndex.Entry e : sub.images) add(sub, e);
                    rec |= sub.recovered;
                    if (!sub.images.isEmpty()) vols++;
                } catch (IOException ignored) {
                    // 깨진 권은 건너뛰고 나머지를 연다
                }
                i++;
            }
        }
        if (pages.isEmpty()) {
            closeExtracted();
            throw new IOException(top.describeEmpty());
        }
        recovered = rec;
        volumes = vols;
    }

    private void add(ZipIndex owner, ZipIndex.Entry e) {
        owners.add(owner);
        pages.add(e);
    }

    @Override
    public String note() {
        String s = volumes > 1 ? volumes + "권 묶음 파일을 이어서 열었습니다 (" + pages.size() + "쪽)" : null;
        if (recovered) {
            String r = "목차가 손상된 파일이라 복구해서 열었습니다 (" + pages.size() + "쪽)";
            s = s == null ? r : s + "\n" + r;
        }
        return s;
    }

    @Override
    public int count() {
        return pages.size();
    }

    private byte[] bytes(int i) throws IOException {
        if (i != cachedIndex) {
            cachedBytes = null;
            cachedBytes = owners.get(i).read(pages.get(i));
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

    private void closeExtracted() {
        for (RandomAccessFile r : extracted) {
            try {
                r.close();
            } catch (IOException ignored) {
                // 이미 닫힘
            }
        }
        extracted.clear();
    }

    private static void deleteQuietly(File f) {
        if (!f.delete()) f.deleteOnExit();
    }

    @Override
    public void close() throws IOException {
        cachedBytes = null;
        closeExtracted();
        pfd.close();
    }
}
