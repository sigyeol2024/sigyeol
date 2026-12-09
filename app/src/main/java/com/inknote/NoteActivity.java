package com.inknote;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 앱 전체가 이 화면 하나: 켜면 바로 종이.
 * 펜으로 쓰고 펜 뒤쪽으로 지운다. 볼륨 아래 = 다음 쪽 (마지막 쪽이면 새 쪽), 볼륨 위 = 이전 쪽.
 * 손가락은 위아래로 끌어 프론트라이트 밝기를 바꾸는 데만 쓴다. 획을 쓸 때마다 잠시 뒤 자동 저장한다.
 *
 * 밝기는 이 앱 안에서만 바뀐다: 다른 앱으로 나가면 원래 밝기로 되돌리고, 돌아오면 다시 적용한다.
 * 화면이 꺼질 때는 조명을 건드리지 않는다 (칩에 값을 쓰면 꺼진 조명이 다시 켜지기 때문).
 */
public final class NoteActivity extends Activity implements InkSurface.Listener {
    private static final float PEN_WIDTH = 5f; // 쪽 단위 (쪽 너비 1000 ≈ 107mm 이므로 약 0.5mm)

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private HandlerThread ioThread;
    private Handler io;
    private InkSurface ink;
    private Note note;
    private int index;
    private boolean dirty, loading;
    private boolean bigme, bigmeWarned;
    private int bigmeOriginal = -1, bigmeApplied = -1, brightShown = -1;
    private float brightStart, brightNow;
    private final Runnable saveSoon = new Runnable() {
        @Override
        public void run() {
            saveNow();
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = Prefs.get(this);
        note = openOrCreate();
        if (note == null) {
            Toast.makeText(this, "노트를 만들 수 없습니다", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        ioThread = new HandlerThread("io");
        ioThread.start();
        io = new Handler(ioThread.getLooper());
        ink = new InkSurface(this, this);
        setContentView(ink);
        hideSystemUi();
        bigme = Light.isBigme();
        if (!bigme) setWindowBrightness(prefs.getFloat("brightness", -1f));
        int start = saved != null ? saved.getInt("page", note.last) : note.last;
        openPage(Math.max(0, Math.min(start, note.pages.size() - 1)));
    }

    /** 마지막에 쓰던 노트를 열고, 없으면 새로 만든다. */
    private Note openOrCreate() {
        String last = prefs.getString("lastNote", null);
        if (last != null) {
            try {
                return Note.load(new File(last));
            } catch (IOException | RuntimeException ignored) {
                // 없거나 망가졌으면 새로 만든다
            }
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float aspect = Math.max(dm.widthPixels, dm.heightPixels) / (float) Math.min(dm.widthPixels, dm.heightPixels);
        try {
            Note n = Note.create(Prefs.root(this), "노트", aspect, 0);
            prefs.edit().putString("lastNote", n.dir.getPath()).apply();
            return n;
        } catch (IOException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 쪽 열기/저장

    /** 지금 쪽 저장 → 다음 쪽 읽기 (모든 파일 작업은 저장 스레드 하나에서 차례로). */
    private void openPage(final int i) {
        saveNow();
        loading = true;
        index = i;
        note.last = i;
        final File f = note.pageFile(i);
        io.post(new Runnable() {
            @Override
            public void run() {
                PageData d;
                try {
                    d = PageData.read(f);
                } catch (IOException e) {
                    d = new PageData();
                }
                final PageData page = d;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        loading = false;
                        ink.setPage(note, page);
                        saveMeta();
                    }
                });
            }
        });
    }

    private void saveNow() {
        ui.removeCallbacks(saveSoon);
        if (!dirty || ink == null || ink.page() == null) return;
        dirty = false;
        final List<Stroke> snap = ink.page().snapshot();
        final File f = note.pageFile(index);
        io.post(new Runnable() {
            @Override
            public void run() {
                try {
                    PageData.write(f, snap);
                } catch (IOException e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(NoteActivity.this, "저장하지 못했습니다", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        });
        saveMeta();
    }

    private void saveMeta() {
        final Note n = note;
        io.post(new Runnable() {
            @Override
            public void run() {
                try {
                    n.save();
                } catch (IOException ignored) {
                    // 다음 저장 때 다시 시도
                }
            }
        });
    }

    private void go(int dir) {
        if (loading) return;
        int target = index + dir;
        if (target < 0) return;
        if (target >= note.pages.size()) {
            if (ink.page().strokes.isEmpty()) return; // 빈 쪽 뒤로는 새 쪽을 만들지 않는다
            note.insertPage(note.pages.size());
        }
        openPage(target);
    }

    // ---------------------------------------------------------------- 필기면 콜백

    @Override
    public void onStrokeDone() {
        dirty = true;
        ui.removeCallbacks(saveSoon);
        ui.postDelayed(saveSoon, 1500);
    }

    @Override
    public float penWidth() {
        return PEN_WIDTH;
    }

    @Override
    public boolean pressureKnown() {
        return prefs.getBoolean("pressure", false);
    }

    @Override
    public void onPressureSeen() {
        prefs.edit().putBoolean("pressure", true).apply();
    }

    // ---------------------------------------------------------------- 밝기 (손가락으로 위아래로 끌기)

    @Override
    public void onBrightnessStart() {
        if (bigme) {
            int cur = bigmeApplied >= 0 ? bigmeApplied : Light.level(getContentResolver());
            brightStart = cur >= 0 ? cur / (float) Light.MAX_LEVEL : 0.5f;
        } else {
            float w = getWindow().getAttributes().screenBrightness;
            brightStart = w >= 0 ? w : systemBrightness();
        }
        brightNow = brightStart;
        brightShown = -1;
        bigmeWarned = false;
    }

    @Override
    public void onBrightnessDrag(float amount) {
        float b = Math.max(0f, Math.min(1f, brightStart + amount));
        if (bigme) {
            int lvl = Math.round(b * Light.MAX_LEVEL);
            if (lvl == bigmeApplied && brightShown >= 0) return;
            String err = Light.setLevel(this, lvl, false);
            if (err != null) {
                if (!bigmeWarned) Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                bigmeWarned = true;
                return;
            }
            bigmeApplied = lvl;
            brightShown = lvl;
            ink.setOverlay("밝기 " + lvl + " / " + Light.MAX_LEVEL, 0);
        } else {
            brightNow = b;
            setWindowBrightness(b);
            int pct = Math.round(b * 100);
            if (brightShown < 0 || Math.abs(pct - brightShown) >= 5 || pct == 0 || pct == 100) {
                brightShown = pct; // 전자잉크는 다시 그리기가 느려서 5% 단위로만 표시를 바꾼다
                ink.setOverlay("밝기 " + pct + "%", 0);
            }
        }
    }

    @Override
    public void onBrightnessEnd() {
        if (brightShown < 0) return;
        if (bigme) {
            ink.setOverlay("밝기 " + bigmeApplied + " / " + Light.MAX_LEVEL, 900);
            if (bigmeApplied >= 0) prefs.edit().putInt("bigme_level", bigmeApplied).apply();
        } else {
            ink.setOverlay("밝기 " + Math.round(brightNow * 100) + "%", 900);
            prefs.edit().putFloat("brightness", brightNow).apply();
        }
    }

    private float systemBrightness() {
        try {
            int v = android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0f, Math.min(1f, v / 255f));
        } catch (RuntimeException e) {
            return 0.5f;
        }
    }

    private void setWindowBrightness(float b) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = b < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : b;
        getWindow().setAttributes(lp);
    }

    private final Runnable bigmeReapply = new Runnable() {
        @Override
        public void run() {
            if (!screenOn()) return; // 화면이 꺼져 있으면 조명을 건드리지 않는다
            int saved = prefs.getInt("bigme_level", -1);
            if (saved >= 0 && Light.setLevel(NoteActivity.this, saved, false) == null) bigmeApplied = saved;
        }
    };

    /** 들어올 때 이 앱에서 정한 밝기로 (기기가 깨어나며 원래 값을 다시 켜는 경우를 위해 조금 뒤 한 번 더). */
    private void bigmeEnter() {
        bigmeOriginal = Light.level(getContentResolver());
        bigmeApplied = -1;
        int saved = prefs.getInt("bigme_level", -1);
        if (saved >= 0 && saved != bigmeOriginal) {
            bigmeReapply.run();
            ui.postDelayed(bigmeReapply, 700);
        }
    }

    /** 다른 앱으로 나갈 때 원래 밝기로. 화면을 꺼서 멈춘 경우에는 아무것도 하지 않는다. */
    private void bigmeLeave() {
        ui.removeCallbacks(bigmeReapply);
        if (screenOn() && bigmeApplied >= 0 && bigmeOriginal >= 0 && bigmeApplied != bigmeOriginal) {
            Light.setLevel(this, bigmeOriginal, false);
        }
        bigmeApplied = -1;
    }

    /** 화면이 켜져 있고 사용 중인지 (꺼지는 중이면 false). */
    private boolean screenOn() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (RuntimeException e) {
            return true;
        }
    }

    // ---------------------------------------------------------------- 키·수명주기

    @Override
    protected void onResume() {
        super.onResume();
        if (bigme) bigmeEnter();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                if (e.getRepeatCount() == 0) go(1);
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
                if (e.getRepeatCount() == 0) go(-1);
                return true;
            default:
                return super.onKeyDown(code, e);
        }
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_PAGE_UP) return true;
        return super.onKeyUp(code, e);
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", index);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (bigme) bigmeLeave();
        // 화면을 끄거나 다른 앱으로 갈 때는 바로 저장하고, 다 써질 때까지 (최대 2초) 기다린다
        if (note == null || io == null) return;
        saveNow();
        saveMeta();
        final CountDownLatch done = new CountDownLatch(1);
        io.post(new Runnable() {
            @Override
            public void run() {
                done.countDown();
            }
        });
        try {
            done.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (ioThread != null) ioThread.quitSafely();
    }
}
