package com.inknote;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/**
 * 노트 한 권 = 폴더 하나: meta.properties + 쪽마다 p{번호}.ink.
 * 쪽 순서는 meta 의 번호 목록으로 정해서, 쪽을 끼워 넣거나 지워도 파일 이름을 바꿀 필요가 없다.
 */
final class Note {
    static final float PAGE_W = 1000f;

    final File dir;
    String title;
    float aspect;   // 쪽 높이 / 너비
    int template;   // 0 빈 종이, 1 줄, 2 모눈, 3 점
    final ArrayList<Integer> pages = new ArrayList<>();
    int nextId, last;
    long updated;

    private Note(File dir) {
        this.dir = dir;
    }

    float pageH() {
        return PAGE_W * aspect;
    }

    static Note create(File root, String title, float aspect, int template) throws IOException {
        File dir = new File(root, "n" + System.currentTimeMillis());
        while (dir.exists()) dir = new File(root, "n" + System.nanoTime());
        if (!dir.mkdirs()) throw new IOException("노트 폴더를 만들 수 없습니다");
        Note n = new Note(dir);
        n.title = title;
        n.aspect = Math.max(0.5f, Math.min(3f, aspect));
        n.template = template;
        n.pages.add(1);
        n.nextId = 2;
        n.save();
        return n;
    }

    static Note load(File dir) throws IOException {
        Properties p = new Properties();
        Reader r = new InputStreamReader(new FileInputStream(new File(dir, "meta.properties")), StandardCharsets.UTF_8);
        try {
            p.load(r);
        } finally {
            r.close();
        }
        Note n = new Note(dir);
        n.title = p.getProperty("title", "노트");
        n.aspect = parseF(p.getProperty("aspect"), 1.33f);
        n.template = parseI(p.getProperty("template"), 0);
        for (String s : p.getProperty("pages", "1").split(",")) {
            int id = parseI(s.trim(), -1);
            if (id > 0) n.pages.add(id);
        }
        if (n.pages.isEmpty()) n.pages.add(1);
        int maxId = 0;
        for (int id : n.pages) maxId = Math.max(maxId, id);
        n.nextId = Math.max(parseI(p.getProperty("next"), 0), maxId + 1);
        n.last = Math.max(0, Math.min(parseI(p.getProperty("last"), 0), n.pages.size() - 1));
        n.updated = parseL(p.getProperty("updated"), dir.lastModified());
        return n;
    }

    void save() throws IOException {
        updated = System.currentTimeMillis();
        Properties p = new Properties();
        p.setProperty("title", title);
        p.setProperty("aspect", Float.toString(aspect));
        p.setProperty("template", Integer.toString(template));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(pages.get(i));
        }
        p.setProperty("pages", sb.toString());
        p.setProperty("next", Integer.toString(nextId));
        p.setProperty("last", Integer.toString(last));
        p.setProperty("updated", Long.toString(updated));
        File tmp = new File(dir, "meta.properties.tmp");
        Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8);
        try {
            p.store(w, null);
        } finally {
            w.close();
        }
        File f = new File(dir, "meta.properties");
        if (!tmp.renameTo(f)) {
            if (!f.delete() || !tmp.renameTo(f)) throw new IOException("노트 정보를 저장할 수 없습니다");
        }
    }

    File pageFile(int index) {
        return new File(dir, "p" + pages.get(index) + ".ink");
    }

    /** at 위치에 빈 쪽을 끼워 넣는다. */
    void insertPage(int at) {
        pages.add(Math.max(0, Math.min(at, pages.size())), nextId++);
    }

    /**
     * at 위치의 쪽을 목록에서 뺀다 (마지막 한 쪽은 빼지 않고 빈 쪽으로 바꾼다).
     * 지울 파일을 돌려주며, 실제 삭제는 저장 스레드에서 한다.
     */
    File removePage(int at) {
        File f = pageFile(at);
        if (pages.size() > 1) pages.remove(at);
        else pages.set(0, nextId++);
        return f;
    }

    void delete() {
        File[] fs = dir.listFiles();
        if (fs != null) for (File f : fs) if (!f.delete()) f.deleteOnExit();
        if (!dir.delete()) dir.deleteOnExit();
    }

    /** root 안의 모든 노트, 최근 고친 순. */
    static List<Note> list(File root) {
        ArrayList<Note> out = new ArrayList<>();
        File[] ds = root.listFiles();
        if (ds != null) {
            for (File d : ds) {
                if (!d.isDirectory() || !new File(d, "meta.properties").isFile()) continue;
                try {
                    out.add(load(d));
                } catch (IOException ignored) {
                    // 망가진 노트는 목록에서 뺀다
                }
            }
        }
        Collections.sort(out, new Comparator<Note>() {
            @Override
            public int compare(Note a, Note b) {
                return Long.compare(b.updated, a.updated);
            }
        });
        return out;
    }

    private static int parseI(String s, int d) {
        try {
            return s == null ? d : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return d;
        }
    }

    private static long parseL(String s, long d) {
        try {
            return s == null ? d : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return d;
        }
    }

    private static float parseF(String s, float d) {
        try {
            return s == null ? d : Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return d;
        }
    }
}
