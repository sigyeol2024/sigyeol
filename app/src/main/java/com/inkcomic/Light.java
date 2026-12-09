package com.inkcomic;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import java.io.File;
import java.util.Locale;

/**
 * Bigme 기기 프론트라이트 제어.
 * Bigme 는 안드로이드 표준 밝기 설정을 프론트라이트에 쓰지 않는다. 대신 LM3630A 칩에
 * 직접 값을 보내야 한다 (/dev/lm3630a, 차가운 빛 0x7901 / 따뜻한 빛 0x7902).
 * 밝기 단계는 Bigme 자체 설정과 같은 0~36 이며, 단계마다 칩에 보내는 실제 값은 아래 표를 따른다.
 * (Bigme B7 Pro 에서 확인된 KOReader 패치 koreader-bigme-frontlight 의 표와 같다.)
 */
final class Light {
    private Light() {}

    static final int MAX_LEVEL = 36;
    private static final int COLD = 0x7901;
    private static final int[] RAW = {
            0, 2, 20, 30, 40, 50, 60, 70, 80, 90,
            102, 108, 114, 120, 126, 132, 138, 144, 150, 156,
            162, 168, 174, 180, 188, 192, 198, 204, 206, 208,
            210, 212, 214, 216, 218, 220, 222};
    private static final Uri PROVIDER = Uri.parse("content://com.xrz.SettingProvider");

    private static Boolean loaded;

    private static native int nativeIoctl(int request, int value);

    /** Bigme 프론트라이트 칩이 있는 기기인가 */
    static boolean isBigme() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND + " " + Build.MODEL).toLowerCase(Locale.ROOT);
        return m.contains("bigme") || m.contains("hibreak") || new File("/dev/lm3630a").exists();
    }

    private static boolean load() {
        if (loaded == null) {
            try {
                System.loadLibrary("inklight");
                loaded = true;
            } catch (Throwable t) {
                loaded = false;
            }
        }
        return loaded;
    }

    /** 지금 Bigme 밝기 단계 (0~36). 모르면 -1. */
    static int level(ContentResolver cr) {
        try {
            int v = android.provider.Settings.System.getInt(cr, "ColdValue", -1);
            return v >= 0 && v <= MAX_LEVEL ? v : -1;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /**
     * 밝기 단계를 바꾼다. 성공하면 null, 실패하면 이유.
     * syncSettings 가 true 면 Bigme 자체 밝기 화면에도 같은 값이 보이게 설정값도 바꾼다
     * ('시스템 설정 수정' 권한이 있어야 하며, 없으면 빛만 바뀐다).
     */
    static String setLevel(Context c, int level, boolean syncSettings) {
        level = Math.max(0, Math.min(MAX_LEVEL, level));
        if (!load()) return "밝기 조절 모듈을 불러오지 못했습니다";
        int rc;
        try {
            rc = nativeIoctl(COLD, RAW[level]);
        } catch (Throwable t) {
            return "밝기 조절 모듈 오류";
        }
        if (rc != 0) return "이 기기의 프론트라이트에 접근할 수 없습니다 (오류 " + (-rc) + ")";
        if (syncSettings) sync(c.getContentResolver(), level);
        return null;
    }

    private static void sync(ContentResolver cr, int level) {
        put(cr, "ColdValue", level);
        put(cr, "screen_brightness_cold", RAW[level]);
        try {
            if (android.provider.Settings.System.getInt(cr, "LightMode", -1) == 4) put(cr, "LightUser_Brightness", level);
        } catch (RuntimeException ignored) {
            // 읽을 수 없으면 사용자 프리셋은 건드리지 않는다
        }
    }

    private static void put(ContentResolver cr, String key, int value) {
        try {
            Bundle b = new Bundle();
            b.putString("name", key);
            b.putInt("type", 1);
            b.putInt("value", value);
            cr.call(PROVIDER, "setting_put_data_system", null, b);
        } catch (RuntimeException ignored) {
            // 동기화 실패는 무시 (빛은 이미 바뀌었다)
        }
    }
}
