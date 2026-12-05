package com.geely.drivemem.ui;

import android.content.Context;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.geely.drivemem.util.Style;

/** A window with a title and a text, for the (i) of a card or a label.
 * A tap on it or outside it closes it. */
final class InfoDialog {
    private InfoDialog() {}

    static void show(Context c, String title, CharSequence info) {
        android.app.Dialog dialog = new android.app.Dialog(c);
        dialog.setCanceledOnTouchOutside(true);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Style.dp(c, 32);
        root.setPadding(pad, pad, pad, pad);
        root.setBackground(Style.card(Style.cardFillColor(), c));
        root.addView(Style.title(c, title));
        TextView body = new TextView(c);
        body.setText(info);
        body.setTextColor(Style.TEXT);
        body.setTextSize(20);
        body.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Style.dp(c, 12);
        root.addView(body, blp);
        root.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(root);
        android.view.Window window = dialog.getWindow();
        if (window != null) window.setLayout(Style.dp(c, 760), ViewGroup.LayoutParams.WRAP_CONTENT);
        dialog.show();
        if (window != null) window.setLayout(Style.dp(c, 760), ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
