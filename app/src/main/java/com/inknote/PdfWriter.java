package com.inknote;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.Deflater;

/**
 * 아주 작은 PDF 작성기. 한 쪽씩 읽어서 바로 파일에 써 내려가므로 쪽이 수천 개여도 메모리를 거의 쓰지 않는다.
 * 획은 선(벡터)으로 들어가서 확대해도 깨끗하고, 쪽마다 압축(Flate)한다.
 * 쪽 좌표(너비 1000, 아래로 갈수록 y 증가)를 그대로 쓰도록 쪽마다 좌표계를 한 번 바꿔 둔다.
 */
final class PdfWriter {
    private PdfWriter() {}

    interface Pages {
        List<Stroke> read(int index) throws IOException;
    }

    interface Progress {
        void onPage(int done, int total);
    }

    private static final float PAGE_W_PT = 595f; // A 계열 너비(포인트), 높이는 노트 비율대로

    static void write(OutputStream os, int pageCount, float aspect, Pages pages, Progress progress) throws IOException {
        Counting out = new Counting(os);
        float w = PAGE_W_PT, h = Math.round(PAGE_W_PT * aspect * 10f) / 10f, s = w / Note.PAGE_W;
        int objects = 2 + pageCount * 2; // 1 목록, 2 쪽 묶음, 그 뒤로 쪽마다 (쪽, 내용)
        long[] offset = new long[objects + 1];

        out.ascii("%PDF-1.4\n%âãÏÓ\n");
        Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
        byte[] zbuf = new byte[1 << 16];
        StringBuilder sb = new StringBuilder(1 << 16);
        String mediaBox = "[0 0 " + num(w) + " " + num(h) + "]";
        String cm = Float.toString(s) + " 0 0 " + Float.toString(-s) + " 0 " + num(h) + " cm\n"; // 배율은 정확하게
        try {
            for (int i = 0; i < pageCount; i++) {
                int pageObj = 3 + i * 2, contentObj = pageObj + 1;
                sb.setLength(0);
                sb.append(cm).append("1 J 1 j 0 G\n"); // 둥근 끝·이음, 검은색
                for (Stroke st : pages.read(i)) stroke(sb, st);
                byte[] raw = sb.toString().getBytes(StandardCharsets.US_ASCII);
                def.reset();
                def.setInput(raw);
                def.finish();
                java.io.ByteArrayOutputStream z = new java.io.ByteArrayOutputStream(raw.length / 3 + 64);
                while (!def.finished()) {
                    int n = def.deflate(zbuf);
                    z.write(zbuf, 0, n);
                }

                offset[contentObj] = out.count;
                out.ascii(contentObj + " 0 obj\n<< /Length " + z.size() + " /Filter /FlateDecode >>\nstream\n");
                z.writeTo(out);
                out.ascii("\nendstream\nendobj\n");

                offset[pageObj] = out.count;
                out.ascii(pageObj + " 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox " + mediaBox
                        + " /Resources << >> /Contents " + contentObj + " 0 R >>\nendobj\n");
                if (progress != null) progress.onPage(i + 1, pageCount);
            }
        } finally {
            def.end();
        }

        offset[2] = out.count;
        StringBuilder kids = new StringBuilder(pageCount * 8);
        for (int i = 0; i < pageCount; i++) kids.append(3 + i * 2).append(" 0 R ");
        out.ascii("2 0 obj\n<< /Type /Pages /Count " + pageCount + " /Kids [" + kids + "] >>\nendobj\n");
        offset[1] = out.count;
        out.ascii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        long xref = out.count;
        StringBuilder x = new StringBuilder((objects + 1) * 20 + 64);
        x.append("xref\n0 ").append(objects + 1).append("\n0000000000 65535 f \n");
        for (int i = 1; i <= objects; i++) {
            String o = Long.toString(offset[i]);
            for (int k = o.length(); k < 10; k++) x.append('0');
            x.append(o).append(" 00000 n \n");
        }
        x.append("trailer\n<< /Size ").append(objects + 1).append(" /Root 1 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        out.ascii(x.toString());
        out.flush();
    }

    /** 획 하나. 필압이 있으면 굵기가 비슷한 구간끼리 묶어서 선을 긋는다. */
    private static void stroke(StringBuilder sb, Stroke s) {
        if (s.n == 0) return;
        if (s.n == 1) { // 점: 길이 0인 선 + 둥근 끝
            sb.append(num(s.widthAt(0))).append(" w ");
            pt(sb, s.x(0), s.y(0)).append("m ");
            pt(sb, s.x(0), s.y(0)).append("l S\n");
            return;
        }
        float curW = -1;
        boolean open = false;
        for (int i = 1; i < s.n; i++) {
            float wq = Math.round((s.widthAt(i - 1) + s.widthAt(i)) / 2f * 4f) / 4f; // 0.25 단위로 묶기
            if (wq != curW) {
                if (open) sb.append("S\n");
                sb.append(num(wq)).append(" w ");
                pt(sb, s.x(i - 1), s.y(i - 1)).append("m ");
                curW = wq;
                open = true;
            }
            pt(sb, s.x(i), s.y(i)).append("l ");
        }
        if (open) sb.append("S\n");
    }

    private static StringBuilder pt(StringBuilder sb, float x, float y) {
        return sb.append(num(x)).append(' ').append(num(y)).append(' ');
    }

    /** 소수점 한 자리 숫자 (지역 설정과 관계없이 항상 '.' 사용). */
    static String num(float v) {
        int t = Math.round(v * 10f);
        StringBuilder sb = new StringBuilder(8);
        if (t < 0) {
            sb.append('-');
            t = -t;
        }
        sb.append(t / 10);
        if (t % 10 != 0) sb.append('.').append(t % 10);
        return sb.toString();
    }

    /** 쓴 바이트 수를 세는 출력 (목차 위치 계산용). */
    private static final class Counting extends OutputStream {
        private final OutputStream os;
        long count;

        Counting(OutputStream os) {
            this.os = os;
        }

        void ascii(String s) throws IOException {
            write(s.getBytes(StandardCharsets.ISO_8859_1));
        }

        @Override
        public void write(int b) throws IOException {
            os.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            os.write(b, off, len);
            count += len;
        }

        @Override
        public void flush() throws IOException {
            os.flush();
        }
    }
}
