// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;

/**
 * Background cleanup. Two uses, same rules:
 *
 * 1. Automatic (Background apps, key bg_keep: 0 / 1 / 2 / 3 / 4 = unlimited, default 1): when an app the user installed comes to the foreground,
 *    after 3 s (so it doesn't compete with its launch) count how many user apps are still alive in the background; above N, stop the least recently used ones.
 * 2. Manual (the panel's "Clear background", Power & time's "Clean up background"): stop every background user app except the foreground one, and report how many were stopped and how much memory was freed.
 *
 * Only touches third-party (non-system) apps; never VeraHome, the Vera keyboard, system apps and services, the foreground app, or apps marked "Keep in background"
 * (long-press app → Keep in background, key bgkeep_<package>). Uses killBackgroundProcesses, and killUid for background processes that won't stop (see kill), not forceStop:
 * alarms, notifications and sync are not cleared; apps with running services or that are visible are left alone. Foreground changes come from HostService's TaskStackListener (no polling).
 * Every decision is written to logcat (tag VeraHome, "bgclean …").
 */
final class Cleaner {
    interface Done { void done(int stopped, long freedMb); }

    private Cleaner() { }

    static final String LIMIT_KEY = "bg_keep";
    static final String[] LIMIT_L = L.a(new String[] { "0", "1", "2", "3", "Unlimited" }, new String[] { "0 个", "1 个", "2 个", "3 个", "不限" });
    private static final String TAG = "VeraHome";

    /** Default when the user hasn't chosen: 2 on 957 MB models (PW6 / KS), 1 on 512 MB models. Measured on a PW6 test device (loop0 direct I/O, launcher → WeRead → Duokan →
     *  Moon+ Reader, 3 rotations, docs/jank.md section 6): 1 = 14.7 s / rotation, median 171 MB disk read per switch; 2 = 8.4 s, 24 MB; 3 = 8.7 s, 23 MB;
     *  MemAvailable minimum 309 / 332 / 316 MB; none of the three had lmkd / kernel OOM kills. */
    static int defaultLimit() {
        // By default keep no background apps at all: an app is stopped when you leave it, which saves the most power (user request).
        // To keep some, change "Background apps", or long-press an app and choose "Keep in background".
        return 0;
    }

    /** Maximum number of user apps kept in the background; -1 = unlimited. */
    static int limit(Context c) {
        int i = defaultLimit();
        try { i = Store.prefs(c, "home").getInt(LIMIT_KEY, i); } catch (Throwable ignored) { }
        return i >= 4 ? -1 : Math.max(0, i);
    }

    static boolean keepAlive(Context c, String pkg) {
        // By default nothing is kept: leaving an app (back to the launcher) stops it — saves the most power and no background memory use.
        // WeRead is the exception: its bookshelf/reading state lives in the process, so killing it means a cold start and bookshelf reload every time,
        // which feels like "I was just reading it, why so slow". Kept by default; can still be turned off by long-pressing the app.
        boolean def = "com.tencent.weread.eink".equals(pkg);
        try { return Store.prefs(c, "home").getBoolean("bgkeep_" + pkg, def); } catch (Throwable t) { return def; }
    }

    static void setKeepAlive(Context c, String pkg, boolean on) {
        Store.prefs(c, "home").edit().putBoolean("bgkeep_" + pkg, on).apply();
    }

    /** Apps the user installed (not system apps, not our own). */
    static boolean userApp(Context c, String pkg) {
        if (pkg == null || pkg.length() == 0 || pkg.equals(c.getPackageName()) || pkg.startsWith("com.veradroid.") || pkg.equals("android") || pkg.startsWith("com.android.")) return false;
        try {
            ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0 && ai.uid >= Process.FIRST_APPLICATION_UID;
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    // ------------------------------------------------------------------ automatic

    /** Order in which user apps were last in the foreground (most recent first). Kept in-process; after HostService restarts it starts over (unrecorded apps count as oldest). */
    private static final LinkedList<String> recent = new LinkedList<String>();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static volatile String front;   // read by the VeraBgClean thread
    private static Context appCtx;
    private static final Runnable enforce = new Runnable() { @Override public void run() { enforceNow(); } };

    /** The foreground app changed (called by HostService). */
    static void onForeground(Context c, String pkg) {
        appCtx = c.getApplicationContext();
        front = pkg;
        boolean toApp = userApp(c, pkg);
        if (toApp) {
            recent.remove(pkg);
            recent.addFirst(pkg);
            while (recent.size() > 40) recent.removeLast();
        }
        // Also clean up when returning home / switching to another app: with the default 0, the app you left gets stopped.
        // When switching to another user app wait 3 s (don't compete with its cold start); 1.2 s is enough when going home.
        ui.removeCallbacks(enforce);
        // Wait a little longer before cleaning after going home: right after leaving, the app is still perceptible/foreground, and cleaning too early can kill it by mistake (user switches right back)
        ui.postDelayed(enforce, toApp ? 3000 : 2500);
    }

    private static void enforceNow() {
        final Context c = appCtx;
        final int n = c == null ? -1 : limit(c);
        if (n < 0) return;
        final String fg = front;
        final List<String> rec = new ArrayList<String>(recent);   // copy on the main thread; the background thread only reads the copy
        new Thread(new Runnable() { @Override public void run() {
            List<String> bg = backgroundUserApps(c, fg);
            // Sort by most recently used: recorded ones in recorded order, unrecorded ones last (oldest)
            List<String> order = new ArrayList<String>();
            for (String p : rec) if (bg.contains(p)) order.add(p);
            for (String p : bg) if (!order.contains(p)) order.add(p);
            if (order.size() <= n) { Log.i(TAG, "bgclean: front=" + fg + " background=" + order + " limit=" + n + " -> nothing to stop"); return; }
            List<String> stop = order.subList(n, order.size());
            Log.i(TAG, "bgclean: front=" + fg + " background=" + order + " limit=" + n + " -> stop " + stop);
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            // The app just switched away from still counts as "visible" until the new app draws, and the system won't kill it (Anki takes over ten seconds on first open on the emulator):
            // if it won't stop, retry every 3 s, at most three times; if it's still alive it has a foreground service or similar, so leave it
            List<String> left = new ArrayList<String>(stop);
            for (int round = 0; round < 3 && !left.isEmpty(); round++) {
                if (round > 0) { try { Thread.sleep(3000); } catch (InterruptedException e) { return; } }
                if (front != null && !front.equals(fg)) { Log.i(TAG, "bgclean: front changed to " + front + ", stop retrying"); return; }
                for (String p : left) kill(am, p);
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
                Set<String> still = runningPackages(c);
                List<String> next = new ArrayList<String>();
                for (String p : left) if (still.contains(p)) next.add(p);
                left = next;
            }
            Log.i(TAG, "bgclean: done" + (left.isEmpty() ? "" : ", still running (left alone): " + left));
        } }, "VeraBgClean").start();
    }

    // ------------------------------------------------------------------ manual

    /** Stop every background user app except keepPkg (the foreground one). Callback on the main thread: how many were stopped and how many MB MemAvailable grew. */
    static void run(final Context c, final String keepPkg, final Done cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                long before = memAvailableMb();
                final int n = cleanSync(c, keepPkg);
                final long freed = Math.max(0, memAvailableMb() - before);
                if (cb != null) h.post(new Runnable() { @Override public void run() { cb.done(n, freed); } });
            }
        }, "VeraCleaner").start();
    }

    /** Same as above, done on the calling thread (don't call on the main thread): returns how many were really stopped. */
    static int cleanSync(Context c, String keepPkg) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        List<String> victims = backgroundUserApps(c, keepPkg);
        Log.i(TAG, "bgclean manual: front=" + keepPkg + " stop " + victims);
        for (String p : victims) kill(am, p);
        if (victims.isEmpty()) return 0;
        try { Thread.sleep(800); } catch (InterruptedException ignored) { }
        Set<String> still = runningPackages(c);
        int stopped = 0;
        for (String p : victims) if (!still.contains(p)) stopped++; else Log.i(TAG, "bgclean: " + p + " still running (foreground service?) - left alone");
        return stopped;
    }

    /**
     * The user tapped "Close" in the app switcher: the task is already removed; end its process here (not on the main thread). First killBackgroundProcesses, then killUid
     * for whatever is still alive (only the process ends, not a "force stop": alarms, notifications and sync remain); apps with a foreground service are left alone. Ignores "Keep in background" (the user tapped exactly this one).
     * Returns whether the process is gone.
     */
    static boolean closeSync(Context c, String pkg) {
        if (pkg == null || !userApp(c, pkg)) return false;
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        Log.i(TAG, "switcher close: " + pkg);
        if (pkg.equals(front)) front = null;   // the switcher sits on top of it: the task is removed, it's no longer the foreground
        // The task is removed, but the switcher is a half-screen window on top of it, and its Activity is only destroyed after the switcher goes away; until then its process still counts as "foreground",
        // so importance isn't checked here. The user asked to close it; only apps running a foreground service (music, download, read-aloud) are left alone.
        try {
            List<ActivityManager.RunningServiceInfo> svcs = am.getRunningServices(200);
            if (svcs != null) for (ActivityManager.RunningServiceInfo si : svcs)
                if (si.foreground && si.service != null && pkg.equals(si.service.getPackageName())) {
                    Log.i(TAG, "switcher close: " + pkg + " runs a foreground service - process left alone");
                    return false;
                }
        } catch (Throwable ignored) { }
        try { am.killBackgroundProcesses(pkg); } catch (Throwable t) { Log.w(TAG, "switcher close: " + pkg + ": " + t); }
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            int uid = -1;
            if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs)
                if (p.pkgList != null && java.util.Arrays.asList(p.pkgList).contains(pkg)) uid = p.uid;
            if (uid >= Process.FIRST_APPLICATION_UID) {
                Object amn = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
                amn.getClass().getMethod("killUid", int.class, int.class, String.class).invoke(amn, uid % 100000, uid / 100000, "VeraHome switcher close");
                Log.i(TAG, "switcher close: " + pkg + " process ended (killUid)");
            }
        } catch (Throwable t) { Log.w(TAG, "switcher close killUid " + pkg + ": " + t); }
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        return !runningPackages(c).contains(pkg);
    }

    // ------------------------------------------------------------------ shared

    /** User apps that have a live process now, minus the foreground one, those kept in background, and perceptible processes running a foreground service / audiobook / download. */
    private static List<String> backgroundUserApps(Context c, String fg) {
        Set<String> protectedPkgs = new HashSet<String>();
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
            if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs) {
                // Only protect foreground / visible / foreground-service (<=200) apps; the "previous app" just left for the launcher is perceptible(230);
                // it used to be protected too, so it stayed in the background after leaving. Now it isn't: leaving ends it.
                if (p.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE && p.pkgList != null) {
                    for (String pkg : p.pkgList) protectedPkgs.add(pkg);
                }
            }
        } catch (Throwable ignored) { }
        List<String> out = new ArrayList<String>();
        for (String p : runningPackages(c)) {
            if (p.equals(fg) || !userApp(c, p)) continue;
            if (keepAlive(c, p)) { Log.i(TAG, "bgclean: " + p + " marked keep-in-background - kept"); continue; }
            if (protectedPkgs.contains(p)) { Log.i(TAG, "bgclean: " + p + " foreground/perceptible service - kept"); continue; }
            out.add(p);
        }
        return out;
    }

    static Set<String> runningPackages(Context c) {
        Set<String> out = new HashSet<String>();
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
            if (procs != null) for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.uid < Process.FIRST_APPLICATION_UID || p.pkgList == null) continue;
                for (String pkg : p.pkgList) out.add(pkg);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /**
     * Stop a background app: first killBackgroundProcesses (on 7.1 it only kills "cached" processes, not the "previous app" just switched away from);
     * if it's still alive and only in background state (importance ≥ BACKGROUND: no foreground service, not visible, not perceptible), end its process with killUid —
     * like the system killing processes when low on memory, only the process ends, not a "force stop": alarms, notifications, sync and boot broadcasts remain. Apps with running services are left alone.
     */
    private static void kill(ActivityManager am, String pkg) {
        // never the app in front, also when it came to the front after the list was made (user switched within the 3 s)
        if (pkg.equals(front)) { Log.i(TAG, "bgclean: " + pkg + " is in front now - left alone"); return; }
        // Check the real top Activity once more: the user may have switched back to this app after cleanup started (the log once showed an adj=100 app being killed).
        try {
            List<ActivityManager.RunningTaskInfo> t = am.getRunningTasks(1);
            if (t != null && !t.isEmpty() && t.get(0).topActivity != null
                    && pkg.equals(t.get(0).topActivity.getPackageName())) {
                Log.i(TAG, "bgclean: " + pkg + " is the top activity now - left alone");
                return;
            }
        } catch (Throwable ignored) { }
        try { am.killBackgroundProcesses(pkg); } catch (Throwable t) { Log.w(TAG, "bgclean: " + pkg + ": " + t); }
        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
        try {
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null) return;
            int uid = -1;
            boolean onlyBackground = true;
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.pkgList == null || !java.util.Arrays.asList(p.pkgList).contains(pkg)) continue;
                uid = p.uid;
                // It used to kill only "cached" (>=400): an app just left for the launcher is still perceptible(230), never killable, so it stayed in the background forever.
                // Now the threshold is perceptible: as long as it isn't foreground/visible (another app is in front), leaving it ends the process.
                if (p.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE) onlyBackground = false;
            }
            if (uid < 0) return;   // already stopped
            if (!onlyBackground) { Log.i(TAG, "bgclean: " + pkg + " is visible / has a foreground service - left alone"); return; }
            if (pkg.equals(front)) { Log.i(TAG, "bgclean: " + pkg + " is in front now - left alone"); return; }
            try {
                List<ActivityManager.RunningTaskInfo> tt = am.getRunningTasks(1);
                if (tt != null && !tt.isEmpty() && tt.get(0).topActivity != null
                        && pkg.equals(tt.get(0).topActivity.getPackageName())) {
                    Log.i(TAG, "bgclean: " + pkg + " became the top activity - left alone");
                    return;
                }
            } catch (Throwable ignored) { }
            Object amn = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
            amn.getClass().getMethod("killUid", int.class, int.class, String.class).invoke(amn, uid % 100000, uid / 100000, "VeraHome bgclean");
            Log.i(TAG, "bgclean: " + pkg + " process ended (killUid, background only)");
        } catch (Throwable t) { Log.w(TAG, "bgclean killUid " + pkg + ": " + t); }
    }

    /** MemAvailable from /proc/meminfo (MB). */
    static long memAvailableMb() {
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/meminfo"));
            try {
                String l;
                while ((l = r.readLine()) != null) if (l.startsWith("MemAvailable:")) return Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024;
            } finally { r.close(); }
        } catch (Throwable ignored) { }
        return 0;
    }

    /** The app the user was in before opening the panel (the task under the panel). */
    @SuppressWarnings("deprecation")
    static String previousApp(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.RunningTaskInfo t : am.getRunningTasks(4)) {
                if (t.topActivity == null) continue;
                String pkg = t.topActivity.getPackageName();
                if (!pkg.equals(c.getPackageName())) return pkg;
            }
        } catch (Throwable ignored) { }
        return null;
    }
}
