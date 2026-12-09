package com.inkcomic;

import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;

/** 그림 파일이 들어 있는 폴더 하나를 한 권으로 본다. */
final class FolderSource implements PageSource {
    private final ContentResolver cr;
    private final ArrayList<Uri> pages = new ArrayList<>();
    private int cachedIndex = -1;
    private byte[] cachedBytes;

    FolderSource(ContentResolver cr, Uri dirDocUri) throws IOException {
        this.cr = cr;
        String treeId = DocumentsContract.getTreeDocumentId(dirDocUri);
        Uri tree = DocumentsContract.buildTreeDocumentUri(dirDocUri.getAuthority(), treeId);
        String dirId = DocumentsContract.getDocumentId(dirDocUri);
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId);

        final ArrayList<String[]> found = new ArrayList<>();
        Cursor c = cr.query(kids, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
        if (c == null) throw new IOException("폴더를 읽을 수 없습니다");
        try {
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (name == null || name.startsWith(".")) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                if (Formats.isImage(name, mime)) found.add(new String[]{id, name});
            }
        } finally {
            c.close();
        }
        Collections.sort(found, new Comparator<String[]>() {
            @Override
            public int compare(String[] a, String[] b) {
                return NaturalOrder.INSTANCE.compare(a[1], b[1]);
            }
        });
        for (String[] f : found) pages.add(DocumentsContract.buildDocumentUriUsingTree(tree, f[0]));
    }

    @Override
    public String note() {
        return null;
    }

    @Override
    public int count() {
        return pages.size();
    }

    private byte[] bytes(int i) throws IOException {
        if (i != cachedIndex) {
            cachedBytes = null;
            InputStream in = cr.openInputStream(pages.get(i));
            if (in == null) throw new FileNotFoundException();
            cachedBytes = Images.readAll(in);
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
    public void close() {
        cachedBytes = null;
    }
}
