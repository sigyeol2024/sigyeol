package com.inkcomic;

import android.content.Context;
import android.content.SharedPreferences;

/** 보기 설정. 모든 책에 공통으로 적용된다. */
final class Settings {
    static final int RTL = 0, FIT = 1, CROP = 2, SPLIT = 3, CONTRAST = 4,
            REFRESH = 5, VOL = 6, TAP = 7, ORIENT = 8, PAGENUM = 9, SHARPEN = 10, BOLD = 11,
            QUALITY = 12, CLARITY = 13, VSWIPE = 14;
    private static final String[] KEYS = {
            "rtl", "fit", "crop", "split", "contrast", "refresh", "vol", "tap", "orient", "pagenum",
            "sharpen", "bold", "quality", "clarity", "vswipe"};
    private static final int[] DEFAULTS = {1, 0, 1, 1, 1, 0, 0, 0, 0, 0, 1, 0, 1, 0, 0};
    private static final int[] REFRESH_EVERY = {0, 1, 5, 10};

    final int[] v = new int[KEYS.length];

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ink", Context.MODE_PRIVATE);
    }

    static Settings load(SharedPreferences p) {
        Settings s = new Settings();
        for (int i = 0; i < KEYS.length; i++) s.v[i] = p.getInt("s_" + KEYS[i], DEFAULTS[i]);
        return s;
    }

    void save(SharedPreferences p, int key) {
        p.edit().putInt("s_" + KEYS[key], v[key]).apply();
    }

    Settings copy() {
        Settings s = new Settings();
        System.arraycopy(v, 0, s.v, 0, v.length);
        return s;
    }

    boolean rtl() { return v[RTL] != 0; }
    boolean fitWidth() { return v[FIT] != 0; }
    boolean crop() { return v[CROP] != 0; }
    boolean split() { return v[SPLIT] != 0; }
    int contrast() { return v[CONTRAST]; }
    int refreshEvery() { return REFRESH_EVERY[v[REFRESH] % REFRESH_EVERY.length]; }
    boolean volumeUpIsNext() { return v[VOL] != 0; }
    boolean tapInvert() { return v[TAP] != 0; }
    int orientation() { return v[ORIENT]; }
    boolean pageNumber() { return v[PAGENUM] != 0; }
    int sharpen() { return v[SHARPEN]; }
    boolean bold() { return v[BOLD] != 0; }
    boolean sharpScaling() { return v[QUALITY] != 0; }
    int clarity() { return v[CLARITY]; }
    /** 위아래 밀기: 0 밝기(앱 안), 1 밝기(기기 전체), 2 쪽 넘기기 */
    int verticalSwipe() { return v[VSWIPE]; }
}
