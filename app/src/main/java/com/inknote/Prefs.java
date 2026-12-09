package com.inknote;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

final class Prefs {
    private Prefs() {}

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("note", Context.MODE_PRIVATE);
    }

    /** 노트를 두는 곳 (앱 전용 폴더: 권한 필요 없음) */
    static File root(Context c) {
        File r = new File(c.getFilesDir(), "notes");
        if (!r.isDirectory()) //noinspection ResultOfMethodCallIgnored
            r.mkdirs();
        return r;
    }
}
