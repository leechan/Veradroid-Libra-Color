// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.ActivityManager;
import android.app.ActivityManagerNative;
import android.app.ITaskStackListener;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.input.InputManager;
import android.os.FileObserver;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Always-on listener for what the host sends: "open this app" (ctl/app) and gesture actions (ctl/act.panel, act.home,
 * act.switch, act.back, act.appopt). Uses inotify, so it costs nothing while idle (no polling).
 */
public class HostService extends Service {
    private final Handler handler = new Handler();
    private CtlWatch.Listener observer;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) { return START_STICKY; }

    @Override public void onCreate() {
        super.onCreate();
        observer = new CtlWatch.Listener() {
            @Override public void onCtl(final String path) {
                if (path == null) return;
                handler.post(new Runnable() { @Override public void run() { handle(path); } });
            }
        };
        CtlWatch.add(observer);
        handler.post(new Runnable() { @Override public void run() { handle("app"); } });
        // Notices the host wrote before the launcher came up (APKs in the apps folder that failed to install at boot)
        handler.post(new Runnable() { @Override public void run() {
            String[] l = new File(HostLink.CTL).list();
            if (l != null) for (String n : l) if (n.startsWith("notice.")) handle(n);
        } });
        // Lock-screen PIN feature removed: clear any PIN set by an old version so it can't still block the user after an upgrade
        handler.post(new Runnable() { @Override public void run() {
            try {
                getSharedPreferences("lock", MODE_PRIVATE).edit().clear().apply();
                createDeviceProtectedStorageContext().getSharedPreferences("lock", MODE_PRIVATE).edit().clear().apply();
            } catch (Throwable ignored) { }
        } });
        watchForeground();
        AppProf.migrate(this);
        keepAnimationsOff();
        NavBarService.apply(this);
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            registerReceiver(panelCloser, f);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "panel closer: " + t); }
    }

    // The foreground app's package name goes to /dev/kfb/fg; the host's veradroid-input uses it to disable "swipe up from bottom edge = Back"
    // in some apps (in WeRead, swipe up = toolbar). Uses a TaskStackListener (notified whenever the task stack changes), no polling.
    private String lastFg = null, lastFgAct = null;
    /** Which app display settings apply to ("home" = launcher / our own pages); the app the launcher just sent LAUNCH for (not sent again when the task-stack notification arrives) */
    static volatile String profPkg = null, launchedPkg = null;
    static volatile String fgAct;   // current foreground activity (excluding PanelActivity), recorded when the Panel opens
    private static int lastReaderMode = -1;

    static boolean isReaderActivity(String pkg, String cls) {
        if (pkg == null || cls == null || pkg.length() == 0 || cls.length() == 0) return false;
        if ("com.veradroid.home.PanelActivity".equals(cls)) return false;
        if ("org.koreader.launcher".equals(pkg) || pkg.startsWith("org.koreader.")) return true;
        if ("com.veradroid.home.ReaderActivity".equals(cls)) return true;
        int dot = cls.lastIndexOf('.');
        String simple = dot >= 0 ? cls.substring(dot + 1) : cls;
        String low = simple.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("setting") || low.contains("shelf") || low.contains("store")
                || low.contains("search") || low.contains("login") || low.contains("home")
                || low.contains("main") || low.contains("catalog") || low.contains("toc")
                || low.contains("detail") || low.contains("wereadfragment")) return false;
        return low.contains("reader") || low.contains("readbook") || low.contains("reading")
                || low.contains("readactivity") || low.contains("activityread")
                || low.contains("bookview") || low.contains("pdfview") || low.contains("epubview")
                || low.contains("comicview") || low.contains("viewer");
    }
    // HOME key (system sends CLOSE_SYSTEM_DIALOGS, reason=homekey / recentapps) and screen off: close the pull-down panel
    private final android.content.BroadcastReceiver panelCloser = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (Panel.isOpen()) { android.util.Log.i("VeraHome", "panel: " + i.getAction() + " " + i.getStringExtra("reason") + " - closing"); Panel.close(); }
        }
    };
    private final Runnable fgCheck = new Runnable() { @Override public void run() { writeForeground(); } };
    private final Runnable fgCheckLate = new Runnable() { @Override public void run() { writeForeground(); } };
    // Apps with very slow cold start (WeRead / EinkBro take 5–15 s to draw the first screen on the emulator): at 1.5 s the top of the stack is still
    // the previous app and the system may not notify again, so background app limiting never saw it come to the foreground (0.91 gate: opened three apps, no cleanup triggered). Check again at 5 s and 15 s.
    private final Runnable fgCheck5 = new Runnable() { @Override public void run() { writeForeground(); } };
    private final Runnable fgCheck15 = new Runnable() { @Override public void run() { writeForeground(); } };
    // Fallback: TaskStackListener is already event-driven; only check the top of the stack every 120 s, to avoid a cross-process Binder wakeup and periodic GC every 10 s.
    private final Runnable fgPoll = new Runnable() { @Override public void run() { writeForeground(); handler.postDelayed(this, 120000); } };
    private void watchForeground() {
        try {
            ActivityManagerNative.getDefault().registerTaskStackListener(new ITaskStackListener.Stub() {
                @Override public void onTaskStackChanged() {
                    handler.removeCallbacks(fgCheck); handler.postDelayed(fgCheck, 30);
                    // Slow-starting apps: at 30 ms the top of the stack is sometimes still the previous app, and no further change may be notified — check again after 1.5 s (only after the stack changed, not polling)
                    handler.removeCallbacks(fgCheckLate); handler.postDelayed(fgCheckLate, 1500);
                    handler.removeCallbacks(fgCheck5); handler.postDelayed(fgCheck5, 5000);
                    handler.removeCallbacks(fgCheck15); handler.postDelayed(fgCheck15, 15000);
                }
                @Override public void onActivityPinned() { }
                @Override public void onPinnedActivityRestartAttempt() { }
                @Override public void onPinnedStackAnimationEnded() { }
                @Override public void onActivityForcedResizable(String packageName, int taskId) { }
                @Override public void onActivityDismissingDockedStack() { }
            });
        } catch (Throwable t) { android.util.Log.w("VeraHome", "foreground listener: " + t); }
        handler.post(fgCheck);
        handler.postDelayed(fgPoll, 120000);
    }
    /** The activity really in the foreground now (package/class), or null. fgAct only updates at the next foreground check and may still be the previous page. */
    static String topActivity(Context c) {
        try {
            List<ActivityManager.RunningTaskInfo> l = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getRunningTasks(1);
            if (l != null && !l.isEmpty() && l.get(0).topActivity != null)
                return l.get(0).topActivity.getPackageName() + "/" + l.get(0).topActivity.getClassName();
        } catch (Throwable ignored) { }
        return null;
    }
    private static volatile Context appCtx;

    /** The launcher (HomeActivity) came to the foreground: send "fg home" just like when the task-stack notification sees the launcher, without waiting for it (see HomeActivity.onResume). */
    static void foregroundHome() {
        if (lastReaderMode != 0) {
            lastReaderMode = 0;
            HostLink.epd("READER 0");
        }
        if (appCtx != null) Stats.trackForeground(appCtx, "home");
        if ("home".equals(profPkg)) return;
        launchedPkg = null;
        profPkg = "home";
        AppProf.fg("home");
    }

    private void writeForeground() {
        appCtx = getApplicationContext();
        String pkg = "", cls = "";
        try {
            List<ActivityManager.RunningTaskInfo> l = ((ActivityManager) getSystemService(Context.ACTIVITY_SERVICE)).getRunningTasks(1);
            if (l != null && !l.isEmpty() && l.get(0).topActivity != null) {
                pkg = l.get(0).topActivity.getPackageName();
                cls = l.get(0).topActivity.getClassName();
            }
        } catch (Throwable ignored) { }
        // Per-app font size: only checked when the foreground app (or which of our own pages) changes; AppFont only writes the setting when the value really changes
        if (!(pkg + "/" + cls).equals(lastFgAct)) {
            lastFgAct = pkg + "/" + cls; AppFont.forForeground(this, pkg, cls);
            if (!cls.equals("com.veradroid.home.PanelActivity")) fgAct = lastFgAct;
            int rm = isReaderActivity(pkg, cls) ? 1 : 0;
            if (rm != lastReaderMode) {
                lastReaderMode = rm;
                HostLink.epd("READER " + rm);
            }
            Panel.onForeground(lastFgAct);   // pull-down panel: close it when the foreground activity changes
        }
        // Per-app display settings (host appprof.sh): tell the host when the foreground app changes. Our own pages shown over an app (panel, settings, display settings…)
        // don't count as switching apps: the app underneath keeps its settings. When switching to another app (not the launcher), the display bridge hides its solid-colour starting window (the white / black cold-start screen).
        String prof = pkg.length() == 0 ? null : !pkg.equals(getPackageName()) ? pkg : AppFont.overlay(cls) ? null : "home";
        if (prof != null && !prof.equals(profPkg)) {
            Stats.trackForeground(this, prof);
            if (AppProf.host()) {
                if (!prof.equals("home") && !prof.equals(launchedPkg)) HostLink.epd("LAUNCH " + AppProf.LAUNCH_MS);
                AppProf.fg(prof);
            }
            launchedPkg = null;
            profPkg = prof;
        }
        if (pkg.equals(lastFg)) return;
        // WeRead has its own full time/battery top bar: auto-hide the VeraHome floating status bar to avoid two overlapping bars and the once-a-minute redraw wakeups
        if (pkg.length() > 0 && !pkg.equals(getPackageName())) {
            StatusBarService.setAppSuppressed(this, "com.tencent.weread.eink".equals(pkg));
        }
        // Background app limit: when a user app comes to the foreground, trim the extras per the setting after 3 s.
        // But our own pages shown over an app (app optimisation / settings / panel / app switcher) don't count as "back to the launcher":
        // otherwise with "Background apps = 0", opening the app optimisation page would kill the app being read underneath as a background process, and it would reload when the page is closed.
        if (!(pkg.equals(getPackageName()) && AppFont.overlay(cls))) {
            Cleaner.onForeground(this, pkg);
        }
        try {
            File tmp = new File(HostLink.KFB + "fg.tmp");
            FileWriter w = new FileWriter(tmp);
            w.write(pkg + "\n");
            w.close();
            if (tmp.renameTo(new File(HostLink.KFB + "fg"))) lastFg = pkg;
        } catch (Exception ignored) { }
    }

    /**
     * Window / transition / animator duration scales always stay at 0 (on e-ink every animation frame is a refresh). vd_setup in init.kindle.rc sets them to 0 at boot,
     * but some apps (and "Developer options"-style tools) set them back to 1: watch these three settings and set them back to 0 when they change. ContentObserver, no polling.
     */
    private static final String[] ANIM_KEYS = { android.provider.Settings.Global.WINDOW_ANIMATION_SCALE,
        android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE };
    private android.database.ContentObserver animObserver;
    private void keepAnimationsOff() {
        animObserver = new android.database.ContentObserver(handler) {
            @Override public void onChange(boolean self) { animationsOff(); }
        };
        try {
            for (String k : ANIM_KEYS)
                getContentResolver().registerContentObserver(android.provider.Settings.Global.getUriFor(k), false, animObserver);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "animation scale observer: " + t); }
        animationsOff();
    }
    private void animationsOff() {
        for (String k : ANIM_KEYS) {
            try {
                float v = android.provider.Settings.Global.getFloat(getContentResolver(), k, 1f);
                if (v != 0f) {
                    android.provider.Settings.Global.putFloat(getContentResolver(), k, 0f);
                    android.util.Log.i("VeraHome", "animation scale " + k + " was " + v + " - set back to 0");
                }
            } catch (Throwable t) { android.util.Log.w("VeraHome", "animation scale " + k + ": " + t); }
        }
    }

    @Override public void onDestroy() {
        try { unregisterReceiver(panelCloser); } catch (Throwable ignored) { }
        try { if (animObserver != null) getContentResolver().unregisterContentObserver(animObserver); } catch (Throwable ignored) { }
        if (observer != null) CtlWatch.remove(observer);
        super.onDestroy();
    }

    private void handle(String name) {
        File f = new File(HostLink.CTL + name);
        if (!f.exists()) return;
        if (name.equals("app")) {
            String want = null;
            try { BufferedReader r = new BufferedReader(new FileReader(f)); want = r.readLine(); r.close(); } catch (Exception ignored) { }
            f.delete();
            if (want == null) return;
            want = want.trim();
            if (want.length() == 0) return;
            if (want.equals("home")) { goHome(false); return; }
            if (AppProf.host()) { launchedPkg = want; AppProf.launching(want); } else applyAppDisplay(want);
            AppFont.forForeground(this, want, null);   // switch the font size before launch, so the app doesn't draw once and then re-layout
            HostLink.cmd("appdirs " + want);
            Intent i = getPackageManager().getLaunchIntentForPackage(want);
            if (i != null) startActivity(i);
        } else if (name.equals("storage.notice")) {
            // The host resized storage (auto-grow, result of an offline resize, cleanup after power loss): tell the user (st_notify in boot/lib/storage.sh)
            String l = null;
            try { BufferedReader r = new BufferedReader(new FileReader(f)); l = r.readLine(); r.close(); } catch (Exception ignored) { }
            f.delete();
            String msg = storageNotice(l);
            if (msg != null) VeraToast.show(this, msg);
        } else if (name.startsWith("notice.")) {
            if (name.endsWith(".tmp")) return;
            String title = null; StringBuilder body = new StringBuilder();
            try {
                BufferedReader r = new BufferedReader(new FileReader(f));
                title = r.readLine();
                String line;
                while ((line = r.readLine()) != null && body.length() < 1000) { if (body.length() > 0) body.append('\n'); body.append(line); }
                r.close();
            } catch (Exception ignored) { }
            f.delete();
            if (title == null || title.trim().length() == 0) return;
            notice(title.trim(), body.toString().trim());
        } else if (name.equals("saver.once")) {
            // Host request before locking: rotate the image about to be shown to the current orientation (while Android is not frozen yet).
            // The image from the folder is at /dev/kfb/saver.once.in; write the result to /dev/kfb/ctl/saver.once.png, then write .done.
            String rs = null;
            try { BufferedReader r = new BufferedReader(new FileReader(f)); rs = r.readLine(); r.close(); } catch (Exception ignored) { }
            f.delete();
            int rot = 0;
            try { rot = Integer.parseInt(rs == null ? "" : rs.trim()); } catch (Exception ignored) { }
            final int R = rot;
            final File done = new File(HostLink.CTL + "saver.once.done");
            if (R == 0) {
                try { done.createNewFile(); } catch (Throwable ignored) { }
                return;
            }
            new Thread(new Runnable() { @Override public void run() {
                try {
                    File in = new File(HostLink.KFB + "saver.once.in");
                    File out = new File(HostLink.CTL + "saver.once.png");
                    File tmp = new File(HostLink.CTL + "saver.once.png.tmp");
                    String why = SaverImage.rotateTo(HostService.this, in, R, tmp);
                    if (why == null && tmp.renameTo(out)) out.setReadable(true, false);
                    else android.util.Log.w("VeraHome", "saver.once: " + why);
                } catch (Throwable t) {
                    android.util.Log.w("VeraHome", "saver.once: " + t);
                } finally {
                    try { done.createNewFile(); } catch (Throwable ignored) { }
                }
            }}, "saver-once").start();
        } else if (name.equals("usb.ask")) {
            // USB cable plugged in (usb_ask in host boot/lib/usb.sh): ask whether to switch to USB transfer
            f.delete();
            usbAsk();
        } else if (name.equals("usb.gone")) {
            // Cable unplugged: dismiss the plug-in prompt if it's still open
            f.delete();
            if (usbDialog != null) { try { usbDialog.dismiss(); } catch (Throwable ignored) { } usbDialog = null; }
        } else if (name.startsWith("act.")) {
            f.delete();
            Perf.begin();   // host gesture arrived: time how long the panel / switcher takes to open from here
            String act = name.substring(4);
            if (act.equals("panel")) { if (Panel.isOpen()) Panel.close(); else Panel.open(this); }
            else if (Panel.isOpen() && act.equals("back")) Panel.close();
            else if (act.equals("switch")) { Panel.close(); start(SwitcherActivity.class); }
            else if (act.equals("appopt")) appOpt();
            else if (act.equals("home")) { Panel.close(); goHome(false); }
            else if (act.equals("back")) key(KeyEvent.KEYCODE_BACK);
        }
    }

    static String storageNotice(String l) {
        if (l == null) return null;
        String[] a = l.trim().split(" ");
        try {
            if (a[0].equals("grown") && a.length >= 3) return L.s("Storage nearly full, automatically grown to ", "存储空间快满了，已自动扩大到 ") + StorageActivity.size(Integer.parseInt(a[2]));
            if (a[0].equals("pending") && a.length >= 2) return L.s("Storage nearly full, will grow next time VeraDroid starts, to ", "存储空间快满了，下次启动 VeraDroid 时会扩大到 ") + StorageActivity.size(Integer.parseInt(a[1]));
            if (a[0].equals("full")) return L.s("Storage nearly full and can't grow any more (", "存储空间快满了，已经不能再扩大（") + (a.length > 1 && a[1].equals("fat") ? L.s("FAT allows at most 4 GB per file", "FAT 格式单个文件最大 4 GB") : L.s("no free space left on Kobo", "Kobo 没有剩余空间了")) + L.s("). Please delete apps or books you don't use.", "）。请删掉不用的应用或书。");
            if (a[0].equals("result") && a.length >= 5) {
                String op = a[2].equals("grow") ? L.s("grown", "扩大") : a[2].equals("shrink") ? L.s("shrunk", "缩小") : L.s("resized", "调整");
                if (a[1].equals("ok")) return L.s("Storage ", "存储空间已") + op + L.s(" to ", "到 ") + StorageActivity.size(Integer.parseInt(a[4]));
                if (a[1].equals("rolledback")) return L.s("Storage resize was interrupted and rolled back; data unchanged", "存储空间" + op + "被中断，已恢复原样，数据没有变化");
                return L.s("Storage was not ", "存储空间没有") + op + L.s("; data unchanged (see Settings → Network & transfer storage → Storage for the reason)", "，数据没有变化（设置 → 网络与传书存储 → 存储空间 里有原因）");
            }
        } catch (Exception ignored) { }
        return null;
    }

    /**
     * Host notice (ctl/notice.*: first line title, rest body): leave an entry in the notification shade (visible again under "Notifications" in the pull-down panel)
     * and pop up a dialog that stays until the user taps "OK". Currently only one kind: an APK in the apps folder failed to install (apk_failed in afterboot.sh).
     */
    private int noticeId = 7100;
    private android.app.Dialog noticeDialog;
    private android.widget.TextView noticeText;
    private android.app.Dialog usbDialog;
    /**
     * USB cable plugged in while Android is in the foreground: Kobo's USB (MTP / mass storage) is stopped then, so nothing shows up on the computer (Android and the computer
     * must not write user storage at the same time). Ask whether to switch to USB transfer: switching = back to Kobo (host usbswitch, same as "Back to Kobo"), then Kobo enters USB transfer;
     * after unplugging, launch VeraDroid from the library to come back. Chargers trigger it too (can't tell them apart), hence "No" and "Don't ask again". Not asked while locked.
     */
    private void usbAsk() {
        if (usbDialog != null && usbDialog.isShowing()) return;
        try {
            Context c = new android.view.ContextThemeWrapper(this, android.R.style.Theme_Holo_Light_NoActionBar);
            final android.app.Dialog d = new android.app.Dialog(c);
            d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            android.widget.LinearLayout box = new android.widget.LinearLayout(c);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            int p = Ui.dp(c, 20);
            box.setPadding(p, p, p, p);
            box.setBackground(Ui.frame(c, false));
            android.widget.TextView t = Ui.text(c, L.s("Connected to a computer: switch to USB transfer?", "已连接电脑：要切换到 USB 传输吗？"), 18, true);
            t.setPadding(0, 0, 0, Ui.dp(c, 10));
            box.addView(t);
            android.widget.TextView m = Ui.text(c, L.s("Returns to Kobo so the computer can see the Kobo drive; after unplugging, launch VeraDroid from the library to come back to Android in one tap."
                + "\n\nTo stay in Android: use Transfer (Settings → Transfer, open the web page in a computer browser) or adb. Just charging? Tap \"No\".",
                "会退回 Kobo，电脑上就能看到 Kobo 盘；拔线后在书库点“VeraDroid 启动”，一键回到安卓。"
                + "\n\n不想离开安卓：用“传书”（设置 → 传书，电脑浏览器打开网页传文件）或 adb。只是在充电就点“不用”。"), 16, false);
            m.setPadding(0, 0, 0, Ui.dp(c, 16));
            box.addView(m);
            android.widget.LinearLayout row = new android.widget.LinearLayout(c);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            android.widget.LinearLayout.LayoutParams w1 = new android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            android.widget.LinearLayout.LayoutParams w2 = new android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            android.widget.LinearLayout.LayoutParams w3 = new android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            w2.leftMargin = Ui.dp(c, 8); w3.leftMargin = Ui.dp(c, 8);
            row.addView(Ui.button(c, L.s("Don't ask again", "不再询问"), 15, false, new android.view.View.OnClickListener() {
                @Override public void onClick(android.view.View v) { try { d.dismiss(); } catch (Throwable ignored) { } HostLink.cmd("usbnoask");
                    VeraToast.show(HostService.this, L.s("Won't ask again when plugged in (can be changed in Settings → Device)", "以后插线不再询问（设置 → 设备 里可以改回来）")); }
            }), w1);
            row.addView(Ui.button(c, L.s("No", "不用"), 15, false, new android.view.View.OnClickListener() {
                @Override public void onClick(android.view.View v) { try { d.dismiss(); } catch (Throwable ignored) { } }
            }), w2);
            row.addView(Ui.button(c, L.s("Switch", "切换"), 15, true, new android.view.View.OnClickListener() {
                @Override public void onClick(android.view.View v) { try { d.dismiss(); } catch (Throwable ignored) { } HostLink.cmd("usbswitch"); }
            }), w3);
            box.addView(row);
            d.setContentView(box);
            android.view.Window w = d.getWindow();
            if (w != null) {
                w.setType(android.view.WindowManager.LayoutParams.TYPE_SYSTEM_ALERT);
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                w.setWindowAnimations(0);
            }
            d.show();
            if (w != null) w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (w != null) w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86), android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            usbDialog = d;
        } catch (Throwable e) { android.util.Log.w("VeraHome", "usb dialog: " + e); }
    }

    private void notice(String title, String text) {
        try {
            android.app.Notification n = new android.app.Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new android.app.Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build();
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(noticeId++, n);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "notice: " + t); }
        // A notice dialog is already open (several APKs failed together at boot): append to the same dialog instead of stacking several
        String item = title + "\n" + text;
        if (noticeDialog != null && noticeDialog.isShowing() && noticeText != null) {
            noticeText.setText(noticeText.getText() + "\n\n" + item);
            return;
        }
        try {
            Context c = new android.view.ContextThemeWrapper(this, android.R.style.Theme_Holo_Light_NoActionBar);
            final android.app.Dialog d = new android.app.Dialog(c);
            d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            android.widget.LinearLayout box = new android.widget.LinearLayout(c);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            int p = Ui.dp(c, 20);
            box.setPadding(p, p, p, p);
            box.setBackground(Ui.frame(c, false));
            android.widget.TextView m = Ui.text(c, item, 16, false);
            m.setPadding(0, 0, 0, Ui.dp(c, 14));
            box.addView(m);
            box.addView(Ui.button(c, L.s("OK", "知道了"), 16, true, new android.view.View.OnClickListener() {
                @Override public void onClick(android.view.View v) { try { d.dismiss(); } catch (Throwable ignored) { } }
            }));
            d.setContentView(box);
            android.view.Window w = d.getWindow();
            if (w != null) {
                w.setType(android.view.WindowManager.LayoutParams.TYPE_SYSTEM_ALERT);
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                w.setWindowAnimations(0);
            }
            d.show();
            if (w != null) w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (w != null) w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86), android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            noticeDialog = d; noticeText = m;
        } catch (Throwable t) { android.util.Log.w("VeraHome", "notice dialog: " + t); }
    }

    /**
     * Swipe up on the left part of the bottom edge (appopt in host action.sh): the foreground app's "App optimisation" page
     * (refresh mode, full refresh, contrast, font size… applies to that app only). When the launcher or our own page is in front there's no "current app", so open the pull-down panel (global display settings).
     * Our pages shown over an app (panel, switcher, settings) don't count: use the app underneath (profPkg).
     */
    private void appOpt() {
        String top = topActivity(this), pkg = null;
        if (top != null) {
            String tp = top.substring(0, top.indexOf('/')), tc = top.substring(top.indexOf('/') + 1);
            if (tc.endsWith(".AppDisplayActivity")) return;          // already open
            if (!tp.equals(getPackageName())) pkg = tp;
            else if (AppFont.overlay(tc) && profPkg != null && !profPkg.equals("home")) pkg = profPkg;
        }
        if (pkg == null) { if (!Panel.isOpen()) Panel.open(this); return; }
        Panel.close();
        String label = pkg;
        try { label = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0))); } catch (Throwable ignored) { }
        Intent i = new Intent(this, AppDisplayActivity.class);
        i.putExtra("pkg", pkg);
        i.putExtra("label", label);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(i);
    }

    private void start(Class<?> c) {
        Intent i = new Intent(this, c);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(i);
    }

    private void applyAppDisplay(String pkg) {
        String spec = Store.prefs(this, "home").getString("appdisp_" + pkg, "");
        if (spec == null || spec.length() == 0) HostLink.cmd("appdisp home");
        else HostLink.cmd("appdisp " + pkg + "|" + spec);
    }

    private void goHome(boolean settings) {
        if (settings) { SettingsActivity.open(this); return; }   // Settings opens over the current app; Back returns to it (doesn't switch to the launcher)
        HostLink.cmd("appdisp home");
        // Cancel a possibly pending "new app first frame" hold; otherwise that frame is held when going home and the screen stays on the previous app
        HostLink.epd("LAUNCH 0");
        Intent i = HomeActivity.homeIntent(this);
        startActivity(i);
        // The launcher takes a moment to draw: a few fallback refreshes, to avoid "already home but the screen still shows the old app"
        handler.postDelayed(new Runnable() { @Override public void run() { HostLink.epd("REDRAW"); } }, 350);
        handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 900);
        handler.postDelayed(new Runnable() { @Override public void run() { HostLink.epd("REDRAW"); } }, 1800);
    }

    private void key(int code) {
        try {
            InputManager im = (InputManager) getSystemService(Context.INPUT_SERVICE);
            Method m = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
            long now = SystemClock.uptimeMillis();
            m.invoke(im, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0), 0);
            m.invoke(im, new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0), 0);
        } catch (Throwable ignored) { }
    }
}
