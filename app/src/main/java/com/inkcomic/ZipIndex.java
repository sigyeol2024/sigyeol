package com.inkcomic;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * CBZ/ZIP 읽기. 파일 끝의 중앙 디렉터리(목차)만 읽어 그림 목록을 만들고,
 * 그림은 필요할 때 한 장씩만 꺼낸다. 압축을 미리 풀지 않으므로 큰 파일도 바로 열린다.
 * ZIP64, UTF-8 / CP949(한국어 윈도우) / Shift_JIS 파일 이름을 지원한다.
 */
final class ZipIndex {
    static final class Entry {
        final String name;
        final int method;
        final long compSize, size, localOffset;

        Entry(String name, int method, long compSize, long size, long localOffset) {
            this.name = name;
            this.method = method;
            this.compSize = compSize;
            this.size = size;
            this.localOffset = localOffset;
        }
    }

    private static final long MAX_ENTRY = 256L << 20;
    private static final long FFFF = 0xFFFFL, FFFFFFFF = 0xFFFFFFFFL;
    private static final String[] NAME_CHARSETS = {"UTF-8", "MS949", "x-windows-949", "EUC-KR", "Shift_JIS"};

    final List<Entry> images;
    private final FileChannel ch;

    /** 채널은 닫지 않는다. 파일 디스크립터의 주인이 닫는다. */
    ZipIndex(FileChannel ch) throws IOException {
        this.ch = ch;
        long fileSize = ch.size();
        if (fileSize < 22) throw new IOException("ZIP 파일이 아닙니다");

        int tailLen = (int) Math.min(fileSize, 22 + 65535);
        ByteBuffer tail = read(fileSize - tailLen, tailLen);
        int eocd = -1;
        for (int i = tailLen - 22; i >= 0; i--) {
            if (tail.getInt(i) == 0x06054b50) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) throw new IOException("ZIP 목차를 찾을 수 없습니다");

        long entries = u16(tail, eocd + 10);
        long cdSize = u32(tail, eocd + 12);
        long cdOff = u32(tail, eocd + 16);
        if (entries == FFFF || cdSize == FFFFFFFF || cdOff == FFFFFFFF) {
            long locatorPos = fileSize - tailLen + eocd - 20;
            if (locatorPos >= 0) {
                ByteBuffer loc = read(locatorPos, 20);
                if (loc.getInt(0) == 0x07064b50) {
                    ByteBuffer z = read(loc.getLong(8), 56);
                    if (z.getInt(0) != 0x06064b50) throw new IOException("ZIP64 목차가 손상되었습니다");
                    cdSize = z.getLong(40);
                    cdOff = z.getLong(48);
                }
            }
        }
        if (cdSize < 0 || cdSize > (64L << 20) || cdOff < 0 || cdOff + cdSize > fileSize) {
            throw new IOException("ZIP 목차가 손상되었습니다");
        }

        ByteBuffer cd = read(cdOff, (int) cdSize);
        ArrayList<Entry> list = new ArrayList<>();
        int p = 0;
        while (p + 46 <= cdSize && cd.getInt(p) == 0x02014b50) {
            int flags = (int) u16(cd, p + 8);
            int method = (int) u16(cd, p + 10);
            long comp = u32(cd, p + 20);
            long size = u32(cd, p + 24);
            int nLen = (int) u16(cd, p + 28);
            int xLen = (int) u16(cd, p + 30);
            int cLen = (int) u16(cd, p + 32);
            long off = u32(cd, p + 42);
            int nameAt = p + 46, extraAt = nameAt + nLen, extraEnd = extraAt + xLen;
            if (extraEnd > cdSize) break;

            if (comp == FFFFFFFF || size == FFFFFFFF || off == FFFFFFFF) {
                int q = extraAt;
                while (q + 4 <= extraEnd) {
                    int tag = (int) u16(cd, q), len = (int) u16(cd, q + 2);
                    int d = q + 4;
                    if (tag == 0x0001) {
                        if (size == FFFFFFFF && d + 8 <= extraEnd) { size = cd.getLong(d); d += 8; }
                        if (comp == FFFFFFFF && d + 8 <= extraEnd) { comp = cd.getLong(d); d += 8; }
                        if (off == FFFFFFFF && d + 8 <= extraEnd) { off = cd.getLong(d); }
                        break;
                    }
                    q = d + len;
                }
            }

            byte[] raw = new byte[nLen];
            for (int k = 0; k < nLen; k++) raw[k] = cd.get(nameAt + k);
            String name = decodeName(raw, (flags & 0x800) != 0);
            boolean encrypted = (flags & 1) != 0;
            if (!encrypted && isPageImage(name)) list.add(new Entry(name, method, comp, size, off));
            p = extraEnd + cLen;
        }

        Collections.sort(list, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return NaturalOrder.INSTANCE.compare(a.name, b.name);
            }
        });
        images = list;
    }

    /** 그림 한 장의 압축을 풀어 바이트로 돌려준다. */
    synchronized byte[] read(Entry e) throws IOException {
        if (e.compSize > MAX_ENTRY || e.size > MAX_ENTRY || e.compSize < 0 || e.size < 0) {
            throw new IOException("그림 파일이 너무 큽니다");
        }
        ByteBuffer h = read(e.localOffset, 30);
        if (h.getInt(0) != 0x04034b50) throw new IOException("ZIP 항목이 손상되었습니다");
        long data = e.localOffset + 30 + u16(h, 26) + u16(h, 28);
        int comp = (int) e.compSize;

        if (e.method == 0) return read(data, comp).array();
        if (e.method != 8) throw new IOException("지원하지 않는 압축 방식입니다 (" + e.method + ")");

        byte[] in = new byte[comp + 1]; // nowrap Inflater 는 끝에 여분 1바이트가 필요하다
        ByteBuffer b = ByteBuffer.wrap(in, 0, comp);
        while (b.hasRemaining()) {
            if (ch.read(b, data + b.position()) < 0) throw new EOFException();
        }
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(in);
            byte[] out = new byte[(int) e.size];
            int total = 0, stalls = 0;
            while (total < out.length) {
                int n = inf.inflate(out, total, out.length - total);
                if (n == 0) {
                    if (inf.finished() || inf.needsInput() || inf.needsDictionary() || ++stalls > 4) break;
                }
                total += n;
            }
            if (total < out.length) throw new IOException("ZIP 항목이 잘려 있습니다");
            return out;
        } catch (DataFormatException x) {
            throw new IOException("압축을 풀 수 없습니다", x);
        } finally {
            inf.end();
        }
    }

    private ByteBuffer read(long pos, int len) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(len);
        b.order(ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) {
            if (ch.read(b, pos + b.position()) < 0) throw new EOFException();
        }
        return b;
    }

    static boolean isPageImage(String name) {
        if (name.endsWith("/")) return false;
        if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/")) return false;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (name.startsWith(".", slash + 1)) return false;
        return Formats.isImageName(name);
    }

    private static String decodeName(byte[] raw, boolean utf8) {
        if (utf8) return new String(raw, StandardCharsets.UTF_8);
        for (String cs : NAME_CHARSETS) {
            try {
                return Charset.forName(cs).newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(raw)).toString();
            } catch (Exception ignored) {
                // 다음 문자셋 시도
            }
        }
        return new String(raw, StandardCharsets.ISO_8859_1);
    }

    private static long u16(ByteBuffer b, int i) {
        return b.getShort(i) & 0xFFFFL;
    }

    private static long u32(ByteBuffer b, int i) {
        return b.getInt(i) & 0xFFFFFFFFL;
    }
}
