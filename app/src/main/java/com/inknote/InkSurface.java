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
 * 펜: 쓰기. 펜 뒤쪽(지우개 쪽): 닿은 획 지우기.
 * 손가락 하나로 위아래로 끌기: 프론트라이트 밝기. 그 밖의 손가락·손바닥은 모두 무시한다.
 * 펜이 화면 가까이 있거나 방금 뗐을 때, 손가락이 여럿 닿았을 때는 손바닥으로 보고 무시한다.
 */
@SuppressLint("ViewConstructor")
final class InkSurface extends SurfaceView implements SurfaceHolder.Callback {
    interface Listener {
        void onStrokeDone();

        void onBrightnessStart();

        /** 시작점부터 끈 양 (위로 +, 화면 높이의 60% = 1.0) */
        void onBrightnessDrag(float amount);

        void onBrightnessEnd();

        float penWidth();

        boolean pressureKnown();

        void onPressureSeen();
    }

    private static final float ERASER_R = 18f;       // 지우개 반지름 (쪽 단위, 약 2mm)
    private static final long PALM_MS = 800;         // 펜이 가까이 있거나 뗀 뒤 이 시간 동안 손가락 무시

    private final Listener listener;
    private final SurfaceHolder holder;
    private final Paint paint = Renderer.pen();
    private final Rect dirty = new Rect(), tmp = new Rect(), overlayRect = new Rect();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), box = new Paint();
    private final float slop;
    private final Runnable hideOverlay = new Runnable() {
        @Override
        public void run() {
            if (overlayRect.isEmpty()) return;
            Rect r = new Rect(overlayRect);
            overlayRect.setEmpty();
            present(r);
        }
    };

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

    // 손가락 (밝기)
    private boolean fingerIgnored, adjusting;
    private float fx, fy;

    InkSurface(Context c, Listener l) {
        super(c);
        listener = l;
        holder = getHolder();
        holder.setFormat(PixelFormat.OPAQUE);
        holder.addCallback(this);
        float d = getResources().getDisplayMetrics().density;
        slop = Math.max(ViewConfiguration.get(c).getScaledTouchSlop() * 2f, 16 * d);
        text.setColor(Color.BLACK);
        text.setTextSize(20 * d);
        text.setTextAlign(Paint.Align.CENTER);
        box.setColor(Color.BLACK);
    }

    /** 위쪽 가운데에 잠깐 보이는 안내 (밝기). hideAfterMs > 0 이면 그 뒤 사라진다. */
    void setOverlay(String msg, long hideAfterMs) {
        removeCallbacks(hideOverlay);
        if (msg != null && surfaceReady && buf != null) {
            float tw = text.measureText(msg), th = text.getTextSize(), pad = th * 0.6f;
            int cx = getWidth() / 2, top = Math.round(th * 1.5f);
            Rect r = new Rect(Math.round(cx - tw / 2 - pad), top, Math.round(cx + tw / 2 + pad), Math.round(top + th + pad * 2));
            Rect area = new Rect(r);
            if (!overlayRect.isEmpty()) area.union(overlayRect);
            Canvas c = null;
            try {
                c = holder.lockCanvas(new Rect(area));
            } catch (RuntimeException ignored) {
                // 화면이 준비되지 않음
            }
            if (c != null) {
                try {
                    c.drawBitmap(buf, 0, 0, null);
                    c.drawRect(r, box);
                    box.setColor(Color.WHITE);
                    c.drawRect(r.left + 3, r.top + 3, r.right - 3, r.bottom - 3, box);
                    box.setColor(Color.BLACK);
                    c.drawText(msg, cx, r.top + pad + th - text.descent() / 2, text);
                } finally {
                    holder.unlockCanvasAndPost(c);
                }
                overlayRect.set(r);
            }
        }
        if (hideAfterMs > 0) postDelayed(hideOverlay, hideAfterMs);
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
        if (penId < 0 && (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN)
                && isPen(e, ai)) {
            if (adjusting) { // 밝기 조절 중 펜이 닿으면 밝기 조절은 끝낸다
                adjusting = false;
                listener.onBrightnessEnd();
            }
            fingerIgnored = true;
            penId = e.getPointerId(ai);
            penStart(e, ai);
            return true;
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
        }
        fingerEvent(e, a);
        return true;
    }

    /** 손가락 하나로 위아래로 끌 때만 밝기 조절. 나머지는 무시. */
    private void fingerEvent(MotionEvent e, int a) {
        long now = SystemClock.uptimeMillis();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
                fingerIgnored = now - lastPenAt < PALM_MS; // 펜을 쓰는 중 닿은 손바닥
                adjusting = false;
                fx = e.getX();
                fy = e.getY();
                break;
            case MotionEvent.ACTION_POINTER_DOWN: // 손가락이 여럿 = 손바닥으로 본다
                fingerIgnored = true;
                if (adjusting) {
                    adjusting = false;
                    listener.onBrightnessEnd();
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (fingerIgnored) break;
                if (now - lastPenAt < PALM_MS) { // 끄는 도중 펜이 다가오면 그만
                    fingerIgnored = true;
                    if (adjusting) {
                        adjusting = false;
                        listener.onBrightnessEnd();
                    }
                    break;
                }
                if (!adjusting) {
                    float dx = Math.abs(e.getX() - fx), dy = Math.abs(e.getY() - fy);
                    if (dx > slop * 1.5f) {
                        fingerIgnored = true; // 옆으로 움직이면 손바닥으로 본다
                    } else if (dy > slop && dy > dx * 2f) {
                        adjusting = true;
                        fy = e.getY(); // 여기서부터 잰다 (갑자기 튀지 않게)
                        listener.onBrightnessStart();
                    }
                }
                if (adjusting) listener.onBrightnessDrag((fy - e.getY()) / (getHeight() * 0.6f));
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (adjusting) listener.onBrightnessEnd();
                adjusting = false;
                fingerIgnored = false;
                break;
            default:
                break;
        }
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
            cur = new Stroke(Color.BLACK, listener.penWidth(), listener.pressureKnown());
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
            if (cur.n > 5 && maxP - minP > 0.15f && !listener.pressureKnown()) {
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
}
