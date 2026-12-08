// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.content.Context;
import android.graphics.PixelFormat;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.os.Handler;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;

/**
 * Pull-down panel, modelled on Kobo's "Quick actions": swiping down from the top edge (or tapping the status bar, or the
 * quick-settings button in the home top bar) brings up a panel covering the top half of the screen.
 * The first page has only three things: a row of round toggles, a brightness bar and a colour-temperature bar. E-ink-specific
 * items (refresh mode, full refresh, contrast, page animation, font size, display settings for the current app) sit behind
 * the "Display" row; the rest (Transfer, sleep, switch apps, clean up, power off) behind "More"; notifications are under the
 * bell at top right. The pages swap content in place and the panel keeps its size, so each time only the panel area refreshes once.
 *
 * The panel is a floating window (added straight to WindowManager by this process, like the status bar), not an Activity:
 * as an Activity, every open went through "pause the app below → switch task → resume the panel → create the window"; however
 * fast the panel drew itself, gesture-to-frame took 100+ ms longer, and on close the app below was resumed again (some apps
 * redraw or even reload because of it). Now the window stays attached; opening just makes it visible and checks it against the
 * host status files (only changed controls are updated), and the app below never knows the panel was there.
 * Opening the panel writes no settings and sends no state-changing commands.
 */
final class Panel {
    private static Panel instance;

    /** Open the panel (does nothing if it is already open). Always call from the main thread. */
    /** Foreground activity (package/class, not counting PanelActivity) when the panel was opened. When another activity comes to the front (HOME pressed, app switched, new page opened) the panel closes. */
    static volatile String openedOver;
    static void onForeground(String act) {   // called by HostService (main thread): the foreground activity changed
        if (act == null || act.endsWith("/com.veradroid.home.PanelActivity")) return;
        if (openedOver != null && !act.equals(openedOver) && isOpen()) { android.util.Log.i("VeraHome", "panel: foreground " + act + " (opened over " + openedOver + ") - closing"); close(); }
    }

    static void open(Context c) {
        // Query the foreground right now: HostService.fgAct is only updated at its next foreground check (right after returning
        // to the launcher from the stats or settings page it still holds the old page). Using that stale value as "the page in
        // front when opened" makes the next check see a "changed" foreground and close the panel just opened (Voyage emulator:
        // it closed by itself 2.5 s after opening)
        String top = HostService.topActivity(c);
        openedOver = top != null && !top.endsWith("/com.veradroid.home.PanelActivity") ? top : HostService.fgAct;
        if (Blocks.on(c)) { if (instance != null && instance.showing) instance.finish(); BlocksPanel.open(c); return; }
        BlocksPanel.close();
        Context app = c.getApplicationContext();
        String conf = QUICK_DEFAULT, name = "";
        try { android.content.SharedPreferences sp = Store.prefs(app, "home"); conf = sp.getString("quick", QUICK_DEFAULT); name = sp.getString("panelname", ""); } catch (Throwable ignored) { }
        // Quick buttons / panel name changed in Settings: the resident panel was built from the old config; discard and rebuild
        if (instance != null && !(conf + "|" + name).equals(instance.builtConf)) { instance.destroy(); instance = null; }
        if (instance == null) instance = new Panel(new android.view.ContextThemeWrapper(app, android.R.style.Theme_Holo_Light_NoActionBar));
        instance.open();
    }

    static void close() { openedOver = null; if (instance != null) instance.finish(); BlocksPanel.close(); }
    static boolean isOpen() { return (instance != null && instance.showing) || BlocksPanel.isOpen(); }

    private final Context ctx;
    private final WindowManager wm;
    private Frame frame;
    private boolean attached, showing;

    /** Outermost layer of the panel: handles Back; a tap below the panel (outside the window) closes it. */
    private final class Frame extends LinearLayout {
        Frame() { super(ctx); }
        @Override public boolean dispatchKeyEvent(KeyEvent e) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP) { if (current != P_MAIN) show(P_MAIN); else finish(); }
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                || (e.getActionMasked() == MotionEvent.ACTION_DOWN && (e.getY() < 0 || e.getY() > getHeight()))) { finish(); return true; }
            Perf.touch(e);
            return super.dispatchTouchEvent(e);
        }
    }

    private final Handler handler = new Handler();
    private LinearLayout root, notes;
    private TextView clock, info, title, contrastValue, xferLine, cleanLabel, restartLabel, rebootLabel, offLabel;
    private View backBtn, bellBtn;
    private LevelBar light, warm;
    private View lightRow, warmRow, sleepRow;
    private Check autoLight;
    private final LinearLayout[] pages = new LinearLayout[4];
    private static final int P_MAIN = 0, P_DISPLAY = 1, P_MORE = 2, P_NOTES = 3;
    private static final String[] PAGE_TITLE = L.a(new String[] { "", "Display", "More", "Notifications" }, new String[] { "", "显示", "更多", "通知" });
    private int current = P_MAIN;
    private final boolean[] built = new boolean[4];

    // Round toggles on the first page (3 to 6 of them, chosen and ordered in Settings, key quick): id -> toggle
    private final java.util.Map<String, Round> quick = new java.util.LinkedHashMap<String, Round>();
    static final String[] QUICK_ID = { "wifi", "bt", "clear", "clean", "settings", "xfer", "shot", "kindle", "anim", "switch", "restart", "stop", "lightf", "home" };
    static final String[] QUICK_NAME = L.a(
        new String[] { "Wi-Fi", "Bluetooth", "Clear ghosting", "Clean up", "Settings", "Transfer", "Screenshot", "Back to Kobo", "Page animation", "Switch apps", "Restart", "Power off", "Light filter", "Home" },
        new String[] { "Wi-Fi", "蓝牙", "清残影", "清后台", "设置", "传输", "截图", "回 Kobo", "翻页动画", "切换应用", "重启", "关机", "浅色过滤", "回桌面" });
    /** Light filter (host KFB_LIGHTF): colours lighter than the threshold become pure white (epd.c build_lut); Darken (KFB_DARKEN): the rest is pushed one step darker */
    static final String[] LIGHTF_L = L.a(new String[] { "Off", "Low", "Medium", "High" }, new String[] { "关", "弱", "中", "强" });
    static final String[] LIGHTF_V = { "0", "1", "2", "3" };
    static final String LIGHTF_DESC = L.s(
        "Colours lighter than a set brightness become pure white: removes light grey, beige and pale green backgrounds and translucent grey overlays, "
        + "so there is less dithering noise and less large-area change, fewer flashes and clearer text. "
        + "Low: only near-white backgrounds; Medium: typical light grey / eye-care green backgrounds; High: medium-light grey too (light grey text and images may be lost).",
        "比一定亮度浅的颜色直接变成纯白：去掉浅灰、米色、浅绿的底色和半透明的灰色蒙层，抖动噪点和大面积变化少了，闪刷少、字更清楚。"
        + "弱：只去接近白的底色；中：一般的浅灰 / 护眼绿底；强：连中浅灰也去掉（浅灰的字和图会丢）。");
    static final String DARKEN_DESC = L.s("Parts not filtered to white are pushed one step darker: light grey text turns black and is clearer; images get darker.",
        "没有被滤成白的部分再压深一档：浅灰的字变黑，更清楚；图片会偏暗。");
    static int lightfLast = 2;       // level used when the quick toggle is turned back on (the last one used, default "Medium")
    /** By default this row has five, like Kobo's: network, Bluetooth, dark mode, clear ghosting (in place of sync), all settings. Models without Bluetooth do not show Bluetooth. */
    static final String QUICK_DEFAULT = "wifi,xfer,clear,clean,settings";   // at most 5 in the panel

    private String panelName = "", builtConf = "";
    private boolean btOk;            // host says this device has Kobo's Bluetooth stack (btsupported=1 in status)
    private int btOn = 0;
    private Seg mode, flash, sleep, font;
    private Icons.Toggle animToggle, xferToggle;
    private int wifiOn = 1, invertOn = 0;
    private int contrastIdx = 1;
    private int lightfOn = 0;        // host KFB_LIGHTF (global): 0 = off
    private int animOn = 0;          // host KFB_ANIM_MODE: 0 = off, 1–5 = on (follow gesture / slide left, right, up, down)
    private int animLast = 1;        // mode used last time, restored when turned back on (no longer always reset to 1)
    private String seenStatus = null;  // raw status + settings text when the panel was last drawn: unchanged means no redraw (e-ink)
    private int powerArmed;   // 0 = not armed, 1 = restart Android, 2 = reboot device, 3 = power off

    private static final String[] CONTRAST = { "1.0", "1.3", "1.6", "1.9", "2.2" };
    private static final String[] MODE_V = { "0", "1", "2" };
    private static final String[] FLASH_V = { "0", "1", "3", "6", "8" };   // 8 is the host default and must be in the table
    private static final int[] SLEEP_S = { 300, 600, 900, 1800, 3600, 0 };
    private static final float[] FONT_S = { 0.85f, 1.0f, 1.15f, 1.3f };

    private Panel(Context c) {
        ctx = c;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        btOk = BluetoothActivity.supported();

        frame = new Frame();
        frame.setOrientation(LinearLayout.VERTICAL);
        root = frame;
        root.setBackgroundColor(Color.WHITE);

        // Top row: time, date / battery (first page) or "‹ title" (other pages); notifications and collapse on the right
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(6), dp(8), 0);
        backBtn = Icons.bar(ctx, Icons.Kind.BACK, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_MAIN); }
        });
        backBtn.setVisibility(View.GONE);
        top.addView(backBtn);
        title = Ui.text(ctx, "", 22, true);
        title.setVisibility(View.GONE);
        top.addView(title);
        clock = Ui.text(ctx, "", 26, true);
        clock.setPadding(dp(8), 0, 0, 0);
        top.addView(clock);
        info = Ui.text(ctx, "", 14, false);
        info.setPadding(dp(12), 0, 0, 0);
        info.setSingleLine(true);
        top.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bellBtn = Icons.bar(ctx, Icons.Kind.BELL, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_NOTES); }
        });
        top.addView(bellBtn);
        top.addView(Icons.bar(ctx, Icons.Kind.CHEV_U, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        root.addView(top);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), 0, dp(18), 0);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        for (int i = 0; i < pages.length; i++) {
            LinearLayout p = new LinearLayout(ctx);
            p.setOrientation(LinearLayout.VERTICAL);
            p.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            content.addView(p, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            pages[i] = p;
        }
        // Bottom edge of the panel: a thick black line, clearly separating it from the app below
        root.addView(Ui.rule(ctx, dp(2), Color.BLACK));

        // Build only the first page; the other three are built when first opened
        build(P_MAIN);
    }

    /** Height fixed at a bit over half the screen: the panel does not grow or shrink when switching to "Display" / "More". */
    private WindowManager.LayoutParams params() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (int) (ctx.getResources().getDisplayMetrics().heightPixels * 0.52),
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,      // one layer above the status bar strip (TYPE_PHONE): covers it without removing it first
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.windowAnimations = 0;
        lp.setTitle("VeraPanel");
        return lp;
    }

    // One-shot display hint when the panel opens / closes (epd.c HINT): during this time, frames changing more than PANEL_HINT_PCT % of the screen use REAGL instead of DU
    static final int PANEL_HINT_MS = 1200, PANEL_HINT_PCT = 20;

    private void open() {
        if (showing) return;
        showing = true;
        HostLink.epdHint(PANEL_HINT_MS, PANEL_HINT_PCT);
        if (attached) Perf.measure(root, "panel (reused)");
        paintClock();
        readStatus();
        if (!attached) {
            Perf.measure(root, "panel");
            try { wm.addView(frame, params()); attached = true; }
            catch (Throwable t) { android.util.Log.w("VeraHome", "panel: " + t); showing = false; return; }
        } else {
            frame.setVisibility(View.VISIBLE);
        }
        HostLink.cmd("status");   // only asks the host to rewrite the status file (battery, brightness); changes no settings
        if (!battReceiverOn) {
            android.content.IntentFilter bf = new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            bf.addAction(Intent.ACTION_POWER_CONNECTED);
            bf.addAction(Intent.ACTION_POWER_DISCONNECTED);
            bf.addAction(Intent.ACTION_TIME_TICK);
            try { ctx.registerReceiver(battReceiver, bf); battReceiverOn = true; } catch (Throwable ignored) { }
        }
        handler.removeCallbacks(recheck);
        handler.postDelayed(recheck, 700);
    }

    private boolean battReceiverOn;
    private final android.content.BroadcastReceiver battReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!showing) return;
            paintClock();
            readStatus();
        }
    };

    /** Close: the window stays, just invisible; switch back to the first page now so the first frame is right next time. */
    private void finish() {
        if (!showing) return;
        showing = false;
        handler.removeCallbacks(recheck);
        resetPowerBtns();
        if (battReceiverOn) { try { ctx.unregisterReceiver(battReceiver); } catch (Throwable ignored) { } battReceiverOn = false; }
        HostLink.epdHint(PANEL_HINT_MS, PANEL_HINT_PCT);
        frame.setVisibility(View.GONE);
        if (current != P_MAIN) show(P_MAIN);
    }

    private void destroy() {
        handler.removeCallbacksAndMessages(null);
        if (battReceiverOn) { try { ctx.unregisterReceiver(battReceiver); } catch (Throwable ignored) { } battReceiverOn = false; }
        showing = false;
        if (attached) { try { wm.removeViewImmediate(frame); } catch (Throwable ignored) { } attached = false; }
    }

    private void startActivity(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try { ctx.startActivity(i); } catch (Throwable t) { android.util.Log.w("VeraHome", "panel start: " + t); }
    }

    /** A hint in the panel (the panel is not an Activity and cannot show our dialogs): written where the small text in the top row is. */
    private void hint(String s) { set(info, s); seenStatus = null; }

    /** The host writes back new status within 700 ms; redraw only if the content really changed (usually it doesn't). */
    private final Runnable recheck = new Runnable() { @Override public void run() { readStatus(); } };

    // ------------------------------------------------------------------ small widgets

    /** Round toggle: an icon in a circle with a line of small text below; on = black disc, white icon. No pressed state (on e-ink that is an extra frame). */
    private final class Round extends LinearLayout {
        private final Icons.IconView icon;
        private final View disc;
        private boolean on;

        Round(Icons.Kind kind, String caption, View.OnClickListener l) {
            super(ctx);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout d = new LinearLayout(ctx);
            d.setGravity(Gravity.CENTER);
            icon = new Icons.IconView(ctx, kind);
            icon.setDuplicateParentStateEnabled(false);
            d.addView(icon, new LinearLayout.LayoutParams(dp(28), dp(28)));
            disc = d;
            addView(d, new LinearLayout.LayoutParams(dp(60), dp(60)));
            TextView t = Ui.text(ctx, caption, 13, false);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setPadding(0, dp(4), 0, 0);
            addView(t);
            paint();
            setClickable(true);
            setOnClickListener(l);
            Ui.fast(this);
        }

        private void paint() {
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(on ? Color.BLACK : Color.WHITE);
            g.setStroke(2, Color.BLACK);
            disc.setBackground(g);
            // Set the icon colour explicitly, not only via inverted: after a state change it occasionally matched the background, so the icon seemed to vanish
            icon.setInverted(on);
            icon.setColor(on ? Color.WHITE : Color.BLACK);
            icon.invalidate();
        }

        void set(boolean v) { if (v != on) { on = v; paint(); } }
    }

    /** Checkbox with a tick, drawn by hand (the system CheckBox has grey and animation). */
    private final class Check extends View {
        private boolean on;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Check() { super(ctx); }
        void set(boolean v) { if (v != on) { on = v; invalidate(); } }
        boolean get() { return on; }
        @Override protected void onDraw(Canvas c) {
            int s = Math.min(getWidth(), getHeight());
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2);
            c.drawRect(1, 1, s - 1, s - 1, p);
            if (on) {
                p.setStrokeWidth(Math.max(3, s / 8f));
                c.drawLine(s * 0.22f, s * 0.52f, s * 0.43f, s * 0.74f, p);
                c.drawLine(s * 0.43f, s * 0.74f, s * 0.80f, s * 0.26f, p);
            }
        }
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(5), 0, dp(5));
        return r;
    }

    /** A "name …… control" row. */
    private LinearLayout labeled(String name, View control, int controlWeightPercent) {
        LinearLayout r = row();
        TextView t = Ui.text(ctx, name, 16, false);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 100 - controlWeightPercent));
        if (controlWeightPercent > 0) r.addView(control, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, controlWeightPercent));
        else r.addView(control);
        return r;
    }

    /** A tappable entry row: name, a short description on the right, and ›. */
    private View nav(String name, String hint, View.OnClickListener l) {
        LinearLayout r = row();
        r.setPadding(0, dp(12), 0, dp(12));
        r.addView(Ui.text(ctx, name, 18, true));
        TextView h = Ui.text(ctx, hint, 14, false);
        h.setGravity(Gravity.END);
        h.setSingleLine(true);
        h.setPadding(dp(12), 0, dp(4), 0);
        r.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(new Icons.IconView(ctx, Icons.Kind.CHEV_R), new LinearLayout.LayoutParams(dp(20), dp(20)));
        r.setClickable(true);
        r.setOnClickListener(l);
        Ui.fast(r);
        return r;
    }

    private static final long LEVEL_GUARD_MS = 1500L;
    private long lightGuardUntil = 0L, warmGuardUntil = 0L;

    private void commitLevel(String cmd, int v) {
        long until = android.os.SystemClock.uptimeMillis() + LEVEL_GUARD_MS;
        if ("warmth".equals(cmd)) warmGuardUntil = until;
        else lightGuardUntil = until;
        seenStatus = null;
        seenStamp = -1;
        HostLink.cmd(cmd + " " + v);
    }

    private LevelBar slider(LinearLayout parent, Icons.Kind lo, Icons.Kind hi, final String cmd) {
        LinearLayout r = row();
        final LevelBar bar = new LevelBar(ctx);
        bar.setListener(new LevelBar.Listener() {
            @Override public void onCommit(int v) { commitLevel(cmd, v); }
        });
        // The small / large icons at both ends act as − / +: one tap moves one step
        r.addView(Icons.bar(ctx, lo, 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                int unit = bar.getMax() <= 24 ? 1 : Math.max(1, Math.round(bar.getMax() / 24f));
                bar.setValue(bar.getValue() - unit);
                commitLevel(cmd, bar.getValue());
            }
        }));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(34), 1);
        bp.leftMargin = dp(4); bp.rightMargin = dp(4);
        r.addView(bar, bp);
        r.addView(Icons.bar(ctx, hi, 30, new View.OnClickListener() {
            @Override public void onClick(View v) {
                int unit = bar.getMax() <= 24 ? 1 : Math.max(1, Math.round(bar.getMax() / 24f));
                bar.setValue(bar.getValue() + unit);
                commitLevel(cmd, bar.getValue());
            }
        }));
        parent.addView(r);
        return bar;
    }

    private View bigButton(String label, View.OnClickListener l) {
        TextView t = Ui.text(ctx, label, 16, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(6), dp(11), dp(6), dp(11));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.WHITE);
        g.setStroke(2, Color.BLACK);
        g.setCornerRadius(dp(6));
        t.setBackground(g);
        t.setClickable(true);
        t.setOnClickListener(l);
        Ui.fast(t);
        return t;
    }

    private void stylePowerBtn(TextView t, String label, boolean filled) {
        if (t == null) return;
        t.setText(label);
        t.setTextColor(filled ? Color.WHITE : Color.BLACK);
        GradientDrawable g = new GradientDrawable();
        g.setColor(filled ? Color.BLACK : Color.WHITE);
        g.setStroke(2, Color.BLACK);
        g.setCornerRadius(dp(6));
        t.setBackground(g);
    }

    private void resetPowerBtns() {
        powerArmed = 0;
        stylePowerBtn(restartLabel, L.s("Restart Android", "重启安卓"), true);
        stylePowerBtn(rebootLabel, L.s("Reboot", "重启机器"), true);
        stylePowerBtn(offLabel, L.s("Power off", "关机"), true);
    }

    private TextView powerButton(final String label, final int want) {
        TextView t = Ui.text(ctx, label, 16, true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(4), dp(11), dp(4), dp(11));
        stylePowerBtn(t, label, true);
        t.setClickable(true);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (powerArmed != want) {
                    resetPowerBtns();
                    powerArmed = want;
                    stylePowerBtn((TextView) v, L.s("Tap again", "再点确认"), false);
                    return;
                }
                resetPowerBtns();
                HostLink.cmd(want == 1 ? "restart" : (want == 2 ? "reboot" : "poweroff"));
                finish();
            }
        });
        Ui.fast(t);
        return t;
    }

    private void addCell(LinearLayout r, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (r.getChildCount() > 0) lp.leftMargin = dp(8);
        r.addView(v, lp);
    }

    // ------------------------------------------------------------------ pages

    private void build(int i) {
        if (built[i]) return;
        built[i] = true;
        switch (i) {
        case P_MAIN: buildMain(pages[i]); break;
        case P_DISPLAY: buildDisplay(pages[i]); break;
        case P_MORE: buildMore(pages[i]); break;
        default: buildNotes(pages[i]); break;
        }
    }

    /** Swap a page in place inside the panel: title row and content change in the same frame. */
    private void show(int idx) {
        Perf.measure(root, "panel page " + idx);
        boolean fresh = !built[idx];
        build(idx);
        current = idx;
        boolean main = idx == P_MAIN;
        backBtn.setVisibility(main ? View.GONE : View.VISIBLE);
        title.setVisibility(main ? View.GONE : View.VISIBLE);
        title.setText(PAGE_TITLE[idx]);
        clock.setVisibility(main ? View.VISIBLE : View.GONE);
        info.setVisibility(main ? View.VISIBLE : View.INVISIBLE);
        bellBtn.setVisibility(idx == P_NOTES ? View.INVISIBLE : View.VISIBLE);
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        if (fresh) { seenStatus = null; readStatus(); }   // fill newly built controls once from the current state
        if (idx == P_DISPLAY) readLocal();
        if (idx == P_NOTES) loadNotes();
        if (idx == P_MORE && powerArmed != 0) resetPowerBtns();
    }

    private void buildMain(LinearLayout p) {
        String conf = QUICK_DEFAULT;
        try {
            android.content.SharedPreferences sp = Store.prefs(ctx, "home");
            conf = sp.getString("quick", QUICK_DEFAULT);
            panelName = sp.getString("panelname", "");
        } catch (Throwable ignored) { }
        builtConf = conf + "|" + panelName;
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(10), 0, dp(8));
        int n = 0;
        for (String raw : conf.split(",")) {
            final String id = raw.trim();
            int k = -1;
            for (int i = 0; i < QUICK_ID.length; i++) if (QUICK_ID[i].equals(id)) k = i;
            if (k < 0 || quick.containsKey(id) || n >= 6) continue;
            if ("bt".equals(id) && !btOk) continue;   // this device has no Bluetooth (or the host is too old to pair from here)
            Round t = new Round(quickIcon(id), QUICK_NAME[k], new View.OnClickListener() {
                @Override public void onClick(View v) { quickAction(id); }
            });
            if ("wifi".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { finish(); WifiActivity.open(ctx); return true; }
            });
            if ("bt".equals(id)) t.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    finish();
                    startActivity(new Intent(ctx, BluetoothActivity.class));
                    return true;
                }
            });
            quick.put(id, t);
            r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            n++;
        }
        if (n > 0) p.addView(r);

        light = slider(p, Icons.Kind.SUN_S, Icons.Kind.SUN_L, "light");
        lightRow = (View) light.getParent();
        // Auto brightness: shown only on models with a light sensor (haslightauto=1 in host status), at the right end of the brightness row
        autoLight = new Check();
        final LinearLayout auto = new LinearLayout(ctx);
        auto.setOrientation(LinearLayout.HORIZONTAL);
        auto.setGravity(Gravity.CENTER_VERTICAL);
        auto.setPadding(dp(8), dp(6), 0, dp(6));
        auto.addView(autoLight, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView at = Ui.text(ctx, L.s("Auto", "自动"), 15, false);
        at.setPadding(dp(6), 0, 0, 0);
        auto.addView(at);
        auto.setClickable(true);
        auto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { autoLight.set(!autoLight.get()); HostLink.cmd("lightauto " + (autoLight.get() ? 1 : 0)); }
        });
        Ui.fast(auto);
        auto.setVisibility(View.GONE);
        ((LinearLayout) lightRow).addView(auto);
        autoLight.setTag(auto);
        warm = slider(p, Icons.Kind.WARM, Icons.Kind.WARM, "warmth");
        warmRow = (View) warm.getParent();

        p.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1));
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        p.addView(nav(L.s("Display", "显示"), L.s("Refresh mode, contrast, page animation, font size", "刷新方式、对比度、翻页动画、字号"), new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_DISPLAY); }
        }));
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        p.addView(nav(L.s("More", "更多"), L.s("Transfer, sleep, switch apps, power off", "传书、休眠、切换应用、关机"), new View.OnClickListener() {
            @Override public void onClick(View v) { show(P_MORE); }
        }));
    }

    private static Icons.Kind quickIcon(String id) {
        if ("wifi".equals(id)) return Icons.Kind.WIFI;
        if ("bt".equals(id)) return Icons.Kind.BLUETOOTH;
        if ("invert".equals(id)) return Icons.Kind.INVERT;
        if ("clear".equals(id)) return Icons.Kind.REFRESH;
        if ("xfer".equals(id)) return Icons.Kind.UPLOAD;
        if ("shot".equals(id)) return Icons.Kind.CAMERA;
        if ("kindle".equals(id)) return Icons.Kind.EXIT;
        if ("home".equals(id)) return Icons.Kind.HOME;
        if ("clean".equals(id)) return Icons.Kind.CLEAN;
        if ("anim".equals(id)) return Icons.Kind.SWITCH;
        if ("lightf".equals(id)) return Icons.Kind.EYE;
        if ("settings".equals(id)) return Icons.Kind.GEAR;
        if ("switch".equals(id)) return Icons.Kind.GRID;
        if ("restart".equals(id)) return Icons.Kind.REFRESH;
        return Icons.Kind.POWER;
    }

    private void quickAction(String id) {
        if ("wifi".equals(id)) { wifiOn = wifiOn == 1 ? 0 : 1; HostLink.cmd("wifi " + wifiOn); paintToggles(); }
        else if ("bt".equals(id)) toggleBt();
        else if ("invert".equals(id)) { invertOn = invertOn == 1 ? 0 : 1; HostLink.cmd("invert"); paintToggles(); }
        else if ("clear".equals(id)) {
            // Close the panel and wait for it to leave the screen (about 0.5 s) before the full refresh: refreshing while the panel was still up left ghosting there once it closed
            finish();
            handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 500);
        }
        else if ("xfer".equals(id)) toggleXfer();
        else if ("shot".equals(id)) screenshot();
        else if ("kindle".equals(id)) { HostLink.cmd("exit"); finish(); }
        else if ("home".equals(id)) openHome(false);
        else if ("anim".equals(id)) toggleAnim();
        else if ("lightf".equals(id)) { lightfOn = lightfOn > 0 ? 0 : lightfLast; HostLink.settings("KFB_LIGHTF=" + lightfOn + "\n"); paintToggles(); }
        else if ("settings".equals(id)) { finish(); SettingsActivity.open(ctx); }   // shown over the current app; Back returns to it
        else if ("switch".equals(id)) { startActivity(new Intent(ctx, SwitcherActivity.class)); finish(); }
        else if ("restart".equals(id)) { HostLink.cmd("restart"); finish(); }
        else if ("stop".equals(id)) HostLink.cmd("stop");
        else if ("clean".equals(id)) { final String prev = Cleaner.previousApp(ctx); finish(); cleanNow(ctx, prev); }
    }

    /** The panel's "Clean up": stop all background user apps except the foreground one, and show at the bottom of the screen how many were stopped and how much memory was freed. */
    static void cleanNow(final Context c, String front) {
        Cleaner.run(c, front, new Cleaner.Done() { @Override public void done(int stopped, long freedMb) {
            VeraToast.show(c, stopped == 0 ? L.s("No background apps to clean up", "后台没有可以清理的应用")
                : L.s("Closed ", "已清理 ") + stopped + L.s(" apps, freed about ", " 个应用，释放约 ") + freedMb + " MB");
        } });
    }

    private void openHome(boolean settings) {
        Intent i = HomeActivity.homeIntent(ctx);
        if (settings) i.putExtra("settings", true);
        startActivity(i);
        finish();
        // Same as the blocks panel: the panel window is only hidden and the home page's first frame occasionally doesn't reach the e-ink screen, so add a full refresh
        handler.postDelayed(new Runnable() { @Override public void run() { HostLink.epd("FULL"); } }, 1200);
    }

    /** Bluetooth is managed by Kobo (Android has no Bluetooth service). A tap only toggles it (like the Wi-Fi tile; user report PW6 1.01:
     *  opening the settings page on tap was unintuitive). The command goes via the host to switch Kobo's Bluetooth (bt.sh enable / disable,
     *  turning on takes up to about 15 s); pairing and key mapping are on the "Bluetooth page turner" page opened by long press. */
    private void toggleBt() {
        btOn = btOn == 1 ? 0 : 1;
        HostLink.cmd(btOn == 1 ? "bt enable" : "bt disable");
        paintToggles();
        VeraToast.show(ctx, btOn == 1 ? L.s("Turning Bluetooth on… (long-press to pair)", "正在打开蓝牙…（长按进入配对）") : L.s("Turning Bluetooth off…", "正在关闭蓝牙…"));
    }

    private void toggleAnim() {
        animOn = animOn > 0 ? 0 : animLast;
        HostLink.settings("KFB_ANIM_MODE=" + animOn + "\n");
        paintToggles();
    }

    private void toggleXfer() {
        Transfer t = Transfer.get(ctx);
        if (t.running()) t.stop(); else if (!t.start()) VeraToast.show(ctx, L.s("Transfer did not start: ", "传输没打开：") + t.lastError());
        HostLink.cmd("status");
        paintToggles();
        handler.postDelayed(new Runnable() { @Override public void run() { paintToggles(); } }, 900);
    }

    private void screenshot() {
        // Close the panel first, or the screenshot shows the panel itself
        finish();
        handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("screenshot"); } }, 1200);
    }

    /** "Display": e-ink display settings. All take effect immediately. */
    private void buildDisplay(LinearLayout p) {
        mode = new Seg(ctx, L.a(new String[] { "Balanced", "Best greys", "Fastest" }, new String[] { "均衡", "灰度最准", "最快" }), 15, new Seg.Listener() {
            @Override public void onPick(int i) { HostLink.settings("KFB_MODE=" + MODE_V[i] + "\n"); }
        });
        p.addView(labeled(L.s("Refresh mode", "刷新方式"), mode, 76));
        flash = new Seg(ctx, L.a(new String[] { "Never", "Every page", "3 pages", "6 pages", "8 pages" }, new String[] { "不全刷", "每页", "3 页", "6 页", "8 页" }), 15, new Seg.Listener() {
            @Override public void onPick(int i) { HostLink.settings("KFB_FLASH=" + FLASH_V[i] + "\n"); }
        });
        p.addView(labeled(L.s("Full refresh", "整屏刷新"), flash, 76));
        font = new Seg(ctx, L.a(new String[] { "Small", "Normal", "Large", "X-large" }, new String[] { "小", "标准", "大", "特大" }), 15, new Seg.Listener() {
            @Override public void onPick(int i) { AppFont.setUser(ctx, FONT_S[i]); }
        });
        p.addView(labeled(L.s("App font size", "应用字号"), font, 76));
        LinearLayout cr = new LinearLayout(ctx);
        cr.setOrientation(LinearLayout.HORIZONTAL);
        cr.setGravity(Gravity.CENTER_VERTICAL);
        cr.addView(Icons.bar(ctx, Icons.Kind.MINUS, 24, new View.OnClickListener() {
            @Override public void onClick(View v) { setContrast(contrastIdx - 1); }
        }));
        contrastValue = Ui.text(ctx, CONTRAST[contrastIdx], 18, true);
        contrastValue.setGravity(Gravity.CENTER);
        cr.addView(contrastValue, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        cr.addView(Icons.bar(ctx, Icons.Kind.PLUS, 24, new View.OnClickListener() {
            @Override public void onClick(View v) { setContrast(contrastIdx + 1); }
        }));
        LinearLayout two = row();
        two.addView(Ui.text(ctx, L.s("Contrast", "对比度"), 16, false));
        two.addView(cr);
        two.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1));
        two.addView(Ui.text(ctx, L.s("Page animation", "翻页动画"), 16, false));
        animToggle = new Icons.Toggle(ctx, animOn > 0, new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { animOn = on ? animLast : 0; HostLink.settings("KFB_ANIM_MODE=" + animOn + "\n"); paintToggles(); }
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.leftMargin = dp(10);
        two.addView(animToggle, tp);
        p.addView(two);
        p.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1));
        p.addView(Ui.rule(ctx, 1, Color.BLACK));
        // Per-app display settings: for the app that was in use before the panel opened
        p.addView(nav(L.s("Current app", "当前应用的优化"), L.s("Refresh, full refresh, contrast, font size for this app only", "刷新、全刷、对比度、字号，只对这一个应用生效"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                String pkg = Cleaner.previousApp(ctx);
                if (pkg == null) { hint(L.s("The launcher is in front: long-press an app icon on the home screen and choose \"App optimization\"", "现在前台是桌面：长按桌面上的应用图标，选“应用优化”")); return; }
                String label = pkg;
                try { label = String.valueOf(ctx.getPackageManager().getApplicationLabel(ctx.getPackageManager().getApplicationInfo(pkg, 0))); } catch (Throwable ignored) { }
                Intent i = new Intent(ctx, AppDisplayActivity.class);
                i.putExtra("pkg", pkg);
                i.putExtra("label", label);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                startActivity(i);
                finish();
            }
        }));
    }

    private void buildMore(LinearLayout p) {
        LinearLayout xr = row();
        xr.addView(Ui.text(ctx, L.s("Transfer", "传书"), 16, false));
        xferLine = Ui.text(ctx, "", 14, true);
        xferLine.setPadding(dp(12), 0, dp(8), 0);
        xferLine.setSingleLine(true);
        xr.addView(xferLine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        xferToggle = new Icons.Toggle(ctx, Transfer.get(ctx).running(), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { toggleXfer(); }
        });
        xr.addView(xferToggle);
        p.addView(xr);
        sleep = new Seg(ctx, L.a(new String[] { "5 min", "10 min", "15 min", "30 min", "1 h", "Never" }, new String[] { "5分", "10分", "15分", "30分", "1小时", "永不" }), 14, new Seg.Listener() {
            @Override public void onPick(int i) { HostLink.cmd("sleeptime " + SLEEP_S[i]); }
        });
        sleepRow = labeled(L.s("Auto sleep", "自动休眠"), sleep, 76);
        p.addView(sleepRow);

        LinearLayout go = row();
        addCell(go, bigButton(L.s("Home", "桌面"), new View.OnClickListener() { @Override public void onClick(View v) { openHome(false); } }));
        addCell(go, bigButton(L.s("Switch apps", "切换应用"), new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(ctx, SwitcherActivity.class)); finish(); }
        }));
        addCell(go, bigButton(L.s("Screenshot", "截图"), new View.OnClickListener() { @Override public void onClick(View v) { screenshot(); } }));
        p.addView(go);
        LinearLayout go2 = row();
        cleanLabel = (TextView) bigButton(L.s("Clean up", "清理后台"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                cleanLabel.setText(L.s("Cleaning up…", "清理中…"));
                String prev = Cleaner.previousApp(ctx);   // the app in use before the panel opened; kept when cleaning up
                Cleaner.run(ctx, prev, new Cleaner.Done() {
                    @Override public void done(int stopped, long freedMb) {
                        cleanLabel.setText(stopped == 0 ? L.s("No background apps", "没有后台应用") : L.s("Closed ", "已清理 ") + stopped + L.s("", " 个"));
                    }
                });
            }
        });
        addCell(go2, cleanLabel);
        addCell(go2, bigButton(L.s("Back to Kobo", "回 Kobo"), new View.OnClickListener() { @Override public void onClick(View v) { HostLink.cmd("exit"); finish(); } }));
        p.addView(go2);
        LinearLayout goPwr = row();
        restartLabel = powerButton(L.s("Restart Android", "重启安卓"), 1);
        rebootLabel = powerButton(L.s("Reboot", "重启机器"), 2);
        offLabel = powerButton(L.s("Power off", "关机"), 3);
        addCell(goPwr, restartLabel);
        addCell(goPwr, rebootLabel);
        addCell(goPwr, offLabel);
        p.addView(goPwr);
        // Optimise the device (same as the blocks panel: clean up → speed up → save power); the result is written on the button
        final TextView opt = (TextView) bigButton(L.s("Optimise device (clean up · speed up · save power)", "优化机器状态（清后台 · 提速 · 省电）"), null);
        opt.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            opt.setText(L.s("Optimising…", "正在优化…"));
            Optimizer.run(ctx, Cleaner.previousApp(ctx), new Optimizer.Done() { @Override public void done(Optimizer.Result r) {
                StringBuilder sb = new StringBuilder(r.summary());
                for (Optimizer.Suggestion s : r.tips) sb.append(L.s("\nTip: ", "\n建议：")).append(s.text);
                opt.setText(sb.toString());
            } });
        } });
        LinearLayout go3 = row();
        addCell(go3, opt);
        p.addView(go3);
    }

    private void buildNotes(LinearLayout p) {
        notes = new LinearLayout(ctx);
        notes.setOrientation(LinearLayout.VERTICAL);
        PageScrollView sv = new PageScrollView(ctx);
        sv.addView(notes);
        p.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        p.addView(bigButton(L.s("Clear all", "全部清除"), new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (StatusBarNotification n : NotifService.active()) {
                    NotifService s = NotifService.instance;
                    if (s != null && n.isClearable()) s.cancelNotification(n.getKey());
                }
                loadNotes();
            }
        }));
    }

    // ------------------------------------------------------------------ state

    private void setContrast(int idx) {
        int next = Math.max(0, Math.min(CONTRAST.length - 1, idx));
        if (next == contrastIdx) return;
        contrastIdx = next;
        contrastValue.setText(CONTRAST[contrastIdx]);
        HostLink.settings("KFB_CONTRAST=" + CONTRAST[contrastIdx] + "\n");
    }

    private static void set(TextView v, String t) { if (v != null && !t.equals(String.valueOf(v.getText()))) v.setText(t); }
    private static void vis(View v, boolean on) { if (v != null && (v.getVisibility() == View.VISIBLE) != on) v.setVisibility(on ? View.VISIBLE : View.GONE); }

    private void paintClock() { set(clock, Ui.clock(ctx)); }

    /** App font size is an Android-side setting, read only when the "Display" page opens. */
    private void readLocal() {
        if (font == null) return;
        float fs = 1.0f;
        try { fs = Settings.System.getFloat(ctx.getContentResolver(), Settings.System.FONT_SCALE, 1.0f); } catch (Throwable ignored) { }
        int best = 0;
        for (int i = 0; i < FONT_S.length; i++) if (Math.abs(FONT_S[i] - fs) < Math.abs(FONT_S[best] - fs)) best = i;
        font.select(best);
    }

    /** Check the controls against the host status and settings files. Read-only; returns at once if nothing changed since last time. */
    private long seenStamp = -1;
    private void readStatus() {
        // Neither file was rewritten (by mtime and length): no need to even read them. This check is all that runs on the way to opening the panel.
        java.io.File f1 = new java.io.File(HostLink.CTL + "status"), f2 = new java.io.File(HostLink.KFB + "settings");
        long ino1 = HostLink.inode(HostLink.CTL + "status"), ino2 = HostLink.inode(HostLink.KFB + "settings");
        int[] live = Ui.liveBattery(ctx);
        long batStamp = live != null ? (live[0] * 13L + live[1] * 3L) : -1L;
        long stamp = f1.lastModified() * 31 + f1.length() * 7 + ino1 * 131 + f2.lastModified() * 17 + f2.length() + ino2 * 53 + System.currentTimeMillis() / 86400000L + batStamp * 97L;
        if (stamp == seenStamp && seenStatus != null) return;
        seenStamp = stamp;
        Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        if (live != null) {
            st.put("battery", String.valueOf(live[0]));
            st.put("charging", live[1] == 1 ? "1" : "0");
        }
        Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        String key = new java.util.TreeMap<String, String>(st).toString() + new java.util.TreeMap<String, String>(cfg).toString();
        if (key.equals(seenStatus)) return;
        seenStatus = key;
        StringBuilder sb = new StringBuilder((L.zh() ? new SimpleDateFormat("M月d日 EEE", Locale.CHINA) : new SimpleDateFormat("EEE, MMM d", Locale.US)).format(new Date()));
        if (st.get("battery") != null) {
            sb.append(L.s("  Battery ", "  电量 ")).append(Ui.clampBat(st.get("battery"))).append("%");
            if ("1".equals(st.get("charging"))) sb.append(L.s(" (charging)", "（充电中）"));
        }
        set(info, (panelName.length() > 0 ? panelName + "  ·  " : "") + sb.toString());
        int max = HostLink.num(st, "lightmax", 24);
        // Older hosts do not send these flags; treat missing as "present".
        vis(lightRow, HostLink.num(st, "haslight", 1) == 1);
        vis(warmRow, HostLink.num(st, "haswarmth", 1) == 1);
        vis((View) autoLight.getTag(), HostLink.num(st, "haslightauto", 0) == 1);
        autoLight.set(HostLink.num(st, "lightauto", 0) == 1);
        long nowUptime = android.os.SystemClock.uptimeMillis();
        if (light.getMax() != max) light.setMax(max);
        if (nowUptime >= lightGuardUntil && light.getValue() != HostLink.num(st, "light", 0)) light.setValue(HostLink.num(st, "light", 0));
        if (warm.getMax() != 24) warm.setMax(24);
        if (nowUptime >= warmGuardUntil && warm.getValue() != HostLink.num(st, "warmth", 0)) warm.setValue(HostLink.num(st, "warmth", 0));
        wifiOn = HostLink.num(st, "wifi", 1);
        invertOn = HostLink.num(st, "invert", 0);
        btOn = HostLink.num(st, "bton", 0);
        try { animOn = Integer.parseInt(cfg.get("KFB_ANIM_MODE")); } catch (Throwable ignored) { animOn = 0; }
        if (animOn > 0) animLast = animOn;
        lightfOn = Math.max(0, Math.min(3, HostLink.num(cfg, "KFB_LIGHTF", 0)));
        if (lightfOn > 0) lightfLast = lightfOn;
        paintToggles();
        if (mode != null) pick(mode, MODE_V, cfg.get("KFB_MODE"), 0);
        if (flash != null) pick(flash, FLASH_V, cfg.get("KFB_FLASH"), 0);
        String c = cfg.get("KFB_CONTRAST");
        contrastIdx = nearest(CONTRAST, c, 1);
        set(contrastValue, CONTRAST[contrastIdx]);
        if (sleep != null) {
            vis(sleepRow, HostLink.num(st, "hassleeptime", 1) == 1);
            int sl = HostLink.num(st, "sleep", 600), bi = 1;
            if (sl <= 0) bi = SLEEP_S.length - 1;
            else for (int i = 0; i < SLEEP_S.length - 1; i++) if (Math.abs(SLEEP_S[i] - sl) < Math.abs(SLEEP_S[bi] - sl)) bi = i;
            sleep.select(bi);
        }
    }

    private void pick(Seg s, String[] values, String cur, int def) {
        s.select(nearest(values, cur, def));
    }

    /** For values not in the table (the settings page also offers full refresh every 10 / 20 pages, the web page contrast 1.5 / 2.0 / 2.5) pick the nearest item instead of falling back to the first one ("Never"). */
    private static int nearest(String[] values, String cur, int def) {
        int idx = def;
        for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) return i;
        try {
            double v = Double.parseDouble(cur), best = Double.MAX_VALUE;
            for (int i = 0; i < values.length; i++) {
                double d = Math.abs(Double.parseDouble(values[i]) - v);
                if (d < best) { best = d; idx = i; }
            }
        } catch (Throwable ignored) { }
        return idx;
    }

    private void on(String id, boolean v) { Round r = quick.get(id); if (r != null) r.set(v); }

    private void paintToggles() {
        Transfer t = Transfer.get(ctx);
        on("wifi", wifiOn == 1);
        on("bt", btOn == 1);
        on("invert", invertOn == 1);
        on("anim", animOn > 0);
        on("lightf", lightfOn > 0);
        on("xfer", t.running());
        if (animToggle != null) animToggle.set(animOn > 0);
        if (xferToggle != null) xferToggle.set(t.running());
        if (xferLine != null) {
            String line = "";
            if (t.running()) {
                String ip = HostLink.kv(HostLink.CTL + "status").get("lanip");
                line = (ip == null || ip.isEmpty() ? L.s("(connect to Wi-Fi first)", "（先连上 Wi-Fi）") : "http://" + ip + ":" + t.port()) + "  PIN " + t.pin();
            }
            set(xferLine, line);
        }
    }

    private void loadNotes() {
        if (notes == null) return;
        notes.removeAllViews();
        StatusBarNotification[] list = NotifService.active();
        int shown = 0;
        for (final StatusBarNotification sbn : list) {
            Notification n = sbn.getNotification();
            if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
            CharSequence nt = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence body = n.extras.getCharSequence(Notification.EXTRA_TEXT);
            if (nt == null && body == null) continue;
            LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(6), 0, dp(6));
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(Ui.text(ctx, nt == null ? "" : nt.toString(), 17, true));
            if (body != null) {
                TextView bt = Ui.text(ctx, body.toString(), 14, false);
                bt.setMaxLines(2);
                bt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(bt);
            }
            final PendingIntent pi = n.contentIntent;
            col.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { if (pi != null) pi.send(); } catch (Exception ignored) { }
                    NotifService s = NotifService.instance;
                    if (s != null && sbn.isClearable()) s.cancelNotification(sbn.getKey());
                    finish();
                }
            });
            r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(Icons.bar(ctx, Icons.Kind.CLOSE, 22, new View.OnClickListener() {
                @Override public void onClick(View v) {
                    NotifService s = NotifService.instance;
                    if (s != null) s.cancelNotification(sbn.getKey());
                    loadNotes();
                }
            }));
            notes.addView(r);
            notes.addView(Ui.rule(ctx, 1, Color.BLACK));
            shown++;
        }
        if (shown == 0) {
            TextView none = Ui.text(ctx, NotifService.instance == null ? L.s("Notifications are not ready yet", "通知功能还没有就绪") : L.s("No notifications", "没有通知"), 16, false);
            none.setPadding(0, dp(14), 0, dp(10));
            notes.addView(none);
        }
    }

    private int dp(int v) { return Ui.dp(ctx, v); }
}
