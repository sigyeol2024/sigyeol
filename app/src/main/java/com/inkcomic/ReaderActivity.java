package com.inkcomic;

import android.app.Activity;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.Looper;
import android.text.TextUtils;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * 만화 보기 화면.
 * 지금 쪽과 앞뒤 한 쪽씩만 미리 만들어 두고(메모리 최소), 넘길 때는 비트맵을 옮겨 그리기만 한다.
 * 위치는 쪽을 넘길 때마다 저장하므로 앱이 언제 종료되어도 그 자리에서 다시 열린다.
 */
public final class ReaderActivity extends Activity implements ReaderView.Listener {
    static final String EXTRA_NAME = "name";
    static final String EXTRA_DIR = "dir";

    private static final Object[][] OPTIONS = {
            {Settings.RTL, "읽기 방향", new String[]{"왼쪽 → 오른쪽", "오른쪽 → 왼쪽"}},
            {Settings.FIT, "화면 맞춤", new String[]{"쪽 맞춤", "폭 맞춤"}},
            {Settings.CROP, "여백 자르기", new String[]{"끔", "켬"}},
            {Settings.SPLIT, "펼침면 나누기", new String[]{"끔", "켬"}},
            {Settings.QUALITY, "확대·축소", new String[]{"빠르게", "선명하게"}},
            {Settings.REFRESH, "잔상 제거", new String[]{"끔", "매 쪽", "5쪽마다", "10쪽마다"}},
            {Settings.CONTRAST, "진하게", new String[]{"끔", "약하게", "중간", "강하게", "최강"}},
            {Settings.SHARPEN, "선명하게", new String[]{"끔", "약하게", "중간", "강하게"}},
            {Settings.CLARITY, "윤곽 강조", new String[]{"끔", "약하게", "강하게"}},
            {Settings.BOLD, "글자 굵게", new String[]{"끔", "켬"}},
            {Settings.VOL, "볼륨키", new String[]{"아래 = 다음", "위 = 다음"}},
            {Settings.TAP, "좌우 탭", new String[]{"기본", "반대로"}},
            {Settings.VSWIPE, "위아래 밀기", new String[]{"밝기 (앱 안)", "밝기 (기기 전체)", "쪽 넘기기"}},
            {Settings.ORIENT, "화면 방향", new String[]{"자동", "세로", "가로"}},
            {Settings.PAGENUM, "쪽 번호", new String[]{"숨김", "표시"}},
    };

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SparseArray<Page> cache = new SparseArray<>();
    private final HashSet<Integer> pending = new HashSet<>();

    private SharedPreferences prefs;
    private Settings s;
    private FrameLayout root;
    private ReaderView view;
    private View menu;
    private TextView menuPos;
    private SeekBar menuBar;
    private HandlerThread thread;
    private Handler worker;

    private PageSource source;
    private Uri uri;
    private String key, name;
    private boolean isDir;
    private int count;
    private int page, viewIdx; // viewIdx: 한 쪽 안의 몇 번째 화면인지 (-1 = 마지막)
    private int vw, vh;
    private Page shown;
    private int lastShownPage = -1, turns;
    private float brightStart, brightNow = -1;
    private boolean bigme, bigmeWarned;
    private int bigmeOriginal = -1, bigmeApplied = -1;
    private int brightShown = -1;
    private volatile int generation, wantPage;
    private volatile boolean dead;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = Settings.prefs(this);
        s = Settings.load(prefs);
        applyOrientation();

        uri = getIntent().getData();
        if (uri == null) {
            finish();
            return;
        }
        isDir = getIntent().getBooleanExtra(EXTRA_DIR, false);
        name = getIntent().getStringExtra(EXTRA_NAME);
        if (name == null) name = Sources.displayName(this, uri);
        key = uri.toString();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {
            // 다른 앱에서 연 파일은 영구 권한이 없을 수 있다
        }

        page = saved != null ? saved.getInt("page") : prefs.getInt("p:" + key, 0);
        viewIdx = saved != null ? saved.getInt("view") : 0;
        prefs.edit().putString("last_uri", key).putString("last_name", name).putBoolean("last_dir", isDir).apply();

        root = new FrameLayout(this);
        view = new ReaderView(this, this);
        root.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        hideSystemUi();
        view.show(null, 0, "여는 중…", null, false);
        bigme = Light.isBigme();
        applySavedBrightness();

        thread = new HandlerThread("render");
        thread.start();
        worker = new Handler(thread.getLooper());
        final Context app = getApplicationContext();
        final Uri u = uri;
        final boolean dir = isDir;
        worker.post(new Runnable() {
            @Override
            public void run() {
                try {
                    final PageSource src = Sources.open(app, u, dir);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            onSourceReady(src);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            onOpenFailed(e.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void onSourceReady(final PageSource src) {
        if (dead) {
            closeOnWorker(src);
            return;
        }
        if (src.count() == 0) {
            closeOnWorker(src);
            onOpenFailed("볼 수 있는 그림이 없습니다");
            return;
        }
        source = src;
        count = src.count();
        page = Math.max(0, Math.min(page, count - 1));
        prefs.edit().putInt("n:" + key, count).apply();
        if (src.note() != null) Toast.makeText(this, src.note(), Toast.LENGTH_LONG).show();
        show();
    }

    private void onOpenFailed(String why) {
        if (dead) return;
        if (key.equals(prefs.getString("last_uri", null))) prefs.edit().remove("last_uri").apply();
        Toast.makeText(this, "열 수 없습니다\n" + (why == null ? "알 수 없는 오류" : why), Toast.LENGTH_LONG).show();
        finish();
    }

    // ---------------------------------------------------------------- 쪽 이동

    private void show() {
        if (source == null || vw == 0) return;
        wantPage = page;
        Page p = cache.get(page);
        if (p != null) display(p);
        else request(page);
        request(page + 1);
        request(page - 1);
        for (int i = cache.size() - 1; i >= 0; i--) {
            if (Math.abs(cache.keyAt(i) - page) > 1) {
                Page old = cache.valueAt(i);
                cache.removeAt(i);
                release(old);
            }
        }
        prefs.edit().putInt("p:" + key, page).apply();
    }

    private void display(Page p) {
        List<int[]> vs = views(p);
        if (viewIdx < 0 || viewIdx >= vs.size()) viewIdx = vs.size() - 1;
        int[] v = vs.get(viewIdx);
        Bitmap b = p.parts == null ? null : p.parts[v[0]];
        boolean flash = false;
        if (lastShownPage != page) {
            if (lastShownPage >= 0) turns++;
            lastShownPage = page;
            int every = s.refreshEvery();
            flash = every > 0 && turns > 0 && turns % every == 0;
        }
        Page old = shown;
        shown = p;
        if (old != null && old != p && cache.indexOfValue(old) < 0) old.recycle();
        view.show(b, v[1], p.error, s.pageNumber() ? (page + 1) + " / " + count : null, flash);
    }

    /** 한 쪽을 몇 개의 화면으로 나눠 보는지: {부분 번호, 위쪽 위치} 목록. */
    private List<int[]> views(Page p) {
        ArrayList<int[]> list = new ArrayList<>();
        if (p.parts == null) {
            list.add(new int[]{0, 0});
            return list;
        }
        for (int i = 0; i < p.parts.length; i++) {
            int bh = p.parts[i].getHeight();
            if (bh > vh) {
                int step = Math.max(1, vh - vh / 20); // 5% 겹쳐서 이어 보기 쉽게
                for (int t = 0; ; t += step) {
                    if (t + vh >= bh) {
                        list.add(new int[]{i, bh - vh});
                        break;
                    }
                    list.add(new int[]{i, t});
                }
            } else {
                list.add(new int[]{i, 0});
            }
        }
        return list;
    }

    private void next() {
        if (source == null) return;
        Page p = cache.get(page);
        if (p != null) {
            int n = views(p).size();
            int vi = viewIdx < 0 ? n - 1 : Math.min(viewIdx, n - 1);
            if (vi + 1 < n) {
                viewIdx = vi + 1;
                display(p);
                return;
            }
        }
        if (page + 1 < count) {
            page++;
            viewIdx = 0;
            show();
        } else {
            Toast.makeText(this, "마지막 쪽입니다", Toast.LENGTH_SHORT).show();
        }
    }

    private void prev() {
        if (source == null) return;
        Page p = cache.get(page);
        if (p != null) {
            int n = views(p).size();
            int vi = viewIdx < 0 ? n - 1 : Math.min(viewIdx, n - 1);
            if (vi > 0) {
                viewIdx = vi - 1;
                display(p);
                return;
            }
        }
        if (page > 0) {
            page--;
            viewIdx = -1;
            show();
        } else {
            Toast.makeText(this, "첫 쪽입니다", Toast.LENGTH_SHORT).show();
        }
    }

    private void jump(int target) {
        if (source == null) return;
        page = Math.max(0, Math.min(target, count - 1));
        viewIdx = 0;
        show();
        if (menuBar != null) menuBar.setProgress(page);
        if (menuPos != null) menuPos.setText(posText(page));
    }

    // ---------------------------------------------------------------- 렌더링 (백그라운드 스레드 1개)

    private void request(final int pg) {
        if (pg < 0 || pg >= count || cache.get(pg) != null || pending.contains(pg)) return;
        pending.add(pg);
        final int gen = generation, w = vw, h = vh;
        final Settings snap = s.copy();
        final PageSource src = source;
        worker.post(new Runnable() {
            @Override
            public void run() {
                Page r = null;
                if (!dead && gen == generation && Math.abs(pg - wantPage) <= 1) {
                    r = PageRenderer.render(src, pg, w, h, snap);
                }
                final Page res = r;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        onRendered(pg, gen, res);
                    }
                });
            }
        });
    }

    private void onRendered(int pg, int gen, Page r) {
        if (gen == generation) pending.remove(pg);
        if (r == null) return;
        if (dead || gen != generation || Math.abs(pg - page) > 1 || cache.get(pg) != null) {
            r.recycle();
            return;
        }
        cache.put(pg, r);
        if (pg == page) display(r);
    }

    /** 설정이나 화면 크기가 바뀌면 만들어 둔 쪽을 모두 버린다. 화면에 떠 있는 것은 바뀔 때까지 둔다. */
    private void invalidateAll() {
        generation++;
        pending.clear();
        for (int i = 0; i < cache.size(); i++) {
            Page p = cache.valueAt(i);
            if (p != shown) p.recycle();
        }
        cache.clear();
    }

    private void release(Page p) {
        if (p != shown) p.recycle();
    }

    private void closeOnWorker(final PageSource src) {
        worker.post(new Runnable() {
            @Override
            public void run() {
                try {
                    src.close();
                } catch (Exception ignored) {
                    // 닫기 실패는 무시
                }
            }
        });
    }

    // ---------------------------------------------------------------- 입력

    @Override
    public void onViewSize(int w, int h) {
        if (w == vw && h == vh) return;
        vw = w;
        vh = h;
        invalidateAll();
        show();
    }

    @Override
    public void onTapZone(int zone) {
        if (menu != null) {
            hideMenu();
            return;
        }
        if (zone == 0) {
            showMenu();
            return;
        }
        boolean leftIsNext = s.rtl() ^ s.tapInvert();
        if ((zone < 0) == leftIsNext) next();
        else prev();
    }

    @Override
    public void onNav(int dir) {
        if (menu != null) hideMenu();
        else if (dir > 0) next();
        else prev();
    }

    private int keyDir(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                return s.volumeUpIsNext() ? -1 : 1;
            case KeyEvent.KEYCODE_VOLUME_UP:
                return s.volumeUpIsNext() ? 1 : -1;
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_SPACE:
                return 1;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_DPAD_UP:
                return -1;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return s.rtl() ? -1 : 1;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return s.rtl() ? 1 : -1;
            default:
                return 0;
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_MENU) {
            if (menu != null) hideMenu();
            else showMenu();
            return true;
        }
        int d = keyDir(code);
        if (d == 0) return super.onKeyDown(code, e);
        if (e.getRepeatCount() == 0) {
            if (menu != null) hideMenu();
            else if (d > 0) next();
            else prev();
        }
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (keyDir(code) != 0 || code == KeyEvent.KEYCODE_MENU) return true; // 볼륨 조절음/창 방지
        return super.onKeyUp(code, e);
    }

    @Override
    public void onBackPressed() {
        if (menu != null) hideMenu();
        else {
            super.onBackPressed();
            overridePendingTransition(0, 0);
        }
    }

    // ---------------------------------------------------------------- 밝기 (위아래로 끌기)

    @Override
    public boolean brightnessGesture() {
        return s.verticalSwipe() != 2;
    }

    @Override
    public void onBrightnessStart() {
        if (bigme) {
            int cur = bigmeApplied >= 0 ? bigmeApplied : Light.level(getContentResolver());
            brightStart = cur >= 0 ? cur / (float) Light.MAX_LEVEL : 0.5f;
            brightNow = brightStart;
            brightShown = -1;
            bigmeWarned = false;
            return;
        }
        if (s.verticalSwipe() == 1 && !canWriteSystem()) {
            requestWriteSystem();
            return;
        }
        brightStart = currentBrightness();
        brightNow = brightStart;
        brightShown = -1;
    }

    @Override
    public void onBrightnessDrag(float amount) {
        if (bigme) {
            bigmeDrag(amount);
            return;
        }
        if (s.verticalSwipe() == 1 && !canWriteSystem()) return;
        float b = Math.max(0f, Math.min(1f, brightStart + amount));
        if (Math.abs(b - brightNow) < 0.004f && brightShown >= 0) return;
        brightNow = b;
        setBrightness(b);
        int pct = Math.round(b * 100);
        if (brightShown < 0 || Math.abs(pct - brightShown) >= 5 || pct == 0 || pct == 100) {
            brightShown = pct; // 전자잉크는 다시 그리기가 느려서 5% 단위로만 표시를 바꾼다
            view.setOverlay("밝기 " + pct + "%", 0);
        }
    }

    @Override
    public void onBrightnessEnd() {
        if (brightShown < 0) return;
        if (bigme) {
            view.setOverlay("밝기 " + bigmeApplied + " / " + Light.MAX_LEVEL, 900);
            if (s.verticalSwipe() == 0 && bigmeApplied >= 0) prefs.edit().putInt("bigme_level", bigmeApplied).apply();
            return;
        }
        view.setOverlay("밝기 " + Math.round(brightNow * 100) + "%", 900);
        if (s.verticalSwipe() == 0) prefs.edit().putFloat("brightness", brightNow).apply();
    }

    // Bigme: 프론트라이트 칩을 직접 조절한다 (표준 밝기 설정이 프론트라이트에 반영되지 않는 기기)

    private void bigmeDrag(float amount) {
        float b = Math.max(0f, Math.min(1f, brightStart + amount));
        int lvl = Math.round(b * Light.MAX_LEVEL);
        if (lvl == bigmeApplied && brightShown >= 0) return;
        String err = Light.setLevel(this, lvl, s.verticalSwipe() == 1 && canWriteSystem());
        if (err != null) {
            if (!bigmeWarned) Toast.makeText(this, err, Toast.LENGTH_LONG).show();
            bigmeWarned = true;
            return;
        }
        bigmeApplied = lvl;
        brightNow = lvl / (float) Light.MAX_LEVEL;
        brightShown = lvl;
        view.setOverlay("밝기 " + lvl + " / " + Light.MAX_LEVEL, 0);
    }

    private final Runnable bigmeReapply = new Runnable() {
        @Override
        public void run() {
            int saved = prefs.getInt("bigme_level", -1);
            if (!screenOn()) return; // 화면이 꺼져 있으면 조명을 건드리지 않는다
            if (s.verticalSwipe() == 0 && saved >= 0 && Light.setLevel(ReaderActivity.this, saved, false) == null) {
                bigmeApplied = saved;
            }
        }
    };

    /** '앱 안' 모드: 들어올 때 저장한 밝기로 (기기가 깨어나며 원래 값을 다시 켜는 경우를 위해 조금 뒤 한 번 더). */
    private void bigmeEnter() {
        bigmeOriginal = Light.level(getContentResolver());
        bigmeApplied = -1;
        int saved = prefs.getInt("bigme_level", -1);
        if (s.verticalSwipe() == 0 && saved >= 0 && saved != bigmeOriginal) {
            bigmeReapply.run();
            ui.postDelayed(bigmeReapply, 700);
        }
    }

    /**
     * '앱 안' 모드: 다른 앱으로 나갈 때 원래 밝기로 되돌린다.
     * 화면을 꺼서 멈춘 경우에는 아무것도 하지 않는다: 칩에 값을 쓰면 꺼진 조명이 다시 켜지고,
     * 화면을 다시 켤 때는 Bigme 시스템이 자기 설정(원래 밝기)으로 조명을 켠다.
     */
    private void bigmeLeave() {
        ui.removeCallbacks(bigmeReapply);
        if (!screenOn()) {
            bigmeApplied = -1;
            return;
        }
        if (s.verticalSwipe() == 0 && bigmeApplied >= 0 && bigmeOriginal >= 0 && bigmeApplied != bigmeOriginal) {
            Light.setLevel(this, bigmeOriginal, false);
        }
        bigmeApplied = -1;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (bigme) bigmeEnter();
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

    @Override
    protected void onPause() {
        super.onPause();
        if (bigme) bigmeLeave();
    }

    /** 지금 밝기 (0~1). 앱에서 정한 값이 없으면 기기 설정값. */
    private float currentBrightness() {
        float w = getWindow().getAttributes().screenBrightness;
        if (s.verticalSwipe() == 0 && w >= 0) return w;
        try {
            int v = android.provider.Settings.System.getInt(getContentResolver(),
                    android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0f, Math.min(1f, v / 255f));
        } catch (RuntimeException e) {
            return 0.5f;
        }
    }

    private void setBrightness(float b) {
        if (s.verticalSwipe() == 1) {
            try {
                android.provider.Settings.System.putInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                android.provider.Settings.System.putInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS, Math.round(b * 255));
            } catch (RuntimeException e) {
                Toast.makeText(this, "기기 밝기를 바꿀 수 없습니다", Toast.LENGTH_SHORT).show();
            }
        } else {
            setWindowBrightness(b);
        }
    }

    private void setWindowBrightness(float b) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = b;
        getWindow().setAttributes(lp);
    }

    /** "앱 안" 모드면 저장해 둔 밝기를, 아니면 기기 설정을 따른다. */
    private void applySavedBrightness() {
        float b = s.verticalSwipe() == 0 ? prefs.getFloat("brightness", -1f) : -1f;
        setWindowBrightness(b < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : b);
    }

    private boolean canWriteSystem() {
        return Build.VERSION.SDK_INT < 23 || android.provider.Settings.System.canWrite(this);
    }

    private void requestWriteSystem() {
        Toast.makeText(this, "기기 밝기를 바꾸려면 '시스템 설정 수정'을 허용해 주세요", Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ignored) {
            // 설정 화면이 없는 기기
        }
    }

    // ---------------------------------------------------------------- 메뉴

    private String posText(int p) {
        return (p + 1) + " / " + count;
    }

    private void showMenu() {
        if (menu != null) return;
        FrameLayout overlay = new FrameLayout(this);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideMenu();
            }
        });

        LinearLayout top = Ui.panel(this);
        TextView title = Ui.text(this, name, 18);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        top.addView(title);
        LinearLayout r1 = Ui.row(this);
        r1.addView(Ui.button(this, "서재", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goLibrary();
            }
        }), Ui.weight(this));
        r1.addView(Ui.button(this, "처음", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                jump(0);
            }
        }), Ui.weight(this));
        r1.addView(Ui.button(this, "끝", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                jump(count - 1);
            }
        }), Ui.weight(this));
        top.addView(r1);
        overlay.addView(top, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        LinearLayout bottom = Ui.panel(this);
        menuPos = Ui.text(this, source == null ? "불러오는 중…" : posText(page), 16);
        menuPos.setGravity(Gravity.CENTER);
        bottom.addView(menuPos);
        menuBar = new SeekBar(this);
        menuBar.setMax(Math.max(0, count - 1));
        menuBar.setProgress(page);
        menuBar.setEnabled(source != null);
        menuBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                if (source != null) menuPos.setText(posText(p));
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                jump(b.getProgress());
            }
        });
        bottom.addView(menuBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));
        LinearLayout row = null;
        for (int i = 0; i < OPTIONS.length; i++) {
            if (i % 3 == 0) { // 한 줄에 3개
                row = Ui.row(this);
                bottom.addView(row);
            }
            row.addView(optionButton(i), Ui.weight(this));
        }
        overlay.addView(bottom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        menu = overlay;
    }

    private TextView optionButton(int i) {
        final int k = (Integer) OPTIONS[i][0];
        final String label = (String) OPTIONS[i][1];
        final String[] values = (String[]) OPTIONS[i][2];
        final TextView b = Ui.button(this, label + "\n" + values[s.v[k] % values.length], null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                s.v[k] = (s.v[k] + 1) % values.length;
                s.save(prefs, k);
                b.setText(label + "\n" + values[s.v[k]]);
                onSettingChanged(k);
            }
        });
        return b;
    }

    private void onSettingChanged(int k) {
        switch (k) {
            case Settings.RTL:
            case Settings.FIT:
            case Settings.CROP:
            case Settings.SPLIT:
            case Settings.CONTRAST:
            case Settings.SHARPEN:
            case Settings.BOLD:
            case Settings.QUALITY:
            case Settings.CLARITY:
                viewIdx = 0;
                invalidateAll();
                show();
                break;
            case Settings.ORIENT:
                applyOrientation();
                break;
            case Settings.VSWIPE:
                if (s.verticalSwipe() == 1 && !canWriteSystem()) requestWriteSystem();
                if (bigme) {
                    if (s.verticalSwipe() == 1 && bigmeApplied >= 0 && canWriteSystem()) {
                        Light.setLevel(this, bigmeApplied, true); // 지금 밝기를 기기 설정으로 굳힌다
                    } else if (s.verticalSwipe() == 2 && bigmeApplied >= 0 && bigmeOriginal >= 0) {
                        Light.setLevel(this, bigmeOriginal, false);
                        bigmeApplied = -1;
                    }
                } else {
                    applySavedBrightness();
                }
                break;
            case Settings.PAGENUM:
                Page p = cache.get(page);
                if (p != null) display(p);
                break;
            default:
                break;
        }
    }

    private void hideMenu() {
        if (menu == null) return;
        root.removeView(menu);
        menu = null;
        menuPos = null;
        menuBar = null;
        hideSystemUi();
    }

    private void goLibrary() {
        Intent i = new Intent(this, LibraryActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(LibraryActivity.EXTRA_NO_RESUME, true);
        startActivity(i);
        finish();
        overridePendingTransition(0, 0);
    }

    // ---------------------------------------------------------------- 화면/수명주기

    private void applyOrientation() {
        int o = s.orientation();
        setRequestedOrientation(o == 1 ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : o == 2 ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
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
        if (hasFocus && menu == null) hideSystemUi();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // 돌아왔을 때 화면은 다시 그리지 않고(전자잉크 깜빡임 방지) 앞뒤 쪽만 다시 준비한다
        if (source != null && vw > 0) {
            request(page + 1);
            request(page - 1);
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            // 대기 중에는 보고 있는 쪽만 남겨서 시스템에 덜 정리되게 한다
            for (int i = cache.size() - 1; i >= 0; i--) {
                if (cache.keyAt(i) != page) {
                    Page old = cache.valueAt(i);
                    cache.removeAt(i);
                    release(old);
                }
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
        out.putInt("view", viewIdx);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dead = true;
        if (worker != null) {
            if (source != null) closeOnWorker(source);
            thread.quitSafely();
        }
    }
}
