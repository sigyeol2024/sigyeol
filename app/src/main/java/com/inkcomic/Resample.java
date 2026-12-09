package com.inkcomic;

/**
 * 분리형 Lanczos-2 리샘플러 (가로 한 번, 세로 한 번).
 * 확대할 때는 단순 보간보다 테두리가 훨씬 또렷하고, 축소할 때는 필터 폭을 넓혀
 * 스크린톤 무늬(모아레)를 막는다. 흑백 그림이면 한 채널만 계산해서 3배 빠르다.
 */
final class Resample {
    private Resample() {}

    interface Rows {
        /** 원본의 y 번째 줄(ARGB, 불투명)을 dst 에 채운다. */
        void get(int y, int[] dst);
    }

    interface Sink {
        void put(int y, int[] row);
    }

    private static final int SHIFT = 14, ONE = 1 << SHIFT;

    static final class Weights {
        final int[] start, count, w;
        final int taps;

        Weights(int[] start, int[] count, int[] w, int taps) {
            this.start = start;
            this.count = count;
            this.w = w;
            this.taps = taps;
        }
    }

    static double lanczos2(double x) {
        x = Math.abs(x);
        if (x < 1e-9) return 1;
        if (x >= 2) return 0;
        double px = Math.PI * x;
        return 2 * Math.sin(px) * Math.sin(px / 2) / (px * px);
    }

    static Weights weights(int src, int dst) {
        double ratio = src / (double) dst;
        double scale = Math.max(1.0, ratio);
        double support = 2.0 * scale;
        int taps = (int) Math.ceil(support * 2) + 1;
        int[] start = new int[dst], count = new int[dst], w = new int[dst * taps];
        double[] tmp = new double[taps];
        for (int i = 0; i < dst; i++) {
            double center = (i + 0.5) * ratio - 0.5;
            int lo = Math.max(0, (int) Math.floor(center - support) + 1);
            int hi = Math.min(src - 1, (int) Math.floor(center + support));
            int n = Math.min(taps, hi - lo + 1);
            double sum = 0;
            for (int k = 0; k < n; k++) {
                tmp[k] = lanczos2((lo + k - center) / scale);
                sum += tmp[k];
            }
            if (n <= 0 || Math.abs(sum) < 1e-9) {
                lo = Math.max(0, Math.min(src - 1, (int) Math.round(center)));
                n = 1;
                tmp[0] = 1;
                sum = 1;
            }
            int acc = 0, best = 0;
            for (int k = 0; k < n; k++) {
                int q = (int) Math.round(tmp[k] / sum * ONE);
                w[i * taps + k] = q;
                acc += q;
                if (tmp[k] > tmp[best]) best = k;
            }
            w[i * taps + best] += ONE - acc; // 반올림 오차 보정: 평평한 면은 정확히 그대로
            start[i] = lo;
            count[i] = n;
        }
        return new Weights(start, count, w, taps);
    }

    static void run(Rows src, int sw, int sh, int dw, int dh, boolean gray, Sink sink) {
        Weights wx = weights(sw, dw), wy = weights(sh, dh);
        int[] row = new int[sw];
        int[] mid = new int[dw * sh]; // 가로만 바꾼 중간 결과 (0x00RRGGBB 또는 회색값)

        for (int y = 0; y < sh; y++) {
            src.get(y, row);
            int ob = y * dw;
            for (int x = 0; x < dw; x++) {
                int s = wx.start[x], n = wx.count[x], base = x * wx.taps;
                if (gray) {
                    int acc = 0;
                    for (int k = 0; k < n; k++) acc += (row[s + k] & 255) * wx.w[base + k];
                    mid[ob + x] = clamp((acc + (ONE >> 1)) >> SHIFT);
                } else {
                    int ar = 0, ag = 0, ab = 0;
                    for (int k = 0; k < n; k++) {
                        int p = row[s + k], wt = wx.w[base + k];
                        ar += ((p >> 16) & 255) * wt;
                        ag += ((p >> 8) & 255) * wt;
                        ab += (p & 255) * wt;
                    }
                    mid[ob + x] = (clamp((ar + (ONE >> 1)) >> SHIFT) << 16)
                            | (clamp((ag + (ONE >> 1)) >> SHIFT) << 8)
                            | clamp((ab + (ONE >> 1)) >> SHIFT);
                }
            }
        }

        int[] out = new int[dw];
        int[] cr = new int[dw], cg = gray ? null : new int[dw], cb = gray ? null : new int[dw];
        for (int y = 0; y < dh; y++) {
            int s = wy.start[y], n = wy.count[y], base = y * wy.taps;
            java.util.Arrays.fill(cr, 0);
            if (!gray) {
                java.util.Arrays.fill(cg, 0);
                java.util.Arrays.fill(cb, 0);
            }
            for (int k = 0; k < n; k++) {
                int wt = wy.w[base + k], rb = (s + k) * dw;
                if (gray) {
                    for (int x = 0; x < dw; x++) cr[x] += mid[rb + x] * wt;
                } else {
                    for (int x = 0; x < dw; x++) {
                        int p = mid[rb + x];
                        cr[x] += ((p >> 16) & 255) * wt;
                        cg[x] += ((p >> 8) & 255) * wt;
                        cb[x] += (p & 255) * wt;
                    }
                }
            }
            for (int x = 0; x < dw; x++) {
                int r = clamp((cr[x] + (ONE >> 1)) >> SHIFT);
                if (gray) {
                    out[x] = 0xFF000000 | (r << 16) | (r << 8) | r;
                } else {
                    out[x] = 0xFF000000 | (r << 16)
                            | (clamp((cg[x] + (ONE >> 1)) >> SHIFT) << 8)
                            | clamp((cb[x] + (ONE >> 1)) >> SHIFT);
                }
            }
            sink.put(y, out);
        }
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }
}
