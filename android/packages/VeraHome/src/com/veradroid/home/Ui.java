// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Plain black-and-white widgets for the e-ink panel: thin black frames, pressed = inverted, no shadows or ripples. */
final class Ui {
    /** Time format: Settings → Appearance can choose 12-hour (24-hour by default). */
    static String clockPattern(Context c) {
        try { return Store.prefs(c, "home").getBoolean("clock12", false) ? "a h:mm" : "HH:mm"; } catch (Throwable t) { return "HH:mm"; }
    }
    static String clock(Context c) {
        return new java.text.SimpleDateFormat(clockPattern(c), java.util.Locale.CHINA).format(new java.util.Date());
    }

    /** Live battery state [percent, charging(0|1)] from sticky ACTION_BATTERY_CHANGED (kernel healthd). */
    static int[] liveBattery(Context c) {
        try {
            android.content.Intent bi = c.registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (bi == null) return null;
            int level = bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
            int scale = bi.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
            int status = bi.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
            int plugged = bi.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0);
            int pct = (level >= 0 && scale > 0) ? (level * 100 / scale) : -1;
            if (pct > 100) pct = 100;
            int chg = (status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                    || status == android.os.BatteryManager.BATTERY_STATUS_FULL
                    || plugged > 0) ? 1 : 0;
            if (pct >= 0) return new int[] { pct, chg };
        } catch (Throwable ignored) { }
        return null;
    }

    /** Clamp battery percentage to 0..100 (avoids out-of-range values like 105% when full or on driver glitches). */
    static String clampBat(String raw) {
        if (raw == null) return null;
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < 0) v = 0;
            if (v > 100) v = 100;
            return String.valueOf(v);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    /** Remove the ~1.5mm gray shadow bar the Holo theme draws at the top by default (windowContentOverlay). */
    static void noOverlay(android.app.Activity a) {
        if (a == null) return;
        try {
            android.view.View cv = a.findViewById(android.R.id.content);
            if (cv instanceof android.widget.FrameLayout) ((android.widget.FrameLayout) cv).setForeground(null);
        } catch (Throwable ignored) { }
    }

    private Ui() { }

    /**
     * Call at the start of background threads (library scan, app list, decoding icons / covers / wallpapers...): drops to background priority. On old single-core models (PW4 i.MX6SLL)
     * a background thread at the main thread's priority gets half the CPU, so Home's first frame and redraws after a tap take twice as long; lowered, it still runs at full speed when the main thread is idle.
     */
    /** Single-core models (PW4 i.MX6SLL, KT4 etc.): do less optional up-front work on the main thread (such as pre-building the settings page). */
    static final boolean ONE_CORE = Runtime.getRuntime().availableProcessors() <= 1;

    static void lowPriority() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); } catch (Throwable ignored) { }
    }

    /** Single-thread executor at background priority ({@link #lowPriority}). */
    static java.util.concurrent.ExecutorService lowExecutor(final String name) {
        return java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
            @Override public Thread newThread(final Runnable r) {
                Thread t = new Thread(new Runnable() { @Override public void run() { lowPriority(); r.run(); } }, name);
                t.setDaemon(true);
                return t;
            }
        });
    }

    static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    static TextView text(Context c, String s, float sp, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(Color.BLACK);
        Fonts.apply(t, bold);
        return t;
    }

    static Drawable frame(Context c, boolean filled) {
        // block style: square black frame (no pressed state drawn on e-ink, see fast()), same as Blocks controls
        if (Blocks.on(c)) return filled ? Blocks.plainFilled(c) : Blocks.plain(c);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(filled ? Color.BLACK : Color.WHITE);
        normal.setStroke(2, Color.BLACK);
        normal.setCornerRadius(dp(c, 6));
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(filled ? Color.WHITE : Color.BLACK);
        pressed.setStroke(2, Color.BLACK);
        pressed.setCornerRadius(dp(c, 6));
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_pressed }, pressed);
        s.addState(new int[] {}, normal);
        return s;
    }

    static Button button(Context c, String label, float sp, boolean filled, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(label);
        b.setTextSize(sp);
        b.setTypeface(Fonts.typeface(c));
        b.setAllCaps(false);
        b.setMinWidth(dp(c, 56));
        b.setMinimumWidth(dp(c, 56));
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        int idle = filled ? Color.WHITE : Color.BLACK, press = filled ? Color.BLACK : Color.WHITE;
        b.setTextColor(new ColorStateList(new int[][] { { android.R.attr.state_pressed }, {} }, new int[] { press, idle }));
        b.setBackground(frame(c, filled));
        if (Blocks.on(c)) { b.setTextColor(idle); Fonts.apply(b, true); b.setMinHeight(dp(c, 48)); b.setMinimumHeight(dp(c, 48)); }
        if (l != null) b.setOnClickListener(l);
        fast(b);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(c, 8);
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * A tap takes effect immediately on release without first drawing a "pressed" state: on e-ink the pressed highlight is an extra frame (the display bridge also waits 70 ms for that small change);
     * the old flow was press → highlight frame → release → (queued) click → new page. Views that can be long-pressed are left alone and use the system's handling.
     * Moving the finger out of the view (or a scroll outside taking over) cancels the click.
     */
    /** Shared base for all dialogs: white paper + 2px black border + 14dp rounded corners (various places used to mix 4/6/square). */
    static GradientDrawable dialogBg(Context c) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(2, Color.BLACK);
        bg.setCornerRadius(dp(c, 14));
        return bg;
    }

    /** Scrim behind dialogs: a light gray layer over the whole page so the dialog stands out (only one extra e-ink refresh, no constant flashing). */
    static void dimBehind(android.app.Dialog d) {
        Window w = d.getWindow();
        if (w == null) return;
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setDimAmount(0.22f);
    }

    /** When a dialog holds a whole page of content, turn pages with hardware page keys / volume keys / arrow keys. */
    static void pageKeys(final android.app.Dialog d, final PageScrollView sv) {
        d.setOnKeyListener(new android.content.DialogInterface.OnKeyListener() {
            @Override public boolean onKey(android.content.DialogInterface di, int code, KeyEvent e) {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int dir = 0;
                if (code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_DPAD_DOWN) dir = 1;
                else if (code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_DPAD_UP) dir = -1;
                if (dir == 0) return false;
                if (e.getRepeatCount() > 0) return true;   // swallow long-press repeats without turning (otherwise one press means a string of refreshes)
                if (sv.page(dir)) sv.postInvalidate();
                return true;
            }
        });
    }

    static void fast(View v) {
        final int slop = android.view.ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        v.setOnTouchListener(new View.OnTouchListener() {
            private boolean armed;
            @Override public boolean onTouch(View view, android.view.MotionEvent e) {
                if (view.isLongClickable() || !view.isEnabled()) return false;
                switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    armed = true;
                    Perf.touch(e);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (e.getX() < -slop || e.getY() < -slop || e.getX() > view.getWidth() + slop || e.getY() > view.getHeight() + slop) armed = false;
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if (armed) { armed = false; clickAfterDispatch(view); }
                    return true;
                default:
                    armed = false;
                    return true;
                }
            }
        });
    }

    /**
     * Run the tap on release after this touch dispatch (posted, like the PerformClick in the system's View.onTouchEvent).
     * Taps often rebuild the page (removeAllViews / page change): changing the view tree synchronously mid-dispatch leaves the TouchTarget the ViewGroup is iterating pointing
     * at a recycled object, resetCancelNextUpFlag throws an NPE and Home crashes (on KT5 with a stuck second touch point). It only queues one message, no slowdown.
     */
    static void clickAfterDispatch(final View v) {
        if (!v.post(new Runnable() { @Override public void run() { if (v.isAttachedToWindow()) v.performClick(); } })) v.performClick();
    }

    static View rule(Context c, int px, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px));
        return v;
    }
}
