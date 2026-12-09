package com.inkcomic;

import java.util.Comparator;

/** "2.jpg" 가 "10.jpg" 보다 앞에 오도록 숫자 부분을 숫자로 비교하는 정렬. */
final class NaturalOrder implements Comparator<String> {
    static final NaturalOrder INSTANCE = new NaturalOrder();

    private NaturalOrder() {}

    @Override
    public int compare(String a, String b) {
        int i = 0, j = 0;
        final int na = a.length(), nb = b.length();
        while (i < na && j < nb) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (isDigit(ca) && isDigit(cb)) {
                int si = i, sj = j;
                while (si < na && a.charAt(si) == '0') si++;
                while (sj < nb && b.charAt(sj) == '0') sj++;
                int ei = si, ej = sj;
                while (ei < na && isDigit(a.charAt(ei))) ei++;
                while (ej < nb && isDigit(b.charAt(ej))) ej++;
                int la = ei - si, lb = ej - sj;
                if (la != lb) return la - lb;
                for (int k = 0; k < la; k++) {
                    int d = a.charAt(si + k) - b.charAt(sj + k);
                    if (d != 0) return d;
                }
                int za = si - i, zb = sj - j;
                if (za != zb) return za - zb;
                i = ei;
                j = ej;
            } else {
                int d = key(ca) - key(cb);
                if (d != 0) return d;
                i++;
                j++;
            }
        }
        return (na - i) - (nb - j);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** 폴더 구분자를 가장 앞으로 보내서 같은 폴더의 파일끼리 묶이게 한다. */
    private static int key(char c) {
        if (c == '/' || c == '\\') return 0;
        return Character.toLowerCase(c);
    }
}
