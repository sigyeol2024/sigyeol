package com.inkcomic;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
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
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * CBZ/ZIP 읽기. 파일 끝의 중앙 디렉터리(목차)만 읽어 그림 목록을 만들고,
 * 그림은 필요할 때 한 장씩만 꺼낸다. 압축을 미리 풀지 않으므로 큰 파일도 바로 열린다.
 * ZIP64, UTF-8 / CP949(한국어 윈도우) / Shift_JIS 파일 이름을 지원한다.
 *
 * 목차가 없거나 깨진 파일(덜 받은 파일, 앞뒤에 군더더기가 붙은 파일)은
 * 처음부터 각 항목 머리말을 따라가며 읽을 수 있는 그림을 모두 찾는다 (복구 모드).
 * 확장자로 그림을 못 찾으면 파일 내용(앞부분)을 보고 그림인지 판단한다.
 * 다른 파일 안에 들어 있는 ZIP(압축 안의 압축)도 base/length 구간으로 직접 읽는다.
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

    private static final int LOCAL = 0x04034b50, CENTRAL = 0x02014b50, EOCD = 0x06054b50,
            DESCRIPTOR = 0x08074b50, Z64_LOCATOR = 0x07064b50, Z64_EOCD = 0x06064b50;
    private static final long MAX_ENTRY = 256L << 20;
    private static final long FFFF = 0xFFFFL, FFFFFFFF = 0xFFFFFFFFL;
    private static final long EOCD_SEARCH = 8L << 20; // 끝에 붙은 군더더기를 이만큼까지 건너뛰며 목차를 찾는다
    private static final String[] NAME_CHARSETS = {"UTF-8", "MS949", "x-windows-949", "EUC-KR", "Shift_JIS"};

    /** 쪽으로 쓸 그림 */
    final ArrayList<Entry> images = new ArrayList<>();
    /** 안에 들어 있는 ZIP/CBZ (여러 권 묶음) */
    final ArrayList<Entry> archives = new ArrayList<>();
    /** 확장자로는 그림이 아닌 나머지 파일 */
    private final ArrayList<Entry> others = new ArrayList<>();
    private final TreeMap<String, Integer> extCounts = new TreeMap<>();
    private int encrypted, total;
    /** 목차 없이 복구 모드로 읽었으면 true */
    final boolean recovered;
    private final FileChannel ch;
    private final long base, fileSize;

    ZipIndex(FileChannel ch) throws IOException {
        this(ch, 0, ch.size());
    }

    /** ch 의 [base, base+length) 구간을 ZIP 파일로 본다. 채널은 닫지 않는다. */
    ZipIndex(FileChannel ch, long base, long length) throws IOException {
        this.ch = ch;
        this.base = base;
        this.fileSize = length;
        if (fileSize < 30) throw new IOException("ZIP 파일이 너무 작습니다");

        boolean found = false;
        try {
            found = readCentralDirectory();
        } catch (IOException ignored) {
            // 목차가 깨졌다 → 복구 모드
        }
        boolean rec = false;
        if (!found || total == 0) {
            clearLists();
            scanLocalHeaders();
            rec = total > 0;
            if (!rec && !found) throw new IOException("ZIP 파일이 손상되어 그림을 찾을 수 없습니다");
        }
        if (images.isEmpty() && !others.isEmpty()) sniffOthers();
        Comparator<Entry> byName = new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return NaturalOrder.INSTANCE.compare(a.name, b.name);
            }
        };
        Collections.sort(images, byName);
        Collections.sort(archives, byName);
        recovered = rec;
    }

    private void clearLists() {
        images.clear();
        archives.clear();
        others.clear();
        extCounts.clear();
        encrypted = 0;
        total = 0;
    }

    /** 항목 하나를 종류별로 나눈다. */
    private void classify(String name, int flags, int method, long comp, long size, long local) {
        if (name.endsWith("/") || name.endsWith("\\")) return;
        if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/")) return;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (name.startsWith(".", slash + 1)) return;
        total++;
        String lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot > slash ? lower.substring(dot) : "(확장자 없음)";
        Integer c = extCounts.get(ext);
        extCounts.put(ext, c == null ? 1 : c + 1);
        if ((flags & 1) != 0) {
            encrypted++;
            return;
        }
        Entry e = new Entry(name, method, comp, size, local);
        if (Formats.isImageName(name)) images.add(e);
        else if (lower.endsWith(".zip") || lower.endsWith(".cbz")) archives.add(e);
        else if (size > 64 && size < MAX_ENTRY) others.add(e);
    }

    /** 확장자가 없거나 낯선 파일 중 내용이 그림인 것을 찾는다. */
    private void sniffOthers() {
        for (Entry e : others) {
            try {
                byte[] head = head(e, 16);
                if (head != null && isImageMagic(head)) images.add(e);
            } catch (IOException ignored) {
                // 읽을 수 없는 항목은 건너뛴다
            }
        }
    }

    static boolean isImageMagic(byte[] b) {
        if (b.length < 12) return false;
        int b0 = b[0] & 255, b1 = b[1] & 255, b2 = b[2] & 255, b3 = b[3] & 255;
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true;                       // JPEG
        if (b0 == 0x89 && b1 == 'P' && b2 == 'N' && b3 == 'G') return true;            // PNG
        if (b0 == 'G' && b1 == 'I' && b2 == 'F' && b3 == '8') return true;             // GIF
        if (b0 == 'B' && b1 == 'M') return true;                                       // BMP
        if (b0 == 'R' && b1 == 'I' && b2 == 'F' && b3 == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return true; // WEBP
        return b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';              // HEIF/AVIF
    }

    /** 항목의 앞부분 n 바이트 (압축돼 있으면 조금만 풀어서). */
    private byte[] head(Entry e, int n) throws IOException {
        long data = dataStart(e);
        int avail = (int) Math.min(e.compSize, 1 << 16);
        if (avail <= 0 || data + avail > fileSize) return null;
        byte[] raw = new byte[avail + 1];
        readInto(raw, avail, data);
        if (e.method == 0) {
            byte[] r = new byte[Math.min(n, avail)];
            System.arraycopy(raw, 0, r, 0, r.length);
            return r;
        }
        if (e.method != 8) return null;
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(raw, 0, avail + 1);
            byte[] out = new byte[n];
            int got = 0;
            while (got < n) {
                int k = inf.inflate(out, got, n - got);
                if (k == 0) break;
                got += k;
            }
            return got == n ? out : null;
        } catch (DataFormatException x) {
            return null;
        } finally {
            inf.end();
        }
    }

    /** 항목 데이터가 시작하는 위치 (이 ZIP 구간 기준). */
    long dataStart(Entry e) throws IOException {
        ByteBuffer h = read(e.localOffset, 30);
        if (h.getInt(0) != LOCAL) throw new IOException("ZIP 항목이 손상되었습니다");
        return e.localOffset + 30 + u16(h, 26) + u16(h, 28);
    }

    /** 채널 기준 절대 위치 (안에 든 ZIP 을 압축 없이 바로 읽을 때). */
    long absoluteDataStart(Entry e) throws IOException {
        return base + dataStart(e);
    }

    /** 항목을 파일로 풀어낸다 (압축된 안쪽 ZIP 용). */
    void extract(Entry e, File dst) throws IOException {
        long data = dataStart(e);
        if (data + e.compSize > fileSize) throw new IOException("파일이 잘려 있습니다");
        FileOutputStream out = new FileOutputStream(dst);
        byte[] in = new byte[1 << 16];
        try {
            if (e.method == 0) {
                long left = e.compSize, p = data;
                while (left > 0) {
                    int n = (int) Math.min(in.length, left);
                    readInto(in, n, p);
                    out.write(in, 0, n);
                    p += n;
                    left -= n;
                }
                return;
            }
            if (e.method != 8) throw new IOException("지원하지 않는 압축 방식입니다 (" + e.method + ")");
            Inflater inf = new Inflater(true);
            byte[] buf = new byte[1 << 16];
            try {
                long p = data, end = data + e.compSize;
                boolean fed = false;
                while (!inf.finished()) {
                    if (inf.needsInput()) {
                        int n = (int) Math.min(in.length, end - p);
                        if (n <= 0) {
                            if (fed) break;
                            inf.setInput(new byte[1]); // 끝 표시용 여분 바이트
                            fed = true;
                            continue;
                        }
                        readInto(in, n, p);
                        p += n;
                        inf.setInput(in, 0, n);
                    }
                    int k = inf.inflate(buf);
                    if (k > 0) out.write(buf, 0, k);
                    else if (!inf.needsInput() && !inf.finished()) break;
                }
            } catch (DataFormatException x) {
                throw new IOException("압축을 풀 수 없습니다", x);
            } finally {
                inf.end();
            }
        } finally {
            out.close();
        }
    }

    /** 그림을 못 찾았을 때 보여 줄 설명. */
    String describeEmpty() {
        if (total == 0) return "ZIP 안에 파일이 없습니다";
        if (encrypted > 0 && encrypted == total) return "암호가 걸린 ZIP이라 열 수 없습니다";
        StringBuilder sb = new StringBuilder("ZIP 안에 볼 수 있는 그림이 없습니다\n(들어 있는 것: ");
        int shown = 0;
        for (Map.Entry<String, Integer> m : extCounts.entrySet()) {
            if (shown++ == 4) {
                sb.append(" 등");
                break;
            }
            if (shown > 1) sb.append(", ");
            sb.append(m.getKey()).append(' ').append(m.getValue()).append("개");
        }
        sb.append(')');
        if (extCounts.containsKey(".rar") || extCounts.containsKey(".cbr")) sb.append("\nRAR은 지원하지 않습니다");
        if (encrypted > 0) sb.append("\n암호가 걸린 파일 ").append(encrypted).append("개");
        return sb.toString();
    }

    // ------------------------------------------------------------ 정상 경로: 중앙 디렉터리

    /** 목차를 찾아 읽는다. 찾으면 true. */
    private boolean readCentralDirectory() throws IOException {
        long limit = Math.max(0, fileSize - EOCD_SEARCH);
        long hi = fileSize;
        int chunk = 1 << 20;
        while (hi > limit) {
            long lo = Math.max(limit, hi - chunk);
            int len = (int) (Math.min(fileSize, hi + 21) - lo);
            ByteBuffer b = read(lo, len);
            for (int i = len - 22; i >= 0; i--) {
                if (b.getInt(i) != EOCD) continue;
                if (tryEocd(lo + i, b, i)) return true;
            }
            hi = lo;
        }
        return false;
    }

    /** eocdPos 에 있는 목차 끝 기록이 진짜인지 확인하고 목록을 만든다. 가짜면 false. */
    private boolean tryEocd(long eocdPos, ByteBuffer b, int i) throws IOException {
        long entries = u16(b, i + 10);
        long cdSize = u32(b, i + 12);
        long cdOff = u32(b, i + 16);
        boolean zip64 = false;
        if (entries == FFFF || cdSize == FFFFFFFF || cdOff == FFFFFFFF) {
            if (eocdPos >= 20) {
                ByteBuffer loc = read(eocdPos - 20, 20);
                if (loc.getInt(0) == Z64_LOCATOR) {
                    long z64Pos = loc.getLong(8);
                    if (z64Pos >= 0 && z64Pos + 56 <= fileSize) {
                        ByteBuffer z = read(z64Pos, 56);
                        if (z.getInt(0) == Z64_EOCD) {
                            cdSize = z.getLong(40);
                            cdOff = z.getLong(48);
                            zip64 = true;
                        }
                    }
                }
            }
        }
        if (cdSize < 0 || cdSize > (64L << 20) || cdOff < 0) return false;
        if (cdSize == 0) return entries == 0;
        // 적힌 위치 그대로 먼저 보고, 아니면 앞에 군더더기가 붙은 파일로 보고 차이만큼 옮겨 본다
        long[] deltas = zip64 ? new long[]{0}
                : new long[]{0, (eocdPos - cdSize) - cdOff, (eocdPos - 76 - cdSize) - cdOff};
        for (long delta : deltas) {
            long cdStart = cdOff + delta;
            if (cdStart < 0 || cdStart + cdSize > fileSize) continue;
            ByteBuffer cd = read(cdStart, (int) cdSize);
            if (cd.getInt(0) == CENTRAL) {
                parseCentral(cd, (int) cdSize, delta);
                return true;
            }
        }
        return false;
    }

    private void parseCentral(ByteBuffer cd, int cdSize, long delta) {
        int p = 0;
        while (p + 46 <= cdSize && cd.getInt(p) == CENTRAL) {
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

            String name = decodeName(bytes(cd, nameAt, nLen), (flags & 0x800) != 0);
            long local = off + delta;
            if (local >= 0 && local + 30 + comp <= fileSize) classify(name, flags, method, comp, size, local);
            p = extraEnd + cLen;
        }
    }

    // ------------------------------------------------------------ 복구 경로: 항목 머리말 따라가기

    private void scanLocalHeaders() {
        try {
            scanInto();
        } catch (IOException e) {
            // 파일 끝이 잘려 있다: 여기까지 찾은 것만 쓴다
        }
    }

    private void scanInto() throws IOException {
        long pos = find(0, LOCAL);
        int guard = 0;
        while (pos >= 0 && pos + 30 <= fileSize && guard++ < 500000) {
            ByteBuffer h = read(pos, 30);
            int sig = h.getInt(0);
            if (sig != LOCAL) {
                if (sig == CENTRAL || sig == EOCD) break;
                pos = find(pos + 1, LOCAL); // 깨진 부분은 건너뛰고 다음 머리말을 찾는다
                continue;
            }
            int flags = (int) u16(h, 6), method = (int) u16(h, 8);
            long comp = u32(h, 18), size = u32(h, 22);
            int nLen = (int) u16(h, 26), xLen = (int) u16(h, 28);
            long dataStart = pos + 30 + nLen + xLen;
            if (dataStart > fileSize) break;
            ByteBuffer nx = read(pos + 30, nLen + xLen);
            String name = decodeName(bytes(nx, 0, nLen), (flags & 0x800) != 0);
            if (comp == FFFFFFFF || size == FFFFFFFF) { // ZIP64 지역 확장 필드
                int q = nLen, end = nLen + xLen;
                while (q + 4 <= end) {
                    int tag = (int) u16(nx, q), len = (int) u16(nx, q + 2);
                    if (tag == 0x0001 && len >= 16 && q + 20 <= end) {
                        size = nx.getLong(q + 4);
                        comp = nx.getLong(q + 12);
                        break;
                    }
                    q += 4 + len;
                }
            }

            boolean sizesLater = (flags & 8) != 0 && (comp == 0 || comp == FFFFFFFF);
            long next;
            if (sizesLater) {
                // 크기가 항목 뒤에 적힌 형식 (스트리밍으로 만든 ZIP)
                long[] r = method == 8 ? inflatedLength(dataStart) : storedLength(dataStart);
                if (r == null) {
                    pos = find(pos + 4, LOCAL);
                    continue;
                }
                comp = r[0];
                size = r[1];
                next = skipDescriptor(dataStart + comp);
            } else {
                next = dataStart + comp;
                if ((flags & 8) != 0) next = skipDescriptor(next);
            }
            if (dataStart + comp > fileSize) break; // 잘린 마지막 항목
            if (method == 0) size = comp;
            if (method == 0 || method == 8 || (flags & 1) != 0) classify(name, flags, method, comp, size, pos);
            pos = next;
        }
    }

    /** 압축된 항목을 끝까지 풀어 보며 {압축 크기, 원래 크기}를 알아낸다. 실패하면 null. */
    private long[] inflatedLength(long start) throws IOException {
        Inflater inf = new Inflater(true);
        byte[] in = new byte[1 << 16], out = new byte[1 << 16];
        long p = start, total = 0;
        try {
            while (!inf.finished()) {
                if (inf.needsInput()) {
                    int n = (int) Math.min(in.length, fileSize - p);
                    if (n <= 0) return null; // 파일이 중간에 끊김
                    readInto(in, n, p);
                    p += n;
                    inf.setInput(in, 0, n);
                }
                int k = inf.inflate(out);
                total += k;
                if (k == 0 && !inf.finished() && !inf.needsInput()) return null;
                if (total > MAX_ENTRY) return null;
            }
            return new long[]{inf.getBytesRead(), total};
        } catch (DataFormatException e) {
            return null;
        } finally {
            inf.end();
        }
    }

    /** 압축 안 한 항목: 뒤따르는 크기 기록(PK 7 8)을 찾아 크기가 맞는지 확인한다. */
    private long[] storedLength(long start) throws IOException {
        long p = start;
        while (true) {
            long d = find(p, DESCRIPTOR);
            if (d < 0 || d + 16 > fileSize) return null;
            ByteBuffer b = read(d, 16);
            if (u32(b, 8) == d - start) return new long[]{d - start, u32(b, 12)};
            p = d + 1;
        }
    }

    private long skipDescriptor(long p) throws IOException {
        if (p + 4 > fileSize) return p;
        if (read(p, 4).getInt(0) == DESCRIPTOR) {
            if (p + 20 <= fileSize && isHeader(read(p + 16, 4).getInt(0))) return p + 16;
            if (p + 28 <= fileSize && isHeader(read(p + 24, 4).getInt(0))) return p + 24; // ZIP64
            return p + 16;
        }
        if (isHeader(read(p, 4).getInt(0))) return p;
        return p + 12; // 서명 없는 크기 기록
    }

    private static boolean isHeader(int sig) {
        return sig == LOCAL || sig == CENTRAL || sig == EOCD;
    }

    /** from 부터 4바이트 서명이 처음 나오는 위치. 없으면 -1. */
    private long find(long from, int sig) throws IOException {
        byte s0 = (byte) sig, s1 = (byte) (sig >> 8), s2 = (byte) (sig >> 16), s3 = (byte) (sig >> 24);
        byte[] buf = new byte[1 << 16];
        long p = Math.max(0, from);
        while (p + 4 <= fileSize) {
            int n = (int) Math.min(buf.length, fileSize - p);
            readInto(buf, n, p);
            for (int i = 0; i + 3 < n; i++) {
                if (buf[i] == s0 && buf[i + 1] == s1 && buf[i + 2] == s2 && buf[i + 3] == s3) return p + i;
            }
            if (n < buf.length) break;
            p += n - 3;
        }
        return -1;
    }

    // ------------------------------------------------------------ 그림 꺼내기

    /** 그림 한 장의 압축을 풀어 바이트로 돌려준다. */
    synchronized byte[] read(Entry e) throws IOException {
        if (e.compSize > MAX_ENTRY || e.size > MAX_ENTRY || e.compSize < 0 || e.size < 0) {
            throw new IOException("그림 파일이 너무 큽니다");
        }
        long data = dataStart(e);
        int comp = (int) e.compSize;
        if (data + comp > fileSize) throw new IOException("파일이 잘려 있어 이 쪽을 읽을 수 없습니다");

        if (e.method == 0) return read(data, comp).array();
        if (e.method != 8) throw new IOException("지원하지 않는 압축 방식입니다 (" + e.method + ")");

        byte[] in = new byte[comp + 1]; // nowrap Inflater 는 끝에 여분 1바이트가 필요하다
        readInto(in, comp, data);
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
            if (ch.read(b, base + pos + b.position()) < 0) throw new EOFException();
        }
        return b;
    }

    private void readInto(byte[] dst, int len, long pos) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(dst, 0, len);
        while (b.hasRemaining()) {
            if (ch.read(b, base + pos + b.position()) < 0) throw new EOFException();
        }
    }

    private static byte[] bytes(ByteBuffer b, int at, int len) {
        byte[] r = new byte[len];
        for (int k = 0; k < len; k++) r[k] = b.get(at + k);
        return r;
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
