// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;

/** Switch between the apps that are running (recent tasks), or go to the home screen. */
public class SwitcherActivity extends Activity {
    /** Package name -> label / icon, cached in-process. Label and icon may change after an app update: HomeActivity clears this on install/uninstall. */
    static final java.util.Map<String, String> LABELS = new java.util.HashMap<String, String>();
    static final java.util.Map<String, android.graphics.drawable.Drawable.ConstantState> ICONS = new java.util.HashMap<String, android.graphics.drawable.Drawable.ConstantState>();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        w.setWindowAnimations(0);
        w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);   // no dark shade behind (e-ink: it would show as a gray block)
        setFinishOnTouchOutside(true);

        LinearLayout root = new LinearLayout(this);
        this.root = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 14));
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(new Icons.IconView(this, Icons.Kind.SWITCH), new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30)));
        android.widget.TextView ht = Ui.text(this, L.s("Switch apps", "切换应用"), 22, true);
        ht.setPadding(Ui.dp(this, 10), 0, 0, 0);
        hd.addView(ht);
        root.addView(hd);
        root.addView(Ui.rule(this, 2, Color.BLACK));
        blk = Blocks.on(this);
        if (blk) {   // block style: the whole sheet has a double-line frame + shadow, a small English line above the title, a thick black line below it
            hd.removeView(ht);
            hd.addView(Blocks.titled(this, "Switch apps", L.s("Switch apps", "切换应用"), 22, true));
            ((LinearLayout.LayoutParams) hd.getChildAt(0).getLayoutParams()).rightMargin = Ui.dp(this, 10);
        }

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = blk ? new PageScrollView(this) : new ScrollView(this);
        sv.addView(list);
        // the list can be longer than a screen (paged); memory and "Close all" stay fixed under the list and do not page away (weight: the list shrinks first when space runs out)
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        footBox = new LinearLayout(this);
        footBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(footBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fill();
        if (blk) {   // block style: margins left and right so the frame and shadow are fully visible; outside the sheet is transparent (the app below shows through)
            setContentView(Blocks.sheet(this, root));
        } else
        setContentView(root);
        Perf.measure(root, "switcher");
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout list, footBox;
    private View root;
    private boolean blk;

    /** Running apps + "Home". Re-read on every open (tasks change); the window and frame are reused. */
    private void fill() {
        list.removeAllViews();
        final PackageManager pm = getPackageManager();
        final ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        int n = 0;
        try {
            @SuppressWarnings("deprecation")
            List<ActivityManager.RecentTaskInfo> tasks = am.getRecentTasks(12, ActivityManager.RECENT_IGNORE_UNAVAILABLE);
            for (final ActivityManager.RecentTaskInfo t : tasks) {
                if (t.baseIntent == null) continue;
                ComponentName cn = t.baseIntent.getComponent();
                if (cn == null) continue;
                String pkg = cn.getPackageName();
                if (pkg.equals(getPackageName())) continue;
                String label = LABELS.get(pkg);
                android.graphics.drawable.Drawable icon = null;
                android.graphics.drawable.Drawable.ConstantState cs = ICONS.get(pkg);
                if (label == null || cs == null) {
                    // ask PackageManager and decode the icon only the first time this app is seen; later use the in-process cache (the switcher must open fast every time)
                    try {
                        label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
                        icon = pm.getApplicationIcon(pkg);
                        LABELS.put(pkg, label);
                        if (icon.getConstantState() != null) ICONS.put(pkg, icon.getConstantState());
                    } catch (Exception ignored) { if (label == null) label = pkg; }
                } else icon = cs.newDrawable(getResources());
                final Intent open = new Intent(t.baseIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                final int id = t.id;
                final String tpkg = pkg;
                // close by persistentId: tasks restored from disk at boot that have not started yet have id -1 (7.1 getRecentTasks); removeTask wants persistentId
                list.addView(item(label, null, icon, tpkg, t.persistentId, new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        // same as tapping an icon on Home: first let the host switch to this app's display settings / density and the display bridge cover the plain starting window, then bring the task to front
                        // (it used to rely only on the task-stack notification, so the host learned 0.1-5 s late; Duokan needs a density change, so its reading page was rebuilt at the old density first and then again)
                        if (AppProf.host()) { HostService.launchedPkg = tpkg; AppProf.launching(tpkg); }
                        try {
                            if (id >= 0) am.moveTaskToFront(id, 0);
                            else startActivity(open);
                        } catch (Exception e) { startActivity(open); }
                        finish();
                    }
                }));
                n++;
            }
        } catch (Throwable ignored) { }
        if (n == 0) {
            android.widget.TextView none = Ui.text(this, L.s("No running apps", "没有正在运行的应用"), 18, false);
            none.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 20));
            list.addView(none);
        }
        list.addView(item(L.s("Home", "桌面"), Icons.Kind.GRID, null, null, -1, new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(HomeActivity.homeIntent(SwitcherActivity.this));
                finish();
            }
        }));
        footBox.removeAllViews();
        footBox.addView(footer(n));
    }

    // ------------------------------------------------------------------ close / lock / close all

    /**
     * Bottom row: "available / total memory" on the left, "Close all" on the right. The trash can does not ask; locked apps stay; after closing, go Home.
     * Memory is read once when the switcher opens and once after closing an app (/proc/meminfo); no periodic refresh.
     */
    private View footer(int apps) {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.HORIZONTAL);
        f.setGravity(Gravity.CENTER_VERTICAL);
        f.setPadding(0, Ui.dp(this, 12), 0, 0);
        mem = Ui.text(this, memLine(), 15, false);
        f.addView(mem, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (apps > 0) {
            View.OnClickListener all = new View.OnClickListener() { @Override public void onClick(View v) { closeAll(); } };
            f.addView(blk ? Blocks.button(this, L.s("Close all", "全部关闭"), false, all) : Ui.button(this, L.s("Close all", "全部关闭"), 16, false, all));
        }
        return f;
    }

    private android.widget.TextView mem;

    static String memLine() {
        long total = 0, avail = 0;
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/meminfo"));
            try {
                String l;
                while ((l = r.readLine()) != null) {
                    if (l.startsWith("MemTotal:")) total = Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024;
                    else if (l.startsWith("MemAvailable:")) avail = Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024;
                }
            } finally { r.close(); }
        } catch (Throwable ignored) { }
        return total <= 0 ? "" : String.format(L.s("Free memory %d MB / %d MB total", "可用内存 %d MB / 共 %d MB"), avail, total);
    }

    /** Whether this app can be closed from the switcher: VeraHome, the input method and system apps are not closed (they would be restarted right away). */
    private boolean closable(String pkg) {
        return pkg != null && !pkg.equals(getPackageName()) && Cleaner.userApp(this, pkg);
    }

    /** Close an app: remove its task from recents, then kill its process in the background (same as "Clean background": apps with a foreground service are not killed). */
    private void close(final String pkg, int taskId, View row) {
        removeTask(taskId);
        if (row != null && row.getParent() == list) list.removeView(row);
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() { @Override public void run() {
            Cleaner.closeSync(SwitcherActivity.this, pkg);
            h.post(new Runnable() { @Override public void run() { if (mem != null) mem.setText(memLine()); } });
        } }, "VeraSwitchClose").start();
    }

    /** Close all: locked ones (keep in background) stay, the rest are closed, then go Home and report how many were closed and how much memory was freed. */
    private void closeAll() {
        final ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        final java.util.List<String> pkgs = new java.util.ArrayList<String>();
        try {
            @SuppressWarnings("deprecation")
            List<ActivityManager.RecentTaskInfo> tasks = am.getRecentTasks(24, ActivityManager.RECENT_IGNORE_UNAVAILABLE);
            for (ActivityManager.RecentTaskInfo t : tasks) {
                if (t.baseIntent == null || t.baseIntent.getComponent() == null) continue;
                String pkg = t.baseIntent.getComponent().getPackageName();
                if (!closable(pkg) || Cleaner.keepAlive(this, pkg)) continue;
                removeTask(t.persistentId);   // a restored task has t.id = -1
                if (!pkgs.contains(pkg)) pkgs.add(pkg);
            }
        } catch (Throwable ignored) { }
        final android.content.Context app = getApplicationContext();
        startActivity(HomeActivity.homeIntent(this));   // MAIN / HOME: the existing home task (perf/general a357cf1)
        finish();
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() { @Override public void run() {
            long before = Cleaner.memAvailableMb();
            int n = 0;
            for (String p : pkgs) if (Cleaner.closeSync(app, p)) n++;
            final int closed = pkgs.size();
            final long freed = Math.max(0, Cleaner.memAvailableMb() - before);
            h.post(new Runnable() { @Override public void run() {
                VeraToast.show(app, closed == 0 ? L.s("No apps to close (locked apps are kept)", "没有可以关闭的应用（锁着的不关）") : String.format(L.s("Closed %d apps, about %d MB more memory free", "已关闭 %d 个应用，多出约 %d MB 内存"), closed, freed));
            } });
        } }, "VeraSwitchCloseAll").start();
    }

    /** IActivityManager.removeTask (hidden 7.1 API, needs REMOVE_TASKS; VeraHome is platform-signed). */
    private static void removeTask(int taskId) {
        if (taskId < 0) return;
        try {
            Object amn = Class.forName("android.app.ActivityManagerNative").getMethod("getDefault").invoke(null);
            amn.getClass().getMethod("removeTask", int.class).invoke(amn, taskId);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "switcher removeTask " + taskId + ": " + t); }
    }

    /** The switcher stays resident (singleInstance): on close its task moves to the back; next open returns to this instance and only refills the list. */
    @Override public void finish() {
        if (!moveTaskToBack(true)) super.finish();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        Perf.measure(root, "switcher (reused)");
        fill();
    }

    private View item(String label, Icons.Kind kind, android.graphics.drawable.Drawable icon, final String pkg, final int taskId, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 12));
        if (kind != null) {
            r.addView(new Icons.IconView(this, kind), new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
        }
        if (icon != null) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(icon);
            r.addView(iv, new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)));
        }
        android.widget.TextView t = Ui.text(this, label, blk ? 20 : 22, blk);
        t.setPadding(Ui.dp(this, (icon != null || kind != null) ? 16 : 0), 0, 0, 0);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setOnClickListener(l);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        if (closable(pkg)) {
            // lock = keep in background (same switch as in the app's long-press menu): one tap toggles, no prompt; locked apps are not closed by "Close all" or auto-clean
            final View lock = Icons.bar(this, Cleaner.keepAlive(this, pkg) ? Icons.Kind.LOCK : Icons.Kind.UNLOCK, 26, null);
            lock.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                boolean on = !Cleaner.keepAlive(SwitcherActivity.this, pkg);
                Cleaner.setKeepAlive(SwitcherActivity.this, pkg, on);
                ((Icons.IconView) ((ViewGroup) lock).getChildAt(0)).setKind(on ? Icons.Kind.LOCK : Icons.Kind.UNLOCK);
            } });
            lock.setContentDescription(L.s("Lock", "锁定"));
            r.addView(lock);
            View x = Icons.bar(this, Icons.Kind.CLOSE, 26, new View.OnClickListener() {
                @Override public void onClick(View v) { close(pkg, taskId, box); }
            });
            x.setContentDescription(L.s("Close", "关闭"));
            LinearLayout.LayoutParams xl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            xl.leftMargin = Ui.dp(this, 6);
            r.addView(x, xl);
        }
        box.addView(r);
        box.addView(blk ? Blocks.hair(this) : Ui.rule(this, 1, Color.LTGRAY));
        if (blk) { r.setClickable(true); Blocks.fast(r); }
        return box;
    }
}
