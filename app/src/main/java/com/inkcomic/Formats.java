package com.inkcomic;

import java.util.Locale;

/** 파일 이름과 MIME 형식으로 만화/그림 여부를 판단한다. */
final class Formats {
    private Formats() {}

    private static final String[] IMAGE_EXT = {
            ".jpg", ".jpeg", ".jpe", ".jfif", ".jif", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif", ".avif"
    };
    private static final String[] COMIC_EXT = {".cbz", ".zip", ".pdf"};

    static boolean isImageName(String name) {
        return endsWithAny(name, IMAGE_EXT);
    }

    static boolean isImage(String name, String mime) {
        return (mime != null && mime.startsWith("image/")) || isImageName(name);
    }

    static boolean isComic(String name, String mime) {
        if (endsWithAny(name, COMIC_EXT)) return true;
        if (mime == null) return false;
        return mime.equals("application/pdf")
                || mime.equals("application/zip")
                || mime.equals("application/x-zip-compressed")
                || mime.equals("application/x-cbz")
                || mime.equals("application/vnd.comicbook+zip");
    }

    private static boolean endsWithAny(String name, String[] exts) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        for (String e : exts) if (n.endsWith(e)) return true;
        return false;
    }
}
