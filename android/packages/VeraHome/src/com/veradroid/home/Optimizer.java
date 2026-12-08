package com.veradroid.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * "Optimize device" in the pull-down panel: does three things in order, then shows a result card.
 *
 * 1. Clean background: same as "Clean background" ({@link Cleaner#cleanSync}: foreground and kept-in-background apps are left alone).
 * 2. Speed up: ask live non-foreground apps to release caches (trim memory, hidden platform-signed API); ask the host to drop clean page
 *    cache and compact memory (host command optimize, writes ctl/optimize.result; an old host without this command means Android side only);
 *    if apps are waiting for precompilation and the device is charging, the host starts compiling, otherwise only "N apps waiting to optimize (runs while charging)".
 * 3. Save power: only things with no visible change that do not override the user's choices: Wi-Fi power saving goes back to the host's
 *    automatic rule, the Transfer web page is closed after 5 min unused. Visible settings (brightness, auto sleep, Wi-Fi on/off) are not
 *    changed silently; they are listed as suggestions, each with an "Adjust" button.
 */
final class Optimizer {
    private Optimizer() { }

    static final class Suggestion {
        final String text, action;
        final Runnable act;
        Suggestion(String text, String action, Runnable act) { this.text = text; this.action = action; this.act = act; }
    }

    static final class Result {
        int stopped, trimmed;
        long before, after;
        boolean hostOk;
        int compilePending; boolean compileKicked;
        String wifiPs = "";
        boolean xferStopped;
        final List<Suggestion> tips = new ArrayList<Suggestion>();

        /** One-line summary: "Cleaned 2 apps · free memory +120 MB · power saving on". */
        String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(stopped == 0 ? L.s("No background apps to clean", "后台没有要清理的应用") : String.format(L.s("Cleaned %d apps", "已清理 %d 个应用"), stopped));
            long d = after - before;
            sb.append(L.s(" · free memory ", " · 可用内存 ")).append(d >= 0 ? "+" : "").append(d).append(" MB");
            if ("on".equals(wifiPs)) sb.append(L.s(" · power saving on", " · 省电已开"));
            return sb.toString();
        }

        /** Detail lines from the second line on. */
        List<String> details() {
            List<String> l = new ArrayList<String>();
            l.add(String.format(L.s("Free memory now %d MB", "现在可用内存 %d MB"), after) + (trimmed > 0 ? String.format(L.s("; asked %d background processes to release caches", "，已请 %d 个后台进程释放缓存"), trimmed) : ""));
            if (!hostOk) l.add(L.s("This host version cannot compact memory (update VeraDroid to get it)", "这一版宿主不支持整理内存（更新 VeraDroid 后就有）"));
            if (compileKicked) l.add(String.format(L.s("Optimizing %d apps (charging)", "正在优化 %d 个应用（充电中）"), compilePending));
            else if (compilePending > 0) l.add(String.format(L.s("%d apps waiting to optimize (runs while charging)", "%d 个应用待优化（充电时自动进行）"), compilePending));
            if (xferStopped) l.add(L.s("Transfer web page unused for 5 min, closed", "传书网页 5 分钟没人用，已关掉"));
            if ("off".equals(wifiPs)) l.add(L.s("Wi-Fi power saving temporarily off (transfer or large download in progress)", "Wi-Fi 省电暂时关着（正在传书或大量下载）"));
            return l;
        }
    }

    interface Done { void done(Result r); }

    static void run(final Context c, final String front, final Done cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() { @Override public void run() {
            final Result r = new Result();
            r.before = Cleaner.memAvailableMb();
            // 1. clean background
            try { r.stopped = Cleaner.cleanSync(c, front); } catch (Throwable t) { Log.w("VeraHome", "optimize clean: " + t); }
            // 2. speed: ask background processes to release caches, then ask the host to compact memory
            r.trimmed = trimBackground(c, front);
            File res = new File(HostLink.CTL + "optimize.result");
            res.delete();
            HostLink.cmd("optimize");
            for (int i = 0; i < 40 && !res.exists(); i++) { try { Thread.sleep(150); } catch (InterruptedException ignored) { } }
            Map<String, String> hr = HostLink.kv(HostLink.CTL + "optimize.result");
            r.hostOk = res.exists();
            r.compilePending = HostLink.num(hr, "compile_pending", 0);
            r.compileKicked = "1".equals(hr.get("compile_kicked"));
            r.wifiPs = hr.get("wifips") == null ? "" : hr.get("wifips");
            if (!r.hostOk) {   // old host: at least look at the precompile queue (read-only)
                Map<String, String> cs = HostLink.kv(HostLink.CTL + "compile.status");
                if ("waiting".equals(cs.get("state")) || "paused".equals(cs.get("state"))) r.compilePending = Math.max(1, HostLink.num(cs, "total", 1));
            }
            // 3. power: close the Transfer web page if unused
            Transfer t = Transfer.get(c);
            if (t.running() && t.idleMs() >= 5 * 60 * 1000L) { t.stop(); r.xferStopped = true; HostLink.cmd("status"); }
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            r.after = Cleaner.memAvailableMb();
            suggest(c, r);
            Log.i("VeraHome", "optimize: " + r.summary() + " | " + r.details());
            h.post(new Runnable() { @Override public void run() { cb.done(r); } });
        } }, "VeraOptimize").start();
    }

    /** Power drains the user can see: only suggestions; changed only when "Adjust" is tapped. */
    private static void suggest(final Context c, Result r) {
        Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        final int max = Math.max(1, HostLink.num(st, "lightmax", 24));
        int light = HostLink.num(st, "light", 0);
        if (HostLink.num(st, "haslight", 1) == 1 && light * 2 > max && HostLink.num(st, "lightauto", 0) == 0) {
            r.tips.add(new Suggestion(String.format(L.s("Front light %d%%: 40%% saves a lot of power", "前光 %d%%：调到 40%% 能省不少电"), light * 100 / max), L.s("Set to 40%", "调到 40%"), new Runnable() {
                @Override public void run() { HostLink.cmd("light " + Math.round(max * 0.4f)); HostLink.cmd("status"); } }));
        }
        int sleep = HostLink.num(st, "sleep", 600);
        if (HostLink.num(st, "hassleeptime", 1) == 1 && (sleep <= 0 || sleep > 1800)) {
            r.tips.add(new Suggestion(sleep <= 0 ? L.s("Auto sleep is off", "自动休眠关着") : String.format(L.s("Auto sleep after %d min", "自动休眠要等 %d 分钟"), sleep / 60), L.s("Set to 10 min", "改成 10 分钟"), new Runnable() {
                @Override public void run() { HostLink.cmd("sleeptime 600"); HostLink.cmd("status"); } }));
        }
        if (HostLink.num(st, "wifi", 1) == 1 && !Transfer.get(c).running()) {
            r.tips.add(new Suggestion(L.s("Wi-Fi is on: turn it off when not needed to save power", "Wi-Fi 开着：不用网络时关掉更省电"), L.s("Turn off Wi-Fi", "关 Wi-Fi"), new Runnable() {
                @Override public void run() { HostLink.cmd("wifi 0"); HostLink.cmd("status"); } }));
        }
        if (HostLink.num(st, "bton", 0) == 1) {
            String dev = st.get("btdev");
            if (dev == null || dev.length() == 0) r.tips.add(new Suggestion(L.s("Bluetooth is on but no page turner is connected", "蓝牙开着，但没有连着翻页器"), L.s("Check", "去看看"), new Runnable() {
                @Override public void run() { BluetoothActivity.open(c); } }));
        }
    }

    /** Ask app processes other than the foreground one to release caches (TRIM_MEMORY_MODERATE). Asks only, never kills; returns how many were asked. */
    private static int trimBackground(Context c, String front) {
        int n = 0;
        try {
            Object am = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
            java.lang.reflect.Method m = am.getClass().getMethod("setProcessMemoryTrimLevel", String.class, int.class, int.class);
            List<android.app.ActivityManager.RunningAppProcessInfo> procs = ((android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
            if (procs == null) return 0;
            for (android.app.ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.uid < Process.FIRST_APPLICATION_UID || p.processName == null || p.processName.startsWith(c.getPackageName())) continue;
                if (front != null && p.pkgList != null && java.util.Arrays.asList(p.pkgList).contains(front)) continue;
                if (p.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) continue;
                try { if ((Boolean) m.invoke(am, p.processName, 0, 60)) n++; } catch (Throwable ignored) { }
            }
        } catch (Throwable t) { Log.w("VeraHome", "optimize trim: " + t); }
        return n;
    }
}
