package com.inkcomic;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 전자잉크용 위젯: 흰 바탕, 검은 글씨와 테두리, 물결 효과나 그림자 없음. */
final class Ui {
    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context c, String s, float sp) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextColor(Color.BLACK);
        t.setTextSize(sp);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    static TextView button(Context c, String s, View.OnClickListener l) {
        TextView t = text(c, s, 16);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 48));
        int p = dp(c, 10);
        t.setPadding(p, dp(c, 4), p, dp(c, 4));
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.WHITE);
        d.setStroke(Math.max(1, dp(c, 1.5f)), Color.BLACK);
        d.setCornerRadius(dp(c, 4));
        t.setBackground(d);
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** 다른 터치가 밑으로 새지 않는 흰 판. */
    static LinearLayout panel(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 10);
        l.setPadding(p, p, p, p);
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.WHITE);
        d.setStroke(Math.max(1, dp(c, 2)), Color.BLACK);
        l.setBackground(d);
        l.setClickable(true);
        return l;
    }

    static Drawable underline(Context c) {
        GradientDrawable line = new GradientDrawable();
        line.setColor(Color.BLACK);
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(Color.WHITE);
        LayerDrawable ld = new LayerDrawable(new Drawable[]{line, fill});
        ld.setLayerInset(1, 0, 0, 0, Math.max(1, dp(c, 1)));
        return ld;
    }

    static LinearLayout.LayoutParams weight(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = dp(c, 3);
        lp.setMargins(m, m, m, m);
        return lp;
    }

    static LinearLayout.LayoutParams wrap(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = dp(c, 3);
        lp.setMargins(m, m, m, m);
        return lp;
    }

    static LinearLayout.LayoutParams full(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = dp(c, 3);
        lp.setMargins(m, m, m, m);
        return lp;
    }
}
