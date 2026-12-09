package com.inknote;

import android.content.ContentResolver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;

import java.io.IOException;
import java.io.OutputStream;

/** 노트 전체를 PDF 로 (안드로이드 내장 PdfDocument, 획은 선으로 들어가 확대해도 깨끗하다). */
final class PdfExport {
    private PdfExport() {}

    static void write(ContentResolver cr, Uri uri, Note note) throws IOException {
        int pw = 595; // A 계열 너비(포인트), 높이는 노트 비율대로
        int ph = Math.round(pw * note.aspect);
        Renderer.Xf xf = new Renderer.Xf(pw / Note.PAGE_W, 0, 0);
        Paint paint = Renderer.pen();
        PdfDocument doc = new PdfDocument();
        try {
            for (int i = 0; i < note.pages.size(); i++) {
                PageData d = PageData.read(note.pageFile(i));
                PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pw, ph, i + 1).create());
                Canvas c = page.getCanvas();
                for (Stroke s : d.strokes) Renderer.stroke(c, s, xf, paint);
                doc.finishPage(page);
            }
            OutputStream out = cr.openOutputStream(uri);
            if (out == null) throw new IOException("파일을 열 수 없습니다");
            try {
                doc.writeTo(out);
            } finally {
                out.close();
            }
        } finally {
            doc.close();
        }
    }
}
