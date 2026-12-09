package com.inknote;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 앱 전체가 이 화면 하나: 켜면 바로 종이.
 * 펜으로 쓰고 펜 뒤쪽으로 지운다. 볼륨 아래 = 다음 쪽 (마지막 쪽이면 새 쪽), 볼륨 위 = 이전 쪽.
 * 볼륨키를 2초 길게 누르면 노트 전체를 PDF 로 다운로드/InkNote 폴더에 저장한다.
 * 손가락은 위아래로 끌어 프론트라이트 밝기를 바꾸는 데만 쓴다. 획을 쓸 때마다 잠시 뒤 자동 저장한다.
 *
 * 밝기는 이 앱 안에서만 바뀐다: 다른 앱으로 나가면 원래 밝기로 되돌리고, 돌아오면 다시 적용한다.
 * 화면이 꺼질 때는 조명을 건드리지 않는다 (칩에 값을 쓰면 꺼진 조명이 다시 켜지기 때문).
 */
public final class NoteActivity extends Activity implements InkSurface.Listener {
    private static final float PEN_WIDTH = 5f; // 쪽 단위 (쪽 너비 1000 ≈ 107mm 이므로 약 0.5mm)
    private static final long LONG_PRESS_MS = 2000; // 볼륨키를 이만큼 누르고 있으면 PDF 저장
    private static final int REQ_PDF = 1;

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
    private int heldKey;
    private boolean longFired, exporting;
    private File[] pendingExport;
    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            longFired = true;
            exportPdf();
        }
    };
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

    /** 볼륨키: 짧게 = 쪽 넘기기 (키를 뗄 때), 2초 길게 = PDF 저장 */
    private static int keyDir(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return 1;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
                return -1;
            default:
                return 0;
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (keyDir(code) == 0) return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) {
            heldKey = code;
            longFired = false;
            ui.removeCallbacks(longPress);
            ui.postDelayed(longPress, LONG_PRESS_MS);
        }
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        int d = keyDir(code);
        if (d == 0) return super.onKeyUp(code, e);
        if (code == heldKey) {
            ui.removeCallbacks(longPress);
            if (!longFired) go(d);
            heldKey = 0;
        }
        return true;
    }

    // ---------------------------------------------------------------- PDF 저장

    private void exportPdf() {
        if (exporting || note == null) return;
        saveNow(); // 지금 쪽부터 저장 (같은 저장 스레드에서 PDF 보다 먼저 실행된다)
        final File[] files = new File[note.pages.size()];
        for (int i = 0; i < files.length; i++) files[i] = note.pageFile(i);
        final float aspect = note.aspect;
        final String name = "InkNote_" + new SimpleDateFormat("yyyyMMdd_HHmm", Locale.KOREA).format(new Date()) + ".pdf";
        if (Build.VERSION.SDK_INT < 29) { // 오래된 기기: 저장할 곳을 직접 고른다
            pendingExport = files;
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/pdf").putExtra(Intent.EXTRA_TITLE, name);
            try {
                startActivityForResult(i, REQ_PDF);
            } catch (RuntimeException ex) {
                Toast.makeText(this, "이 기기에서는 PDF를 저장할 수 없습니다", Toast.LENGTH_LONG).show();
            }
            return;
        }
        exporting = true;
        Toast.makeText(this, files.length + "쪽을 PDF로 저장하는 중…", Toast.LENGTH_SHORT).show();
        final ContentResolver cr = getContentResolver();
        io.post(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    saveToDownloads(cr, name, files, aspect);
                    msg = "다운로드/InkNote 폴더에 저장했습니다\n" + name;
                } catch (IOException | RuntimeException ex) {
                    msg = "PDF로 저장하지 못했습니다";
                }
                finishExport(msg);
            }
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        final File[] files = pendingExport;
        pendingExport = null;
        if (req != REQ_PDF || res != RESULT_OK || data == null || data.getData() == null || files == null) return;
        final Uri uri = data.getData();
        final ContentResolver cr = getContentResolver();
        final float aspect = note.aspect;
        exporting = true;
        Toast.makeText(this, files.length + "쪽을 PDF로 저장하는 중…", Toast.LENGTH_SHORT).show();
        io.post(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    writePdf(cr, uri, files, aspect);
                    msg = "PDF로 저장했습니다";
                } catch (IOException | RuntimeException ex) {
                    msg = "PDF로 저장하지 못했습니다";
                }
                finishExport(msg);
            }
        });
    }

    /** 다운로드/InkNote 폴더에 바로 저장 (Android 10 이상, 권한 필요 없음). 실패하면 만들던 파일을 지운다. */
    @TargetApi(29)
    private static void saveToDownloads(ContentResolver cr, String name, File[] files, float aspect) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/InkNote");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("파일을 만들 수 없습니다");
        try {
            writePdf(cr, uri, files, aspect);
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, v, null, null);
        } catch (IOException | RuntimeException ex) {
            try {
                cr.delete(uri, null, null);
            } catch (RuntimeException ignored) {
                // 지우지 못해도 그만
            }
            throw ex;
        }
    }

    /** 저장 스레드에서 실행: 한 쪽씩 읽어 바로 써 내려간다. */
    private static void writePdf(ContentResolver cr, Uri uri, final File[] files, float aspect) throws IOException {
        OutputStream raw = cr.openOutputStream(uri);
        if (raw == null) throw new IOException("파일을 열 수 없습니다");
        OutputStream out = new BufferedOutputStream(raw, 1 << 16);
        try {
            PdfWriter.write(out, files.length, aspect, new PdfWriter.Pages() {
                @Override
                public List<Stroke> read(int i) throws IOException {
                    return PageData.read(files[i]).strokes;
                }
            }, null);
        } finally {
            out.close();
        }
    }

    private void finishExport(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                exporting = false;
                Toast.makeText(NoteActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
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
