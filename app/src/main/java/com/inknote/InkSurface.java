package com.inknote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewConfiguration;

import java.util.List;

/**
 * 필기면. 쪽 전체를 비트맵 하나에 그려 두고, 펜이 움직이면 방금 그은 조각만 비트맵에 더한 뒤
 * 그 작은 사각형만 화면에 보낸다 (SurfaceView 부분 갱신). 전자잉크는 바뀐 영역만 다시 그리므로
 * 화면 전체를 갱신하는 것보다 펜 반응이 훨씬 빠르다.
 *
 * 펜: 쓰기. 펜 뒤쪽(지우개 쪽): 닿은 획 지우기. 손가락: 좌우로 밀기 = 쪽 넘기기, 탭 = 메뉴,
 * 두 손가락 탭 = 되돌리기, 세 손가락 탭 = 다시 하기. 펜이 화면 가까이 있을 때 손바닥은 무시한다.
 */
@SuppressLint("ViewConstructor")
final class InkSurface extends SurfaceView implements SurfaceHolder.Callback {
    interface Listener {
        void onStrokeDone();

        void onSwipe(int dir); // 1 다음 쪽, -1 이전 쪽

        void onTap();

        void onUndoGesture();

        void onRedoGesture();

        boolean fingerDraws();

        float penWidth();

        boolean pressureKnown();

        void onPressureSeen();
    }

    private static final float ERASER_R = 18f;       // 지우개 반지름 (쪽 단위, 약 2mm)
    private static final long PALM_MS = 600;         // 펜을 뗀 뒤 이 시간 동안 손가락 무시

    private final Listener listener;
    private final SurfaceHolder holder;
    private final Paint paint = Renderer.pen();
    private final Rect dirty = new Rect(), tmp = new Rect();
    private final float slop;

    private Bitmap buf;
    private Canvas bufCanvas;
    private Renderer.Xf xf;
    private Note note;
    private PageData page;
    private boolean surfaceReady;

    // 펜
    private boolean penDown, erasing;
    private int penId = -1;
    private Stroke cur;
    private float minP = 2, maxP = -1;
    private long lastPenAt;

    // 손가락
    private boolean fingerIgnored, fingerMoved, fingerDrawing;
    private int fingerMax;
    private float fx, fy;
    private long fingerAt;

    InkSurface(Context c, Listener l) {
        super(c);
        listener = l;
        holder = getHolder();
        holder.setFormat(PixelFormat.OPAQUE);
        holder.addCallback(this);
        slop = Math.max(ViewConfiguration.get(c).getScaledTouchSlop() * 1.5f,
                12 * getResources().getDisplayMetrics().density);
    }

    void setPage(Note n, PageData d) {
        note = n;
        page = d;
        cur = null;
        penDown = false;
        penId = -1;
        rebuild();
        present(null);
    }

    PageData page() {
        return page;
    }

    // ------------------------------------------------------------ 그리기

    @Override
    public void surfaceCreated(SurfaceHolder h) {
        surfaceReady = true;
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int format, int w, int hh) {
        surfaceReady = true;
        if (buf == null || buf.getWidth() != w || buf.getHeight() != hh) {
            if (buf != null) buf.recycle();
            buf = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888);
            bufCanvas = new Canvas(buf);
            rebuild();
        }
        present(null);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        surfaceReady = false;
    }

    /** 쪽 전체를 다시 그린다. */
    private void rebuild() {
        if (buf == null || note == null) return;
        xf = Renderer.Xf.fit(buf.getWidth(), buf.getHeight(), note.pageH());
        redrawRegion(null);
    }

    /** 비트맵의 region 부분만 다시 그린다 (null 이면 전체). */
    private void redrawRegion(Rect region) {
        if (bufCanvas == null || page == null) return;
        bufCanvas.save();
        if (region != null) bufCanvas.clipRect(region);
        bufCanvas.drawColor(Color.WHITE);
        for (Stroke s : page.strokes) {
            if (region != null) {
                Renderer.bounds(s, xf, tmp);
                if (!Rect.intersects(tmp, region)) continue;
            }
            Renderer.stroke(bufCanvas, s, xf, paint);
        }
        bufCanvas.restore();
    }

    /** 비트맵의 r 부분을 화면에 보낸다 (null 이면 전체). */
    void present(Rect r) {
        if (!surfaceReady || buf == null) return;
        Canvas c;
        try {
            c = r == null ? holder.lockCanvas() : holder.lockCanvas(new Rect(r));
        } catch (RuntimeException e) {
            return;
        }
        if (c == null) return;
        try {
            c.drawBitmap(buf, 0, 0, null);
        } finally {
            holder.unlockCanvasAndPost(c);
        }
    }

    /** 잔상 제거: 검은 화면을 한 번 보냈다가 다시 그린다. */
    void flash() {
        if (!surfaceReady) return;
        Canvas c = holder.lockCanvas();
        if (c == null) return;
        c.drawColor(Color.BLACK);
        holder.unlockCanvasAndPost(c);
        postDelayed(new Runnable() {
            @Override
            public void run() {
                present(null);
            }
        }, 160);
    }

    /** 획 목록이 바뀐 뒤(되돌리기 등) 그 부분만 다시 그린다. */
    void refresh(List<Stroke> changed) {
        if (changed == null || changed.isEmpty() || xf == null) return;
        Rect u = null;
        for (Stroke s : changed) {
            Renderer.bounds(s, xf, tmp);
            if (u == null) u = new Rect(tmp);
            else u.union(tmp);
        }
        redrawRegion(u);
        present(u);
    }

    void refreshAll() {
        rebuild();
        present(null);
    }

    // ------------------------------------------------------------ 입력

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        if (isPen(e, 0)) lastPenAt = SystemClock.uptimeMillis(); // 펜이 가까이 있음 → 손바닥 무시
        return super.onHoverEvent(e);
    }

    private static boolean isPen(MotionEvent e, int i) {
        int t = e.getToolType(i);
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (page == null || xf == null) return true;
        int a = e.getActionMasked();
        int ai = e.getActionIndex();

        // 펜이 새로 닿음 (손바닥이 먼저 닿아 있어도 펜은 따로 따라간다)
        if (penId < 0 && (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN)) {
            boolean pen = isPen(e, ai);
            if (pen || (a == MotionEvent.ACTION_DOWN && listener.fingerDraws())) {
                fingerDrawing = !pen;
                fingerIgnored = true; // 이번 동작은 손가락 제스처가 아니다
                penId = e.getPointerId(ai);
                penStart(e, ai);
                return true;
            }
        }
        if (penId >= 0) {
            int pi = e.findPointerIndex(penId);
            boolean penUp = (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_POINTER_UP)
                    && e.getPointerId(ai) == penId;
            if (a == MotionEvent.ACTION_CANCEL || pi < 0) {
                penEnd(e, -1);
            } else if (penUp) {
                penEnd(e, ai);
            } else if (a == MotionEvent.ACTION_MOVE) {
                int hs = e.getHistorySize();
                for (int h = 0; h < hs; h++) {
                    penMove(e.getHistoricalX(pi, h), e.getHistoricalY(pi, h), e.getHistoricalPressure(pi, h));
                }
                penMove(e.getX(pi), e.getY(pi), e.getPressure(pi));
                flush();
            }
            return true;
        }
        fingerEvent(e, a);
        return true;
    }

    private void penStart(MotionEvent e, int i) {
        penDown = true;
        if (Build.VERSION.SDK_INT >= 30) requestUnbufferedDispatch(e); // 입력을 모아 두지 않고 바로 받는다
        erasing = e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER
                || (e.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_SECONDARY)) != 0;
        dirty.setEmpty();
        float x = e.getX(i), y = e.getY(i);
        if (erasing) {
            page.beginErase();
            eraseAt(x, y);
        } else {
            cur = new Stroke(Color.BLACK, listener.penWidth(), listener.pressureKnown() && !fingerDrawing);
            minP = 2;
            maxP = -1;
            addPoint(x, y, e.getPressure(i));
            Renderer.dot(bufCanvas, cur, xf, paint);
            Renderer.around(x, y, cur.maxRadius() * xf.s + 2, tmp);
            dirty.union(tmp);
        }
        flush();
    }

    /** i: 펜 포인터 위치 (-1 이면 취소: 마지막 점 없이 끝낸다) */
    private void penEnd(MotionEvent e, int i) {
        if (i >= 0) penMove(e.getX(i), e.getY(i), e.getPressure(i));
        flush();
        if (erasing) {
            page.endErase();
        } else if (cur != null) {
            page.addStroke(cur);
            if (!fingerDrawing && cur.n > 5 && maxP - minP > 0.15f && !listener.pressureKnown()) {
                listener.onPressureSeen(); // 이 펜은 필압을 보낸다 → 다음 획부터 필압 반영
            }
        }
        cur = null;
        penDown = false;
        penId = -1;
        erasing = false;
        lastPenAt = SystemClock.uptimeMillis();
        listener.onStrokeDone();
    }

    private void penMove(float x, float y, float p) {
        if (erasing) {
            eraseAt(x, y);
            return;
        }
        if (cur == null) return;
        float px = xf.px(x), py = xf.py(y);
        float lx = cur.x(cur.n - 1), ly = cur.y(cur.n - 1);
        float dx = px - lx, dy = py - ly;
        if (dx * dx + dy * dy < 0.16f) return; // 0.4 쪽 단위보다 가까운 점은 버린다
        addPoint(x, y, p);
        Renderer.segment(bufCanvas, cur, cur.n - 1, xf, paint);
        float r = cur.maxRadius() * xf.s + 2;
        Renderer.around(xf.vx(lx), xf.vy(ly), r, tmp);
        dirty.union(tmp);
        Renderer.around(x, y, r, tmp);
        dirty.union(tmp);
    }

    private void addPoint(float x, float y, float p) {
        if (p < minP) minP = p;
        if (p > maxP) maxP = p;
        cur.add(Math.max(0, xf.px(x)), Math.max(0, xf.py(y)), Math.max(0f, Math.min(1f, p)));
    }

    private void eraseAt(float x, float y) {
        List<Stroke> gone = page.eraseAt(xf.px(x), xf.py(y), ERASER_R);
        if (gone == null) return;
        Rect u = null;
        for (Stroke s : gone) {
            Renderer.bounds(s, xf, tmp);
            if (u == null) u = new Rect(tmp);
            else u.union(tmp);
        }
        redrawRegion(u);
        dirty.union(u);
    }

    private void flush() {
        if (dirty.isEmpty()) return;
        present(dirty);
        dirty.setEmpty();
    }

    private void fingerEvent(MotionEvent e, int a) {
        long now = SystemClock.uptimeMillis();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                fingerIgnored = now - lastPenAt < PALM_MS; // 펜을 쓰는 중 닿은 손바닥
                fingerMoved = false;
                fingerMax = 1;
                fx = e.getX();
                fy = e.getY();
                fingerAt = now;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                fingerMax = Math.max(fingerMax, e.getPointerCount());
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(e.getX() - fx) > slop || Math.abs(e.getY() - fy) > slop) fingerMoved = true;
                break;
            case MotionEvent.ACTION_UP:
                if (fingerIgnored || now - lastPenAt < PALM_MS) {
                    fingerIgnored = false;
                    break;
                }
                long dt = now - fingerAt;
                float dx = e.getX() - fx, dy = e.getY() - fy;
                if (fingerMax == 2 && dt < 500 && !fingerMoved) listener.onUndoGesture();
                else if (fingerMax == 3 && dt < 500 && !fingerMoved) listener.onRedoGesture();
                else if (fingerMax == 1) {
                    if (Math.abs(dx) > getWidth() * 0.15f && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        listener.onSwipe(dx < 0 ? 1 : -1);
                    } else if (!fingerMoved && dt < 600) {
                        listener.onTap();
                    }
                }
                break;
            default:
                break;
        }
    }
}
