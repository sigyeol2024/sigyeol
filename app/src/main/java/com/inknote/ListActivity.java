package com.inknote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/** 노트 목록. 스크롤 없이 쪽 단위로 넘긴다. 앱을 켜면 마지막 노트를 바로 연다. */
public final class ListActivity extends Activity {
    static final String EXTRA_NO_RESUME = "noResume";

    private SharedPreferences prefs;
    private final ArrayList<Note> notes = new ArrayList<>();
    private LinearLayout list;
    private TextView pageLabel, autoButton;
    private int listPage, rows = 8;
    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA);

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = Prefs.get(this);
        buildUi();
        String last = prefs.getString("lastNote", null);
        if (saved == null && !getIntent().getBooleanExtra(EXTRA_NO_RESUME, false)
                && prefs.getBoolean("autoOpen", true) && last != null && new File(last).isDirectory()) {
            open(new File(last));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        notes.clear();
        notes.addAll(Note.list(Prefs.root(this)));
        render();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        int pad = Ui.dp(this, 8);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout head = Ui.row(this);
        TextView title = Ui.text(this, "InkNote", 22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(Ui.button(this, "＋ 새 노트", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                newNote();
            }
        }), Ui.wrap(this));
        root.addView(head);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int n = Math.max(3, (b - t) / Ui.dp(ListActivity.this, 64));
                if (n != rows) {
                    rows = n;
                    list.post(new Runnable() {
                        @Override
                        public void run() {
                            render();
                        }
                    });
                }
            }
        });

        LinearLayout foot = Ui.row(this);
        foot.addView(Ui.button(this, "◀ 이전", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listPage--;
                render();
            }
        }), Ui.wrap(this));
        pageLabel = Ui.text(this, "", 15);
        pageLabel.setGravity(Gravity.CENTER);
        foot.addView(pageLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        foot.addView(Ui.button(this, "다음 ▶", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                listPage++;
                render();
            }
        }), Ui.wrap(this));
        root.addView(foot);

        autoButton = Ui.button(this, "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs.edit().putBoolean("autoOpen", !prefs.getBoolean("autoOpen", true)).apply();
                render();
            }
        });
        root.addView(autoButton, Ui.full(this));
        setContentView(root);
    }

    private void render() {
        list.removeAllViews();
        autoButton.setText("앱을 켜면 마지막 노트 열기: " + (prefs.getBoolean("autoOpen", true) ? "켬" : "끔"));
        int pages = Math.max(1, (notes.size() + rows - 1) / rows);
        listPage = Math.max(0, Math.min(listPage, pages - 1));
        pageLabel.setText(notes.isEmpty() ? "" : (listPage + 1) + " / " + pages);
        if (notes.isEmpty()) {
            TextView m = Ui.text(this, "'＋ 새 노트'를 눌러 시작하세요.\n\n펜으로 쓰고, 펜 뒤쪽으로 지웁니다.", 17);
            m.setGravity(Gravity.CENTER);
            list.addView(m, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            return;
        }
        for (int k = 0; k < rows; k++) {
            int i = listPage * rows + k;
            View row = i < notes.size() ? makeRow(notes.get(i)) : new View(this);
            list.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        if (notes.size() > 0) {
            TextView hint = Ui.text(this, "노트를 길게 누르면 지울 수 있습니다", 13);
            hint.setGravity(Gravity.CENTER);
            list.addView(hint);
        }
    }

    private View makeRow(final Note n) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.underline(this));
        row.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        TextView name = Ui.text(this, n.title, 18);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView info = Ui.text(this, n.pages.size() + "쪽 · " + fmt.format(new Date(n.updated)), 14);
        info.setPadding(Ui.dp(this, 8), 0, 0, 0);
        row.addView(info);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                open(n.dir);
            }
        });
        row.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                confirmDelete(n);
                return true;
            }
        });
        return row;
    }

    private void confirmDelete(final Note n) {
        new AlertDialog.Builder(this)
                .setMessage("'" + n.title + "' 노트를 지울까요?\n지운 노트는 되살릴 수 없습니다.")
                .setPositiveButton("지우기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        n.delete();
                        if (n.dir.getPath().equals(prefs.getString("lastNote", null))) {
                            prefs.edit().remove("lastNote").apply();
                        }
                        notes.remove(n);
                        render();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void newNote() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float aspect = Math.max(dm.widthPixels, dm.heightPixels) / (float) Math.min(dm.widthPixels, dm.heightPixels);
        try {
            Note n = Note.create(Prefs.root(this), "노트 " + fmt.format(new Date()), aspect, 0);
            open(n.dir);
        } catch (IOException e) {
            Toast.makeText(this, "노트를 만들 수 없습니다", Toast.LENGTH_LONG).show();
        }
    }

    private void open(File dir) {
        Intent i = new Intent(this, NoteActivity.class).putExtra(NoteActivity.EXTRA_DIR, dir.getPath());
        startActivity(i);
        overridePendingTransition(0, 0);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_PAGE_DOWN) {
            if (e.getRepeatCount() == 0) {
                listPage++;
                render();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_PAGE_UP) {
            if (e.getRepeatCount() == 0) {
                listPage--;
                render();
            }
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_PAGE_UP) return true;
        return super.onKeyUp(code, e);
    }
}
