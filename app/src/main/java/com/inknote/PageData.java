package com.inknote;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 한 쪽의 획들과 되돌리기 기록.
 * 파일 형식 (빅엔디언): "INK1", 획 수, 획마다 {색, 굵기, 필압 여부, 점 수, 점마다 {x×20, y×20 (short), 필압×255 (byte)}}.
 * 좌표를 0.05 단위 정수로 저장해서 한 획이 수백 바이트 수준으로 작다.
 */
final class PageData {
    private static final int MAGIC = 0x494E4B31; // "INK1"
    private static final int MAX_UNDO = 300;

    final ArrayList<Stroke> strokes = new ArrayList<>();
    private final ArrayList<Op> undo = new ArrayList<>(), redo = new ArrayList<>();
    private Op erasing;

    /** 되돌리기 한 단계: 획 추가 또는 지우기(여러 획). */
    private static final class Op {
        final boolean add;
        final ArrayList<Stroke> list = new ArrayList<>();
        final ArrayList<Integer> idx = new ArrayList<>();

        Op(boolean add) {
            this.add = add;
        }
    }

    // ------------------------------------------------------------ 편집

    void addStroke(Stroke s) {
        strokes.add(s);
        Op op = new Op(true);
        op.list.add(s);
        op.idx.add(strokes.size() - 1);
        push(op);
    }

    /** 지우개로 문지르기 시작 (한 번 문지른 것이 되돌리기 한 단계). */
    void beginErase() {
        erasing = new Op(false);
    }

    /** (x, y) 반지름 r 안에 닿는 획을 지운다. 지운 획들을 돌려준다 (화면 갱신용). */
    List<Stroke> eraseAt(float x, float y, float r) {
        ArrayList<Stroke> gone = null;
        for (int i = strokes.size() - 1; i >= 0; i--) {
            Stroke s = strokes.get(i);
            if (s.hits(x, y, r)) {
                strokes.remove(i);
                if (erasing == null) erasing = new Op(false);
                erasing.list.add(s);
                erasing.idx.add(i);
                if (gone == null) gone = new ArrayList<>();
                gone.add(s);
            }
        }
        return gone;
    }

    void endErase() {
        if (erasing != null && !erasing.list.isEmpty()) push(erasing);
        erasing = null;
    }

    /** 이 쪽의 모든 획을 지운다 (되돌리기 가능). */
    List<Stroke> clear() {
        ArrayList<Stroke> all = new ArrayList<>(strokes);
        beginErase();
        for (int i = strokes.size() - 1; i >= 0; i--) {
            erasing.list.add(strokes.remove(i));
            erasing.idx.add(i);
        }
        endErase();
        return all;
    }

    private void push(Op op) {
        undo.add(op);
        if (undo.size() > MAX_UNDO) undo.remove(0);
        redo.clear();
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }

    /** 되돌리기. 바뀐 획들을 돌려준다 (없으면 null). */
    List<Stroke> undo() {
        if (undo.isEmpty()) return null;
        Op op = undo.remove(undo.size() - 1);
        if (op.add) {
            strokes.remove(op.list.get(0));
        } else {
            for (int k = op.list.size() - 1; k >= 0; k--) {
                strokes.add(Math.min(op.idx.get(k), strokes.size()), op.list.get(k));
            }
        }
        redo.add(op);
        return op.list;
    }

    List<Stroke> redo() {
        if (redo.isEmpty()) return null;
        Op op = redo.remove(redo.size() - 1);
        if (op.add) {
            strokes.add(Math.min(op.idx.get(0), strokes.size()), op.list.get(0));
        } else {
            for (Stroke s : op.list) strokes.remove(s);
        }
        undo.add(op);
        return op.list;
    }

    // ------------------------------------------------------------ 저장

    /** 저장용 사본 (저장은 다른 스레드에서 한다). */
    ArrayList<Stroke> snapshot() {
        return new ArrayList<>(strokes);
    }

    static void write(File f, List<Stroke> list) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 1 << 15));
        try {
            out.writeInt(MAGIC);
            out.writeInt(list.size());
            for (Stroke s : list) {
                out.writeInt(s.color);
                out.writeFloat(s.width);
                out.writeByte(s.pressure ? 1 : 0);
                out.writeInt(s.n);
                for (int i = 0; i < s.n; i++) {
                    out.writeShort(q(s.x(i)));
                    out.writeShort(q(s.y(i)));
                    out.writeByte(Math.round(Math.max(0f, Math.min(1f, s.p(i))) * 255));
                }
            }
        } finally {
            out.close();
        }
        if (!tmp.renameTo(f)) {
            if (!f.delete() || !tmp.renameTo(f)) throw new IOException("저장 실패");
        }
    }

    static PageData read(File f) throws IOException {
        PageData d = new PageData();
        if (!f.isFile()) return d;
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 15));
        try {
            if (in.readInt() != MAGIC) throw new IOException("쪽 파일 형식이 다릅니다");
            int count = in.readInt();
            for (int k = 0; k < count; k++) {
                int color = in.readInt();
                float width = in.readFloat();
                boolean pr = in.readByte() != 0;
                int n = in.readInt();
                if (n < 0 || n > 1_000_000) throw new IOException("쪽 파일이 손상되었습니다");
                Stroke s = new Stroke(color, width, pr);
                for (int i = 0; i < n; i++) {
                    float x = (in.readShort() & 0xFFFF) / 20f;
                    float y = (in.readShort() & 0xFFFF) / 20f;
                    float p = (in.readByte() & 0xFF) / 255f;
                    s.add(x, y, p);
                }
                d.strokes.add(s);
            }
        } finally {
            in.close();
        }
        return d;
    }

    /** 0.05 단위 정수 (0 ~ 3276.75 쪽 단위). */
    private static short q(float v) {
        int i = Math.round(v * 20f);
        return (short) Math.max(0, Math.min(65535, i));
    }
}
