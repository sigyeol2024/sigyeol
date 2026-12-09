package com.inkcomic;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * 미리 만든 비트맵을 그대로 옮겨 그리기만 하는 뷰. 애니메이션 없음.
 * 탭: 왼쪽 1/3, 가운데(메뉴), 오른쪽 1/3. 좌우/상하로 밀기도 된다.
 */
@SuppressLint("ViewConstructor")
final class ReaderView extends View {
    interface Listener {
        /** -1 왼쪽, 0 가운데, 1 오른쪽 */
        void onTapZone(int zone);

        /** 1 다음, -1 이전 */
        void onNav(int dir);

        void onViewSize(int w, int h);

        /** 위아래로 끌면 밝기를 조절할지 */
        boolean brightnessGesture();

        void onBrightnessStart();

        /** 시작점부터 끈 양 (위로 +, 화면 높이의 60% = 1.0) */
        void onBrightnessDrag(float amount);

        void onBrightnessEnd();
    }

    private final Listener listener;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint box = new Paint();
    private final Paint frame = new Paint();
    private final Rect src = new Rect(), dst = new Rect();
    private final float slop;
    private Bitmap bmp;
    private int top;
    private String message, status, overlay;
    private boolean flashing;
    private float downX, downY;
    private boolean adjusting;
    private final Runnable clearOverlay = new Runnable() {
        @Override
        public void run() {
            overlay = null;
            invalidate();
        }
    };
    private final Runnable endFlash = new Runnable() {
        @Override
        public void run() {
            flashing = false;
            invalidate();
        }
    };

    ReaderView(Context c, Listener l) {
        super(c);
        listener = l;
        // 소프트웨어로 그리면 아주 긴 비트맵도 GPU 텍스처 한계 없이 일부분만 그릴 수 있다
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        float d = getResources().getDisplayMetrics().density;
        slop = Math.max(ViewConfiguration.get(c).getScaledTouchSlop() * 2f, 24 * d);
        text.setColor(Color.BLACK);
        text.setTextSize(18 * d);
        text.setTextAlign(Paint.Align.CENTER);
        box.setColor(Color.WHITE);
        frame.setColor(Color.BLACK);
    }

    void show(Bitmap b, int top, String message, String status, boolean flash) {
        this.bmp = b;
        this.top = top;
        this.message = message;
        this.status = status;
        removeCallbacks(endFlash);
        if (flash) {
            flashing = true; // 검은 화면을 한 번 그려 잔상을 지운다
            postDelayed(endFlash, 160);
        } else {
            flashing = false;
        }
        invalidate();
    }

    /** 위쪽 가운데에 잠깐 보이는 안내 (밝기 등). hideAfterMs > 0 이면 그 뒤에 사라진다. */
    void setOverlay(String text, long hideAfterMs) {
        removeCallbacks(clearOverlay);
        if (text == null ? overlay != null : !text.equals(overlay)) {
            overlay = text;
            invalidate();
        }
        if (hideAfterMs > 0) postDelayed(clearOverlay, hideAfterMs);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w > 0 && h > 0) listener.onViewSize(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (flashing) {
            c.drawColor(Color.BLACK);
            return;
        }
        c.drawColor(Color.WHITE);
        int w = getWidth(), h = getHeight();
        if (bmp != null && !bmp.isRecycled()) {
            int bw = bmp.getWidth(), bh = bmp.getHeight();
            int x = (w - bw) / 2;
            if (bh > h) {
                src.set(0, top, bw, Math.min(bh, top + h));
                dst.set(x, 0, x + bw, src.height());
                c.drawBitmap(bmp, src, dst, null);
            } else {
                c.drawBitmap(bmp, x, (h - bh) / 2, null);
            }
        } else if (message != null) {
            String[] lines = message.split("\n");
            float lh = text.getTextSize() * 1.4f;
            float y = h / 2f - (lines.length - 1) * lh / 2f;
            for (String line : lines) {
                c.drawText(line, w / 2f, y, text);
                y += lh;
            }
        }
        if (overlay != null) {
            float tw = text.measureText(overlay), pad = text.getTextSize() * 0.6f;
            float top = text.getTextSize() * 1.5f;
            c.drawRect(w / 2f - tw / 2 - pad, top - pad, w / 2f + tw / 2 + pad, top + text.getTextSize() + pad, frame);
            c.drawRect(w / 2f - tw / 2 - pad + 3, top - pad + 3, w / 2f + tw / 2 + pad - 3, top + text.getTextSize() + pad - 3, box);
            c.drawText(overlay, w / 2f, top + text.getTextSize() - text.descent() / 2, text);
        }
        if (status != null) {
            float sz = text.getTextSize() * 0.8f;
            Paint p = new Paint(text);
            p.setTextSize(sz);
            p.setTextAlign(Paint.Align.RIGHT);
            float tw = p.measureText(status);
            float pad = sz * 0.3f;
            c.drawRect(w - tw - pad * 3, h - sz - pad * 2, w, h, box);
            c.drawText(status, w - pad, h - pad - p.descent(), p);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            adjusting = false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!adjusting && listener.brightnessGesture()) {
                float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
                if (dy > slop && dy > dx * 1.5f) {
                    adjusting = true;
                    downY = e.getY(); // 여기서부터 잰다 (갑자기 튀지 않게)
                    listener.onBrightnessStart();
                }
            }
            if (adjusting) listener.onBrightnessDrag((downY - e.getY()) / (getHeight() * 0.6f));
        } else if (action == MotionEvent.ACTION_CANCEL) {
            if (adjusting) listener.onBrightnessEnd();
            adjusting = false;
        } else if (action == MotionEvent.ACTION_UP) {
            if (adjusting) {
                adjusting = false;
                listener.onBrightnessEnd();
                return true;
            }
            float dx = e.getX() - downX, dy = e.getY() - downY;
            float adx = Math.abs(dx), ady = Math.abs(dy);
            int w = getWidth(), h = getHeight();
            if (adx > w * 0.12f && adx > ady * 1.5f) {
                listener.onTapZone(dx < 0 ? 1 : -1); // 왼쪽으로 밀기 = 오른쪽 탭과 같음
            } else if (ady > h * 0.12f && ady > adx * 1.5f && !listener.brightnessGesture()) {
                listener.onNav(dy < 0 ? 1 : -1); // 위로 밀기 = 다음
            } else if (adx < slop && ady < slop) {
                listener.onTapZone(downX < w / 3f ? -1 : downX > w * 2f / 3f ? 1 : 0);
            }
        }
        return true;
    }
}
