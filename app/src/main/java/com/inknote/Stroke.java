package com.inknote;

/**
 * 펜 한 획. 좌표는 "쪽 단위" (쪽 너비 = 1000) 이고 필압은 0~1.
 * 다 그린 뒤에는 바뀌지 않으므로 저장 스레드와 함께 써도 안전하다.
 */
final class Stroke {
    final int color;
    final float width;      // 쪽 단위 기본 굵기
    final boolean pressure; // 필압 반영 여부
    float[] pts = new float[3 * 64]; // x, y, p 반복
    int n;
    float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;

    Stroke(int color, float width, boolean pressure) {
        this.color = color;
        this.width = width;
        this.pressure = pressure;
    }

    void add(float x, float y, float p) {
        if (n * 3 + 3 > pts.length) {
            float[] g = new float[pts.length * 2];
            System.arraycopy(pts, 0, g, 0, n * 3);
            pts = g;
        }
        pts[n * 3] = x;
        pts[n * 3 + 1] = y;
        pts[n * 3 + 2] = p;
        n++;
        if (x < minX) minX = x;
        if (y < minY) minY = y;
        if (x > maxX) maxX = x;
        if (y > maxY) maxY = y;
    }

    float x(int i) { return pts[i * 3]; }
    float y(int i) { return pts[i * 3 + 1]; }
    float p(int i) { return pts[i * 3 + 2]; }

    /** i 번째 점에서의 실제 굵기 (쪽 단위). */
    float widthAt(int i) {
        return pressure ? width * pressureFactor(p(i)) : width;
    }

    static float pressureFactor(float p) {
        p = p < 0 ? 0 : p > 1 ? 1 : p;
        return 0.35f + 0.9f * p; // 살짝 누르면 가늘게, 꾹 누르면 1.25배
    }

    /** 가장 굵을 때의 반지름 (화면 갱신 범위 계산용). */
    float maxRadius() {
        return (pressure ? width * 1.25f : width) / 2f + 1f;
    }

    /** 지우개 원(cx, cy, r)에 닿는지. */
    boolean hits(float cx, float cy, float r) {
        float m = r + maxRadius();
        if (cx < minX - m || cx > maxX + m || cy < minY - m || cy > maxY + m) return false;
        if (n == 1) return dist2(cx, cy, x(0), y(0)) <= sq(r + widthAt(0) / 2);
        for (int i = 1; i < n; i++) {
            float lim = r + Math.max(widthAt(i - 1), widthAt(i)) / 2;
            if (segDist2(cx, cy, x(i - 1), y(i - 1), x(i), y(i)) <= lim * lim) return true;
        }
        return false;
    }

    private static float sq(float v) { return v * v; }

    private static float dist2(float ax, float ay, float bx, float by) {
        return sq(ax - bx) + sq(ay - by);
    }

    private static float segDist2(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
        if (len < 1e-6f) return dist2(px, py, ax, ay);
        float t = ((px - ax) * dx + (py - ay) * dy) / len;
        t = t < 0 ? 0 : t > 1 ? 1 : t;
        return dist2(px, py, ax + t * dx, ay + t * dy);
    }
}
