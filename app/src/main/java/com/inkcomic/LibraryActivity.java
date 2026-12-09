package com.inkcomic;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;

/**
 * 서재: 고른 폴더 안의 만화를 쪽 단위로 넘겨 보는 목록 (스크롤 없음 → 전자잉크에 적합).
 * 앱을 켜면 마지막에 보던 책을 바로 연다 (설정에서 끌 수 있음).
 */
public final class LibraryActivity extends Activity {
    static final String EXTRA_NO_RESUME = "noResume";
    private static final int REQ_TREE = 1, REQ_FILE = 2;
    private static final String HELP = "'폴더 선택'을 눌러 만화가 있는 폴더를 고르세요.\n\n"
            + "CBZ · ZIP · PDF 파일과 그림 폴더를 볼 수 있습니다.";

    private static final class Item {
        final String id, name;
        final boolean dir;

        Item(String id, String name, boolean dir) {
            this.id = id;
            this.name = name;
            this.dir = dir;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayList<String> pathIds = new ArrayList<>(), pathNames = new ArrayList<>();
    private final ArrayList<Integer> pageStack = new ArrayList<>();
    private final ArrayList<Item> items = new ArrayList<>();

    private SharedPreferences prefs;
    private Uri tree;
    private int imageCount, listPage, rows = 8, loadToken;
    private String message = HELP;

    private LinearLayout list;
    private TextView resume, pathLabel, pageLabel, autoButton;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = Settings.prefs(this);
        buildUi();
        restorePath();
        if (saved == null && !getIntent().getBooleanExtra(EXTRA_NO_RESUME, false)
                && prefs.getBoolean("autoResume", true) && prefs.getString("last_uri", null) != null) {
            openLast();
        }
        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderList(); // 읽은 위치 표시 갱신
    }

    // ---------------------------------------------------------------- 화면 구성

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        int pad = Ui.dp(this, 8);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout head = Ui.row(this);
        TextView title = Ui.text(this, "InkComic", 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(Ui.button(this, "파일 열기", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_FILE);
            }
        }), Ui.wrap(this));
        head.addView(Ui.button(this, "폴더 선택", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE);
            }
        }), Ui.wrap(this));
        root.addView(head);

        resume = Ui.button(this, "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openLast();
            }
        });
        resume.setSingleLine(true);
        resume.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        root.addView(resume, Ui.full(this));

        LinearLayout pathRow = Ui.row(this);
        pathRow.addView(Ui.button(this, "▲ 위로", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goUp();
            }
        }), Ui.wrap(this));
        pathLabel = Ui.text(this, "", 15);
        pathLabel.setSingleLine(true);
        pathLabel.setEllipsize(TextUtils.TruncateAt.START);
        pathLabel.setPadding(Ui.dp(this, 8), 0, 0, 0);
        pathRow.addView(pathLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(pathRow);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int n = Math.max(3, (b - t) / Ui.dp(LibraryActivity.this, 64));
                if (n != rows) {
                    rows = n;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            renderList();
                        }
                    });
                }
            }
        });

        LinearLayout foot = Ui.row(this);
        foot.addView(Ui.button(this, "◀ 이전", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                flip(-1);
            }
        }), Ui.wrap(this));
        pageLabel = Ui.text(this, "", 15);
        pageLabel.setGravity(Gravity.CENTER);
        foot.addView(pageLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        foot.addView(Ui.button(this, "다음 ▶", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                flip(1);
            }
        }), Ui.wrap(this));
        root.addView(foot);

        autoButton = Ui.button(this, "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit().putBoolean("autoResume", !prefs.getBoolean("autoResume", true)).apply();
                updateHeader();
            }
        });
        root.addView(autoButton, Ui.full(this));

        setContentView(root);
    }

    private void updateHeader() {
        String last = prefs.getString("last_uri", null);
        if (last == null) {
            resume.setVisibility(View.GONE);
        } else {
            resume.setVisibility(View.VISIBLE);
            String prog = progress(last);
            resume.setText("▶ 이어 읽기: " + prefs.getString("last_name", "") + (prog.isEmpty() ? "" : "  (" + prog + ")"));
        }
        pathLabel.setText(TextUtils.join(" / ", pathNames));
        autoButton.setText("앱을 켜면 이어 읽기: " + (prefs.getBoolean("autoResume", true) ? "켬" : "끔"));
    }

    private void renderList() {
        updateHeader();
        list.removeAllViews();
        int extra = imageCount > 0 ? 1 : 0;
        int total = items.size() + extra;
        int pages = Math.max(1, (total + rows - 1) / rows);
        if (total == 0) {
            pageLabel.setText("");
            TextView m = Ui.text(this, message == null ? "" : message, 17);
            m.setGravity(Gravity.CENTER);
            list.addView(m, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            return; // 불러오는 중에는 listPage 를 건드리지 않는다 (위로 갔을 때 보던 쪽 유지)
        }
        listPage = Math.max(0, Math.min(listPage, pages - 1));
        pageLabel.setText((listPage + 1) + " / " + pages);
        for (int k = 0; k < rows; k++) {
            int idx = listPage * rows + k;
            View row = idx < total ? makeRow(idx - extra) : new View(this);
            list.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
    }

    /** i == -1: 지금 폴더의 그림들을 한 권으로 보기. */
    private View makeRow(int i) {
        final String label, prog;
        final View.OnClickListener click;
        if (i < 0) {
            final String dirId = pathIds.get(pathIds.size() - 1);
            final String dirName = pathNames.get(pathNames.size() - 1);
            final Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, dirId);
            label = "▶ 이 폴더의 그림 보기 (" + imageCount + "장)";
            prog = progress(u.toString());
            click = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openReader(u, dirName, true);
                }
            };
        } else {
            final Item it = items.get(i);
            if (it.dir) {
                label = "▸ " + it.name;
                prog = "";
                click = new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        pageStack.add(listPage);
                        pathIds.add(it.id);
                        pathNames.add(it.name);
                        savePath();
                        listPage = 0;
                        load();
                    }
                };
            } else {
                final Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, it.id);
                label = it.name;
                prog = progress(u.toString());
                click = new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openReader(u, it.name, false);
                    }
                };
            }
        }
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.underline(this));
        row.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        row.setOnClickListener(click);
        TextView name = Ui.text(this, label, 18);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!prog.isEmpty()) {
            TextView p = Ui.text(this, prog, 15);
            p.setPadding(Ui.dp(this, 8), 0, 0, 0);
            row.addView(p);
        }
        return row;
    }

    private String progress(String key) {
        int p = prefs.getInt("p:" + key, -1), n = prefs.getInt("n:" + key, 0);
        if (p < 0 || n <= 0) return "";
        if (p >= n - 1) return "다 읽음";
        return (p + 1) + "/" + n;
    }

    private void flip(int d) {
        listPage += d;
        renderList();
    }

    private void goUp() {
        if (pathIds.size() <= 1) return;
        pathIds.remove(pathIds.size() - 1);
        pathNames.remove(pathNames.size() - 1);
        listPage = pageStack.isEmpty() ? 0 : pageStack.remove(pageStack.size() - 1);
        savePath();
        load();
    }

    // ---------------------------------------------------------------- 폴더 읽기

    private void load() {
        final int token = ++loadToken;
        items.clear();
        imageCount = 0;
        message = tree == null ? HELP : "불러오는 중…";
        renderList();
        if (tree == null) return;

        final Uri t = tree;
        final String dirId = pathIds.get(pathIds.size() - 1);
        final ContentResolver cr = getContentResolver();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final ArrayList<Item> found = new ArrayList<>();
                int images = 0;
                String err = null;
                Cursor c = null;
                try {
                    c = cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(t, dirId), new String[]{
                            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE},
                            null, null, null);
                    if (c == null) throw new IllegalStateException();
                    while (c.moveToNext()) {
                        String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                        if (name == null || name.startsWith(".")) continue;
                        if (Document.MIME_TYPE_DIR.equals(mime)) found.add(new Item(id, name, true));
                        else if (Formats.isComic(name, mime)) found.add(new Item(id, name, false));
                        else if (Formats.isImage(name, mime)) images++;
                    }
                } catch (Exception e) {
                    err = "폴더를 읽을 수 없습니다.\n'폴더 선택'으로 다시 골라 주세요.";
                } finally {
                    if (c != null) c.close();
                }
                Collections.sort(found, new Comparator<Item>() {
                    @Override
                    public int compare(Item a, Item b) {
                        if (a.dir != b.dir) return a.dir ? -1 : 1;
                        return NaturalOrder.INSTANCE.compare(a.name, b.name);
                    }
                });
                final int imgs = images;
                final String error = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (token != loadToken) return;
                        items.clear();
                        items.addAll(found);
                        imageCount = imgs;
                        message = error != null ? error : "이 폴더에는 만화가 없습니다.";
                        renderList();
                    }
                });
            }
        }, "list").start();
    }

    private void restorePath() {
        String t = prefs.getString("tree", null);
        if (t == null) return;
        tree = Uri.parse(t);
        String ids = prefs.getString("path_ids", ""), names = prefs.getString("path_names", "");
        if (!ids.isEmpty()) {
            String[] a = ids.split("\n", -1), b = names.split("\n", -1);
            if (a.length == b.length) {
                for (int i = 0; i < a.length; i++) {
                    pathIds.add(Uri.decode(a[i]));
                    pathNames.add(Uri.decode(b[i]));
                }
            }
        }
        if (pathIds.isEmpty()) resetPath();
    }

    private void resetPath() {
        pathIds.clear();
        pathNames.clear();
        pageStack.clear();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        pathIds.add(rootId);
        String n = rootId.substring(rootId.lastIndexOf(':') + 1);
        n = n.substring(n.lastIndexOf('/') + 1);
        pathNames.add(n.isEmpty() ? "저장소" : n);
        savePath();
    }

    private void savePath() {
        StringBuilder a = new StringBuilder(), b = new StringBuilder();
        for (int i = 0; i < pathIds.size(); i++) {
            if (i > 0) {
                a.append('\n');
                b.append('\n');
            }
            a.append(Uri.encode(pathIds.get(i)));
            b.append(Uri.encode(pathNames.get(i)));
        }
        prefs.edit().putString("path_ids", a.toString()).putString("path_names", b.toString()).apply();
    }

    // ---------------------------------------------------------------- 열기

    private void pick(Intent i, int req) {
        try {
            startActivityForResult(i, req);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "이 기기에는 파일 선택 화면이 없습니다", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri u = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (RuntimeException ignored) {
            // 영구 권한을 못 받아도 이번에는 열 수 있다
        }
        if (req == REQ_TREE) {
            if (tree != null && !tree.equals(u)) {
                try {
                    getContentResolver().releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (RuntimeException ignored) {
                    // 이미 없음
                }
            }
            tree = u;
            prefs.edit().putString("tree", u.toString()).apply();
            resetPath();
            listPage = 0;
            load();
        } else if (req == REQ_FILE) {
            openReader(u, Sources.displayName(this, u), false);
        }
    }

    private void openLast() {
        String u = prefs.getString("last_uri", null);
        if (u == null) return;
        openReader(Uri.parse(u), prefs.getString("last_name", null), prefs.getBoolean("last_dir", false));
    }

    private void openReader(Uri u, String name, boolean dir) {
        Intent i = new Intent(this, ReaderActivity.class);
        i.setData(u);
        i.putExtra(ReaderActivity.EXTRA_NAME, name);
        i.putExtra(ReaderActivity.EXTRA_DIR, dir);
        startActivity(i);
        overridePendingTransition(0, 0);
    }

    // ---------------------------------------------------------------- 키

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                if (e.getRepeatCount() == 0) flip(1);
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
                if (e.getRepeatCount() == 0) flip(-1);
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
}
