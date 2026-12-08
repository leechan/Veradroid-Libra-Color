// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** All VeraDroid dialogs are drawn here: white paper, thin black frame, no Holo/Material. */
final class VeraDialog {
    interface OnPick { void onPick(int index); }

    static final class Builder {
        private final Activity a;
        private String title, message, negative, positive;
        private String[] items;
        private int selected = -1;
        private View extra;
        private OnPick pick;
        private Runnable negativeAction, positiveAction;

        Builder(Activity a) { this.a = a; }

        Builder title(String s) { title = s; return this; }
        Builder message(String s) { message = s; return this; }
        Builder view(View v) { extra = v; return this; }
        Builder items(String[] s, OnPick p) { items = s; pick = p; return this; }
        Builder selected(int i) { selected = i; return this; }
        Builder negative(String label, Runnable action) { negative = label; negativeAction = action; return this; }
        Builder positive(String label, Runnable action) { positive = label; positiveAction = action; return this; }

        Dialog show() {
            final Dialog d = new Dialog(a);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            d.setCanceledOnTouchOutside(true);

            final int screenW = a.getResources().getDisplayMetrics().widthPixels;
            final int screenH = a.getResources().getDisplayMetrics().heightPixels;
            final int boxW = (int) (screenW * 0.86);

            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(14), dp(20), dp(12));
            box.setBackground(Ui.dialogBg(a));
            final boolean blk = Blocks.on(a);

            // fixed title bar: title on the left, "Cancel" on the right
            LinearLayout header = new LinearLayout(a);
            header.setGravity(Gravity.CENTER_VERTICAL);
            boolean hasHeader = (title != null && title.length() > 0) || negative != null;
            if (title != null && title.length() > 0) {
                TextView t = Ui.text(a, title, 22, true);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                header.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            } else {
                header.addView(new View(a), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            if (negative != null) {
                TextView close = Ui.text(a, negative, 16, false);
                close.setGravity(Gravity.CENTER);
                close.setPadding(dp(14), dp(6), dp(6), dp(6));
                close.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { d.dismiss(); if (negativeAction != null) negativeAction.run(); }
                });
                header.addView(close);
            }
            if (hasHeader) box.addView(header);

            // content in the middle
            LinearLayout body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            if (message != null && message.length() > 0) {
                TextView m = Ui.text(a, message, 15, false);
                m.setTextColor(blk ? Color.BLACK : Color.DKGRAY);
                m.setPadding(0, dp(6), 0, dp(10));
                body.addView(m);
            }
            if (extra != null) {
                if (extra instanceof EditText) ((EditText) extra).setCursorVisible(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(10);
                body.addView(extra, lp);
            }
            if (items != null) {
                for (int i = 0; i < items.length; i++) {
                    final int at = i;
                    TextView b = Ui.text(a, items[i], 17, i == selected);
                    b.setGravity(Gravity.CENTER_VERTICAL);
                    b.setPadding(dp(14), dp(12), dp(14), dp(12));
                    b.setBackground(blk ? (i == selected ? Blocks.plainFilled(a) : Blocks.plain(a)) : Ui.frame(a, i == selected));
                    if (i == selected) b.setTextColor(Color.WHITE);
                    b.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            d.dismiss();
                            if (pick != null) pick.onPick(at);
                        }
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = dp(5);
                    body.addView(b, lp);
                }
            }

            // measure the content first, then give the scroll area a definite height (otherwise ScrollView inside WRAP measures as 0)
            final int innerW = Math.max(1, boxW - dp(40) - (blk ? Blocks.shade(a) : 0));
            body.measure(View.MeasureSpec.makeMeasureSpec(innerW, View.MeasureSpec.AT_MOST),
                         View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int cap = Math.max(dp(160), (int) (screenH * 0.62f));
            int bodyH = Math.max(1, Math.min(body.getMeasuredHeight(), cap));
            PageScrollView sv = new PageScrollView(a);
            sv.setBackgroundColor(Color.TRANSPARENT);
            sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bodyH));

            // fixed bottom: only the confirm button ("Cancel" is already in the title row)
            if (positive != null) {
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.END);
                row.setPadding(0, dp(12), 0, 0);
                View b = Ui.button(a, positive, 16, true, new View.OnClickListener() {
                    @Override public void onClick(View v) { d.dismiss(); if (positiveAction != null) positiveAction.run(); }
                });
                if (blk) b.setBackground(Blocks.plainFilled(a));
                row.addView(b);
                box.addView(row);
            }

            // the scrim and the dialog are in the same window: when the window closes, the scrim always goes with it, nothing left behind
            FrameLayout root = new FrameLayout(a);
            View scrim = new View(a);
            scrim.setBackgroundColor(0x40000000);
            scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { d.dismiss(); } });
            root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(box, new FrameLayout.LayoutParams(boxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            d.setContentView(root);
            d.show();
            Window w = d.getWindow();
            if (w != null) {
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);   // the theme's dim covers the content in this e-ink compositing chain
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setWindowAnimations(0);
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.setGravity(Gravity.CENTER);
            }
            Ui.pageKeys(d, sv);
            return d;
        }

        private int dp(int v) { return Ui.dp(a, v); }
    }
}
