package com.github.tvbox.osc.mobile.ext.webpages;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

/** Small toolbar glyphs drawn in dp, colored by the host Material theme. */
final class ReaderStyle {
    final int surface, ink, muted, accent, tint, outline;
    ReaderStyle(int surface, int ink, int muted, int accent, int tint, int outline) {
        this.surface = surface;
        this.ink = ink;
        this.muted = muted;
        this.accent = accent;
        this.tint = tint;
        this.outline = outline;
    }
    GradientDrawable rounded(Context c, int color, int dp) {
        return Sites.shape(c, color, dp);
    }
    void touch(View v, int color, int radius) {
        v.setFocusable(true);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf((accent & 0xffffff) | 0x26000000),
            rounded(v.getContext(), color, radius), null));
    }
    TextView text(Context c, String value, int size, int color, boolean medium) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setIncludeFontPadding(false);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (medium)
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }
    Glyph icon(Context c, String kind, String label, int color, Runnable action) {
        Glyph icon = new Glyph(c, kind, color);
        icon.setContentDescription(label);
        if (action != null) {
            touch(icon, Color.TRANSPARENT, 20);
            icon.setOnClickListener(v -> action.run());
        }
        return icon;
    }
    static final class Glyph extends View {
        private final String kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color;
        Glyph(Context c, String kind, int color) {
            super(c);
            this.kind = kind;
            this.color = color;
        }
        private void path(Canvas c, float... xy) {
            Path line = new Path();
            line.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) line.lineTo(xy[i], xy[i + 1]);
            c.drawPath(line, p);
        }
        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float size = Sites.dp(getContext(), 21);
            c.save();
            c.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
            c.scale(size / 24, size / 24);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.8f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            switch (kind) {
                case "globe":
                    c.drawCircle(12, 12, 9, p);
                    c.drawOval(8, 3, 16, 21, p);
                    path(c, 3, 12, 21, 12);
                    break;
                case "down":
                    path(c, 7, 10, 12, 15, 17, 10);
                    break;
                case "refresh":
                    c.drawArc(4, 4, 20, 20, 35, 270, false, p);
                    path(c, 19, 3, 19, 9, 13, 9);
                    break;
                case "expand":
                    path(c, 9, 4, 4, 4, 4, 9);
                    path(c, 15, 4, 20, 4, 20, 9);
                    path(c, 20, 15, 20, 20, 15, 20);
                    path(c, 4, 15, 4, 20, 9, 20);
                    break;
                case "collapse":
                    path(c, 3, 9, 9, 9, 9, 3);
                    path(c, 15, 3, 15, 9, 21, 9);
                    path(c, 21, 15, 15, 15, 15, 21);
                    path(c, 9, 21, 9, 15, 3, 15);
                    break;
                case "back":
                    path(c, 15, 5, 8, 12, 15, 19);
                    break;
                case "forward":
                    path(c, 9, 5, 16, 12, 9, 19);
                    break;
                case "plus":
                    path(c, 5, 12, 19, 12);
                    path(c, 12, 5, 12, 19);
                    break;
                case "check":
                    path(c, 4, 12, 9, 17, 20, 6);
                    break;
                case "star":
                    path(c, 12, 3, 14.8f, 8.7f, 21, 9.6f, 16.5f, 14, 17.5f, 20.5f, 12, 17.4f, 6.5f, 20.5f, 7.5f,
                        14, 3, 9.6f, 9.2f, 8.7f, 12, 3);
                    break;
                case "layers":
                    path(c, 3, 9, 12, 4, 21, 9, 12, 14, 3, 9);
                    path(c, 4, 14, 12, 18, 20, 14);
                    break;
                case "tools":
                    path(c, 5, 8, 19, 8);
                    path(c, 5, 16, 19, 16);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(10, 8, 2.7f, p);
                    c.drawCircle(15, 16, 2.7f, p);
                    break;
                case "more":
                    p.setStyle(Paint.Style.FILL);
                    for (int x = 5; x <= 19; x += 7) c.drawCircle(x, 12, 1.6f, p);
                    break;
            }
            c.restore();
        }
    }
}
