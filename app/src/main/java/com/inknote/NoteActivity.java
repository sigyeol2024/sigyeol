package com.inknote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 노트 쓰기 화면. 화면 전체가 종이이고, 가운데를 손가락으로 톡 치면 메뉴가 나온다.
 * 획을 하나 쓸 때마다 잠시 뒤 자동 저장한다 (파일 읽기·쓰기는 모두 저장 스레드 하나에서 차례로).
 */
public final class NoteActivity extends Activity implements InkSurface.Listener {
    static final String EXTRA_DIR = "dir";
    private static final int REQ_PDF = 1;
    private static final float[] WIDTHS = {3f, 5f, 8f}; // 쪽 단위 (쪽 너비 1000 ≈ 107mm)
    private static final String[] WIDTH_NAMES = {"가늘게", "보통", "굵게"};
    private static final int[] REFRESH = {0, 1, 5, 10};
    private static final String[] REFRESH_NAMES = {"끔", "매 쪽", "5쪽마다", "10쪽마다"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private HandlerThread ioThread;
    private Handler io;
    private FrameLayout root;
    private InkSurface ink;
    private View menu;
    private Note note;
    private int index, turns;
    private boolean dirty, loading;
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
        String dir = getIntent().getStringExtra(EXTRA_DIR);
        try {
            note = Note.load(new File(dir));
        } catch (IOException | RuntimeException e) {
            Toast.makeText(this, "노트를 열 수 없습니다", Toast.LENGTH_LONG).show();
            prefs.edit().remove("lastNote").apply();
            finish();
            return;
        }
        prefs.edit().putString("lastNote", dir).apply();
        ioThread = new HandlerThread("io");
        ioThread.start();
        io = new Handler(ioThread.getLooper());

        root = new FrameLayout(this);
        ink = new InkSurface(this, this);
        root.addView(ink, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        hideSystemUi();
        int start = saved != null ? saved.getInt("page", note.last) : note.last;
        openPage(Math.max(0, Math.min(start, note.pages.size() - 1)), false);
    }

    // ---------------------------------------------------------------- 쪽 열기/저장

    /** 쪽을 읽어서 보여 준다 (지금 쪽 저장 → 다음 쪽 읽기, 같은 스레드에서 차례로). */
    private void openPage(final int i, final boolean turned) {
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
                        if (turned) {
                            turns++;
                            int every = REFRESH[prefs.getInt("refresh", 0) % REFRESH.length];
                            if (every > 0 && turns % every == 0) ink.flash();
                        }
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
        if (target < 0) {
            Toast.makeText(this, "첫 쪽입니다", Toast.LENGTH_SHORT).show();
            return;
        }
        if (target >= note.pages.size()) {
            if (ink.page().strokes.isEmpty()) {
                Toast.makeText(this, "마지막 쪽입니다", Toast.LENGTH_SHORT).show();
                return;
            }
            note.insertPage(note.pages.size()); // 다 쓴 마지막 쪽에서 넘기면 새 쪽
        }
        openPage(target, true);
    }

    // ---------------------------------------------------------------- 필기면 콜백

    @Override
    public void onStrokeDone() {
        dirty = true;
        ui.removeCallbacks(saveSoon);
        ui.postDelayed(saveSoon, 1500);
    }

    @Override
    public void onSwipe(int dir) {
        if (menu != null) hideMenu();
        else go(dir);
    }

    @Override
    public void onTap() {
        if (menu != null) hideMenu();
        else showMenu();
    }

    @Override
    public void onUndoGesture() {
        undo();
    }

    @Override
    public void onRedoGesture() {
        redo();
    }

    @Override
    public boolean fingerDraws() {
        return prefs.getBoolean("finger", false);
    }

    @Override
    public float penWidth() {
        return WIDTHS[prefs.getInt("width", 1) % WIDTHS.length];
    }

    @Override
    public boolean pressureKnown() {
        return prefs.getBoolean("pressure", false);
    }

    @Override
    public void onPressureSeen() {
        prefs.edit().putBoolean("pressure", true).apply();
    }

    private void undo() {
        List<Stroke> ch = ink.page().undo();
        if (ch == null) {
            Toast.makeText(this, "되돌릴 것이 없습니다", Toast.LENGTH_SHORT).show();
            return;
        }
        ink.refresh(ch);
        onStrokeDone();
    }

    private void redo() {
        List<Stroke> ch = ink.page().redo();
        if (ch == null) return;
        ink.refresh(ch);
        onStrokeDone();
    }

    // ---------------------------------------------------------------- 메뉴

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
        TextView title = Ui.text(this, note.title, 18);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title);
        LinearLayout r1 = Ui.row(this);
        r1.addView(Ui.button(this, "목록", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goList();
            }
        }), Ui.weight(this));
        r1.addView(Ui.button(this, "이름 바꾸기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                rename();
            }
        }), Ui.weight(this));
        r1.addView(Ui.button(this, "PDF로 저장", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportPdf();
            }
        }), Ui.weight(this));
        top.addView(r1);
        overlay.addView(top, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        LinearLayout bottom = Ui.panel(this);
        LinearLayout nav = Ui.row(this);
        nav.addView(Ui.button(this, "◀", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideMenu();
                go(-1);
            }
        }), Ui.wrap(this));
        TextView pos = Ui.text(this, (index + 1) + " / " + note.pages.size() + " 쪽", 17);
        pos.setGravity(Gravity.CENTER);
        nav.addView(pos, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        nav.addView(Ui.button(this, "▶", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideMenu();
                go(1);
            }
        }), Ui.wrap(this));
        bottom.addView(nav);

        LinearLayout r2 = Ui.row(this);
        r2.addView(Ui.button(this, "되돌리기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                undo();
            }
        }), Ui.weight(this));
        r2.addView(Ui.button(this, "다시 하기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                redo();
            }
        }), Ui.weight(this));
        r2.addView(Ui.button(this, "쪽 지우기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDeletePage();
            }
        }), Ui.weight(this));
        bottom.addView(r2);

        LinearLayout r3 = Ui.row(this);
        r3.addView(cycle("펜 굵기", "width", WIDTH_NAMES), Ui.weight(this));
        r3.addView(cycle("잔상 제거", "refresh", REFRESH_NAMES), Ui.weight(this));
        r3.addView(toggle("손가락 쓰기", "finger"), Ui.weight(this));
        bottom.addView(r3);

        TextView help = Ui.text(this, "펜 뒤쪽: 지우개 · 두 손가락 탭: 되돌리기 · 좌우로 밀기: 쪽 넘기기", 13);
        help.setGravity(Gravity.CENTER);
        help.setPadding(0, Ui.dp(this, 6), 0, 0);
        bottom.addView(help);
        overlay.addView(bottom, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        menu = overlay;
    }

    private TextView cycle(final String label, final String key, final String[] names) {
        final TextView b = Ui.button(this, label + "\n" + names[prefs.getInt(key, key.equals("width") ? 1 : 0) % names.length], null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int nv = (prefs.getInt(key, key.equals("width") ? 1 : 0) + 1) % names.length;
                prefs.edit().putInt(key, nv).apply();
                b.setText(label + "\n" + names[nv]);
            }
        });
        return b;
    }

    private TextView toggle(final String label, final String key) {
        final TextView b = Ui.button(this, label + "\n" + (prefs.getBoolean(key, false) ? "켬" : "끔"), null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean nv = !prefs.getBoolean(key, false);
                prefs.edit().putBoolean(key, nv).apply();
                b.setText(label + "\n" + (nv ? "켬" : "끔"));
            }
        });
        return b;
    }

    private void hideMenu() {
        if (menu == null) return;
        root.removeView(menu);
        menu = null;
        hideSystemUi();
        ink.present(null); // 메뉴가 있던 자리를 다시 그린다
    }

    private void confirmDeletePage() {
        new AlertDialog.Builder(this)
                .setMessage((index + 1) + "쪽을 지울까요?")
                .setPositiveButton("지우기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        dirty = false;
                        ui.removeCallbacks(saveSoon);
                        final int at = index;
                        final File gone = note.removePage(at);
                        io.post(new Runnable() {
                            @Override
                            public void run() { // 앞서 줄 선 저장이 끝난 뒤에 지운다
                                if (gone != null && !gone.delete()) gone.deleteOnExit();
                            }
                        });
                        hideMenu();
                        openPage(Math.min(at, note.pages.size() - 1), true);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void rename() {
        final EditText et = new EditText(this);
        et.setText(note.title);
        et.setSingleLine(true);
        et.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle("노트 이름")
                .setView(et)
                .setPositiveButton("확인", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String t = et.getText().toString().trim();
                        if (!t.isEmpty()) {
                            note.title = t;
                            saveMeta();
                            hideMenu();
                        }
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void exportPdf() {
        saveNow();
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_TITLE, safeName(note.title) + ".pdf");
        try {
            startActivityForResult(i, REQ_PDF);
        } catch (RuntimeException e) {
            Toast.makeText(this, "이 기기에는 파일 저장 화면이 없습니다", Toast.LENGTH_LONG).show();
        }
    }

    private static String safeName(String s) {
        String t = s.replaceAll("[\\\\/:*?\"<>|\\n]", " ").trim();
        return t.isEmpty() ? "노트" : t;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PDF || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        final Note n = note;
        Toast.makeText(this, "PDF로 저장하는 중…", Toast.LENGTH_SHORT).show();
        io.post(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    PdfExport.write(getContentResolver(), uri, n);
                    msg = "PDF로 저장했습니다 (" + n.pages.size() + "쪽)";
                } catch (IOException | RuntimeException e) {
                    msg = "PDF로 저장하지 못했습니다";
                }
                final String m = msg;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(NoteActivity.this, m, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void goList() {
        saveNow();
        Intent i = new Intent(this, ListActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(ListActivity.EXTRA_NO_RESUME, true);
        startActivity(i);
        finish();
        overridePendingTransition(0, 0);
    }

    // ---------------------------------------------------------------- 키·수명주기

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
            case KeyEvent.KEYCODE_MENU:
                onTap();
                return true;
            default:
                return super.onKeyDown(code, e);
        }
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_PAGE_UP
                || code == KeyEvent.KEYCODE_MENU) return true;
        return super.onKeyUp(code, e);
    }

    @Override
    public void onBackPressed() {
        if (menu != null) hideMenu();
        else goList();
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
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", index);
    }

    @Override
    protected void onPause() {
        super.onPause();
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
