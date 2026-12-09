package com.inkcomic;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** 파일 내용(앞부분 4바이트)을 보고 형식을 정해 연다. 확장자는 믿지 않는다. */
final class Sources {
    private Sources() {}

    static PageSource open(Context ctx, Uri uri, boolean dir) throws IOException {
        ContentResolver cr = ctx.getContentResolver();
        if (dir) return new FolderSource(cr, uri);

        ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
        if (pfd == null) throw new FileNotFoundException();
        byte[] magic = magic(pfd);
        if (magic == null) {
            // 탐색할 수 없는 스트림(일부 클라우드 앱 등): 캐시에 복사해서 연다
            pfd.close();
            File f = copyToCache(ctx, cr, uri);
            pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            magic = magic(pfd);
            if (magic == null) {
                pfd.close();
                throw new IOException("파일을 읽을 수 없습니다");
            }
        }
        try {
            if (magic[0] == 'P' && magic[1] == 'K') return new ZipSource(pfd, ctx.getCacheDir(), uri.toString());
            if (magic[0] == 'R' && magic[1] == 'a' && magic[2] == 'r') {
                throw new IOException("CBR(RAR) 형식은 지원하지 않습니다. CBZ로 변환해 주세요.");
            }
            try {
                return new PdfSource(pfd); // %PDF 이거나, 앞에 군더더기가 붙은 PDF
            } catch (IOException | RuntimeException e) {
                throw new IOException("지원하지 않는 파일입니다 (CBZ, ZIP, PDF만 가능)");
            }
        } catch (IOException e) {
            closeQuietly(pfd);
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(pfd);
            throw new IOException("파일을 열 수 없습니다");
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        try {
            pfd.close();
        } catch (IOException ignored) {
            // 이미 닫힘
        }
    }

    private static byte[] magic(ParcelFileDescriptor pfd) {
        try {
            FileChannel ch = new FileInputStream(pfd.getFileDescriptor()).getChannel();
            if (ch.size() < 8) return null;
            ByteBuffer b = ByteBuffer.allocate(4);
            while (b.hasRemaining()) {
                if (ch.read(b, b.position()) < 0) return null;
            }
            return b.array();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static File copyToCache(Context ctx, ContentResolver cr, Uri uri) throws IOException {
        File f = new File(ctx.getCacheDir(), "stream.bin");
        InputStream in = cr.openInputStream(uri);
        if (in == null) throw new FileNotFoundException();
        FileOutputStream out = new FileOutputStream(f);
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
            out.close();
        }
        return f;
    }

    static String displayName(Context ctx, Uri uri) {
        try {
            Cursor c = ctx.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst() && c.getString(0) != null) return c.getString(0);
                } finally {
                    c.close();
                }
            }
        } catch (RuntimeException ignored) {
            // 이름을 못 얻어도 읽기에는 지장 없다
        }
        String s = uri.getLastPathSegment();
        return s == null ? "만화" : s;
    }
}
