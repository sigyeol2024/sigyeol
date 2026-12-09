package com.inkcomic;

/**
 * 여백 자동 감지. 축소한 흑백(0~255) 그림을 받아 내용이 있는 사각형을 찾는다.
 * 테두리 색으로 바탕(흰색/검은색)을 정하고, 가장자리에 따로 떨어진 작은 덩어리
 * (쪽 번호 같은 것)는 무시한다. 바탕을 정할 수 없거나 결과가 이상하면 null.
 */
final class AutoCrop {
    private AutoCrop() {}

    private static final int THRESHOLD = 40;

    /** @return {left, top, right, bottom} (right/bottom 은 포함하지 않음) 또는 null */
    static int[] detect(int[] lum, int w, int h) {
        if (w < 16 || h < 16) return null;

        int n = 0, bright = 0, dark = 0;
        long sumB = 0, sumD = 0;
        for (int y = 0; y < h; y++) {
            boolean edgeRow = y < 2 || y >= h - 2;
            for (int x = 0; x < w; x++) {
                if (!edgeRow && x == 2) x = w - 2;
                int v = lum[y * w + x];
                n++;
                if (v >= 170) { bright++; sumB += v; }
                else if (v <= 85) { dark++; sumD += v; }
            }
        }
        final boolean white;
        if (bright >= n * 0.6) white = true;
        else if (dark >= n * 0.6) white = false;
        else return null;
        int bg = (int) (white ? sumB / bright : sumD / dark);
        int lim = white ? bg - THRESHOLD : bg + THRESHOLD;

        byte[] m = new byte[w * h];
        for (int i = 0; i < m.length; i++) {
            int v = lum[i];
            if (white ? v < lim : v > lim) m[i] = 1;
        }

        int[] rs = span(m, w, h, true, 0, w);
        if (rs == null) return null;
        int[] cs = span(m, w, h, false, rs[0], rs[1]);
        if (cs == null) return null;
        rs = span(m, w, h, true, cs[0], cs[1]);
        if (rs == null) return null;

        int px = Math.max(1, Math.round(w * 0.01f)), py = Math.max(1, Math.round(h * 0.01f));
        int l = Math.max(0, cs[0] - px), r = Math.min(w, cs[1] + px);
        int t = Math.max(0, rs[0] - py), b = Math.min(h, rs[1] + py);

        if ((long) (r - l) * (b - t) < 0.15 * w * h) return null; // 거의 빈 쪽은 확대하지 않는다
        if (l == 0 && t == 0 && r == w && b == h) return null;
        return new int[]{l, t, r, b};
    }

    /**
     * rows 가 true 면 내용이 있는 행의 범위 [시작, 끝)을, false 면 열의 범위를 찾는다.
     * from~to 는 반대 축에서 세어 볼 구간이다.
     */
    private static int[] span(byte[] m, int w, int h, boolean rows, int from, int to) {
        int len = rows ? h : w, other = to - from;
        int[] cnt = new int[len];
        for (int i = 0; i < len; i++) {
            int c = 0;
            for (int j = from; j < to; j++) c += rows ? m[i * w + j] : m[j * w + i];
            cnt[i] = c;
        }
        int min = Math.max(2, other / 200);
        int first = -1, last = -1;
        for (int i = 0; i < len; i++) {
            if (cnt[i] >= min) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) return null;

        int maxRun = Math.max(1, (int) (len * 0.03f));
        int minGap = Math.max(2, (int) (len * 0.02f));
        float maxExtent = other * 0.25f;

        int e = first;
        while (e <= last && cnt[e] >= min) e++;
        int next = e;
        while (next <= last && cnt[next] < min) next++;
        if (next <= last && e - first <= maxRun && next - e >= minGap
                && extent(m, w, rows, first, e, from, to) < maxExtent) {
            first = next;
        }

        int s = last;
        while (s >= first && cnt[s] >= min) s--;
        int prev = s;
        while (prev >= first && cnt[prev] < min) prev--;
        if (prev >= first && last - s <= maxRun && s - prev >= minGap
                && extent(m, w, rows, s + 1, last + 1, from, to) < maxExtent) {
            last = prev;
        }
        return new int[]{first, last + 1};
    }

    private static int extent(byte[] m, int w, boolean rows, int a, int b, int from, int to) {
        int lo = Integer.MAX_VALUE, hi = -1;
        for (int i = a; i < b; i++) {
            for (int j = from; j < to; j++) {
                if ((rows ? m[i * w + j] : m[j * w + i]) != 0) {
                    if (j < lo) lo = j;
                    if (j > hi) hi = j;
                }
            }
        }
        return hi < 0 ? 0 : hi - lo + 1;
    }
}
