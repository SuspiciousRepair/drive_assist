package com.geely.drivemem.util;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

/** A short message over the screen, sized for this panel.
 *
 * Android's own Toast draws its text at 14sp: about 2 mm tall on the head
 * unit (1 sp = 1 px, read from 75 cm), so nobody could read "no lyrics for
 * this song". Same calls as {@link Toast#makeText}, so every message in the
 * app goes through here: use this, never Toast.makeText. */
public final class BigToast {
    private BigToast() {}

    /** Text size of every message, in sp. */
    static final float TEXT_SP = 28f;

    public static Toast makeText(Context ctx, int resId, int duration) {
        return makeText(ctx, ctx.getText(resId), duration);
    }

    public static Toast makeText(Context ctx, CharSequence text, int duration) {
        Context app = ctx.getApplicationContext();
        TextView v = new TextView(app);
        v.setText(text);
        v.setTextSize(TEXT_SP);
        v.setTextColor(Style.TEXT);
        v.setGravity(Gravity.CENTER);
        v.setMaxWidth(Style.dp(app, 1100));
        int padH = Style.dp(app, 36), padV = Style.dp(app, 22);
        v.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Style.dp(app, 26));
        bg.setColor(Style.CARD_HI);
        bg.setStroke(Style.dp(app, 2), Style.tileStrokeColor());
        v.setBackground(bg);
        Toast t = new Toast(app);
        t.setView(v);
        t.setDuration(duration);
        t.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, Style.dp(app, 120));
        return t;
    }
}
