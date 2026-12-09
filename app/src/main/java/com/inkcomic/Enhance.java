package com.inkcomic;

/**
 * 전자잉크용 화질 보정 (한 줄씩 처리하는 순수 계산).
 * - 진하게: 흰색은 그대로 두고 회색만 진하게 하는 감마 곡선 → 연한 글자가 또렷해진다
 * - 선명하게: 언샤프 마스크(3×3) → 축소하며 번진 테두리를 세운다
 * - 굵게: 2×2 최솟값 → 가는 선을 1픽셀 두껍게
 */
final class Enhance {
    private Enhance() {}

    // 진하게: 끔 / 약하게 / 중간 / 강하게 / 최강
    private static final float[] GAMMA = {1f, 1.4f, 1.8f, 2.4f, 3.2f};
    private static final int[] BLACK = {0, 8, 16, 28, 44};
    private static final int[] WHITE = {255, 250, 244, 238, 228};
    /** 선명하게 세기 (16 = 1배): 끔 / 약하게 / 중간 / 강하게 */
    private static final int[] SHARP = {0, 10, 22, 36};
    /** 윤곽 강조 세기 (16 = 1배): 끔 / 약하게 / 강하게 */
    private static final int[] CLARITY = {0, 12, 26};

    static boolean active(int darken, int sharpen, boolean bold) {
        return darken > 0 || sharpen > 0 || bold;
    }

    static int[] lut(int level) {
        level = Math.max(0, Math.min(level, GAMMA.length - 1));
        int[] t = new int[256];
        float b = BLACK[level], w = WHITE[level], g = GAMMA[level];
        for (int i = 0; i < 256; i++) {
            float x = (i - b) / (w - b);
            x = x < 0 ? 0 : x > 1 ? 1 : x;
            t[i] = Math.round(255f * (float) Math.pow(x, g));
        }
        return t;
    }

    static int sharpAmount(int level) {
        return SHARP[Math.max(0, Math.min(level, SHARP.length - 1))];
    }

    /**
     * prev/cur/next 는 원본의 위·현재·아래 줄 (ARGB). out 에 보정된 현재 줄을 쓴다.
     * vr/vg/vb 는 길이 w 의 작업용 배열.
     */
    static void row(int[] prev, int[] cur, int[] next, int[] out, int w,
                    int[] lut, int amt, boolean bold, int[] vr, int[] vg, int[] vb) {
        if (amt > 0) {
            for (int x = 0; x < w; x++) {
                int a = prev[x], c = cur[x], d = next[x];
                vr[x] = ((a >> 16) & 255) + ((c >> 16) & 255) + ((d >> 16) & 255);
                vg[x] = ((a >> 8) & 255) + ((c >> 8) & 255) + ((d >> 8) & 255);
                vb[x] = (a & 255) + (c & 255) + (d & 255);
            }
        }
        for (int x = 0; x < w; x++) {
            int c = cur[x];
            int r0 = (c >> 16) & 255, g0 = (c >> 8) & 255, b0 = c & 255;
            int r = r0, g = g0, b = b0;
            if (bold) {
                int xr = x + 1 < w ? x + 1 : x;
                int p1 = cur[xr], p2 = next[x], p3 = next[xr];
                r = Math.min(r, Math.min((p1 >> 16) & 255, Math.min((p2 >> 16) & 255, (p3 >> 16) & 255)));
                g = Math.min(g, Math.min((p1 >> 8) & 255, Math.min((p2 >> 8) & 255, (p3 >> 8) & 255)));
                b = Math.min(b, Math.min(p1 & 255, Math.min(p2 & 255, p3 & 255)));
            }
            if (amt > 0) {
                int xl = x > 0 ? x - 1 : x, xr = x + 1 < w ? x + 1 : x;
                int br = vr[xl] + vr[x] + vr[xr], bg = vg[xl] + vg[x] + vg[xr], bb = vb[xl] + vb[x] + vb[xr];
                r += amt * (r0 * 9 - br) / 144;
                g += amt * (g0 * 9 - bg) / 144;
                b += amt * (b0 * 9 - bb) / 144;
            }
            out[x] = 0xFF000000 | (lut[clamp(r)] << 16) | (lut[clamp(g)] << 8) | lut[clamp(b)];
        }
    }

    static int clarityAmount(int level) {
        return CLARITY[Math.max(0, Math.min(level, CLARITY.length - 1))];
    }

    /** 윤곽 강조에 쓰는 주변 범위: 화면 짧은 변의 약 2% */
    static int clarityRadius(int w, int h) {
        return Math.max(3, Math.min(w, h) / 50);
    }

    static int luma(int p) {
        return (((p >> 16) & 255) * 77 + ((p >> 8) & 255) * 150 + (p & 255) * 29) >> 8;
    }

    /** 가장자리에서는 창을 줄이는 상자 흐림 (가로 → 세로, 둘 다 누적합이라 반경과 무관하게 빠르다). */
    static int[] boxBlur(int[] a, int w, int h, int r) {
        int[] t = new int[w * h], o = new int[w * h];
        for (int y = 0; y < h; y++) {
            int base = y * w, sum = 0, lo = 0, hi = -1;
            for (int x = 0; x < w; x++) {
                int nhi = Math.min(w - 1, x + r), nlo = Math.max(0, x - r);
                while (hi < nhi) sum += a[base + ++hi];
                while (lo < nlo) sum -= a[base + lo++];
                t[base + x] = sum / (hi - lo + 1);
            }
        }
        int[] col = new int[w];
        int lo = 0, hi = -1;
        for (int y = 0; y < h; y++) {
            int nhi = Math.min(h - 1, y + r), nlo = Math.max(0, y - r);
            while (hi < nhi) {
                int b = ++hi * w;
                for (int x = 0; x < w; x++) col[x] += t[b + x];
            }
            while (lo < nlo) {
                int b = lo++ * w;
                for (int x = 0; x < w; x++) col[x] -= t[b + x];
            }
            int cnt = hi - lo + 1, ob = y * w;
            for (int x = 0; x < w; x++) o[ob + x] = col[x] / cnt;
        }
        return o;
    }

    /** 한 줄에 윤곽 강조 적용: 주변 평균보다 어두운 곳은 더 어둡게, 밝은 곳은 더 밝게. */
    static void clarityRow(int[] row, int[] lum, int[] mean, int off, int w, int amt) {
        for (int x = 0; x < w; x++) {
            int d = amt * (lum[off + x] - mean[off + x]) / 16;
            if (d == 0) continue;
            int p = row[x];
            row[x] = 0xFF000000 | (clamp(((p >> 16) & 255) + d) << 16)
                    | (clamp(((p >> 8) & 255) + d) << 8) | clamp((p & 255) + d);
        }
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }
}
