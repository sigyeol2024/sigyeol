package com.inknote;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

/** 획 그리기와 쪽 좌표 ↔ 화면 좌표 변환. 화면과 PDF 내보내기가 같은 코드로 그린다. */
final class Renderer {
    private Renderer() {}

    /** 쪽 좌표(너비 1000) → 화면 좌표: v = o + p × s */
    static final class Xf {
        final float s, ox, oy;

        Xf(float s, float ox, float oy) {
            this.s = s;
            this.ox = ox;
            this.oy = oy;
        }

        float vx(float x) { return ox + x * s; }
        float vy(float y) { return oy + y * s; }
        float px(float vx) { return (vx - ox) / s; }
        float py(float vy) { return (vy - oy) / s; }

        /** 쪽이 화면 안에 다 들어오게 가운데 맞춤 */
        static Xf fit(int vw, int vh, float pageH) {
            float s = Math.min(vw / Note.PAGE_W, vh / pageH);
            return new Xf(s, (vw - Note.PAGE_W * s) / 2f, (vh - pageH * s) / 2f);
        }
    }

    static Paint pen() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        return p;
    }

    /** 획 전체 */
    static void stroke(Canvas c, Stroke s, Xf xf, Paint p) {
        p.setColor(s.color);
        if (s.n == 1) {
            dot(c, s, xf, p);
            return;
        }
        for (int i = 1; i < s.n; i++) segment(c, s, i, xf, p);
    }

    /** i-1 번째 점에서 i 번째 점까지 (쓰는 중에 조금씩 그릴 때) */
    static void segment(Canvas c, Stroke s, int i, Xf xf, Paint p) {
        p.setColor(s.color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, (s.widthAt(i - 1) + s.widthAt(i)) / 2f * xf.s));
        c.drawLine(xf.vx(s.x(i - 1)), xf.vy(s.y(i - 1)), xf.vx(s.x(i)), xf.vy(s.y(i)), p);
    }

    static void dot(Canvas c, Stroke s, Xf xf, Paint p) {
        p.setColor(s.color);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(xf.vx(s.x(0)), xf.vy(s.y(0)), Math.max(0.6f, s.widthAt(0) / 2f * xf.s), p);
        p.setStyle(Paint.Style.STROKE);
    }

    /** 획이 화면에서 차지하는 범위 (갱신 영역 계산용) */
    static void bounds(Stroke s, Xf xf, Rect out) {
        float r = s.maxRadius() * xf.s + 2;
        out.set((int) Math.floor(xf.vx(s.minX) - r), (int) Math.floor(xf.vy(s.minY) - r),
                (int) Math.ceil(xf.vx(s.maxX) + r), (int) Math.ceil(xf.vy(s.maxY) + r));
    }

    /** 점 하나 주변 범위 */
    static void around(float vx, float vy, float r, Rect out) {
        out.set((int) Math.floor(vx - r), (int) Math.floor(vy - r), (int) Math.ceil(vx + r), (int) Math.ceil(vy + r));
    }
}
