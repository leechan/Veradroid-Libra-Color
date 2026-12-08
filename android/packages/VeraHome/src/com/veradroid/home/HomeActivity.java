// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.inputmethod.InputMethodManager;

import java.io.File;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * VeraDroid home: a paged grid of the installed apps and a settings page with tabs. White background, black text, no
 * animation - everything is drawn on an e-ink panel, so pages change in one step and then get a flashing refresh.
 * Everything that has to reach the Kobo side goes through {@link HostLink}.
 */
public class HomeActivity extends Activity {
    // "Reset to defaults" asks the host to restore these settings (display, gestures, return mode)
    static final String[] RESET_KEYS = { "KFB_SETTLE", "KFB_MODE", "KFB_FLASH", "KFB_CONTRAST", "KFB_DITHER", "KFB_INVERT", "KFB_LIGHTF", "KFB_DARKEN", "KFB_GESTURES",
        "KFB_ECLIPSE", "KFB_DARKCRUSH", "KFB_HEAVY_FLASH", "KFB_GCN", "KFB_NEWWIN", "KFB_SKIA_OPT", "KFB_FONT_GAMMA", "KFB_IMG_DITHER", "KFB_SCROLLDU", "KFB_IMG",
        "KFB_AUTO_ROTATE", "PAGE_KEYS_SWAP", "KEY_NEXT_LONG", "KEY_PREV_LONG", "KEY_LONG_MS", "IDLE_CAP_MS", "FL_TIMEOUT",
        "RETURN_MODE", "KFB_ANIM_MODE", "KFB_ANIM_STEPS", "KFB_ANIM_DIR", "KFB_ANIM_MIN", "KFB_SMOOTH", "KFB_PACE", "KFB_HOLD", "KFB_CLEAN", "KFB_REAGL_MIN",
        "G_TL", "G_TR", "G_BL", "G_BR", "G_EDGE_BACK", "G_EDGE_PANEL", "G_EDGE_LIGHT", "G_EDGE_LIGHT_SWAP", "G_EDGE_SENS", "GESTURE_HINT", "G_TWO_TAP", "G_TWO_LONG", "G_TWO_BACK", "G_TWO_SLIDE",
        "G_EDGE_THIRDS", "G_EB_L", "G_EB_M", "G_EB_R", "G_EB_HOLD", "G_EB_HOLD_MS" };

    private final Handler handler = new Handler();
    private final List<ResolveInfo> apps = new ArrayList<ResolveInfo>();
    private final Map<String, Long> installed = new HashMap<String, Long>();
    private final Map<String, String> appLabels = new HashMap<String, String>();
    private final Map<String, Drawable> iconCache = new HashMap<String, Drawable>();
    // At startup, draw the home page from the last app list first (the PackageManager query finishes in the background, then refreshes)
    private boolean appsFromCache;
    private long startedAt;
    private boolean wifiLatched;
    private static final String APP_CACHE = "apps-cache.json";
    // App icons load in the background: cells first show an initial-letter placeholder, icons fill in when ready (startup no longer waits for dozens of icons)
    private final Map<String, java.util.List<ImageView>> iconWaiters = new HashMap<String, java.util.List<ImageView>>();
    private final java.util.Set<String> iconReadyBatch = new java.util.HashSet<String>();
    private boolean iconFlushQueued;
    private final Runnable iconFlush = new Runnable() { @Override public void run() {
        iconFlushQueued = false;
        if (isFinishing()) return;
        for (String pkg : new java.util.ArrayList<String>(iconReadyBatch)) {
            Drawable d = iconCache.get(pkg);
            java.util.List<ImageView> l = iconWaiters.remove(pkg);
            if (d == null || l == null) continue;
            for (ImageView v : l) if (pkg.equals(v.getTag())) v.setImageDrawable(d);
        }
        iconReadyBatch.clear();
    } };
    private PackageManager pm;
    private SharedPreferences prefs;
    private boolean resumed, inSettings;
    private int tab = -1, gridPage;
    private String note = "";

    private LinearLayout page;
    private LinearLayout gridHolder, pager;
    private TextView pageLabel;
    private int perPage = 6;
    private long appsLoadedAt;

    // choices that live in this app
    private static final String[] SORTS = L.a(new String[] { "Recently used", "Least recently used", "Name (pinyin)", "Package name", "Recently installed" }, new String[] { "最近使用", "最久未用", "名称拼音", "包名字母", "最近安装" });
    private static final String[] SIZES = L.a(new String[] { "Small", "Medium", "Large" }, new String[] { "小", "中", "大" });
    private static final float[] SIZE_SCALE = { 0.85f, 1.0f, 1.2f };
    private static final String[] DIM_L = L.a(new String[] { "20%", "30%", "50%", "70%", "Original" }, new String[] { "20%", "30%", "50%", "70%", "原图" });
    private static final String[] WALLMODE_L = L.a(new String[] { "Fill", "Fit", "Original size" }, new String[] { "铺满", "完整显示", "原大小" });
    private static final String[] ICONSTYLE_L = L.a(new String[] { "Original", "B&W outlined" }, new String[] { "原样", "黑白描框" });

    // choices the host applies (labels / values)
    private static final String[] CONTRAST_L = L.a(new String[] { "1.0 Soft", "1.3 Standard", "1.6 Darker", "1.9 Very dark", "2.2 Darkest" }, new String[] { "1.0 柔和", "1.3 标准", "1.6 较黑", "1.9 很黑", "2.2 最黑" });
    private static final String[] CONTRAST_V = { "1.0", "1.3", "1.6", "1.9", "2.2" };
    private static final String[] DITHER_L = L.a(new String[] { "Off", "Floyd-Steinberg", "Atkinson", "Ordered" }, new String[] { "关", "Floyd-Steinberg", "Atkinson", "有序点阵" });
    private static final String[] DITHER_V = { "0", "1", "2", "3" };
    private static final String[] MODE_L = L.a(new String[] { "Balanced (little ghosting, no flashing)", "Most accurate grey (best images, slower)", "Fastest (black and white only, more ghosting)" }, new String[] { "均衡（残影少、不闪）", "灰度最准（图片最好，稍慢）", "最快（只有黑白，残影多）" });
    private static final String[] MODE_V = { "0", "1", "2" };
    private static final String[] FLASH_L = L.a(new String[] { "Not by page count", "Every page (least ghosting)", "Every 3 pages", "Every 6 pages", "Every 8 pages", "Every 10 pages", "Every 20 pages" }, new String[] { "不按页数全刷", "每页（残影最少）", "每 3 页", "每 6 页", "每 8 页", "每 10 页", "每 20 页" });
    // Host default is KFB_FLASH=8 (boot/lib/settings.sh); without an 8 option the settings page would wrongly show "Not by page count"
    private static final String[] FLASH_V = { "0", "1", "3", "6", "8", "10", "20" };
    private static final String[] SETTLE_L = L.a(new String[] { "Off", "Fast (40 ms)", "Standard (120 ms)", "Strong (250 ms)" }, new String[] { "关", "快（40 毫秒）", "标准（120 毫秒）", "强（250 毫秒）" });
    private static final String[] SETTLE_V = { "0", "40", "120", "250" };
    private static final String[] ANIM_L = L.a(new String[] { "Follow gesture", "Slide left", "Slide right", "Slide up", "Slide down", "Off (hard refresh)" }, new String[] { "跟随手势", "左滑", "右滑", "上滑", "下滑", "关闭（硬刷新）" });
    private static final String[] ANIM_V = { "1", "2", "3", "4", "5", "0" };
    private static final String[] ANIM_STEP_L = L.a(new String[] { "Fast (6 steps)", "Standard (12 steps)", "Slow (24 steps)" }, new String[] { "快（6 步）", "标准（12 步）", "慢（24 步）" });
    private static final String[] ANIM_STEP_V = { "6", "12", "24" };
    private static final String[] ONOFF_L = L.a(new String[] { "Off", "On" }, new String[] { "关", "开" });
    private static final String[] ONOFF_V = { "0", "1" };
    private static final String[] RETURN_L = L.a(new String[] { "Suspend (reopens in a few seconds)", "Shut down (saves memory)" }, new String[] { "挂起（再打开几秒）", "关闭（省内存）" });
    private static final String[] DNS_L = L.a(new String[] { "Automatic (from Wi-Fi)", "Alibaba 223.5.5.5", "Tencent 119.29.29.29", "Google 8.8.8.8" }, new String[] { "自动（Wi-Fi 给的）", "阿里 223.5.5.5", "腾讯 119.29.29.29", "Google 8.8.8.8" });
    private static final String[] DNS_V = { "auto", "aliyun", "tencent", "google" };
    private static final String[] RETURN_V = { "freeze", "off" };
    private static final String[] ACT_L = L.a(new String[] { "Do nothing", "Back", "Go to Home", "Go to main screen", "Open panel", "Switch apps", "Clear ghosting", "Current app's display settings" }, new String[] { "不做操作", "返回", "回到桌面", "回到主界面", "打开面板", "切换应用", "清除残影", "当前应用的显示设置" });
    private static final String[] ACT_V = { "none", "back", "home", "kindle", "panel", "switch", "clear", "appopt" };
    private static final String[] HOLD_MS_L = L.a(new String[] { "0.3 s", "0.5 s", "0.8 s", "1.2 s" }, new String[] { "0.3 秒", "0.5 秒", "0.8 秒", "1.2 秒" });
    private static final String[] HOLD_MS_V = { "300", "500", "800", "1200" };
    // Apps in whose foreground "swipe up from bottom edge = back" is disabled (they use the upward swipe themselves, e.g. WeRead's reading toolbar)


    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            Stats.sampleBattery(HomeActivity.this);
            refreshStatus();
            if (blocks != null && !inSettings) blocks.tickClock();
            handler.postDelayed(this, 60000 - System.currentTimeMillis() % 60000 + 200);
        }
    };

    /**
     * App icons changed in the background (Transfer web page uploaded icon-<package>.png, or copied into VeraDroid/icons): while in the foreground, check the theme version every 1.5 s;
     * if it changed, clear the icon cache and redraw the home page at once. Previously this was only checked when returning from an app (onResume), so after a web upload the launcher never updated.
     */
    private final Runnable themeCheck = new Runnable() {
        @Override public void run() {
            if (!resumed || isFinishing()) return;
            long tv = Theme.version();
            if (tv != themeVer) { themeVer = tv; wallApplied = ""; themeChanged(); }
            handler.postDelayed(this, 1500);
        }
    };

    /** Redraw once more (no flash) after returning to the launcher: its content may be unchanged, so the system pushes no new frame and the e-ink screen would stay on the previous app. */
    private final Runnable homeRedraw = new Runnable() {
        @Override public void run() { HostLink.epd("REDRAW"); }
    };

    /** Theme/icons changed in the background: drop the icon cache and re-read the apps so the background icon loader fills in the new icons.
     *  Previously this just called renderGrid(), clearing the cache without starting the loader: icons stayed blank until the next app install/uninstall triggered reload. */
    private void themeChanged() {
        iconCache.clear();
        iconCacheKey = iconKey();
        SwitcherActivity.ICONS.clear();
        appsGen++; appsIconKey = iconCacheKey;
        gridRenderedAt = 0;                 // the next reload must redraw, not skip because the list is unchanged
        if (blocks != null) blocks.appsChanged();
        reload();
        changed();
    }

    /**
     * System minute broadcast / time change / time zone change: run tick at once. tick schedules itself by uptime, which stops while the Kobo is really asleep,
     * so after waking it could wait up to a minute; TIME_TICK is due by elapsed time (incl. sleep) and arrives on wake (AlarmManager only sends it on time after the host's alarmfix).
     */
    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!resumed) return;
            String act = i != null ? i.getAction() : null;
            if (Intent.ACTION_BATTERY_CHANGED.equals(act)
                    || Intent.ACTION_POWER_CONNECTED.equals(act)
                    || Intent.ACTION_POWER_DISCONNECTED.equals(act)) {
                refreshStatus();
            } else {
                handler.removeCallbacks(tick);
                tick.run();
            }
        }
    };
    private boolean timeReceiverOn;

    /** This is the standalone settings page shown over an app (SettingsActivity), not the launcher. */
    boolean standalone;

    /**
     * Display density (host appprof.sh: temporarily 320 × screen width / 1080 while Duokan is in the foreground): the launcher does not rebuild for it. Previously every density change rebuilt the whole launcher -
     * it sits right under Duokan, and the rebuilding window first handed over a black frame, then a one-size-larger launcher, which the display bridge drew (measured on PW6: on return, large launcher → half page → full black → correct launcher).
     * Now the manifest declares that it handles density: switching away and back does nothing; only if the density really differs from when the UI was built (user changed system density etc.) after returning, it rebuilds.
     */
    private int builtDpi;

    /**
     * The launcher always lays out at the device's native density (ro.sf.lcd_density), not the density the host temporarily sets for Duokan (0.98 user report: swiping back from Duokan, launcher icons were one size larger at first).
     * Previously, seeing a different density in onResume, the launcher rebuilt itself after 1.5 s - the host often switches back later (diagnostics: 1.7–6.5 s, once not within 30 s),
     * so it first rebuilt a larger launcher at 376, then rebuilt again when the host switched back. Now the Activity's resources always use the default density: no rebuild, no change, however the density switches.
     * If the user really changes the device density (ro.sf.lcd_density in memory.sh), Android must restart, and DENSITY_DEVICE changes with it.
     */
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        int dev = 0;
        try { dev = android.util.DisplayMetrics.class.getField("DENSITY_DEVICE").getInt(null); } catch (Throwable ignored) { }
        if (dev > 0) {
            android.content.res.Configuration o = new android.content.res.Configuration();
            o.fontScale = 0;   // new Configuration() has fontScale 1: if not cleared it overrides the system font scale
            o.densityDpi = dev;
            try { applyOverrideConfiguration(o); } catch (Throwable t) { android.util.Log.w("VeraHome", "pin density: " + t); }
        }
    }
    private final Runnable densityCheck = new Runnable() { @Override public void run() {
        if (resumed && getResources().getConfiguration().densityDpi != builtDpi) recreate();
    } };
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        handler.removeCallbacks(densityCheck);
        if (resumed && c.densityDpi != builtDpi) handler.postDelayed(densityCheck, 1500);
    }

    /**
     * Intent for returning to the launcher: MAIN + HOME, limited to this package, no component name. With a component name (new Intent(c, HomeActivity.class)),
     * ActivityManager does not treat it as the launcher: it opens another task in the app's stack and builds a second HomeActivity (onCreate + full rebuild,
     * returning home takes twice as long and memory holds a second home page), and Back later returns to that copy. This way the existing one is used (onNewIntent).
     */
    static Intent meIntent(Context c) {
        Intent i = homeIntent(c);
        i.putExtra("me", true);
        return i;
    }

    static Intent homeIntent(Context c) {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_HOME);
        i.setPackage(c.getPackageName());
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        return i;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        builtDpi = getResources().getConfiguration().densityDpi;
        Stats.pruneAsync(this);   // expired daily stats and progress keys of deleted books in the prefs file (at most once a day, in the background)
        standalone = getClass() != HomeActivity.class;
        pm = getPackageManager();
        prefs = Store.prefs(this, "home");
        startedAt = android.os.SystemClock.elapsedRealtime();
        loadAppCache();          // draw the home page from the last list first; refresh after the background query finishes
        Store.savedName(this);   // restore the device name from name.txt if prefs got corrupted
        // One-time: set "Background apps kept" to 0, so leaving an app stops it (users can still change it back in settings)
        if (!prefs.getBoolean("bg_keep_v2", false)) {
            prefs.edit().putInt(Cleaner.LIMIT_KEY, 0).putBoolean("bg_keep_v2", true).commit();
        }
        // Remove deleted items (invert etc.) from the quick toggles; fall back to the default if fewer than 3 remain
        if (!prefs.getBoolean("quick_v2", false)) {
            String q = prefs.getString("quick", null);
            if (q == null) prefs.edit().putBoolean("quick_v2", true).commit();
            else {
                StringBuilder sb = new StringBuilder();
                for (String raw : q.split(",")) {
                    String id = raw.trim();
                    boolean known = false;
                    for (String k : Panel.QUICK_ID) if (k.equals(id)) known = true;
                    if (!known || id.length() == 0) continue;
                    if (sb.indexOf(id) >= 0) continue;
                    if (sb.length() > 0) sb.append(',');
                    sb.append(id);
                }
                int n = sb.length() == 0 ? 0 : sb.toString().split(",").length;
                prefs.edit().putString("quick", n >= 3 ? sb.toString() : Panel.QUICK_DEFAULT)
                    .putBoolean("quick_v2", true).commit();
            }
        }
        // Quick toggle order: if the members match the default, use the new default order ("Transfer" second)
        if (!prefs.getBoolean("quick_v3", false)) {
            String q = prefs.getString("quick", "");
            java.util.TreeSet<String> a = new java.util.TreeSet<String>();
            java.util.TreeSet<String> dflt = new java.util.TreeSet<String>();
            for (String s : q.split(",")) if (s.trim().length() > 0) a.add(s.trim());
            for (String s : Panel.QUICK_DEFAULT.split(",")) if (s.trim().length() > 0) dflt.add(s.trim());
            if (!a.isEmpty() && a.equals(dflt)) prefs.edit().putString("quick", Panel.QUICK_DEFAULT).commit();
            prefs.edit().putBoolean("quick_v3", true).commit();
        }
        // Default font size "Large" (only on a fresh install without font_user; left alone once the user has changed it)
        try { if (!prefs.contains("font_user")) AppFont.setUser(this, 1.15f); } catch (Throwable ignored) { }
        // The status bar no longer has a switch: off by default (the user explicitly does not want it); old settings are turned off once too
        if (!prefs.getBoolean("statusbar_v2", false)) {
            prefs.edit().putBoolean("statusbar", false).putBoolean("statusbar_v2", true).commit();
        }
        Store.purgeLegacyCloud();
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        Ui.noOverlay(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        if (!standalone) {
        startService(new Intent(this, HostService.class));
        if (prefs.getBoolean("statusbar", false)) StatusBarService.start(this); else StatusBarService.stop(this);
        NavBarService.apply(this);
        }
        // the app list changes by itself: the user storage unlocks a moment after we start, and apps get installed / removed
        // from the transfer web page
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_USER_UNLOCKED);
        pf.addAction(Intent.ACTION_BOOT_COMPLETED);
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        registerReceiver(pkgReceiver, pf);
        IntentFilter uf = new IntentFilter();
        uf.addAction(Intent.ACTION_USER_UNLOCKED);
        uf.addAction(Intent.ACTION_BOOT_COMPLETED);
        registerReceiver(pkgReceiver, uf);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        setContentView(page);
        // Library index and directory scan are not done at boot: the home page has no books any more; they are read when the library is first opened (or prebuilt while home is idle)
        Perf.coldStart(page);
        themeVer = Theme.version();
        // Do not hold the first frame at boot: the boot screen covers the display, and WindowManager only finishes booting once home has drawn (holding would slow boot)
        if (standalone || getIntent().getBooleanExtra("settings", false) || getIntent().getBooleanExtra("me", false)) openSettingsEntry(); else showHome();
    }

    /**
     * After the home grid is rebuilt (column count / size changed): keep the window from drawing until the page is laid out at its real height (wait at most ms milliseconds),
     * instead of drawing one version and then another (two refreshes on e-ink). If not ready in time, let it through anyway (and schedule a redraw so something triggers it).
     */
    private long holdUntil;
    private void holdFirstFrame(long ms) {
        holdUntil = android.os.SystemClock.uptimeMillis() + ms;
        handler.postDelayed(new Runnable() { @Override public void run() { page.invalidate(); } }, ms + 50);
        Perf.whenAttached(page, new Runnable() { @Override public void run() {
            page.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    boolean ready = inSettings || (appsLoadedAt > 0 && !gridDirty);
                    if (!ready && android.os.SystemClock.uptimeMillis() < holdUntil) return false;
                    page.getViewTreeObserver().removeOnPreDrawListener(this);
                    return true;
                }
            });
        } });
    }

    /** Library data: the index is read, listening starts and the directory scan runs only when first needed. */
    private boolean libReady;
    /** Settings → Appearance → "Library" (on by default). When off, the library tab and search box are hidden, and no index is read or directory scanned. */
    boolean libOn() { return prefs.getBoolean("library", true); }

    void ensureLib() {
        if (libReady || !libOn()) return;
        libReady = true;
        Lib.load(this);
        Lib.addListener(libListener);
        Lib.scan(this, 0);
    }

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            SwitcherActivity.LABELS.clear();
            SwitcherActivity.ICONS.clear();
            handler.removeCallbacks(reloadSoon);
            handler.postDelayed(reloadSoon, 800);
        }
    };
    private final Runnable reloadSoon = new Runnable() { @Override public void run() { reload(); } };

    @Override protected void onStop() {
        super.onStop();
        if (standalone) return;   // the settings page opened a sub-page (Wi-Fi, statistics…): stay on the same page when coming back
        BlocksCards.stopListening(this);
        // coming back (back gesture out of an app) should show the app grid, not whatever page we were on last
        if (inSettings) { tab = -1; showHome(); }
        else if (libPage != null && libPage.searching()) libPage.endSearch();
        try {
            Class<?> vm = Class.forName("dalvik.system.VMRuntime");
            Object rt = vm.getMethod("getRuntime").invoke(null);
            vm.getMethod("trimHeap").invoke(rt);
        } catch (Throwable ignored) { }
    }

    @Override protected void onDestroy() {
        try { unregisterReceiver(pkgReceiver); } catch (Exception ignored) { }
        Lib.removeListener(libListener);
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (standalone || i.getBooleanExtra("settings", false) || i.getBooleanExtra("me", false)) openSettingsEntry();
        else if (i.getBooleanExtra("library", false) && libOn()) showMain(TAB_LIB);
        else if (inSettings) showHome();
        else if (resumed && blocks != null && Blocks.on(this)) { if (blocks.current() != BlocksHome.HOME) { blocks.show(BlocksHome.HOME); changed(); } }
        else if (resumed && mainTab != TAB_HOME) showMain(TAB_HOME);   // Home pressed again while already on the launcher: go to the "Home" tab
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && blocks != null && blocks.scrollKey(e.getKeyCode())) return true;
        return super.dispatchKeyEvent(e);
    }

    @Override protected void onResume() {
        super.onResume();
        // "Continue reading" in block style: grab a thumbnail of the third-party app just left from the display buffer, before the home page draws
        if (Blocks.on(this) && leftForApp && !standalone) { leftForApp = false; try { BlocksCards.captureLastApp(this); } catch (Throwable t) { android.util.Log.w("VeraHome", "lastapp: " + t); } }
        resumed = true;
        // Launcher came to the foreground: tell the host right away (restore default density, launcher display settings) instead of waiting for the task-stack notice - that sometimes comes seconds late, occasionally never
        if (!standalone && AppProf.host()) HostService.foregroundHome();
        // Density was changed while away (Duokan); the host switches back to the default right away on return (fg home): rebuild only if it still differs after a while (densityCheck)
        handler.removeCallbacks(densityCheck);
        if (getResources().getConfiguration().densityDpi != builtDpi) handler.postDelayed(densityCheck, 1500);
        // Hiding the IME is a cross-process call: when returning from an app the system is busy, and on single-core models the main thread waits here over a second (1.2 s measured on the emulator) before drawing home.
        // Send it from a background thread (the window is SOFT_INPUT_STATE_ALWAYS_HIDDEN anyway; this is only a safeguard)
        final InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        final android.os.IBinder tok = getWindow().getDecorView().getWindowToken();
        // Send it a second later: not at the same time as this home frame's layout / draw-done notice (which also takes the system_server window lock)
        if (imm != null && tok != null) handler.postDelayed(new Runnable() { @Override public void run() {
            new Thread(new Runnable() { @Override public void run() {
                try { imm.hideSoftInputFromWindow(tok, 0); } catch (Throwable ignored) { }
            } }, "hide-ime").start();
        } }, 1000);
        StatusBarService.setSuppressed(true);
        StatusBarService.refresh(this);
        HostLink.cmd("status");
        long tv = Theme.version();
        if (tv != themeVer) { themeVer = tv; wallApplied = ""; }   // wallpaper / icons changed on the Transfer web page
        handler.removeCallbacks(themeCheck);
        handler.postDelayed(themeCheck, 1500);                      // keep watching while in the foreground: web uploads take effect at once
        handler.removeCallbacks(homeRedraw);
        handler.postDelayed(homeRedraw, 300);                       // redraw once on return so the screen does not stay on the previous app
        if (!standalone && shownStyle != null && !shownStyle.equals(Blocks.style(this))) applyStyle(Blocks.style(this));
        if (standalone) { if (appsLoadedAt == 0) reload(); refreshStatus(); }
        else if (!inSettings) {
            // Returning from an app does not change the launcher list; keep the existing e-ink grid.
            if (appsLoadedAt == 0) { if (blocks != null) reloadAfterFirstDraw(); else reload(); }
            else if (!iconKey().equals(iconCacheKey)) showHome();   // theme changed: redraw this page synchronously
            // Back from a reader / app: update progress and time synchronously before the window redraws, not as a second update later
            if (libReady && Lib.refreshProgress(this) && libPage != null) { if (mainTab == TAB_LIB) libPage.refresh(); else libPage.refreshSoon(); }
            refreshStatus();
            if (blocks != null && Blocks.on(this)) {
                blocks.dataChanged(); blocksWall(blocks.current());
                // The clock card's signature only covers the "date" (perf/home-1core only rebuilds cards whose data changed); minutes passed while away must be updated here, or it waits for the next full minute
                if (!inSettings) blocks.tickClock();
            }
            // Auto update set to "notify only" and the host found a new version: list the changes for the user to choose. We just asked the host to rewrite status above; check after it is done
        }
        if (libReady) Lib.scan(this, 20000);
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, 60000 - System.currentTimeMillis() % 60000 + 200);
        if (!timeReceiverOn) {
            IntentFilter tf = new IntentFilter(Intent.ACTION_TIME_TICK);
            tf.addAction(Intent.ACTION_TIME_CHANGED); tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            tf.addAction(Intent.ACTION_BATTERY_CHANGED);
            tf.addAction(Intent.ACTION_POWER_CONNECTED); tf.addAction(Intent.ACTION_POWER_DISCONNECTED);
            try { registerReceiver(timeReceiver, tf); timeReceiverOn = true; } catch (Throwable ignored) { }
        }
        if (statusWatch == null) {
            statusWatch = new CtlWatch.Listener() {
                @Override public void onCtl(String path) {
                    if (!"status".equals(path)) return;
                    handler.post(new Runnable() { @Override public void run() {
                        if (!resumed || isFinishing()) return;
                        refreshStatus();
                        if (blocks != null && Blocks.on(HomeActivity.this) && blocks.current() == BlocksHome.S_STORAGE) blocks.dataChanged();
                    } });
                }
            };
            CtlWatch.add(statusWatch);
        }
    }

    private CtlWatch.Listener statusWatch;


    /** This time home was left to open another app (not our own reader / settings page); only then is its screen captured on return. */
    private boolean leftForApp, ownStart;

    /** Every startActivity goes through here: note whether it opens one of VeraHome's own pages (reader, statistics, store…). */
    @Override public void startActivityForResult(Intent intent, int requestCode, Bundle options) {
        try { android.content.ComponentName cn = intent.getComponent(); ownStart = cn != null && getPackageName().equals(cn.getPackageName()); } catch (Throwable ignored) { }
        super.startActivityForResult(intent, requestCode, options);
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        if (Blocks.on(this) && !ownStart && !standalone) { leftForApp = true; BlocksCards.onLeaveHome(this); }
        ownStart = false;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(themeCheck);
        handler.removeCallbacks(homeRedraw);
        if (statusWatch != null) { CtlWatch.remove(statusWatch); statusWatch = null; }
        if (timeReceiverOn) { try { unregisterReceiver(timeReceiver); } catch (Throwable ignored) { } timeReceiverOn = false; }
        if (!ReaderActivity.opening) {   // when opening the built-in reader, the reader releases the status bar once its first page is drawn
            StatusBarService.setSuppressed(false);
            StatusBarService.refresh(this);
        }
    }

    @Override public void onBackPressed() {
        // Standalone settings page: Back on the root page ("Me") closes it and returns to the original app
        if (standalone && !inSettings && blocks != null && Blocks.on(this) && blocks.current() == BlocksHome.ME) { finish(); return; }
        if (inSettings) settingsBack();
        else if (blocks != null && Blocks.on(this)) blocks.back();
        else if (libPage != null && libPage.searching()) libPage.endSearch();
    }

    /**
     * A finger is down on the launcher: do not swap the whole page now (BlocksHome.dataChanged waits for lift). After returning from a reader / app, library progress, covers and stats update in the background,
     * rebuilding the whole home page - the press lands on the old page, which has been replaced by lift time, so the tap is lost (user: "Continue reading" / "Recently read" needed two taps).
     */
    private final List<Runnable> afterTouch = new ArrayList<Runnable>();
    /** Touch entry: hand only one finger to the system, cancel if the page changes mid-gesture, do not crash on system dispatch errors (see TouchGuard). */
    private final TouchGuard touchGuard = new TouchGuard(new TouchGuard.Target() {
        @Override public boolean superDispatch(android.view.MotionEvent e) { return HomeActivity.super.dispatchTouchEvent(e); }
        @Override public void gestureEnded() {
            if (afterTouch.isEmpty()) return;
            final List<Runnable> l = new ArrayList<Runnable>(afterTouch);
            afterTouch.clear();
            // The tap on lift (performClick) is posted: queue the rebuild after it so the tap still hits the original page
            handler.post(new Runnable() { @Override public void run() { for (Runnable x : l) x.run(); } });
        }
    });
    boolean touching() { return touchGuard.active(); }
    void afterTouch(Runnable r) { if (!afterTouch.contains(r)) afterTouch.add(r); }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        Perf.touch(e);
        return touchGuard.dispatch(e, getWindow().getDecorView());
    }

    private float scale() { return SIZE_SCALE[Math.min(SIZES.length - 1, Math.max(0, prefs.getInt("size", 1)))]; }
    private int dp(int v) { return Ui.dp(this, v); }
    /** A framed value that says what it is now and shows a chevron: tap to go to the next choice. */
    private class ValueButton extends LinearLayout {
        private final TextView label;
        ValueButton(Context c, String t) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(Ui.frame(c, false));
            setPadding(dp(14), dp(8), dp(8), dp(8));
            setClickable(true);
            label = Ui.text(c, t, 18 * scale(), false);
            label.setDuplicateParentStateEnabled(true);
            label.setTextColor(new android.content.res.ColorStateList(new int[][] { { android.R.attr.state_pressed }, {} }, new int[] { Color.WHITE, Color.BLACK }));
            addView(label);
            addView(new Icons.IconView(c, Icons.Kind.CHEV_R), new LinearLayout.LayoutParams(dp(22), dp(22)));
        }
        void setText(CharSequence t) { label.setText(t); }
    }

    private ValueButton valueButton(String t, View.OnClickListener l) {
        ValueButton b = new ValueButton(this, t);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    private TextView text(String s, float sp, boolean bold) { return Ui.text(this, s, sp * scale(), bold); }
    private Button button(String s, View.OnClickListener l) { return Ui.button(this, s, 18 * scale(), false, l); }

    /** Pages change in one step; ask for a flashing full refresh right after, so no ghost of the old page stays. */
    void changed() { if (prefs.getBoolean("flashui", false)) HostLink.flashSoon(handler); }

    // ------------------------------------------------------------------ entry points used by the block style (BlocksHome)

    /** Block-style view tree; null in classic style. */
    private BlocksHome blocks;
    /** Opened a classic settings category from the block-style settings page: return to this page on Back (-1 = not entered from block style). */
    private int blocksReturn = -1;
    static final int REQ_WIDGET_CONFIG = 41;
    int pendingWidget;
    Runnable pendingWidgetDone;

    View perfRoot() { return page; }
    Handler handler() { return handler; }
    List<ResolveInfo> appList() { return apps; }
    boolean appsReady() { return appsLoadedAt > 0 || appsFromCache; }
    /** App list version: incremented only when the list, order, names or icon settings really changed (see reload). */
    long appsVersion() { return appsGen; }
    private long appsGen;
    private String appsIconKey = "";
    ResolveInfo findApp(String pkg) { for (ResolveInfo ri : apps) if (ri.activityInfo.packageName.equals(pkg)) return ri; return null; }
    void refreshStatusNow() { refreshStatus(); }
    /** Sort button on the block-style "Apps" page: the same pref as "App sorting" in settings. */
    void setAppSort(int mode) { prefs.edit().putInt("sort", mode).apply(); reload(); }
    void confirmRestart() { confirm(L.s("Restart the system?", "重启系统？"), L.s("Running apps will be closed.", "正在运行的应用会被关闭。"), new Runnable() { @Override public void run() { HostLink.cmd("restart"); } }); }

    /** Change UI style (classic / blocks): save it and show home in the new style right away (one refresh). */
    void setStyle(String style) {
        prefs.edit().putString(Blocks.STYLE_KEY, style).commit();
        applyStyle(style);
    }

    /**
     * Which style is shown now (recorded by showMain). When the style is changed elsewhere (the SettingsActivity page over an app, or the Transfer web page),
     * this launcher stays as it was until the process restarts (measured on a test device: changed to blocks from the panel's "All settings", launcher was still classic on return). Compare on return to foreground and rebuild in the new style if different.
     */
    private String shownStyle;

    private void applyStyle(String style) {
        settingsViews[0] = null;   // "UI style" on the settings page must follow
        java.util.Arrays.fill(settingsSigs, null);
        if (!("blocks".equals(style) || "color".equals(style)) && blocks != null) {
            if (blocks.root().getParent() != null) ((ViewGroup) blocks.root().getParent()).removeView(blocks.root());
            blocks = null;
            BlocksCards.stopListening(this);
        }
        tab = -1;
        blocksReturn = -1;
        showMain(TAB_HOME);
        changed();
    }

    /** Settings that change every glyph, such as UI font weight: drop and rebuild the whole block-style view tree (incl. top row and bottom tabs), staying on page key (one refresh). */
    void reloadBlocks(int key) {
        if (blocks != null) {
            if (blocks.root().getParent() != null) ((ViewGroup) blocks.root().getParent()).removeView(blocks.root());
            blocks = null;
        }
        showBlocks(key);
        changed();
    }

    /** "More…" tapped on a block-style settings page: open a classic settings category (-1 = category list); Back returns to page back. */
    void openClassicSettings(int t, int back) {
        if (blocks != null && Blocks.on(this)) { blocks.openCat(t); return; }
        blocksReturn = back;
        tab = t;
        showSettings();
        changed();
    }

    /** Classic settings category name (used as the block-style settings page title). */
    static String catName(int t) { return t < 0 ? L.s("All settings", "全部设置") : t == 0 && !BluetoothActivity.supported() ? "Wi-Fi" : t == 5 && HostLink.isKobo() ? L.s("Device & management", "设备与管理") : CATS[Math.min(CATS.length - 1, t)]; }
    static final int CAT_COUNT = 7, CAT_XFER_ = 4, CAT_ABOUT_ = 6;

    /** Block style: currently building block-style settings content (section / row / action… below are drawn as blocks); bGroup is the current group box. */
    private boolean bs;
    private LinearLayout bGroup;

    /** Block-style "classic settings category": the same settings items (same pref keys and host commands), drawn as blocks. */
    View blocksCategory(int t) {
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), 0, dp(16), dp(8));
        int keep = tab;
        tab = t; bs = true; bGroup = null;
        try { fillSettings(list, HostLink.kv(HostLink.KFB + "settings")); }
        finally { bs = false; bGroup = null; tab = keep; }
        return list;
    }

    private LinearLayout bNewGroup(LinearLayout list, String title) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(Blocks.frame(this));
        int st = Blocks.stroke(this), sh = Blocks.shade(this);
        g.setPadding(st, st, st + sh, st + sh);
        if (title != null) g.addView(Blocks.header(this, title));
        list.addView(g, Blocks.gap(this, list.getChildCount() == 0 ? 4 : 14));
        return g;
    }

    /** Add to the current group (opens an untitled one if there is none), with a thin line between rows. */
    private void bAdd(LinearLayout list, View v) {
        if (bGroup == null) bGroup = bNewGroup(list, null);
        if (bGroup.getChildCount() > 0 && !(bGroup.getChildCount() == 1 && bGroup.getChildAt(0).getTag() == HEADER_TAG)) bGroup.addView(Blocks.hair(this));
        bGroup.addView(v, Blocks.match());
    }
    private static final Object HEADER_TAG = new Object();

    /** Block-style settings row: bold name and one or two lines of description on the left, control on the right (callers add it to the tag). */
    private LinearLayout bRow(LinearLayout list, String title, String desc) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(12), dp(8), dp(8), dp(8));
        r.setMinimumHeight(dp(60));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(0, 0, dp(8), 0);
        left.addView(Ui.text(this, title, 17, true));
        if (desc != null && desc.length() > 0) {
            TextView d = Ui.text(this, desc, 12, false);
            d.setPadding(0, dp(2), 0, 0);
            d.setMaxLines(3);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            left.addView(d);
        }
        r.addView(left, Blocks.weight(1));
        r.setTag(r);
        bAdd(list, r);
        return r;
    }

    /** The stepper's value cell is sized to the longest option (the explanation in parentheses is left out of the value cell). */
    private Blocks.Stepper bStepper(String[] labels, int idx, Blocks.Stepper.Listener l) {
        String[] shortL = new String[labels.length];
        android.graphics.Paint p = new android.graphics.Paint();
        p.setTextSize(16 * getResources().getDisplayMetrics().scaledDensity);
        p.setTypeface(Fonts.typeface(this));
        float w = 0;
        for (int i = 0; i < labels.length; i++) {
            String x = labels[i];
            int k = x.indexOf('（'); if (k < 0) k = x.indexOf(" (");
            shortL[i] = k > 0 ? x.substring(0, k) : x;
            w = Math.max(w, p.measureText(shortL[i]));
        }
        Blocks.Stepper st = new Blocks.Stepper(this, shortL, idx, l);
        int dpw = (int) (w / getResources().getDisplayMetrics().density) + 24;
        st.setValueWidth(Math.max(112, Math.min(196, dpw)));
        return st;
    }

    /** Same as warm(), but attached under parent (block-style pages hang in their own FrameLayout). */
    void warmIn(View v, ViewGroup parent) {
        if (page.getWidth() == 0 || parent.getWidth() == 0) return;
        v.measure(View.MeasureSpec.makeMeasureSpec(parent.getWidth(), View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(parent.getHeight(), View.MeasureSpec.EXACTLY));
        v.layout(0, 0, parent.getWidth(), parent.getHeight());
        try { v.draw(warmCanvas(parent.getWidth(), parent.getHeight())); } catch (Throwable ignored) { }
    }

    /**
     * The hidden bitmap used for pre-drawing: shared by the whole prebuild and released when done ({@link #dropWarm}). Previously every prebuilt page created and recycled a full-screen bitmap,
     * throwing away 2–5 MB every 0.3 s for five or six seconds after boot, keeping background GC busy on old single-core models (user diagnostics: every GC after boot freed several MB of large objects).
     */
    private Bitmap warmBmp;
    private android.graphics.Canvas warmCv;
    private android.graphics.Canvas warmCanvas(int w, int h) {
        if (warmBmp == null || warmBmp.getWidth() != w || warmBmp.getHeight() != h) {
            dropWarm();
            warmBmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            warmCv = new android.graphics.Canvas(warmBmp);
        }
        return warmCv;
    }
    private void dropWarm() {
        if (warmBmp != null) warmBmp.recycle();
        warmBmp = null; warmCv = null;
    }

    /** "Settings" from the panel / host: block style opens "Me" (the block-style settings), classic style opens classic settings. */
    private void openSettingsEntry() {
        if (Blocks.on(this)) { tab = -1; blocksReturn = -1; showBlocks(BlocksHome.ME); changed(); }
        else showSettings();
    }

    private void showBlocks(int key) {
        Perf.measure(page, "blocks main");
        inSettings = false;
        if (blocks == null) { blocks = new BlocksHome(this); if (!standalone) BlocksCards.startListening(this); }
        refreshStatus();
        if (appsLoadedAt == 0) reload();   // start reading the app list right away (previously waited until the first frame was drawn)
        else if (prefs.getInt("sort", 0) != loadedSort) reload();
        blocks.show(key < 0 ? blocks.current() : key);
        showOnly(blocks.root());
        prebuildSettingsSoon();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_WIDGET_CONFIG && pendingWidget != 0) {
            int id = pendingWidget; pendingWidget = 0;
            if (res == RESULT_OK) { BlocksCards.addWidget(this, id); if (pendingWidgetDone != null) pendingWidgetDone.run(); }
            else try { BlocksCards.host(this).deleteAppWidgetId(id); } catch (Throwable ignored) { }
            pendingWidgetDone = null;
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (blocks != null) BlocksCards.startListening(this);
    }

    // ------------------------------------------------------------------ home (home / library)

    static final int TAB_HOME = 0, TAB_LIB = 1;
    private int mainTab = TAB_HOME;
    private LibraryPage libPage;
    private final TextView[] clockViews = new TextView[2], stateViews = new TextView[2];
    private long themeVer;

    /** Theme wallpaper: shown only on the home page; library and settings stay white. */
    private String wallApplied = "";
    private void applyWallpaper(boolean home) {
        // Leave it alone if nothing changed: the theme version only updates on return to foreground / theme change in the app, so no file check on page switch
        final String key = home + "|" + themeVer + "|" + prefs.getInt("wallpaperdim", 2) + "|" + prefs.getInt("wallmode", 0);
        if (key.equals(wallApplied)) return;
        wallApplied = key;
        int sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
        // Only take the already-processed image; the main thread neither waits for background processing nor decodes itself (Theme.wallpaperIfReady). If not ready, use white first,
        // and apply it once more when the background is done (retry only once: no loop when the image cannot be opened).
        wallHome = home;
        Drawable w = home ? Theme.wallpaperIfReady(this, sw, sh) : null;
        if (w != null) page.setBackground(w); else page.setBackgroundColor(Color.WHITE);
        if (home && w == null && Theme.hasWallpaper() && !wallPending) {
            wallPending = true;
            Theme.prepareAsync(this, new Runnable() { @Override public void run() {
                wallPending = false;
                if (isFinishing() || !wallHome || !key.equals(wallApplied)) return;   // page / setting already changed
                Drawable d = Theme.wallpaperIfReady(HomeActivity.this, getResources().getDisplayMetrics().widthPixels,
                                                    getResources().getDisplayMetrics().heightPixels);
                if (d != null) page.setBackground(d);
            } });
        }
    }
    private boolean wallPending, wallHome;

    /**
     * Block style: the wallpaper is only under the "Home" tab (like classic style shows it only on home); cards are drawn solid white / translucent white according to "Card cover".
     * The block root view itself has no background, so the page background (white or wallpaper) shows through. BlocksHome.show calls this on every page change;
     * only the wallpaper already processed in the background is used (Theme.wallpaperIfReady); no decoding on the main thread.
     */
    void blocksWall(int key) {
        boolean on = key == BlocksHome.HOME && !standalone && Theme.hasWallpaper();
        Blocks.veil = on ? Blocks.wallCardAlpha(this) : 255;
        applyWallpaper(on);
    }

    private void showHome() { if (standalone) { finish(); return; } showMain(mainTab); }

    /**
     * Home and library are two complete view trees (each with its own top and bottom bar): tapping the bottom bar just swaps trees, so tab highlight, top bar and content change in the same frame.
     * The library used to be a separate Activity: window first, then a background directory scan, then covers filled in one by one - four or five refreshes on e-ink.
     */
    private void showMain(int which) {
        if (standalone) { openSettingsEntry(); return; }   // UI style changed in the standalone settings page: reopen settings in the new style
        shownStyle = Blocks.style(this);
        if (Blocks.on(this)) { showBlocks(-1); return; }
        if (which == TAB_LIB && !libOn()) which = TAB_HOME;
        Perf.measure(page, which == TAB_LIB ? "library" : "home");
        inSettings = false;
        mainTab = which;
        // The icon cache is only dropped when icon size, style or theme changed: previously every return to home re-decoded all icons
        String ik = iconKey();
        if (!ik.equals(iconCacheKey)) { iconCache.clear(); iconCacheKey = ik; gridRenderedAt = 0; }
        // The home view tree is built once and kept: returning from settings just swaps it back. Rebuilt only when layout settings change (columns, size, clock format).
        String sig = homeSig();
        if (homeRoot == null || !sig.equals(homeSigBuilt)) {
            if (libPage != null && libPage.root().getParent() != null) ((ViewGroup) libPage.root().getParent()).removeView(libPage.root());
            libPage = null;
            homeRoot = new LinearLayout(this);
            homeRoot.setOrientation(LinearLayout.VERTICAL);
            homeSigBuilt = sig;
            gridRenderedAt = 0;
            buildHome();
            homeGrid = gridHolder; homePager = pager; homeLabel = pageLabel;
            // A newly built grid only knows how many fit on a page after its first layout: don't draw before that page is laid out, to avoid drawing one version and then another
            if (page.isAttachedToWindow()) holdFirstFrame(600);
        } else {
            gridHolder = homeGrid; pager = homePager; pageLabel = homeLabel;
        }
        applyWallpaper(which == TAB_HOME);
        refreshStatus();
        if (which == TAB_LIB) {
            ensureLib();
            if (libPage == null) libPage = new LibraryPage(this);
            else libPage.refresh();
            Lib.scan(this, 20000);   // check for new books in the background; nothing happens if nothing changed
            showOnly(libPage.root());
        } else {
            if (libPage != null && libPage.searching()) libPage.endSearch();
            showOnly(homeRoot);
        }
        // List already loaded and sort unchanged: draw from it (app installs/removals trigger reload via pkgReceiver), no re-query on every return home
        if (appsLoadedAt == 0 || prefs.getInt("sort", 0) != loadedSort) reload();
        else if (gridRenderedAt < appsLoadedAt) renderGrid();
        prebuildSettingsSoon();
    }

    private LinearLayout homeRoot;
    private String homeSigBuilt;
    private TextView homeLabel;
    private LinearLayout homeGrid, homePager;
    private long gridRenderedAt;

    private String homeSig() {
        return cols() + "|" + prefs.getInt("size", 1) + "|" + prefs.getBoolean("clock12", false) + "|" + libOn() + "|" + OneHand.on(this);
    }

    /**
     * Top bar (one each for home and library, identical). Like the Kobo home: a small line with time and battery on top, a rounded search box below,
     * quick settings (opens the pull-down panel) and the menu on the right; an extra "Back to Kobo" on the far left, since we are another system running inside Kobo.
     */
    View topChrome(final int which) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout st = new LinearLayout(this);
        st.setOrientation(LinearLayout.HORIZONTAL);
        st.setPadding(dp(20), dp(6), dp(20), 0);
        clockViews[which] = Ui.text(this, "", 14, true);
        st.addView(clockViews[which], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stateViews[which] = Ui.text(this, "", 14, false);
        st.addView(stateViews[which]);
        box.addView(st);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(2), dp(8), dp(6));
        bar.addView(Icons.bar(this, Icons.Kind.EXIT, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("exit"); }
        }));
        // The search box is only a button here (not an input field, no focus or cursor); tapping it swaps in the real input field
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(Color.WHITE);
        pbg.setStroke(2, Color.BLACK);
        pbg.setCornerRadius(dp(26));
        pill.setBackground(pbg);
        pill.setPadding(dp(14), dp(9), dp(14), dp(9));
        pill.addView(new Icons.IconView(this, Icons.Kind.SEARCH), new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView hint = Ui.text(this, L.s("Search titles, authors, apps", "搜索书名、作者、应用"), 17, false);
        hint.setPadding(dp(10), 0, 0, 0);
        hint.setSingleLine(true);
        pill.addView(hint);
        pill.setClickable(true);
        if (!libOn()) pill.setVisibility(View.GONE);   // search happens on the library page: hidden when the library is off
        pill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!libOn()) return;
                if (mainTab != TAB_LIB) showMain(TAB_LIB);
                libPage.beginSearch();
                changed();
            }
        });
        Ui.fast(pill);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        pp.leftMargin = dp(4); pp.rightMargin = dp(4);
        bar.addView(pill, pp);
        bar.addView(Icons.bar(this, Icons.Kind.SLIDERS, 28, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Panel.open(HomeActivity.this);
            }
        }));
        bar.addView(Icons.bar(this, Icons.Kind.MORE, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { mainMenu(); }
        }));
        box.addView(bar);
        return box;
    }

    /** Bottom bar: Home / Library, fixed at the bottom like Kobo's Home / Library. The current one is bold with a thick line on top. */
    View bottomNav(int which) {
        if (!libOn()) { View none = new View(this); none.setVisibility(View.GONE); return none; }   // only the "Home" tab left: no bottom bar at all
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        box.addView(Ui.rule(this, 2, Color.BLACK));
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        final String[] names = L.a(new String[] { "Home", "Library" }, new String[] { "主页", "书库" });
        final Icons.Kind[] kinds = { Icons.Kind.HOME, Icons.Kind.BOOK };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            View mark = new View(this);
            mark.setBackgroundColor(i == which ? Color.BLACK : Color.WHITE);
            cell.addView(mark, new LinearLayout.LayoutParams(dp(72), dp(4)));
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER);
            line.setPadding(0, dp(9), 0, dp(12));
            line.addView(new Icons.IconView(this, kinds[i]), new LinearLayout.LayoutParams(dp(24), dp(24)));
            TextView t = Ui.text(this, names[i], 18, i == which);
            t.setPadding(dp(8), 0, 0, 0);
            line.addView(t);
            cell.addView(line);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (idx == mainTab && !inSettings) { if (idx == TAB_LIB && libPage != null && libPage.searching()) { libPage.endSearch(); changed(); } return; }
                    showMain(idx);
                    changed();
                }
            });
            Ui.fast(cell);
            nav.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(nav);
        return box;
    }

    /** Menu at the right of the top bar (the three-dot menu at the top right of the Kobo home). */
    void mainMenu() {
        new VeraDialog.Builder(this)
            .items(L.a(new String[] { "Transfer", "Usage statistics", "All settings", "Full refresh now", "Back to Kobo", "Power off…" }, new String[] { "传书", "使用统计", "全部设置", "整屏刷新一次", "回到 Kobo", "关机…" }), new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    switch (which) {
                    case 0: startActivity(new Intent(HomeActivity.this, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); break;
                    case 1: startActivity(new Intent(HomeActivity.this, StatsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); break;
                    case 2: tab = -1; openSettingsEntry(); changed(); break;
                    case 3: HostLink.cmd("clear"); break;
                    case 4: HostLink.cmd("exit"); break;
                    default: powerMenu(); break;
                    }
                }
            }).show();
    }

    private void buildHome() {
        View oneHand = OneHand.topSpacer(this);   // one-hand mode: leave a space at the top (for the pull-down panel), top bar and grid move to the lower half
        if (oneHand != null) homeRoot.addView(oneHand);
        homeRoot.addView(topChrome(TAB_HOME));
        homeRoot.addView(Ui.rule(this, 2, Color.BLACK));

        // The home page is just the app grid (the "Continue reading" above it was removed: books are all in "Library", tap a book to continue reading)
        PagedBox grid = new PagedBox(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(8), dp(10), dp(8), dp(4));
        grid.setListener(new PagedBox.Listener() {
            @Override public void onPage(int dir) { int before = gridPage; gridPage = Math.max(0, gridPage + dir); renderGrid(); if (gridPage != before) changed(); }
        });
        gridHolder = grid;
        homeRoot.addView(gridHolder, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        pager = new LinearLayout(this);
        pager.setOrientation(LinearLayout.HORIZONTAL);
        pager.setGravity(Gravity.CENTER);
        pager.setPadding(0, dp(2), 0, dp(2));
        pager.addView(Icons.bar(this, Icons.Kind.BACK, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { if (gridPage > 0) { gridPage--; renderGrid(); changed(); } }
        }));
        pageLabel = text("", 16, false);
        pageLabel.setPadding(dp(20), 0, dp(20), 0);
        pager.addView(pageLabel);
        pager.addView(Icons.bar(this, Icons.Kind.CHEV_R, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { int before = gridPage; gridPage++; renderGrid(); if (gridPage != before) changed(); }
        }));
        homeRoot.addView(pager);
        homeRoot.addView(bottomNav(TAB_HOME));

        // how many cells fit depends on the real height of the holder: wait for the first layout
        gridHolder.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int h = b - t - v.getPaddingTop() - v.getPaddingBottom();
                int rows = Math.max(1, h / cellHeight());
                int np = rows * cols();
                if (np != perPage && h > 0) { perPage = np; gridDirty = true; v.post(new Runnable() { @Override public void run() { renderGrid(); } }); }
            }
        });
    }

    private final Lib.Listener libListener = new Lib.Listener() {
        @Override public void onLibraryChanged(boolean listChanged) {
            if (isFinishing() || isDestroyed()) return;
            if (libPage != null) libPage.onLibraryChanged(listChanged, !inSettings && mainTab == TAB_LIB && blocks == null);
            if (blocks != null && !inSettings) { if (listChanged) blocks.files.forget(); blocks.dataChanged(); }
        }
    };

    /** Long press on a book: same idea as the menu from a long press on a Kobo cover, with only the actions we really have. */
    void bookMenu(final Lib.Book b) {
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        if (b.builtin()) { items.add(L.s("Open", "打开")); acts.add(new Runnable() { @Override public void run() { Lib.openBuiltin(HomeActivity.this, b); } }); }
        items.add(L.s("Open with KOReader", "用 KOReader 打开")); acts.add(new Runnable() { @Override public void run() { Lib.openKoreader(HomeActivity.this, b); } });
        items.add(b.percent >= 100 ? L.s("Mark as unfinished", "标为未读完") : L.s("Mark as read", "标为已读")); acts.add(new Runnable() { @Override public void run() { Lib.markDone(HomeActivity.this, b, b.percent < 100); } });
        items.add(L.s("Book info", "书籍信息")); acts.add(new Runnable() { @Override public void run() {
            new VeraDialog.Builder(HomeActivity.this).title(b.title)
                .message((b.author != null && b.author.length() > 0 ? L.s("Author: ", "作者：") + b.author + "\n" : "") + L.s("Format: ", "格式：") + b.ext()
                    + "\n" + L.s("Size: ", "大小：") + (b.size >= 1048576 ? (b.size * 10 / 1048576) / 10.0 + " MB" : Math.max(1, b.size / 1024) + " KB")
                    + "\n" + L.s("Progress: ", "进度：") + (b.percent >= 100 ? L.s("Finished", "已读完") : b.lastRead > 0 ? b.percent + "%" : L.s("Unread", "未读"))
                    + "\n" + L.s("Location: ", "位置：") + b.path)
                .positive(L.s("OK", "知道了"), null).show();
        } });
        items.add(L.s("Default reader…", "默认阅读器…")); acts.add(new Runnable() { @Override public void run() { readerDefaultDialog(); } });
        items.add(L.s("Delete…", "删除…")); acts.add(new Runnable() { @Override public void run() {
            confirm(L.s("Delete \"", "删除《") + b.title + L.s("\"?", "》？"), L.s("The file will be removed from the device and cannot be recovered.", "文件会从设备上删掉，不能恢复。"), new Runnable() {
                @Override public void run() { if (!Lib.delete(HomeActivity.this, b)) VeraToast.show(HomeActivity.this, L.s("Can't delete (permission or read-only)", "删不掉（权限或只读）")); }
            });
        } });
        new VeraDialog.Builder(this).title(b.title).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).show();
    }

    private void readerDefaultDialog() {
        String cur = prefs.getString("reader_default", "builtin");
        new VeraDialog.Builder(this).title(L.s("Default reader", "默认阅读器"))
            .items(L.a(new String[] { "VeraDroid reader (opens directly)", "KOReader", "Ask every time" }, new String[] { "VeraDroid 阅读器（直接打开）", "KOReader", "每次询问" }), new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    prefs.edit().putString("reader_default", which == 0 ? "builtin" : which == 1 ? "koreader" : "ask").apply();
                }
            }).selected("koreader".equals(cur) ? 1 : "ask".equals(cur) ? 2 : 0).negative(L.s("Cancel", "取消"), null).show();
    }

    /** For search: apps whose name contains this text. */
    List<ResolveInfo> appsMatching(String q) {
        List<ResolveInfo> out = new ArrayList<ResolveInfo>();
        String s = q.toLowerCase(Locale.US);
        for (ResolveInfo ri : apps) if (labelFor(ri).toLowerCase(Locale.US).contains(s)) out.add(ri);
        return out;
    }

    /** Display name: a name set by the user (long press → Rename) takes precedence. */
    String labelFor(ResolveInfo ri) {
        String pkg = ri.activityInfo.packageName;
        String own = prefs.getString("label_" + pkg, null);
        if (own != null && own.length() > 0) return own;
        String label = appLabels.get(pkg);
        return label == null ? String.valueOf(ri.loadLabel(pm)) : label;
    }

    private int loadedSort = -1;

    private int cols() { return Math.max(2, Math.min(5, prefs.getInt("cols", 3))); }
    private int iconPx() { return (int) (dp(84) * scale()); }
    private int cellHeight() { return iconPx() + (int) (dp(64) * scale()) + dp(12); }

    private boolean gridDirty;

    private void renderGrid() {
        if (gridHolder == null) return;
        gridDirty = false;
        gridRenderedAt = System.currentTimeMillis();
        gridHolder.removeAllViews();
        // The home page only holds installed apps; the library opens separately from the bottom navigation.
        java.util.List<ResolveInfo> items = new java.util.ArrayList<ResolveInfo>(apps);
        int total = items.size();
        int pages = Math.max(1, (total + perPage - 1) / perPage);
        if (gridPage >= pages) gridPage = pages - 1;
        int c = cols(), from = gridPage * perPage, to = Math.min(total, from + perPage);
        LinearLayout row = null;
        for (int i = from; i < to; i++) {
            if ((i - from) % c == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                gridHolder.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellHeight()));
            }
            row.addView(cell(items.get(i)), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        if (row != null) for (int k = (to - from) % c; k != 0 && k < c; k++) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        if (apps.isEmpty() && gridPage == 0) {
            TextView empty = text(L.s("No other apps installed yet.\n\nTap \"Transfer\" in the menu at the top right, or put APKs in veradroid/apps.", "还没有安装其他应用。\n\n点右上角菜单里的“传书”，或把 APK 放进 veradroid/apps。"), 16, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(32), dp(24), dp(32), 0);
            gridHolder.addView(empty);
        }
        pager.setVisibility(pages > 1 ? View.VISIBLE : View.INVISIBLE);
        pageLabel.setText((gridPage + 1) + " / " + pages);
    }

    /** Local battery/reading stats; not an installed APK. */
    private View statsCell() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(4), dp(10), dp(4), dp(8));
        Icons.IconView icon = new Icons.IconView(this, Icons.Kind.CHART);
        c.addView(icon, new LinearLayout.LayoutParams(iconPx(), iconPx()));
        TextView t = text(L.s("Statistics", "统计"), 17, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(6), 0, 0);
        c.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StatsActivity.class)); overridePendingTransition(0, 0); }
        });
        return c;
    }

    private View cell(final ResolveInfo ri) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(4), dp(10), dp(4), dp(8));
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImageDrawable(iconFor(ri));
        c.addView(icon, new LinearLayout.LayoutParams(iconPx(), iconPx()));
        TextView t = text(labelFor(ri), 17, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(6), 0, 0);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        c.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { launch(ri); } });
        c.setOnLongClickListener(new View.OnLongClickListener() { @Override public boolean onLongClick(View v) { appMenu(ri); return true; } });
        return c;
    }

    /** Icon style: 0 original, 1 B&W outlined (greyscale, inset by a margin, with a rounded black frame around it). */
    private int iconStyle() { return prefs.getInt("iconstyle", 0) == 1 ? 1 : 0; }
    private String iconCacheKey = "";
    /** The icon cache is valid while icon size, style and theme (custom icons) are unchanged. */
    private String iconKey() { return iconPx() + "|" + iconStyle() + "|" + themeVer; }

    /** Grid icon: a bitmap exactly iconPx square, decoded and scaled once, then kept (no scaling when drawing). */
    /** Left blank until the icon arrives; iconFlush puts it in once the background has it (home startup does not wait for all icons). */
    void bindAppIcon(ResolveInfo ri, ImageView iv) {
        String pkg = ri.activityInfo.packageName;
        iv.setTag(pkg);
        Drawable d = iconCache.get(pkg);
        if (d != null) { iv.setImageDrawable(d); return; }
        iv.setImageDrawable(null);   // blank until the icon arrives from the background (no initial-letter placeholder)
        java.util.List<ImageView> l = iconWaiters.get(pkg);
        if (l == null) { l = new java.util.ArrayList<ImageView>(); iconWaiters.put(pkg, l); }
        l.add(iv);
    }

    Drawable iconFor(ResolveInfo ri) {
        String pkg = ri.activityInfo.packageName;
        Drawable cached = iconCache.get(pkg);
        if (cached != null) return cached;
        Drawable d = loadIcon(ri, iconPx(), iconStyle());
        iconCache.put(pkg, d);
        return d;
    }

    /**
     * Does not touch the cache, so it can be called from background threads. Custom icons (theme folder / VeraDroid/icons / old Icons folder) come first, decoded only to the needed size;
     * drawn onto a size-square bitmap, and the source is recycled right away.
     */
    private Drawable loadIcon(ResolveInfo ri, int size, int style) {
        String pkg = ri.activityInfo.packageName;
        Bitmap custom = null;
        File f = Theme.iconFile(pkg);
        if (f != null) custom = Theme.decodeAtLeast(f, size);
        Drawable src;
        try { src = custom != null ? new android.graphics.drawable.BitmapDrawable(getResources(), custom) : ri.loadIcon(pm).mutate(); }
        catch (Throwable t) { src = new ColorDrawable(Color.TRANSPARENT); }
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        if (style == 1) {
            float sw = Math.max(2f, size / 40f);
            android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(Color.WHITE);
            android.graphics.RectF r = new android.graphics.RectF(sw / 2, sw / 2, size - sw / 2, size - sw / 2);
            c.drawRoundRect(r, size * 0.2f, size * 0.2f, p);
            p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(Color.BLACK);
            c.drawRoundRect(r, size * 0.2f, size * 0.2f, p);
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setSaturation(0);
            src.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
            int pad = Math.round(size * 0.18f);
            src.setBounds(pad, pad, size - pad, size - pad);
        } else src.setBounds(0, 0, size, size);
        src.draw(c);
        if (custom != null) custom.recycle();
        return new android.graphics.drawable.BitmapDrawable(getResources(), out);
    }

    private int reloadGen;
    private boolean reloadQueued, firstDrawn;

    /**
     * Block style, first app-list read at boot: start only after home has drawn its first frame. Previously onCreate and onResume each started a reader thread,
     * and when icons came quickly from the disk cache the result arrived before the first frame, so the cards had to be swapped before home was even drawn; the chain of cross-process calls to system services
     * also competed with the window's first layout for system_server (first frame several hundred ms later on single-core models). The classic grid waits for the app list (holdFirstFrame) and still reads at once.
     */
    private void reloadAfterFirstDraw() {
        if (reloadGen > 0) return;   // the first read has already started (not back yet)
        if (firstDrawn) { reload(); return; }
        if (reloadQueued) return;
        reloadQueued = true;
        Perf.whenAttached(page, new Runnable() { @Override public void run() {
            page.getViewTreeObserver().addOnDrawListener(new android.view.ViewTreeObserver.OnDrawListener() {
                private boolean done;
                @Override public void onDraw() {
                    if (done) return;
                    done = true;
                    final android.view.ViewTreeObserver.OnDrawListener self = this;
                    handler.post(new Runnable() { @Override public void run() {
                        try { page.getViewTreeObserver().removeOnDrawListener(self); } catch (Throwable ignored) { }
                        firstDrawn = true;
                        reloadQueued = false;
                        if (appsLoadedAt == 0) reload();
                    } });
                }
            });
        } });
    }

    /**
     * Used when reading the app list in the background: the finished icon (already drawn at the right size and style) is stored in the cache folder, and the next process start just decodes this small PNG
     * instead of reading resources from every APK, scaling and redrawing at every boot (tens of ms per app on single-core models). App updates, icon settings or theme changes change the file name.
     */
    private Drawable cachedIcon(ResolveInfo ri, int size, int style, long upd, String ik) {
        String pkg = ri.activityInfo.packageName;
        File dir = Store.cache("icons");
        String prefix = pkg + "-" + Integer.toHexString(ri.activityInfo.name.hashCode()) + "-";
        String name = prefix + Integer.toHexString((upd + "|" + size + "|" + style + "|" + ik).hashCode()) + ".png";
        File f = new File(dir, name);
        if (upd > 0 && f.isFile()) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inScaled = false;
                Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                if (bm != null && bm.getWidth() == size) return new android.graphics.drawable.BitmapDrawable(getResources(), bm);
            } catch (Throwable ignored) { }
        }
        Drawable d = loadIcon(ri, size, style);
        if (upd > 0 && d instanceof android.graphics.drawable.BitmapDrawable) {
            File[] old = dir.listFiles();
            if (old != null) for (File x : old) if (x.getName().startsWith(prefix)) x.delete();
            File tmp = new File(dir, name + ".tmp");
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
                try { ((android.graphics.drawable.BitmapDrawable) d).getBitmap().compress(Bitmap.CompressFormat.PNG, 100, out); } finally { out.close(); }
                if (!tmp.renameTo(f)) tmp.delete();
            } catch (Throwable t) { tmp.delete(); }
        }
        return d;
    }

    /**
     * Re-read installed apps: query, names / install times, sorting and icon decoding all run on a background thread; then the main thread swaps in the list at once and draws the grid.
     * Previously all of this ran on the main thread: with dozens of apps installed, returning home / installing or removing apps stalled. When several run back to back, only the last result is used.
     */
    private void loadAppCache() {
        try {
            File f = new File(getFilesDir(), APP_CACHE);
            if (!f.isFile() || f.length() <= 0 || f.length() > 256 * 1024) return;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try { in.read(b); } finally { in.close(); }
            org.json.JSONArray arr = new org.json.JSONArray(new String(b, "UTF-8"));
            List<ResolveInfo> list = new ArrayList<ResolveInfo>();
            for (int i = 0; i < arr.length() && i < 500; i++) {
                org.json.JSONObject o = arr.getJSONObject(i);
                String p = o.optString("p"), c = o.optString("c"), l = o.optString("l");
                if (p.length() == 0 || c.length() == 0) continue;
                ResolveInfo ri = new ResolveInfo();
                ActivityInfo ai = new ActivityInfo();
                ai.packageName = p;
                ai.name = c;
                ApplicationInfo app = new ApplicationInfo();
                app.packageName = p;
                ai.applicationInfo = app;
                ri.activityInfo = ai;
                list.add(ri);
                appLabels.put(p, l.length() == 0 ? p : l);
            }
            if (!list.isEmpty()) {
                apps.addAll(list);
                appsFromCache = true;
            }
        } catch (Throwable ignored) { }
    }

    private void saveAppCache(List<ResolveInfo> list, Map<String, String> labels) {
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (ResolveInfo ri : list) {
                String p = ri.activityInfo.packageName;
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("p", p);
                o.put("c", ri.activityInfo.name);
                o.put("l", labels.get(p));
                arr.put(o);
            }
            File f = new File(getFilesDir(), APP_CACHE), tmp = new File(f.getPath() + ".tmp");
            java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
            try { out.write(arr.toString().getBytes("UTF-8")); } finally { out.close(); }
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (Throwable ignored) { }
    }

    private void reload() {
        final int gen = ++reloadGen;
        final int mode = prefs.getInt("sort", 0);
        final String self = getPackageName();
        final String ik = iconKey();
        final int size = iconPx(), style = iconStyle();
        new Thread(new Runnable() {
            @Override public void run() {
                Ui.lowPriority();
                final List<ResolveInfo> list = new ArrayList<ResolveInfo>();
                final Map<String, Long> inst = new HashMap<String, Long>();
                final Map<String, String> labels = new HashMap<String, String>();
                final Map<String, Drawable> icons = new HashMap<String, Drawable>();
                final Map<String, Long> updBy = new HashMap<String, Long>();
                final Map<String, android.content.pm.PackageInfo> piby = new HashMap<String, android.content.pm.PackageInfo>();
                try { for (android.content.pm.PackageInfo _pi : pm.getInstalledPackages(0)) piby.put(_pi.packageName, _pi); } catch (Throwable ignored) { }
                try {
                    Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                    for (ResolveInfo ri : pm.queryIntentActivities(main, 0)) {
                        String pkg = ri.activityInfo.packageName;
                        if (self.equals(pkg)) continue;
                        ApplicationInfo ai = ri.activityInfo.applicationInfo;
                        // system apps (Settings and the like) are not for this desktop; an updated system app stays visible
                        if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) continue;
                        list.add(ri);
                        try { labels.put(pkg, String.valueOf(ri.loadLabel(pm))); } catch (Throwable ignored) { }
                        long upd = 0;
                        try { android.content.pm.PackageInfo pi = piby.get(pkg); if (pi != null) { inst.put(pkg, pi.firstInstallTime); upd = pi.lastUpdateTime; } } catch (Exception ignored) { }
                        updBy.put(pkg, upd);
                    }
                    final Collator zh = Collator.getInstance(Locale.CHINA);
                    Collections.sort(list, new Comparator<ResolveInfo>() {
                        @Override public int compare(ResolveInfo a, ResolveInfo b) {
                            String pa = a.activityInfo.packageName, pb = b.activityInfo.packageName;
                            switch (mode) {
                            case 0: {
                                long ta = prefs.getLong("t_" + pa, 0), tb = prefs.getLong("t_" + pb, 0);
                                if (ta != tb) return Long.compare(tb, ta);
                                String la = labels.get(pa), lb = labels.get(pb);
                                return zh.compare(la == null ? pa : la, lb == null ? pb : lb);
                            }
                            case 1: {
                                long ta = prefs.getLong("t_" + pa, 0), tb = prefs.getLong("t_" + pb, 0);
                                if (ta != tb) return Long.compare(ta, tb);
                                String la = labels.get(pa), lb = labels.get(pb);
                                return zh.compare(la == null ? pa : la, lb == null ? pb : lb);
                            }
                            case 3: return pa.compareToIgnoreCase(pb);
                            case 4: return Long.compare(get(pb), get(pa));
                            default: {
                                String la = labels.get(pa), lb = labels.get(pb);
                                return zh.compare(la == null ? pa : la, lb == null ? pb : lb);
                            }
                            }
                        }
                        private long get(String p) { Long v = inst.get(p); return v == null ? 0 : v; }
                    });
                } catch (Throwable t) { android.util.Log.w("VeraHome", "reload: " + t); }
                saveAppCache(list, labels);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (gen != reloadGen || isDestroyed()) return;
                        // Same as on screen (same apps, order, names, icons made with the same settings): don't redraw, so no needless extra refresh
                        boolean sameList = sameApps(list, labels) && ik.equals(appsIconKey);
                        boolean same = gridRenderedAt > 0 && ik.equals(iconCacheKey) && sameList;
                        // Block-style pages use appsVersion to tell "did the apps change": only a real change of list / order / names / icon settings counts as a new version,
                        // otherwise every read (boot, return to foreground, installing/removing other apps) would rebuild the whole home and apps pages
                        if (!sameList) appsGen++;
                        appsIconKey = ik;
                        apps.clear(); apps.addAll(list);
                        installed.clear(); installed.putAll(inst);
                        appLabels.clear(); appLabels.putAll(labels);
                        if (ik.equals(iconKey())) {
                            if (!ik.equals(iconCacheKey)) iconCache.clear();   // clear only when icon settings changed; otherwise reuse the icons already drawn last round
                            iconCacheKey = ik;
                        }
                        appsLoadedAt = System.currentTimeMillis();
                        appsFromCache = false;
                        loadedSort = mode;
                        if (same) gridRenderedAt = appsLoadedAt; else renderGrid();
                        if (blocks != null) blocks.appsChanged();

                        // Phase B: icons fill in one by one in the background, flushed in small batches so not every icon flashes on its own
                        new Thread(new Runnable() { @Override public void run() {
                            Ui.lowPriority();
                            for (final ResolveInfo ri : list) {
                                if (gen != reloadGen) return;
                                final String pkg = ri.activityInfo.packageName;
                                if (iconCache.get(pkg) != null && ik.equals(iconCacheKey)) continue;
                                final Drawable d;
                                try {
                                    Long u = updBy.get(pkg);
                                    d = cachedIcon(ri, size, style, u == null ? 0 : u, ik);
                                } catch (Throwable t) { continue; }
                                handler.post(new Runnable() { @Override public void run() {
                                    if (gen != reloadGen || isFinishing()) return;
                                    iconCache.put(pkg, d);
                                    iconReadyBatch.add(pkg);
                                    if (!iconFlushQueued) { iconFlushQueued = true; handler.postDelayed(iconFlush, 150); }
                                } });
                            }
                        } }, "home-icons").start();
                    }
                });
            }
        }, "home-reload").start();
    }

    private boolean sameApps(List<ResolveInfo> list, Map<String, String> labels) {
        if (list.size() != apps.size()) return false;
        for (int i = 0; i < list.size(); i++) {
            String a = list.get(i).activityInfo.packageName, b = apps.get(i).activityInfo.packageName;
            if (!a.equals(b) || !String.valueOf(labels.get(a)).equals(String.valueOf(appLabels.get(a)))) return false;
        }
        return true;
    }

    /**
     * The small line in the top bar: time on the left, Wi-Fi and battery on the right. Updated only on page change and on the minute - previously it changed again 0.8 s after returning home
     * (it contained "free memory", different every time), so on e-ink a corner refreshed again a second after the page was drawn.
     */
    private void refreshStatus() {
        String name = prefs.getString("name", "Colorful You");
        if (name.length() == 0) name = "Colorful You";
        String clock = name + "    " + Ui.clock(this);
        Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
        int[] live = Ui.liveBattery(this);
        String batStr = live != null ? String.valueOf(live[0]) : Ui.clampBat(st.get("battery"));
        boolean chg = live != null ? (live[1] == 1) : "1".equals(st.get("charging"));
        String lanip = st.get("lanip");
        boolean wifiConnected = "1".equals(st.get("wifi")) && lanip != null && lanip.trim().length() > 0;
        // Right after entering Android, wifi_resume takes the interface down/up once, so the state jumps between 0/1:
        // within 12 s of start, once connected it stays shown, never flashing back from "on" to "off".
        long up = android.os.SystemClock.elapsedRealtime() - startedAt;
        if (up < 12000) {
            if (wifiConnected) wifiLatched = true;
            else if (wifiLatched) wifiConnected = true;
        }
        StringBuilder batSb = new StringBuilder();
        if (batStr != null) {
            if (chg) batSb.append(L.s("Charging ", "充电中 "));
            batSb.append(batStr).append("%");
        }
        String batOnly = batSb.toString();
        String state = (!wifiConnected ? L.s("Wi-Fi off   ", "Wi-Fi 关   ") : "") + batOnly;
        if (blocks != null) blocks.refreshStatus(Ui.clock(this), batOnly, wifiConnected);
        for (int i = 0; i < 2; i++) {
            if (clockViews[i] != null && !clock.equals(String.valueOf(clockViews[i].getText()))) clockViews[i].setText(clock);
            if (stateViews[i] != null && !state.equals(String.valueOf(stateViews[i].getText()))) stateViews[i].setText(state);
        }
    }

    private void say(String s) { VeraToast.show(this, s); }

    void launch(ResolveInfo ri) {
        String pkg = ri.activityInfo.packageName;
        prefs.edit().putLong("t_" + pkg, System.currentTimeMillis()).apply();   // no synchronous disk write on the tap
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        i.setClassName(pkg, ri.activityInfo.name);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            HostLink.cmd("appdirs " + pkg);
            if (AppProf.host()) {
                // Per-app display settings (host appprof.sh: user's / built-in recommended) are switched before the app draws its first frame; the display bridge hides the solid-colour starting window
                HostService.launchedPkg = pkg;
                AppProf.launching(pkg);
            } else {
                String spec = prefs.getString("appdisp_" + pkg, "");
                if (spec == null) spec = "";
                if (spec.length() > 0) HostLink.cmd("appdisp " + pkg + "|" + spec);
            }
            AppFont.forForeground(this, pkg, null);   // set the font size before launch so the app doesn't draw once and then re-layout
            startActivity(i);
            // JNI/native apps can take a while to paint; ask the host for one
            // full GC16 after the launch so e-ink does not stay on the old screen.
            handler.postDelayed(new Runnable() { @Override public void run() { HostLink.cmd("clear"); } }, 1500);
        } catch (Exception e) { say(L.s("Launch failed: ", "启动失败：") + e.getMessage()); }
    }

    // ------------------------------------------------------------------ app menu (long press)

    void appMenu(final ResolveInfo ri) {
        final String pkg = ri.activityInfo.packageName;
        final String name = labelFor(ri);
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        items.add(L.s("Open", "打开")); acts.add(new Runnable() { @Override public void run() { launch(ri); } });
        items.add(L.s("Change icon…", "更换图标…")); acts.add(new Runnable() { @Override public void run() {
            pickImage(L.s("Choose an icon for \"", "给“") + name + L.s("\"", "”选一张图标"), new PickFile() {
                @Override public void picked(final File f) {
                    // Decoding the user's image (may be large, may be on FUSE) + PNG compression run in the background: previously on the main thread, freezing 0.5–2 s after the tap
                    new Thread(new Runnable() { @Override public void run() {
                        final String err = Theme.setIcon(pkg, f);
                        runOnUiThread(new Runnable() { @Override public void run() {
                            if (isFinishing()) return;
                            if (err != null) { say(err); return; }
                            iconChanged(pkg);
                        } });
                    } }, "icon-set").start();
                }
            });
        } });
        if (Theme.hasOwnIcon(pkg)) { items.add(L.s("Restore default icon", "恢复默认图标")); acts.add(new Runnable() { @Override public void run() { Theme.clearIcon(pkg); iconChanged(pkg); } }); }
        items.add(L.s("Rename…", "重命名…")); acts.add(new Runnable() { @Override public void run() { renameDialog(ri); } });
        items.add(L.s("App optimization", "应用优化")); acts.add(new Runnable() { @Override public void run() {
            Intent i = new Intent(HomeActivity.this, AppDisplayActivity.class); i.putExtra("pkg", pkg); i.putExtra("label", name); startActivity(i);
        } });
        if (Cleaner.userApp(this, pkg)) {
            final boolean kept = Cleaner.keepAlive(this, pkg);
            items.add(kept ? L.s("Keep in background: on (tap to turn off)", "保持后台：开（点一下关掉）") : L.s("Keep in background: off (tap to turn on)", "保持后台：关（点一下打开）")); acts.add(new Runnable() { @Override public void run() {
                Cleaner.setKeepAlive(HomeActivity.this, pkg, !kept);
                say(!kept ? L.s("\"", "“") + name + L.s("\" will stay in the background and won't be cleaned up automatically", "”会一直留在后台，不会被自动清理") : L.s("\"", "“") + name + L.s("\" is cleaned up per \"Background apps kept\" again", "”恢复按“后台保留应用”清理"));
            } });
        }
        items.add(L.s("Force stop", "强制停止")); acts.add(new Runnable() { @Override public void run() { forceStop(pkg); say(L.s("Stopped ", "已停止 ") + name); } });
        items.add(L.s("Clear cache", "清除缓存")); acts.add(new Runnable() { @Override public void run() { clearCache(pkg); say(L.s("Cache cleared", "已清除缓存")); } });
        items.add(L.s("Clear data…", "清除数据…")); acts.add(new Runnable() { @Override public void run() {
            confirm(L.s("Clear data of \"", "清除“") + name + L.s("\"?", "”的数据？"), L.s("Login state, settings and downloaded content will all be erased, like a fresh install.", "登录状态、设置和下载的内容都会被清掉，等于重新安装。"), new Runnable() {
                @Override public void run() { clearData(pkg); say(L.s("Data cleared", "已清除数据")); }
            });
        } });
        items.add(L.s("Uninstall…", "卸载…")); acts.add(new Runnable() { @Override public void run() {
            confirm(L.s("Uninstall \"", "卸载“") + name + L.s("\"?", "”？"), L.s("The app and its data will be deleted.", "应用和它的数据都会被删除。"), new Runnable() {
                @Override public void run() {
                    uninstall(pkg); say(L.s("Uninstalling…", "正在卸载…"));
                    handler.postDelayed(new Runnable() { @Override public void run() { reload(); say(L.s("Uninstalled", "已卸载")); } }, 2500);
                }
            });
        } });
        new VeraDialog.Builder(this).title(name).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).show();
    }

    /** One app's icon changed: drop only its cache entry and synchronously redraw the current page (one refresh). */
    private void iconChanged(String pkg) {
        themeVer = Theme.version();
        iconCacheKey = iconKey();       // the other apps' icons are still valid
        iconCache.remove(pkg);
        SwitcherActivity.ICONS.remove(pkg);
        appsGen++; appsIconKey = iconCacheKey;
        gridRenderedAt = 0;
        if (blocks != null) blocks.appsChanged();
        reload();                       // run the icon loader once more to fill in the one just changed
        changed();
    }

    /** Change the name an app shows on the launcher; empty restores the original. Stored in pref label_<package>. */
    private void renameDialog(final ResolveInfo ri) {
        final String pkg = ri.activityInfo.packageName;
        final EditText input = new EditText(this);
        input.setText(labelFor(ri));
        input.setSingleLine(true);
        input.setTextSize(20);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        String orig = appLabels.get(pkg);
        new VeraDialog.Builder(this).title(L.s("Rename", "重命名")).message(L.s("Up to 16 characters; leave empty to restore the original name", "最多 16 个字；留空恢复原来的名字") + (orig != null ? L.s(" (", "（") + orig + L.s(")", "）") : "") + L.s(".", "。"))
            .view(input).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Save", "保存"), new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() > 16) t = t.substring(0, 16);
                    if (t.length() == 0 || t.equals(appLabels.get(pkg))) prefs.edit().remove("label_" + pkg).apply();
                    else prefs.edit().putString("label_" + pkg, t).apply();
                    appsGen++;
                    if (blocks != null) blocks.appsChanged();
                    renderGrid();
                    changed();
                }
            }).show();
    }

    interface PickFile { void picked(File f); }

    /**
     * Pick an image: search the usual image folders (VeraDroid/wallpaper, Pictures, Download, DCIM, Books, Kobo's documents…) in the background,
     * then show a list (newest first). No thumbnails: decoding dozens of images one by one is too slow, and e-ink shows little anyway.
     */
    private void pickImage(final String title, final PickFile cb) {
        new Thread(new Runnable() {
            @Override public void run() {
                final List<File> imgs = Theme.findImages();
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (imgs.isEmpty()) {
                            new VeraDialog.Builder(HomeActivity.this).title(title)
                                .message(L.s("No images found.\n\nUpload one on the \"Theme\" page of the Transfer web page, or put jpg / png files in the VeraDroid/wallpaper folder in internal storage or Kobo's documents folder, then try again.", "没有找到图片。\n\n用传书网页的“主题”页上传，或者把 jpg / png 放进内部存储的 VeraDroid/wallpaper 文件夹、Kobo 的 documents 文件夹，再来选。"))
                                .positive(L.s("OK", "知道了"), null).show();
                            return;
                        }
                        String[] names = new String[imgs.size()];
                        for (int i = 0; i < names.length; i++) {
                            File f = imgs.get(i);
                            names[i] = f.getName() + "\n" + Theme.placeLabel(f) + " · " + Math.max(1, f.length() / 1024) + " KB";
                        }
                        new VeraDialog.Builder(HomeActivity.this).title(title).items(names, new VeraDialog.OnPick() {
                            @Override public void onPick(int which) { cb.picked(imgs.get(which)); }
                        }).negative(L.s("Cancel", "取消"), null).show();
                    }
                });
            }
        }, "pick-image").start();
    }

    private void pickWallpaper() {
        pickImage(L.s("Choose wallpaper", "选择壁纸"), new PickFile() {
            @Override public void picked(File f) {
                say(L.s("Processing wallpaper…", "正在处理壁纸…"));
                // Copy, decode, scale and greyscale all happen in the background; the settings page is redrawn only when done (adding the "Layout / Shade / No wallpaper" rows)
                Theme.setWallpaper(HomeActivity.this, f, new Theme.Done() {
                    @Override public void done(String error) {
                        if (error != null) say(error);
                        themeVer = Theme.version(); wallApplied = "";
                        if (inSettings && !isFinishing()) showSettings();
                    }
                });
            }
        });
    }

    /** VeraDroid's own white dialog: not Android's Holo/native power-off prompt. */
    private void box(String title, String msg, String[] labels, final Runnable[] actions) {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Ui.dialogBg(this));
        box.setPadding(dp(24), dp(20), dp(24), dp(16));
        box.addView(text(title, 24, true));
        TextView m = text(msg, 17, false);
        m.setPadding(0, dp(10), 0, dp(18));
        box.addView(m);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.RIGHT);
        for (int i = 0; i < labels.length; i++) {
            final Runnable a = actions[i];
            Button b = Ui.button(this, labels[i], 18 * scale(), i == labels.length - 1, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); if (a != null) a.run(); }
            });
            row.addView(b);
        }
        box.addView(row);
        final int boxW = (int) (getResources().getDisplayMetrics().widthPixels * 0.82);
        FrameLayout root = new FrameLayout(this);
        View scrim = new View(this);
        scrim.setBackgroundColor(0x40000000);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { d.dismiss(); } });
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(box, new FrameLayout.LayoutParams(boxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        d.setContentView(root);
        d.show();
        Window w = d.getWindow();
        if (w != null) {
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setWindowAnimations(0);
        }
    }

    private void confirm(String title, String msg, final Runnable yes) {
        box(title, msg, L.a(new String[] { "Cancel", "OK" }, new String[] { "取消", "确定" }), new Runnable[] { null, yes });
    }

    void fontDialog() {
        final java.util.List<Books.Font> fonts = Books.fonts();
        final String[] names = new String[fonts.size()];
        int selected = 0;
        String current = prefs.getString("system_font_path", null);
        for (int i = 0; i < fonts.size(); i++) {
            names[i] = fonts.get(i).name;
            if ((fonts.get(i).path == null && current == null) || (fonts.get(i).path != null && fonts.get(i).path.equals(current))) selected = i;
        }
        new VeraDialog.Builder(this)
            .title(L.s("System font", "系统字体"))
            .items(names, new VeraDialog.OnPick() {
                @Override public void onPick(int which) {
                    Books.Font f = fonts.get(which);
                    prefs.edit().putString("system_font_path", f.path).putString("system_font_name", f.name)
                        .putString("reader_font_path", f.path).putString("reader_font_name", f.name)
                        .putBoolean("font_choice_made", true).commit();
                    say(L.s("System font set to ", "系统字体已设为 ") + f.name);
                    showSettings();
                    if (prefs.getBoolean("system_font_all", true)) systemFontAll(f.path);
                }
            })
            .selected(selected)
            .negative(L.s("Cancel", "取消"), null)
            .show();
    }

    /**
     * The system font is also used by other apps (host SYSTEM_FONT: the modified fonts.xml and font files are bind-mounted into the system before boot, see host container.sh).
     * path = null: other apps go back to the original font. zygote preloads fonts at boot, so Android must restart for it to apply: ask if it differs from what the host is using now.
     */
    void systemFontAll(String path) {
        HostLink.settings("SYSTEM_FONT=" + (path == null ? "default" : path) + "\n");
        String live = HostLink.kv(HostLink.KFB + "settings").get("SYSTEM_FONT_LIVE");
        if ((path == null ? "" : path).equals(live == null ? "" : live)) return;
        box(L.s("Restart Android", "重启 Android"), L.s("Android must restart for other apps to use it (about 15 s).", "需要重启 Android 才能让其他应用生效（约 15 秒）。"), L.a(new String[] { "Later", "Restart now" }, new String[] { "稍后", "现在重启" }),
            new Runnable[] { null, new Runnable() { @Override public void run() { HostLink.cmd("restart"); } } });
    }

    /** One Wi-Fi switch instead of separate "open" and "close" actions. */
    private void wifiSwitch(LinearLayout list) {
        final int[] on = { HostLink.num(HostLink.kv(HostLink.CTL + "status"), "wifi", 1) };
        LinearLayout r = row(list, "Wi-Fi", L.s("VeraDroid connects through the host's Wi-Fi; turning it off disconnects the Transfer web page and SSH.", "VeraDroid 通过宿主 Wi-Fi 联网；关闭后传书网页和 SSH 都会断开。"));
        Icons.Toggle.Listener wl = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean value) {
                on[0] = value ? 1 : 0;
                HostLink.cmd("wifi " + on[0]);
                HostLink.cmd("status");
                say(value ? L.s("Wi-Fi on", "Wi-Fi 已打开") : L.s("Wi-Fi off", "Wi-Fi 已关闭"));
            }
        };
        ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, on[0] == 1, wl) : new Icons.Toggle(this, on[0] == 1, wl));
        action(list, L.s("Wi-Fi networks", "Wi-Fi 网络"), L.s("Lists the Wi-Fi networks saved on Kobo; tap one to switch to it. \"Nearby networks\" lets you enter a password to join a new network. Also opens with a long press on the Wi-Fi tile in the pull-down panel.", "列出在 Kobo 上保存过的 Wi-Fi，点一个就切换过去；“附近的网络”可以输入密码连接新网络。下拉面板里长按 Wi-Fi 磁贴也能打开。"), L.s("Choose", "选择"), new View.OnClickListener() {
            @Override public void onClick(View v) { WifiActivity.open(HomeActivity.this); }
        });
    }

    void textDialog(String title, String hint, final String key, String def, final int max) {
        final EditText input = new EditText(this);
        input.setText(prefs.getString(key, def));
        input.setSingleLine(true);
        input.setTextSize(20);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this).title(title).message(hint).view(input).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Save", "保存"), new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() > max) t = t.substring(0, max);
                    prefs.edit().putString(key, t).apply();
                    if (blocks != null && Blocks.on(HomeActivity.this)) {
                        int cur = blocks.current();
                        blocks.invalidate(cur);
                        showBlocks(cur);
                    } else {
                        showSettings();
                    }
                    changed();
                }
            }).show();
    }

    /** Panel quick buttons: tap to add (ordered by tap order), tap again to remove; 3 to 6 of them. */
    void quickDialog() {
        final java.util.List<String> chosen = new java.util.ArrayList<String>();
        for (String s : prefs.getString("quick", Panel.QUICK_DEFAULT).split(",")) if (s.trim().length() > 0) chosen.add(s.trim());
        final int MAX = BlocksPanel.MAX_TILES;
        final TextView[] rows = new TextView[Panel.QUICK_ID.length];
        final Runnable paint = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < rows.length; i++) {
                    if (rows[i] == null) continue;
                    int at = chosen.indexOf(Panel.QUICK_ID[i]);
                    rows[i].setText((at >= 0 ? "［" + (at + 1) + "］ " : "［  ］ ") + Panel.QUICK_NAME[i]);
                    rows[i].setTypeface(null, at >= 0 ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                }
            }
        };
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout col1 = new LinearLayout(this); col1.setOrientation(LinearLayout.VERTICAL);
        LinearLayout col2 = new LinearLayout(this); col2.setOrientation(LinearLayout.VERTICAL);
        boolean hasBt = BluetoothActivity.supported();
        if (!hasBt) chosen.remove("bt");
        int visible = 0;
        for (int i = 0; i < rows.length; i++) if (!("bt".equals(Panel.QUICK_ID[i]) && !hasBt)) visible++;
        int half = (visible + 1) / 2;
        int seen = 0;
        for (int i = 0; i < rows.length; i++) {
            final String id = Panel.QUICK_ID[i];
            if ("bt".equals(id) && !hasBt) continue;   // this device has no Bluetooth stack: don't list it as if it could be added
            TextView r = text("", 17, false);
            r.setPadding(dp(6), dp(8), dp(6), dp(8));
            r.setSingleLine(true);
            r.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (chosen.contains(id)) chosen.remove(id);
                    else if (chosen.size() < MAX) chosen.add(id);
                    else say(String.format(L.s("At most %d: remove one first", "最多 %d 个：先点掉一个"), MAX));
                    paint.run();
                }
            });
            rows[i] = r;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (seen++ < half) col1.addView(r, lp); else col2.addView(r, lp);
        }
        // Dialog content is wrap_content: two weighted columns would be measured at 0 width (all text invisible), so give them a fixed column width
        int colW = Math.max(dp(120), getResources().getDisplayMetrics().widthPixels / 2 - dp(56));
        grid.addView(col1, new LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT));
        grid.addView(col2, new LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(grid);
        TextView reset = text(L.s("Restore defaults", "恢复默认"), 15, false);
        reset.setPadding(dp(6), dp(12), dp(6), dp(4));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { prefs.edit().remove("quick").apply(); showSettings(); }
        });
        box.addView(reset);
        paint.run();
        new VeraDialog.Builder(this).title(L.s("Panel quick buttons", "面板快捷按钮")).message(String.format(L.s("Tap to add (the number is the order), tap again to remove; at most %d.", "点一下加入（数字是顺序），再点一下拿掉；最多 %d 个。"), MAX)).view(box)
            .negative(L.s("Close", "关闭"), null)
            .positive(L.s("Save", "保存"), new Runnable() {
                @Override public void run() {
                    if (chosen.size() < 3) { say(L.s("Choose at least 3", "至少选 3 个")); return; }
                    StringBuilder sb = new StringBuilder();
                    for (String s : chosen) { if (sb.length() > 0) sb.append(","); sb.append(s); }
                    prefs.edit().putString("quick", sb.toString()).apply();
                    showSettings();
                }
            }).show();
    }

    void titleDialog() {
        final EditText input = new EditText(this);
        String cur = prefs.getString("name", "Colorful You");
        if (cur.length() == 0) cur = "Colorful You";
        input.setText(cur);
        input.setSelection(cur.length());
        input.setHint(L.s("Default: LibraColour", "默认 LibraColour"));
        input.setSingleLine(true);
        input.setTextSize(20);
        input.setTypeface(Fonts.typeface(this));
        input.setBackground(Ui.frame(this, false));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this)
            .title(L.s("Reader name", "阅读器名称"))
            .message(L.s("Shown at the top left of the launcher instead of the default LibraColour. Up to 24 characters; leave empty to restore the default LibraColour.", "显示在桌面左上角，替换默认的 LibraColour。最多 24 个字；留空恢复默认 LibraColour。"))
            .view(input)
            .negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Save", "保存"), new Runnable() {
                @Override public void run() {
                    String t = input.getText().toString().trim();
                    if (t.length() > 24) t = t.substring(0, 24);
                    if (t.length() == 0) t = "Colorful You";
                    Store.saveName(HomeActivity.this, t);
                    refreshStatus();
                    if (blocks != null && Blocks.on(HomeActivity.this)) {
                        blocks.invalidate(BlocksHome.HOME);
                        blocks.invalidate(BlocksHome.ME);
                        blocks.invalidate(BlocksHome.S_UI);
                        blocks.invalidate(BlocksHome.S_ABOUT);
                        blocks.invalidate(BlocksHome.S_DISPLAY);
                        int page = blocks.current();
                        blocks.invalidate(page);
                        showBlocks(page);
                    } else {
                        showSettings();
                    }
                    changed();
                }
            }).show();
    }


    /** Power menu: Sleep now / Back to Kobo / Power off, replacing Android's native power-off prompt. */
    void powerMenu() {
        if (HostLink.isKobo()) {
            box(L.s("Power", "电源"), L.s("Sleep now: turns off the front light, shows the screensaver and enters deep sleep (press the power button to wake).\nBack to Kobo: fully exits Android and unmounts the image to return to the Kobo system (USB transfer available).", "立即休眠：熄灭前光、显示屏保并进入深度休眠（按电源键唤醒）。\n返回 Kobo：完全退出 Android 并卸载镜像回到 Kobo 系统（USB 传书可用）。"),
                L.a(new String[] { "Cancel", "Sleep now", "Back to Kobo" }, new String[] { "取消", "立即休眠", "返回 Kobo" }),
                new Runnable[] { null,
                    new Runnable() { @Override public void run() { HostLink.cmd("sleep"); } },
                    new Runnable() { @Override public void run() { HostLink.cmd("exit"); } } });
            return;
        }
        box(L.s("Power", "电源"), L.s("Back to Kobo: frozen in the background, reopens in a few seconds.\nPower off: fully exits; next start takes about 15 s.", "返回 Kobo：冻结在后台，再打开几秒。\n关机：完全退出，下次打开约 15 秒。"),
            L.a(new String[] { "Cancel", "Back to Kobo", "Power off" }, new String[] { "取消", "返回 Kobo", "关机" }),
            new Runnable[] { null,
                new Runnable() { @Override public void run() { HostLink.cmd("exit"); } },
                new Runnable() { @Override public void run() { HostLink.cmd("stop"); } } });
    }

    // Package manager calls that are hidden from apps; this app is signed with the platform key, so they are allowed.
    private void forceStop(String pkg) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.class.getMethod("forceStopPackage", String.class).invoke(am, pkg);
        } catch (Throwable t) { say(L.s("Failed: ", "失败：") + t); }
    }

    private void clearCache(String pkg) {
        try {
            Class<?> obs = Class.forName("android.content.pm.IPackageDataObserver");
            PackageManager.class.getMethod("deleteApplicationCacheFiles", String.class, obs).invoke(pm, pkg, null);
        } catch (Throwable t) { say(L.s("Failed: ", "失败：") + t); }
    }

    private void clearData(String pkg) {
        try {
            Class<?> obs = Class.forName("android.content.pm.IPackageDataObserver");
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.class.getMethod("clearApplicationUserData", String.class, obs).invoke(am, pkg, null);
        } catch (Throwable t) { say(L.s("Failed: ", "失败：") + t); }
    }

    private void uninstall(final String pkg) {
        // deletePackage() needs a privileged observer and silently fails with
        // null. The host runs pm uninstall as root instead.
        say(L.s("Uninstalling…", "正在卸载…"));
        HostLink.cmd("uninstallapp " + pkg);
    }

    // ------------------------------------------------------------------ settings (Kobo style: one page of categories, one sub-page per category)

    /** Categories. tab = -1 is the category list, 0..N-1 are the sub-pages. */
    private static final String[] CATS = L.a(new String[] { "Wi-Fi & Bluetooth", "Display & refresh", "Gestures", "Apps & launcher", "Transfer", "Device & updates", "About" }, new String[] { "Wi-Fi 与蓝牙", "显示与刷新", "手势", "应用与桌面", "传书", "设备与更新", "关于" });
    private static final String[] CAT_HINT = L.a(new String[] { "Internet, saved networks, Bluetooth devices, DNS", "Fonts, refresh mode, page animation, ghosting, contrast", "Navigation, edge swipes, two-finger gestures, corner long press, page keys",
        "App grid, wallpaper, icons, panel, status bar, input method", "Books, apps, wallpapers and fonts", "Screensaver, storage, system logs, restart, reset to defaults", "Version, memory, credits" }, new String[] { "联网、已保存的网络、蓝牙设备、DNS", "字体、刷新方式、翻页动画、残影、对比度", "导航方式、边缘滑动、双指手势、四角长按、翻页键", "应用网格、壁纸、图标、面板、状态栏、输入法", "传书、应用、壁纸和字体", "屏保、存储空间、系统日志、重启、恢复默认", "版本、内存、致谢" });
    private static final Icons.Kind[] CAT_ICON = { Icons.Kind.WIFI, Icons.Kind.EYE, Icons.Kind.SWIPE, Icons.Kind.GRID, Icons.Kind.UPLOAD, Icons.Kind.SLIDERS, Icons.Kind.INFO };
    private static final int CAT_XFER = 4, CAT_ABOUT = 6;

    private void section(LinearLayout list, String title) {
        if (bs) { bGroup = bNewGroup(list, title); bGroup.getChildAt(0).setTag(HEADER_TAG); return; }
        TextView h = text(title, 14, true);
        h.setPadding(dp(2), dp(18), 0, dp(6));
        list.addView(h);
        list.addView(Ui.rule(this, 2, Color.BLACK));
    }

    private void showSettings() {
        if (tab >= CATS.length || tab < -1) tab = -1;
        // Block style: every classic settings category is a block-style settings page (the S_CATS group in BlocksHome). "Redraw the settings page" here means redraw the current page.
        if (blocks != null && Blocks.on(this)) {
            int cur = blocks.current();
            if (cur >= 10) { blocks.invalidate(cur); showBlocks(cur); }
            else if (tab < 0) { showBlocks(BlocksHome.ME); }
            else { blocks.openCat(tab); showBlocks(blocks.current()); }
            return;
        }
        Perf.measure(page, tab < 0 ? "settings" : "settings page " + tab);
        inSettings = true;
        handler.removeCallbacks(prebuild);
        handler.removeCallbacks(xferTick);
        applyWallpaper(false);
        showOnly(settingsView(tab));
        if (tab == CAT_XFER) handler.postDelayed(xferTick, 4000);
    }

    /**
     * The view trees of home, library and every settings page all hang under page, and only the visible one is switched: no detaching and reattaching (which would re-attach to the window
     * and re-measure the whole tree every time). Old trees that were rebuilt are removed from page.
     */
    private void showOnly(View v) {
        if (v.getParent() != page) {
            if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
            page.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        for (int i = page.getChildCount() - 1; i >= 0; i--) {
            View c = page.getChildAt(i);
            if (c == v) { if (c.getVisibility() != View.VISIBLE) c.setVisibility(View.VISIBLE); continue; }
            boolean live = c == homeRoot || (libPage != null && c == libPage.root()) || (blocks != null && c == blocks.root());
            for (View sv : settingsViews) if (c == sv) live = true;
            if (!live) page.removeViewAt(i);
            else if (c.getVisibility() != View.GONE) c.setVisibility(View.GONE);
        }
    }

    /**
     * Each settings page's view tree is cached (index = tab + 1): content depends on host settings / status files and this app's prefs; if those are unchanged it is swapped in directly,
     * otherwise (or for the "About" page, which shows free memory) it is rebuilt. When home is idle, the category list and all sub-pages are prebuilt (prebuild),
     * so opening any page is just "swap a tree + draw once".
     */
    private final View[] settingsViews = new View[CATS.length + 1];
    private final String[] settingsSigs = new String[CATS.length + 1];

    private View settingsView(int t) {
        String sig = settingsSig();
        if (t != CAT_ABOUT && settingsViews[t + 1] != null && sig.equals(settingsSigs[t + 1])) return settingsViews[t + 1];
        int keep = tab;
        tab = t;
        LinearLayout sroot = new LinearLayout(this);
        sroot.setOrientation(LinearLayout.VERTICAL);
        buildSettings(sroot);
        tab = keep;
        settingsViews[t + 1] = sroot;
        settingsSigs[t + 1] = sig;
        return sroot;
    }

    String settingsSig() {
        StringBuilder sb = new StringBuilder();
        // The settings pages only use the Wi-Fi switch from the status file (battery etc. change every time; including them would make the cache useless)
        sb.append(new java.util.TreeMap<String, String>(HostLink.kv(HostLink.KFB + "settings"))).append('|')
          .append(HostLink.kv(HostLink.CTL + "status").get("wifi")).append('|').append('|');
        for (Map.Entry<String, ?> e : new java.util.TreeMap<String, Object>(prefs.getAll()).entrySet()) {
            String k = e.getKey();
            // Keys unrelated to the settings display that change often: app last-open times, update check times, per-app display / font size, inbox sync, library sort/filter
            if (k.startsWith("t_") || k.startsWith("update_") || k.startsWith("appdisp_") || k.startsWith("appfont_")
                || k.startsWith("font_") || k.startsWith("inbox") || k.startsWith("lib_") || k.startsWith("label_") || k.equals("reader_default")) continue;
            sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
        }
        sb.append(Transfer.get(this).running()).append('|').append(Theme.hasWallpaper());
        return sb.toString();
    }

    /** Once home is shown and idle, prebuild and lay out the settings pages and the library (invisible). One page at a time, so the main thread is never held for long. */
    private int prebuildNext = -1;
    private final Runnable prebuild = new Runnable() {
        @Override public void run() {
            if (inSettings || isFinishing()) { dropWarm(); return; }
            if (page.getWidth() == 0) { prebuildSettingsSoon(); return; }   // home not laid out yet at boot: wait a bit before building
            // Prebuilding a page holds the main thread for several hundred ms (longer on single-core models): skip while a finger is down or just after a tap, so taps don't queue behind it
            if (touching() || android.os.SystemClock.uptimeMillis() - Perf.start < 2000) { handler.postDelayed(this, 1000); return; }
            if (blocks != null && Blocks.on(HomeActivity.this)) {
                if (!blocks.prebuilt()) { blocks.prebuild(page); handler.postDelayed(this, 300); } else dropWarm();
                return;   // block style: the classic library / settings pages are not prebuilt (built on the spot when entering classic settings)
            }
            // Build the library page first (first-page covers decoded synchronously now): the first tap on "Library" is like every later one, just a tree swap
            if (libOn()) {
                if (libPage == null) { ensureLib(); libPage = new LibraryPage(HomeActivity.this); }
                if (libPage.root().getParent() == null) { warm(libPage.root()); handler.postDelayed(this, 300); return; }
            }
            String sig = settingsSig();
            for (int t = -1; t < CATS.length; t++) {
                if (t == CAT_ABOUT) continue;
                if (settingsViews[t + 1] != null && sig.equals(settingsSigs[t + 1]) && settingsViews[t + 1].getParent() != null) continue;
                View old = settingsViews[t + 1];
                View v = settingsView(t);
                if (old != null && old != v && old.getParent() == page) page.removeView(old);
                warm(v);
                handler.postDelayed(this, 300);
                return;
            }
            dropWarm();
        }
    };

    /** Attach a never-shown view tree to page (invisible), measure and lay it out, then draw it once onto a hidden bitmap. */
    private void warm(View v) {
        if (v.getParent() != null) return;
        // Attach to page first but invisible (GONE takes no part in measure / draw), then measure and lay out by hand: when actually switched to, the size is unchanged and needs no recomputing
        v.setVisibility(View.GONE);
        page.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.measure(View.MeasureSpec.makeMeasureSpec(page.getWidth(), View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(page.getHeight(), View.MeasureSpec.EXACTLY));
        v.layout(0, 0, page.getWidth(), page.getHeight());
        // Then draw it once onto a hidden bitmap: the first draw of a Chinese page has to rasterize every glyph, which takes most of the first-open time;
        // once drawn, the glyphs are in the process cache. The bitmap is recycled afterwards.
        try { v.draw(warmCanvas(page.getWidth(), page.getHeight())); } catch (Throwable ignored) { }
    }

    private void prebuildSettingsSoon() { if (standalone) return; handler.removeCallbacks(prebuild); handler.postDelayed(prebuild, 1500); }

    /** "Back" in settings: a sub-page goes to the category list, the category list goes home. */
    private void settingsBack() {
        if (blocksReturn >= 0 && blocks != null && Blocks.on(this)) {
            int back = blocksReturn;
            blocksReturn = -1;
            tab = -1;
            showBlocks(back);
        } else if (tab >= 0) { tab = -1; showSettings(); } else showHome();
        changed();
    }

    private void buildSettings(LinearLayout sroot) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(10), dp(16), dp(8));
        bar.addView(Icons.bar(this, Icons.Kind.BACK, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { settingsBack(); }
        }));
        TextView t = text(tab < 0 ? L.s("Settings", "设置") : CATS[tab], 24, true);
        t.setPadding(dp(8), 0, 0, 0);
        bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (tab < 0) bar.addView(Icons.bar(this, Icons.Kind.MORE, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { settingsMenu(); }
        }));
        if (standalone) bar.addView(Icons.bar(this, Icons.Kind.CLOSE, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }   // close settings and return to the original app
        }));
        sroot.addView(bar);
        sroot.addView(Ui.rule(this, 2, Color.BLACK));

        final PageScrollView sv = new PageScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(2), dp(16), dp(24));
        sv.addView(list);
        sroot.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // Page by page: swipe on the list, or tap the arrows below
        final LinearLayout pg = new LinearLayout(this);
        pg.setOrientation(LinearLayout.HORIZONTAL);
        pg.setGravity(Gravity.CENTER);
        pg.setPadding(0, dp(2), 0, dp(6));
        final TextView pl = text("", 16, false);
        pl.setPadding(dp(20), 0, dp(20), 0);
        final Runnable label = new Runnable() {
            @Override public void run() {
                String s = sv.currentPage() + " / " + sv.pages();
                if (!s.equals(String.valueOf(pl.getText()))) pl.setText(s);
                int vis = sv.pages() > 1 ? View.VISIBLE : View.INVISIBLE;
                if (pg.getVisibility() != vis) pg.setVisibility(vis);
            }
        };
        pg.addView(Icons.bar(this, Icons.Kind.CHEV_U, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { Perf.measure(page, "settings scroll"); if (sv.page(-1)) { label.run(); changed(); } }
        }));
        pg.addView(pl);
        pg.addView(Icons.bar(this, Icons.Kind.CHEV_D, 26, new View.OnClickListener() {
            @Override public void onClick(View v) { Perf.measure(page, "settings scroll"); if (sv.page(1)) { label.run(); changed(); } }
        }));
        sv.setOnPage(label);
        list.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int tt, int r, int b, int ol, int ot, int or, int ob) { label.run(); }
        });
        sroot.addView(Ui.rule(this, 1, Color.BLACK));
        sroot.addView(pg);
        fillSettings(list, HostLink.kv(HostLink.KFB + "settings"));
    }

    /** Content of one settings category (shared by classic and block style: same pref keys and host commands for every item; only section / row / controls are drawn per style). */
    private void fillSettings(LinearLayout list, Map<String, String> host) {
        switch (tab) {
        case -1:
            langRow(list);
            for (int i = 0; i < CATS.length; i++) {
                if (i == 0) {
                    boolean bt0 = BluetoothActivity.supported();
                    category(list, i, bt0 ? CATS[i] : "Wi-Fi", bt0 ? CAT_HINT[i] : L.s("Internet, saved networks, DNS", "联网、已保存的网络、DNS"));
                } else category(list, i, CATS[i], CAT_HINT[i]);
            }
            break;
        case 0:
            wifiSwitch(list);
            // The Bluetooth chip belongs to Kobo (Android has no Bluetooth service): shown only if the host says this device has Kobo's Bluetooth stack; pairing and connecting go through the host
            if (BluetoothActivity.supported()) action(list, L.s("Bluetooth page turner", "蓝牙翻页器"), L.s("Scan, pair and connect a Bluetooth page turner, and choose which keys its buttons send.", "扫描、配对、连接蓝牙翻页器，选翻页键发成什么键。"), L.s("Open", "打开"), new View.OnClickListener() {
                @Override public void onClick(View v) { BluetoothActivity.open(HomeActivity.this); }
            });
            hostChoice(list, host, "DNS", L.s("Automatic uses the DNS given by Wi-Fi; it can also be fixed to Alibaba/Tencent/Google. Takes effect at once and persists across reboots.", "自动用 Wi-Fi 给的 DNS；也可以固定成阿里/腾讯/Google。改完立即生效，下次开机沿用。"), "DNS_MODE", DNS_L, DNS_V, "auto");
            break;
        case 1:
            section(list, L.s("Font", "字体"));
            action(list, L.s("System font", "系统字体"), L.s("Current: ", "当前：") + prefs.getString("system_font_name", L.s("System default", "系统默认")) + L.s(". Changes the launcher, settings and reader together.", "。桌面、设置、阅读器一起换。"), L.s("Choose", "选择"), new View.OnClickListener() {
                @Override public void onClick(View v) { fontDialog(); }
            });
            {
                LinearLayout r = row(list, L.s("Apply to all apps", "应用到所有应用"), L.s("Other apps (WeRead's \"System default font\", Settings, browser) use this font too. Takes effect after restarting Android.", "其他应用（微信读书的“系统默认字体”、设置、浏览器）也用这个字体。重启 Android 生效。"));
                Icons.Toggle.Listener tl = new Icons.Toggle.Listener() {
                    @Override public void onToggle(boolean on) {
                        prefs.edit().putBoolean("system_font_all", on).commit();
                        systemFontAll(on ? prefs.getString("system_font_path", null) : null);
                    }
                };
                boolean all = prefs.getBoolean("system_font_all", true);
                ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, all, tl) : new Icons.Toggle(this, all, tl));
            }
            action(list, L.s("Import fonts", "导入字体"), L.s("Upload .ttf/.otf on the Transfer web page; they go into the font library automatically. Then come back here to choose.", "在传输网页上传 .ttf/.otf，会自动进入字体库；再回这里选择。"), L.s("Open Transfer", "打开传输"), new View.OnClickListener() {
                @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, TransferActivity.class)); }
            });
            localChoice(list, L.s("Text and icon size", "文字与图标大小"), L.s("Size of the launcher and settings pages; does not affect other apps.", "桌面和设置页的大小，不影响其他应用。"), "size", SIZES, 0, 1);
            action(list, L.s("Display & refresh", "显示与刷新"), L.s("Display profile (smooth / balanced / quality), partial refresh, full-page refresh, night mode and ghosting.", "显示档位（流畅 / 均衡 / 画质），局部刷新、整页刷新、夜间与残影。"), L.s("Open", "打开"), new View.OnClickListener() {
                @Override public void onClick(View v) { HostSettingsActivity.open(HomeActivity.this, "display"); }
            });
            section(list, L.s("Refresh", "刷新"));
            hostChoice(list, host, L.s("Refresh mode", "刷新方式"), L.s("Refresh mode used when only a small part of the screen changes (tapping buttons, scrolling lists). Balanced: fast response, little ghosting; Most accurate grey: most accurate colours, slightly slower; Fastest: black and white only, most responsive, more ghosting.", "屏幕上只有一小块变化时（点按钮、翻列表）用的刷新方式。均衡：反应快，残影少；灰度最准：颜色最准，稍慢；最快：只有黑白，最灵敏，残影多。"),
                "KFB_MODE", MODE_L, MODE_V, "0");
            hostChoice(list, host, L.s("Coalesce scroll refresh", "滑动刷新合并"), L.s("During scrolling and page animations, draw only the frame where it stops, not the frames in between: less ghosting, saves power. When off, every frame is refreshed.", "滑动、翻页动画时只画停下来的那一帧，不画中间帧：残影少、更省电。关掉则每一帧都刷。"), "KFB_SETTLE", SETTLE_L, SETTLE_V, "40");
            hostChoice(list, host, L.s("Full refresh", "整屏刷新"), L.s("After this many page turns (large changes), the whole screen flashes once for a full refresh, clearing accumulated ghosting. Same as \"Page refresh\" on older Kobos.", "每翻这么多页（大面积变化），整个屏幕闪一下彻底刷新，清掉累积的残影。和老款 Kobo 的“页面刷新”一样。"), "KFB_FLASH", FLASH_L, FLASH_V, "8");
            localSwitch(list, L.s("Full refresh after page change", "换页后整屏刷新"), L.s("Flash the whole screen after turning launcher pages, entering/leaving settings or switching categories, clearing the previous page's ghosting. Off by default: full-page changes use the e-ink hardware slide animation instead.", "桌面翻页、进出设置、切换分类后闪一下整屏，清掉上一页的残影。默认关：整页变化改走墨水屏硬件滑动动画。"), "flashui", false);
            action(list, L.s("Full refresh now", "立即整屏刷新"), L.s("Flash the whole screen right away. Use it when there is ghosting on screen.", "马上闪一下整个屏幕。屏幕上有残影时用。"), L.s("Refresh", "刷新"), new View.OnClickListener() {
                @Override public void onClick(View v) { HostLink.cmd("clear"); }
            });
            section(list, L.s("Animation", "动画"));
            hostChoice(list, host, L.s("Page turn animation", "翻页动画"), L.s("Only applies to page turns in reading pages (launcher, bookshelf, settings, dialogs, app switching and other transitions never trigger it). Follow gesture: in the direction of the swipe, tap or page key; or a fixed direction, or off.", "仅限阅读页翻页生效（桌面、书架、设置、弹窗与切应用等界面过渡均不触发）。跟随手势：按滑动、点按或翻页键方向；也可固定方向或关闭。"),
                "KFB_ANIM_MODE", ANIM_L, ANIM_V, "1");
            hostChoice(list, host, L.s("Animation speed", "动画速度"), L.s("More steps is slower and smoother; choose Fast if it feels laggy.", "步数越多越慢越细腻；觉得不跟手就选快。"), "KFB_ANIM_STEPS", ANIM_STEP_L, ANIM_STEP_V, "12");
            section(list, L.s("Image", "画面"));
            hostChoice(list, host, L.s("Contrast", "对比度"), L.s("Higher values make text blacker and sharper; greys in images get darker.", "数值越大文字越黑越清楚，图片里的灰色会变深。"), "KFB_CONTRAST", CONTRAST_L, CONTRAST_V, "1.3");
            hostChoice(list, host, L.s("Grey dithering", "灰度抖动"), L.s("E-ink has limited grey levels; fine dots simulate more shades, so covers and illustrations have smoother gradients.", "墨水屏灰度有限，用细密的小点模拟更多层次，封面和插图的过渡更自然。"), "KFB_DITHER", DITHER_L, DITHER_V, "3");
            hostChoice(list, host, L.s("Invert screen", "屏幕反色"), L.s("White text on black, for reading at night.", "白字黑底，夜间阅读用。"), "KFB_INVERT", ONOFF_L, ONOFF_V, "0");
            hostChoice(list, host, L.s("Light filter", "浅色过滤"), Panel.LIGHTF_DESC, "KFB_LIGHTF", Panel.LIGHTF_L, Panel.LIGHTF_V, "0");
            hostChoice(list, host, L.s("Darken dark tones", "深色加深"), Panel.DARKEN_DESC, "KFB_DARKEN", ONOFF_L, ONOFF_V, "0");
            break;
        case 2:
            section(list, L.s("Navigation", "导航"));
            navModeChoice(list);
            hostChoice(list, host, L.s("Gesture hints", "手势提示"), L.s("Briefly show a hint at the screen edge when a gesture is recognized; when an app is stuck and unresponsive for 2 s, show how to get back to Kobo.", "识别到手势时在屏幕边上闪一下提示；应用卡住、2 秒没反应时提示怎么回到 Kobo。"), "GESTURE_HINT",
                L.a(new String[] { "All", "Only when unresponsive", "Off" }, new String[] { "全部", "只在没响应时", "关" }), new String[] { "all", "stuck", "off" }, "all");
            hostChoice(list, host, L.s("Enable gestures", "启用手势"), L.s("Master switch for all gestures below. When off, none of them work and single-finger taps respond a little faster; swiping up from the bottom edge to go home always works.", "下面所有手势的总开关。关掉后它们都不起作用，单指点按的反应也会快一点；底边上滑回桌面始终生效。"), "KFB_GESTURES", ONOFF_L, ONOFF_V, "1");
            if (HostLink.isKobo() && !bs) {
                section(list, L.s("Page keys and orientation", "实体翻页键与方向"));
                hostChoice(list, host, L.s("Screen orientation", "屏幕方向"), L.s("0° / 180° take effect at once; 90° / 270° landscape restarts Android automatically.", "0° / 180° 立即生效；90° / 270° 横屏需自动重启 Android。"), "KFB_ROTATE", BlocksSettings.ROTATE_L, BlocksSettings.ROTATE_V, "0");
                hostChoice(list, host, L.s("Auto-rotate (gravity sensor)", "重力感应自动旋转"), L.s("Rotates between 0° / 180° in real time when the device is held upside down; touch and page keys follow automatically.", "倒拿设备自动在 0° / 180° 间实时旋转，触摸与物理翻页键自动随动。"), "KFB_AUTO_ROTATE", ONOFF_L, ONOFF_V, "0");
                hostChoice(list, host, L.s("Swap page keys", "翻页键功能互换"), L.s("Swap the previous / next page functions of the two page keys; takes effect at once and follows screen rotation.", "对调上下两个实体翻页键的上一页 / 下一页功能，立即生效且随屏幕旋转同步调整。"), "PAGE_KEYS_SWAP", ONOFF_L, ONOFF_V, "0");
                hostChoice(list, host, L.s("Next page key long press", "下一页键长按"), L.s("Long press the next page key to trigger a shortcut.", "长按实体下一页键触发快捷功能。"), "KEY_NEXT_LONG", BlocksSettings.KEYLONG_L, BlocksSettings.KEYLONG_V, "clear");
                hostChoice(list, host, L.s("Previous page key long press", "上一页键长按"), L.s("Long press the previous page key to trigger a shortcut.", "长按实体上一页键触发快捷功能。"), "KEY_PREV_LONG", BlocksSettings.KEYLONG_L, BlocksSettings.KEYLONG_V, "back");
                hostChoice(list, host, L.s("Page key long press duration", "翻页键长按时长"), L.s("Holding a page key longer than this triggers the long-press function.", "按住翻页键超过此时长即触发长按功能。"), "KEY_LONG_MS", BlocksSettings.KEYLONG_MS_L, BlocksSettings.KEYLONG_MS_V, "500");
            }
            section(list, L.s("Individual gestures (each can be turned off separately, takes effect at once)", "单个手势（每个都能单独关，立即生效）"));
            // Swipe up from the bottom is now fixed to "go home" (hard-coded in vinput, via ctl/act.home); no switch / action choice any more.
            hostChoice(list, host, L.s("Split bottom edge in three", "底边分三段"), L.s("On: swiping up from the left, middle or right third of the bottom edge does the three items below; swiping up and holding still does \"Swipe up and hold\". Off: swiping up anywhere on the bottom edge goes home.", "开：从最下边的左、中、右三分之一往上划分别做下面三项，往上划后停住不动做“上划停住”。关：整条底边上划都是回桌面。"),
                "G_EDGE_THIRDS", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, L.s("　Swipe up on left third", "　左段上划"), L.s("Default: current app's display settings (app optimization; opens the panel on the launcher).", "默认：当前应用的显示设置（应用优化；在桌面上打开面板）。"), "G_EB_L", ACT_L, ACT_V, "appopt");
            hostChoice(list, host, L.s("　Swipe up on middle third", "　中段上划"), L.s("Default: go to Home.", "默认：回到桌面。"), "G_EB_M", ACT_L, ACT_V, "home");
            hostChoice(list, host, L.s("　Swipe up on right third", "　右段上划"), L.s("Default: Back.", "默认：返回。"), "G_EB_R", ACT_L, ACT_V, "back");
            hostChoice(list, host, L.s("　Swipe up and hold", "　上划后停住"), L.s("Swipe up, keep the finger still for a moment, then release. Default: switch apps (recent tasks). With \"Do nothing\", the three thirds act as soon as the swipe reaches them, without waiting for release.", "往上划，手指停住不动一会儿再松开。默认：切换应用（最近任务）。选“不做操作”时三段一划到就生效，不用等松手。"), "G_EB_HOLD", ACT_L, ACT_V, "switch");
            hostChoice(list, host, L.s("　Hold duration", "　停住多久"), L.s("Holding still this long counts as \"Swipe up and hold\".", "停住不动这么久算“上划停住”。"), "G_EB_HOLD_MS", HOLD_MS_L, HOLD_MS_V, "500");
            hostChoice(list, host, L.s("Swipe down from the top: open panel", "从最上边往下划：打开面板"), L.s("Brightness, colour temperature, notifications, power off.", "亮度、色温、通知、关机。"), "G_EDGE_PANEL", ONOFF_L, ONOFF_V, "1");
            if (!bs) {
                hostChoice(list, host, L.s("Slide on left/right edge: brightness / colour temperature", "左右边缘上下滑：亮度 / 色温"), L.s("The side near the page keys adjusts brightness, the other side colour temperature (up/down follows rotation; tapping the edge still turns pages).", "靠近实体翻页键一侧调亮度，另一侧调色温（旋转后上下方向自动随动，轻点边缘仍可正常翻页）。"), "G_EDGE_LIGHT", ONOFF_L, ONOFF_V, "1");
                hostChoice(list, host, L.s("　Swap edge brightness / colour temperature", "　边缘调光 / 色温互换"), L.s("Off: key side adjusts brightness, other side colour temperature; On: key side adjusts colour temperature, other side brightness.", "关闭：按键侧调亮度、另一侧调色温；开启：按键侧调色温、另一侧调亮度。"), "G_EDGE_LIGHT_SWAP", ONOFF_L, ONOFF_V, "0");
            }
            hostChoice(list, host, L.s("Two-finger tap: clear ghosting", "两根手指轻点：清除残影"), L.s("One full-screen refresh.", "整屏刷新一次。"), "G_TWO_TAP", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, L.s("Two-finger swipe left/right: back", "两根手指左右滑：返回"), L.s("Same as the Back key.", "相当于返回键。"), "G_TWO_BACK", ONOFF_L, ONOFF_V, "1");
            hostChoice(list, host, L.s("Edge swipe sensitivity", "边缘滑动灵敏度"), L.s("Swipe up from the bottom edge (home), down from the top edge (panel). High: starting near the edge and a short swipe count; Low: must start right at the edge and swipe further, fewer accidental triggers.", "从屏幕底边上划（回桌面）、顶边下划（开面板）。高：靠近边缘一点、滑一小段就算；低：必须贴着边、滑得更长，不容易误触。"), "G_EDGE_SENS",
                L.a(new String[] { "Low", "Standard", "High" }, new String[] { "低", "标准", "高" }), new String[] { "0", "1", "2" }, "1");
            hostChoice(list, host, L.s("Two-finger slide up/down: brightness / colour temperature", "两根手指上下滑：亮度 / 色温"), L.s("Left half adjusts brightness, right half colour temperature.", "左半屏调亮度，右半屏调色温。"), "G_TWO_SLIDE", ONOFF_L, ONOFF_V, "1");
            section(list, L.s("Corner long press", "四角长按"));
            hostChoice(list, host, L.s("Top-left long press", "左上角长按"), L.s("Hold the top-left corner of the screen for about 2 s.", "在屏幕左上角按住约 2 秒。"), "G_TL", ACT_L, ACT_V, "none");
            hostChoice(list, host, L.s("Top-right long press", "右上角长按"), L.s("Hold the top-right corner of the screen for about 2 s.", "在屏幕右上角按住约 2 秒。"), "G_TR", ACT_L, ACT_V, "none");
            hostChoice(list, host, L.s("Bottom-left long press", "左下角长按"), L.s("Hold the bottom-left corner of the screen for about 2 s.", "在屏幕左下角按住约 2 秒。"), "G_BL", ACT_L, ACT_V, "kindle");
            hostChoice(list, host, L.s("Bottom-right long press", "右下角长按"), L.s("Hold the bottom-right corner of the screen for about 2 s.", "在屏幕右下角按住约 2 秒。"), "G_BR", ACT_L, ACT_V, "none");
            break;
        case 3:
            section(list, L.s("App grid", "应用网格"));
            localChoice(list, L.s("Apps per row", "每行应用数"), L.s("More columns means smaller icons.", "列越多图标越小。"), "cols", L.a(new String[] { "2", "3", "4", "5" }, new String[] { "2 个", "3 个", "4 个", "5 个" }), 2, 3);
            localChoice(list, L.s("App sorting", "应用排序"), L.s("Recently used: just-used first; Least recently used: long-unopened first; Name (pinyin); Package name; Recently installed: newest first.", "最近使用：刚用过的在前；最久未用：很久没打开的在前；名称拼音；包名字母；最近安装：新装的在前。"), "sort", SORTS, 0, 0);
            section(list, L.s("Wallpaper and icons", "壁纸与图标"));
            final boolean hasWall = Theme.hasWallpaper();
            action(list, L.s("Launcher wallpaper", "桌面壁纸"), (hasWall ? L.s("Current: set. ", "当前：已设置。") : L.s("Current: no wallpaper (white). ", "当前：没有壁纸（白底）。"))
                + L.s("Choose an image from VeraDroid/wallpaper, Pictures, Download in internal storage or Kobo's documents; it can also be uploaded on the \"Theme\" page of the Transfer web page. Converted to greyscale and shown only on Home (the \"Home\" tab in block style).", "从内部存储的 VeraDroid/wallpaper、Pictures、Download 或 Kobo 的 documents 里选一张图；传书网页的“主题”页也能上传。转成灰度，只在主页（方块风格是“首页”标签）显示。"),
                L.s("Choose", "选择"), new View.OnClickListener() {
                @Override public void onClick(View v) { pickWallpaper(); }
            });
            if (hasWall) {
                localChoice(list, L.s("Wallpaper layout", "壁纸铺法"), L.s("Fill: enlarged to cover the screen, excess cropped; Fit: the whole image is visible, empty space left white; Original size: not scaled, centred.", "铺满：放大到盖满屏幕，多出来的裁掉；完整显示：整张图都看得到，空出来的地方留白；原大小：不缩放，放在正中间。"), "wallmode", WALLMODE_L, 0, 0);
                localChoice(list, L.s("Wallpaper shade", "壁纸深浅"), L.s("20% is lightest with the clearest text; Original is darkest.", "20% 最淡，文字最清楚；原图最深。"), "wallpaperdim", DIM_L, 0, 2);
                localChoice(list, L.s("Card cover (block style)", "卡片遮盖（方块风格）"), L.s("How cards cover the wallpaper on the block-style home page. Solid white cards: white paper inside cards, clearest text, wallpaper shows only between cards; Translucent, Clear: a little wallpaper shows through the cards too.", "方块风格的首页上，卡片怎么盖住壁纸。实心白卡片：卡片里是白纸，文字最清楚，壁纸只在卡片之间露出来；半透明、通透：卡片里也透出一点壁纸。"), Blocks.WALLCARD_KEY, Blocks.WALLCARD_L, 0, 0);
                action(list, L.s("No wallpaper", "不用壁纸"), L.s("Back to white. The image file is not deleted.", "回到白底。图片文件不会被删掉。"), L.s("Remove", "去掉"), new View.OnClickListener() {
                    // Ask first: this button is in the middle of the settings page, and one accidental tap while paging / tapping the next row removed the wallpaper (measured on a test device)
                    @Override public void onClick(View v) { confirm(L.s("Remove wallpaper?", "不用壁纸？"), L.s("Home goes back to white. The image file is not deleted; you can choose it again under \"Launcher wallpaper\".", "主页回到白底。图片文件不会被删掉，之后可以在“桌面壁纸”里重新选。"), new Runnable() {
                        @Override public void run() { Theme.clearWallpaper(); themeVer = Theme.version(); wallApplied = ""; showSettings(); } }); }
                });
            }
            localChoice(list, L.s("Icon style", "图标样式"), L.s("Original: the app's own icon; B&W outlined: converted to greyscale with a black rounded frame, for a tidier launcher. Long press an app to change its icon.", "原样：应用自己的图标；黑白描框：转成灰度，外面加一圈黑色圆角框，桌面更整齐。单个应用的图标可以长按它换。"), "iconstyle", ICONSTYLE_L, 0, 0);
            section(list, L.s("Appearance", "外观"));
            if (!bs) {
                String devName = prefs.getString("name", "Colorful You");
                if (devName.length() == 0) devName = "Colorful You";
                action(list, L.s("Reader name", "阅读器名称"), L.s("Shown at the top left of the launcher instead of the default VeraDroid. Current: ", "显示在桌面左上角，替换默认的 VeraDroid。当前：") + devName + L.s(".", "。"), L.s("Change", "修改"), new View.OnClickListener() {
                    @Override public void onClick(View v) { titleDialog(); }
                });
                localSwitch(list, L.s("Small English captions", "英文小字"), L.s("The small English line above each Chinese heading in block style (CONTINUE, THIS WEEK…).", "方块风格里每个中文标题上面那行小号英文（CONTINUE、THIS WEEK…）。"), Blocks.CAPS_KEY, true);
            }
            localSwitch(list, L.s("Library", "书库"), L.s("The \"Library\" tab at the bottom of Home and the search box at the top. Turn it off if you only open apps: the library page is no longer shown, the book index is not read and book folders are not scanned.", "主页底部的“书库”标签和顶上的搜索框。只用来开应用的话可以关掉：书库页不再显示，也不再读书的索引、不扫描书的文件夹。"), "library", true);
            if (!bs) localSwitch(list, L.s("12-hour clock", "12 小时制"), L.s("Show the time as AM / PM. Default is 24-hour.", "时间显示成 上午 / 下午 几点。默认 24 小时制。"), "clock12", false);
            if (!bs) localSwitch(list, L.s("One-hand mode", "单手模式"), L.s("Moves Home's top bar and apps to the lower half of the screen, with a large \"Pull-down panel\" button above.", "主页的顶栏和应用挪到下半屏，上面多一个大的“下拉面板”按钮。"), OneHand.KEY, false);
            localSwitch(list, L.s("Status bar", "状态栏"), L.s("Shows time and battery at the top of other apps; tap it to open the pull-down panel. The launcher has its own top bar, so it is not shown there.", "在别的应用顶部显示时间和电量，点它打开下拉面板。桌面自己已经有顶栏，所以桌面不重复显示。"), "statusbar", true);
            if (!bs) {
                section(list, L.s("Pull-down panel", "下拉面板"));
                action(list, L.s("Panel name", "面板名称"), L.s("Name shown at the top of the pull-down panel, e.g. \"Alex's Kobo\". Current: ", "下拉面板顶部显示的名字，比如“某某的 Kobo”。当前：") + (prefs.getString("panelname", "").length() == 0 ? L.s("(not shown)", "（不显示）") : prefs.getString("panelname", "")) + L.s(".", "。"), L.s("Change", "修改"), new View.OnClickListener() {
                    @Override public void onClick(View v) { textDialog(L.s("Panel name", "面板名称"), L.s("Up to 16 characters; leave empty to hide it.", "最多 16 个字；留空就不显示。"), "panelname", "", 16); }
                });
                action(list, L.s("Panel quick buttons", "面板快捷按钮"), L.s("Which round toggles appear in the top row of the pull-down panel, and in what order. Currently ", "下拉面板最上面一排圆形开关放哪几个、什么顺序。当前 ") + prefs.getString("quick", Panel.QUICK_DEFAULT).split(",").length + L.s(".", " 个。"), L.s("Choose", "选择"), new View.OnClickListener() {
                    @Override public void onClick(View v) { quickDialog(); }
                });
            }
            section(list, L.s("Input", "输入"));
            action(list, L.s("Input method", "输入法"), L.s("Enable and switch to the Vera keyboard: Chinese pinyin, English, word suggestions. Tap here once after installing it; afterwards it pops up automatically when you tap an input field.", "启用并切换到 Vera 输入法：中文拼音、英文、候选词。安装好输入法后点这里一次即可；以后点输入框会自动弹出。"), L.s("Enable", "启用"), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { pm.getPackageInfo("com.veradroid.ime", 0); }
                    catch (Exception e) { say(L.s("Vera keyboard (VeraIME.apk) is not installed yet", "还没安装 Vera 输入法（VeraIME.apk）")); return; }
                    Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_INPUT_METHODS,
                        "com.veradroid.ime/.VeraImeService");
                    Settings.Secure.putString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD,
                        "com.veradroid.ime/.VeraImeService");
                    InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (im != null) im.showInputMethodPicker();
                    say(L.s("Vera keyboard enabled; try tapping an input field", "已启用 Vera 输入法；点输入框试试"));
                }
            });
            break;
        case 4:
            buildTransfer(list);
            break;
        case 5: {
            boolean kobo = HostLink.isKobo();
            if (!kobo) {
                section(list, L.s("Backup", "备份"));
                action(list, L.s("Backup before update", "更新前备份"), BackupActivity.desc(), L.s("Choose", "选择"), new View.OnClickListener() {
                    @Override public void onClick(View v) { BackupActivity.choose(HomeActivity.this, new Runnable() { @Override public void run() { showSettings(); } }); }
                });
                action(list, L.s("Backed-up data", "已备份的数据"), L.s("Pre-update backups are kept on the Kobo: how much space they take and when they were made; delete the ones you don't need.", "更新前的备份放在 Kobo 上，占多少地方、哪天做的；不要的可以删掉。"), L.s("View", "查看"), new View.OnClickListener() {
                    @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, BackupActivity.class)); }
                });
            }
            if (!bs) {
                section(list, L.s("Device", "设备"));
                localChoice(list, L.s("Background apps kept", "后台保留应用"), L.s("At most this many of your own apps stay in the background besides the foreground one; extra ones (least recently used) are stopped 3 s after switching apps, to save memory. Apps set to Long press → Keep in background don't count.", "前台以外最多留几个自己装的应用在后台，多出来的（最久没用的）在换应用 3 秒后停掉，省内存。应用长按 → 保持后台 的不算。"),
                    Cleaner.LIMIT_KEY, Cleaner.LIMIT_L, 0, Cleaner.defaultLimit());
                if (kobo) {
                    hostChoice(list, host, L.s("Front light auto-off when idle", "无操作自动息灯"), L.s("A front light timeout separate from device sleep: after a long time without input the front light turns off to save power, and comes back at the previous brightness instantly on touch or a page key.", "独立于整机休眠的前光超时：长时间未操作先熄灭前光省电，触摸或按翻页键瞬间自动恢复原亮度。"), "FL_TIMEOUT", BlocksSettings.FLTO_L, BlocksSettings.FLTO_V, "0");
                    hostChoice(list, host, L.s("CPU cap while reading idle", "阅读静止期 CPU 限频"), L.s("After no input for the set time, the CPU maximum frequency is gently capped at 792 MHz; full speed returns instantly on touch or a page key.", "无输入超过设定时间后自动将 CPU 最高频柔和限制在 792 MHz，触屏或按翻页键瞬间恢复满频。"), "IDLE_CAP_MS", BlocksSettings.IDLECAP_L, BlocksSettings.IDLECAP_V, "10000");
                }
                if (!kobo) {
                    hostChoice(list, host, L.s("Ask when USB is plugged in", "插上 USB 线时询问"), L.s("When a data cable is plugged in while Android is in the foreground: ask whether to switch to USB transfer (return to Kobo so the computer sees the Kobo drive). ", "Android 在前台时插上数据线：问要不要切到 USB 传输（退回 Kobo，电脑上就能看到 Kobo 盘）。")
                        + L.s("If you only charge with a charger and don't want to be asked, choose \"Don't ask\".", "只用充电器充电、不想被问就选“不询问”。"), "USB_ASK", L.a(new String[] { "Ask", "Don't ask" }, new String[] { "询问", "不询问" }), new String[] { "1", "0" }, "1");
                    hostChoice(list, host, L.s("How to return to Kobo", "回到 Kobo 的方式"), L.s("Suspend: the system pauses in the background and comes back to the current screen in a few seconds, but Kobo has a bit less free memory. Shut down: the system exits completely and all memory goes back to Kobo.", "挂起：系统暂停在后台，再打开几秒就回到现在的界面，但 Kobo 可用内存会少一些。关闭：系统完全退出，内存全部还给 Kobo。"), "RETURN_MODE", RETURN_L, RETURN_V, "freeze");
                }
                action(list, L.s("System & performance", "系统与性能"), kobo
                        ? L.s("Low-memory mode, app precompilation (progress and \"Optimize all\").", "小内存模式、应用预编译（进度和“全部优化”）。")
                        : L.s("Wi-Fi power saving, low-memory mode, what to do with the Kobo UI, app precompilation (progress and \"Optimize all\").", "Wi-Fi 省电、小内存模式、Kobo 界面怎么处置、应用预编译（进度和“全部优化”）。"), L.s("Open", "打开"), new View.OnClickListener() {
                    @Override public void onClick(View v) { HostSettingsActivity.open(HomeActivity.this, "system"); }
                });
                action(list, L.s("Screensaver", "屏保"), L.s("Which image to show during sleep: rotate randomly, or always one of them.", "休眠时显示哪张图：随机轮换，或固定其中一张。"), L.s("Choose", "选择"), new View.OnClickListener() {
                    @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, ScreensaverActivity.class)); }
                });
                action(list, L.s("Storage", "存储空间"), L.s("How big Android's space is and how much is used; it can be resized and grows automatically when nearly full.", "Android 用的空间有多大、用了多少；可以调大调小，快满时自动扩大。"), L.s("View", "查看"), new View.OnClickListener() {
                    @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StorageActivity.class)); }
                });
                action(list, L.s("Usage statistics", "使用统计"), L.s("Battery and reading time are recorded on this device and never uploaded.", "本机记录电量和阅读时长，不上传。"), L.s("View", "查看"), new View.OnClickListener() {
                    @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, StatsActivity.class)); }
                });
                action(list, L.s("Restart system", "重启系统"), L.s("Restarts only the system; back to the launcher in about 20 s, without the Kobo UI appearing. Try it when apps are stuck or behaving oddly.", "只重启系统，大约 20 秒后回到桌面，Kobo 界面不会出来。应用卡住、反应异常时可以试试。"), L.s("Restart", "重启"), new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        confirm(L.s("Restart the system?", "重启系统？"), L.s("Running apps will be closed.", "正在运行的应用会被关闭。"), new Runnable() { @Override public void run() { HostLink.cmd("restart"); } });
                    }
                });
            }
            section(list, L.s("Logs", "日志"));
            action(list, L.s("Save full system log", "保存完整系统日志"), L.s("Saves Kobo dmesg, all Android logcat buffers, all dumpsys, getprop, settings, network, process and mount info to Diagnostics. The logs may contain URLs and book titles you have opened.", "保存 Kobo dmesg、Android 全部 logcat buffer、所有 dumpsys、getprop、settings、网络、进程和挂载信息到 Diagnostics。日志里可能有打开过的网址和书名。"), L.s("Save", "保存"), new View.OnClickListener() {
                @Override public void onClick(View v) { HostLink.cmd("diag"); ((TextView) v).setText(L.s("Saved", "已保存")); }
            });
            section(list, L.s("Reset and uninstall", "恢复与卸载"));
            action(list, L.s("Reset to defaults", "恢复默认设置"), L.s("Display, gesture, system and launcher settings return to their defaults. Installed apps and data are not affected.", "显示、手势、系统和桌面设置回到默认值。已安装的应用和数据不受影响。"), L.s("Reset", "恢复"), new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirm(L.s("Reset to defaults?", "恢复默认设置？"), L.s("Display, gesture, system and launcher settings will all return to their defaults.", "显示、手势、系统和桌面设置都会回到默认值。"), new Runnable() { @Override public void run() {
                        prefs.edit().remove("cols").remove("sort").remove("size").remove("flashui").remove("iconstyle").remove("wallmode").remove("navmode").commit();
                        NavBarService.apply(HomeActivity.this);   // navigation goes back to "Gestures": gestures are turned back on below, so the key bar must not stay
                        // No hard-coded values: KEY=default makes the host delete the user's value and fall back to the host default (incl. model defaults, e.g. dithering off and REAGL 50% on PW5).
                        // Previously fixed values like KFB_DITHER=3 were written here, overriding the PW5 model defaults again.
                        StringBuilder r = new StringBuilder();
                        for (String k : RESET_KEYS) r.append(k).append("=default\n");
                        HostLink.settings(r.toString());
                        handler.postDelayed(new Runnable() { @Override public void run() { showSettings(); changed(); } }, 1200);
                    } });
                }
            });
            if (!kobo) {
                action(list, L.s("Uninstall VeraDroid", "卸载 VeraDroid"), L.s("Exits Android and deletes the VeraDroid system and Android data; Books, books and the binding token are kept. It must be reinstalled to be used again.", "退出 Android，删除 VeraDroid 系统和 Android 数据；Books、书和绑定 token 保留。需要重新安装才能使用。"), L.s("Uninstall", "卸载"), new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        confirm(L.s("Uninstall VeraDroid?", "卸载 VeraDroid？"), L.s("Android will exit and the system/Android app data will be deleted. Books and the binding token are kept.", "会退出 Android 并删除系统/Android 应用数据。Books 和绑定 token 保留。"), new Runnable() {
                            @Override public void run() { say(L.s("Uninstalling…", "正在卸载…")); HostLink.cmd("uninstall"); }
                        });
                    }
                });
            }
            break;
        }
        default:
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            String ver = "0.0";
            try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
            info(list, "VeraDroid " + ver, L.s("Original author: ajie · wenjin.jp", "原作者：ajie · wenjin.jp")
                + "\n" + L.s("Kobo port & optimization: Scokyfei", "kobo系统移植优化 : Scokyfei")
                + "\nAndroid " + Build.VERSION.RELEASE + " · " + Build.MODEL
                + "\n" + L.s("Memory ", "内存 ") + (mi.totalMem / (1024 * 1024)) + L.s(" MB, free ", " MB，可用 ") + (mi.availMem / (1024 * 1024)) + " MB"
                + "\n\n" + L.s("Open-source font: LXGW WenKai (SIL OFL 1.1)", "开源字体：霞鹜文楷（SIL OFL 1.1）"));
        }
    }

    /** A row in the category list: icon, name, a one-line description and a › on the right; the whole row is tappable. */
    private void category(LinearLayout list, final int idx, String name, String hint) {
        if (bs) {
            bAdd(list, Blocks.navRow(this, name, hint, new View.OnClickListener() { @Override public void onClick(View v) { if (blocks != null) blocks.openCat(idx); } }));
            return;
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(4), dp(18), 0, dp(18));
        r.addView(new Icons.IconView(this, CAT_ICON[idx]), new LinearLayout.LayoutParams(dp(30), dp(30)));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), 0, dp(8), 0);
        col.addView(text(name, 20, true));
        TextView h = text(hint, 14, false);
        h.setSingleLine(true);
        h.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(h);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(new Icons.IconView(this, Icons.Kind.CHEV_R), new LinearLayout.LayoutParams(dp(22), dp(22)));
        r.setClickable(true);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { tab = idx; showSettings(); changed(); }
        });
        Ui.fast(r);
        list.addView(r);
        list.addView(Ui.rule(this, 1, Color.BLACK));
    }

    /** Menu at the top right of the settings page (like the three-dot menu in Kobo settings: update, device info, restart). */
    private void settingsMenu() {
        new VeraDialog.Builder(this).items(L.a(new String[] { "Device info", "Restart system", "Back to Kobo", "Power off…" }, new String[] { "设备信息", "重启系统", "回到 Kobo", "关机…" }), new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                switch (which) {
                case 0: tab = CAT_ABOUT; showSettings(); changed(); break;
                case 1: confirm(L.s("Restart the system?", "重启系统？"), L.s("Running apps will be closed.", "正在运行的应用会被关闭。"), new Runnable() { @Override public void run() { HostLink.cmd("restart"); } }); break;
                case 2: HostLink.cmd("exit"); break;
                default: powerMenu(); break;
                }
            }
        }).show();
    }

    // ------------------------------------------------------------------ wireless transfer tab

    private TextView xferInfo;
    private final Runnable xferTick = new Runnable() {
        @Override public void run() {
            if (!resumed || !inSettings || tab != CAT_XFER || xferInfo == null) return;
            HostLink.cmd("status");
            handler.postDelayed(new Runnable() { @Override public void run() { updateTransferInfo(); } }, 600);
            handler.postDelayed(this, 4000);
        }
    };

    void updateTransferInfo() {
        if (xferInfo == null) return;
        Transfer t = Transfer.get(this);
        StringBuilder sb = new StringBuilder();
        if (t.running()) {
            Map<String, String> st = HostLink.kv(HostLink.CTL + "status");
            String ip = st.get("lanip");
            sb.append(ip == null || ip.length() == 0 ? L.s("Getting address… (if it stays like this, connect the Kobo to Wi-Fi first)", "正在获取地址…（一直这样的话，请先把 Kobo 连上 Wi-Fi）") : "http://" + ip + ":" + t.port());
            sb.append("\nPIN  ").append(t.pin());
            String work = t.statusText();
            if (work.length() > 0) sb.append("\n\n").append(work.trim());
            else if (t.received() > 0) sb.append("\n\n").append(L.s("Received ", "已收到 ")).append(t.received()).append(L.s(" files", " 个文件"));
        } else {
            sb.append(L.s("Off", "已关闭"));
        }
        if (!sb.toString().equals(String.valueOf(xferInfo.getText()))) xferInfo.setText(sb.toString());
    }

    private void buildTransfer(LinearLayout list) {
        final Transfer t = Transfer.get(this);
        LinearLayout r = row(list, L.s("Wireless transfer", "无线传输"), L.s("Connect your phone and the Kobo to the same Wi-Fi, open the address below in the phone's browser and enter the PIN to upload books and APKs (APKs install automatically); you can also paste a direct http(s) link to download.", "手机和 Kobo 连同一个 Wi-Fi，在手机浏览器打开下面的地址，输入 PIN，就能上传书和 APK（APK 会自动安装），也能粘贴 http(s) 直链下载。"));
        Icons.Toggle.Listener xl = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                if (on) {
                    t.setIdleMinutes(prefs.getInt("xfer_idle", 30));
                    if (!t.start()) say(L.s("Can't start the transfer service: ", "打不开传输服务：") + t.lastError());
                } else t.stop();
                HostLink.cmd("status");
                handler.postDelayed(new Runnable() { @Override public void run() { showSettings(); } }, 900);
            }
        };
        ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, t.running(), xl) : new Icons.Toggle(this, t.running(), xl));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(10));
        box.setBackground(Ui.frame(this, false));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        xferInfo = bs ? Ui.text(this, "", 20, true) : text("", 22, true);
        box.addView(xferInfo);
        if (bs) { box.setBackground(null); box.setPadding(dp(12), dp(10), dp(12), dp(10)); bAdd(list, box); }
        else {
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(8); bp.bottomMargin = dp(8);
            list.addView(box, bp);
            list.addView(Ui.rule(this, 1, Color.BLACK));
        }

        LinearLayout ri = row(list, L.s("Auto turn off", "自动关闭"), L.s("Turns off automatically after this long unused; saves power and is safer.", "没人用满这么久就自动关掉，省电也更安全。"));
        final String[] idleL = L.a(new String[] { "15 min", "30 min", "1 h" }, new String[] { "15 分钟", "30 分钟", "1 小时" });
        final int[] idleV = { 15, 30, 60 };
        int cur = 1;
        for (int i = 0; i < idleV.length; i++) if (idleV[i] == prefs.getInt("xfer_idle", 30)) cur = i;
        if (bs) {
            ((LinearLayout) ri.getTag()).addView(bStepper(idleL, cur, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { prefs.edit().putInt("xfer_idle", idleV[i]).commit(); t.setIdleMinutes(idleV[i]); }
            }));
        } else {
        final int[] at = { cur };
        final ValueButton vb = valueButton(idleL[cur], null);
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                at[0] = (at[0] + 1) % idleV.length;
                vb.setText(idleL[at[0]]);
                prefs.edit().putInt("xfer_idle", idleV[at[0]]).commit();
                t.setIdleMinutes(idleV[at[0]]);
            }
        });
        ((LinearLayout) ri.getTag()).addView(vb);
        }

        updateTransferInfo();
        action(list, L.s("Transfer page", "传书页面"), L.s("A separate page showing the address and PIN in larger text, easy to type on your phone.", "单独一页显示地址和 PIN，字更大，方便照着在手机上输入。"), L.s("Open", "打开"), new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(HomeActivity.this, TransferActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); }
        });
        if (!HostLink.isKobo()) {
            // Wireless debugging (adb): needs kernel IPv6 support; hidden because the Kobo 4.1.15 kernel has IPv6 disabled
            LinearLayout ra = row(list, L.s("Wireless debugging (adb)", "无线调试 (adb)"), AdbWifi.DESC);
            Icons.Toggle.Listener al = new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) {
                    AdbWifi.set(HomeActivity.this, on, 30, new Runnable() { @Override public void run() { showSettings(); } });
                }
            };
            ((LinearLayout) ra.getTag()).addView(bs ? new Blocks.Switch(this, AdbWifi.on(), al) : new Icons.Toggle(this, AdbWifi.on(), al));
        }
    }

    /** Language / 语言: always shown in both languages so it can be found whichever one is active. */
    private void langRow(LinearLayout list) {
        final String[] codes = { L.EN, L.ZH };
        final String[] labels = { L.name(L.EN), L.name(L.ZH) };
        final int cur = L.zh() ? 1 : 0;
        LinearLayout r = row(list, "Language / 语言",
            L.s("Language of the launcher, settings and Kobo-side messages. VeraHome restarts to apply it.",
                "桌面、设置和 Kobo 侧提示的语言。切换后桌面会重新启动。"));
        if (bs) {
            ((LinearLayout) r.getTag()).addView(bStepper(labels, cur, new Blocks.Stepper.Listener() {
                @Override public void onStep(int next) { L.set(HomeActivity.this, codes[next]); }
            }));
            return;
        }
        ((LinearLayout) r.getTag()).addView(valueButton(labels[cur], new View.OnClickListener() {
            @Override public void onClick(View v) { L.set(HomeActivity.this, codes[(cur + 1) % codes.length]); }
        }));
    }

    private LinearLayout row(LinearLayout list, String title, String desc) {
        if (bs) return bRow(list, title, desc);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(12), 0, dp(12));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(text(title, 20, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setTag(top);
        r.addView(top);
        if (desc != null && desc.length() > 0) {
            TextView d = text(desc, 14, false);
            d.setTextColor(Color.BLACK);
            d.setPadding(0, dp(4), dp(8), 0);
            d.setMaxLines(3);   // description text is no longer cut to one line
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(d);
        }
        list.addView(r);
        list.addView(Ui.rule(this, 1, Color.BLACK));
        return r;
    }

    /** A list of gestures, each with a small line icon in front. */
    private void gestureRow(LinearLayout list, String title, Icons.Kind[] kinds, String[] texts) {
        LinearLayout r = row(list, title, null);
        for (int i = 0; i < texts.length; i++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(6), 0, dp(6));
            line.addView(new Icons.IconView(this, kinds[i]), new LinearLayout.LayoutParams(dp(30), dp(30)));
            TextView t = text(texts[i], 16, false);
            t.setPadding(dp(14), 0, 0, 0);
            line.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(line);
        }
    }

    private void info(LinearLayout list, String title, String body) {
        if (bs) {
            LinearLayout c = new LinearLayout(this);
            c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(12), dp(10), dp(12), dp(10));
            c.addView(Ui.text(this, title, 20, true));
            TextView d = Ui.text(this, body, 15, false);
            d.setPadding(0, dp(6), 0, 0);
            c.addView(d);
            bAdd(list, c);
            return;
        }
        LinearLayout r = row(list, title, null);
        TextView d = text(body, 16, false);
        d.setPadding(0, dp(6), 0, 0);
        r.addView(d);
    }

    private void action(LinearLayout list, String title, String desc, String label, View.OnClickListener l) {
        LinearLayout r = row(list, title, desc);
        ((LinearLayout) r.getTag()).addView(bs ? Blocks.button(this, label, false, l) : button(label, l));
    }

    /** A choice kept in this app: tap the value for the next one; the page is drawn again so everything follows at once. */
    private void localChoice(LinearLayout list, String title, String desc, final String key, final String[] labels, final int offset, int def) {
        LinearLayout r = row(list, title, desc);
        int cur = Math.max(0, Math.min(labels.length - 1, prefs.getInt(key, def) - offset));
        if (bs) {
            ((LinearLayout) r.getTag()).addView(bStepper(labels, cur, new Blocks.Stepper.Listener() {
                @Override public void onStep(int next) { localPicked(key, next + offset); }
            }));
            return;
        }
        final ValueButton vb = valueButton(labels[cur], null);
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int c = Math.max(0, prefs.getInt(key, def(key)) - offset);
                int next = (c + 1) % labels.length;
                prefs.edit().putInt(key, next + offset).apply();
                // Only "Text and icon size" changes the page layout and needs a rebuild; others just change the button text,
                // instead of redrawing the whole page on every tap (a full-screen refresh on e-ink).
                if ("size".equals(key)) showSettings(); else vb.setText(labels[next]);
                // Wallpaper / icon look changed: prepare it in the background while still in settings, so home uses it directly
                if ("wallmode".equals(key) || "wallpaperdim".equals(key)) Theme.prepareAsync(HomeActivity.this, null);
                if ("iconstyle".equals(key) || "size".equals(key)) reload();
            }
        });
        ((LinearLayout) r.getTag()).addView(vb);
    }

    /** An option of this app was picked (block-style stepper): does the same as the classic tap-for-next. */
    private void localPicked(String key, int value) {
        prefs.edit().putInt(key, value).apply();
        if ("size".equals(key)) showSettings();
        if ("wallmode".equals(key) || "wallpaperdim".equals(key)) Theme.prepareAsync(HomeActivity.this, null);
        if ("iconstyle".equals(key) || "size".equals(key)) reload();
    }

    /** UI style: Classic (like Kobo) / Blocks (black-and-white block cards) / Colour (colour home page, default on colour models). */
    private void styleChoice(LinearLayout list) {
        LinearLayout r = row(list, L.s("UI style", "界面风格"), L.s("Colour: colour home page, accent colour that changes with the time, rounded cards. Blocks: the original black-and-white block UI. Classic: Home and Library like Kobo.", "色彩：彩色首页、随时间变色的强调色、圆角卡片。方块：原来的黑白方块界面。经典：照 Kobo 的主页和书库。"));
        final String[] keys = { "classic", "blocks", "color" };
        final String[] labels = L.a(new String[] { "Classic", "Blocks", "Colour" }, new String[] { "经典", "方块", "色彩" });
        String cur = Blocks.style(this);
        int idx = 2;
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(cur)) idx = i;
        if (bs) {
            ((LinearLayout) r.getTag()).addView(new Blocks.Stepper(this, labels, idx, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { setStyle(keys[i]); }
            }).wrap());
            return;
        }
        ((LinearLayout) r.getTag()).addView(valueButton(labels[idx], new View.OnClickListener() {
            @Override public void onClick(View v) {
                String cur = Blocks.style(HomeActivity.this);
                int i = 2;
                for (int k = 0; k < keys.length; k++) if (keys[k].equals(cur)) i = k;
                setStyle(keys[(i + 1) % keys.length]);
            }
        }));
    }

    private static final String[] NAV_L = L.a(new String[] { "Gestures", "Three buttons", "Buttons + gestures" }, new String[] { "手势", "三大金刚键", "按键 + 手势" });

    /** Navigation: gestures (default) / three buttons at the bottom (Back / Home / Recents) / both. */
    private void navModeChoice(LinearLayout list) {
        LinearLayout r = row(list, L.s("Navigation", "导航方式"), L.s("Gestures: swipe up from the bottom for back, swipe down from the top for the panel. Three buttons: Back / Home / Recents at the bottom of the screen; apps make room for this bar so nothing is covered.", "手势：从下往上划返回、从上往下划打开面板。三大金刚键：屏幕底部显示 返回 / 主页 / 多任务，应用的显示区域会让出这一条，不会被挡住。"));
        final int[] at = { Math.max(0, Math.min(2, prefs.getInt("navmode", 0))) };
        if (bs) {
            ((LinearLayout) r.getTag()).addView(bStepper(NAV_L, at[0], new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) {
                    prefs.edit().putInt("navmode", i).commit();
                    HostLink.settings("KFB_GESTURES=" + (i == 1 ? "0" : "1") + "\n");
                    NavBarService.apply(HomeActivity.this);
                }
            }));
            return;
        }
        final ValueButton vb = valueButton(NAV_L[at[0]], null);
        vb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                at[0] = (at[0] + 1) % NAV_L.length;
                prefs.edit().putInt("navmode", at[0]).commit();
                vb.setText(NAV_L[at[0]]);
                // Buttons only: turn off the other gestures (swipe up from the very bottom for back still works)
                HostLink.settings("KFB_GESTURES=" + (at[0] == 1 ? "0" : "1") + "\n");
                NavBarService.apply(HomeActivity.this);
            }
        });
        ((LinearLayout) r.getTag()).addView(vb);
    }

    private int def(String key) { return "cols".equals(key) ? 3 : "size".equals(key) ? 1 : Cleaner.LIMIT_KEY.equals(key) ? Cleaner.defaultLimit() : "wallpaperdim".equals(key) ? 2 : 0; }

    private void localSwitch(LinearLayout list, String title, String desc, final String key, boolean def) {
        LinearLayout r = row(list, title, desc);
        Icons.Toggle.Listener tl = new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) {
                prefs.edit().putBoolean(key, on).commit();
                if ("library".equals(key) && !on) {
                    // Library turned off: tear down the library page and stop listening; home is rebuilt with the new setting next time it shows (homeSig includes this switch)
                    if (libPage != null && libPage.root().getParent() != null) ((ViewGroup) libPage.root().getParent()).removeView(libPage.root());
                    libPage = null;
                    if (libReady) { Lib.removeListener(libListener); libReady = false; }
                    if (mainTab == TAB_LIB) mainTab = TAB_HOME;
                }
                if ("statusbar".equals(key)) {
                    if (on) StatusBarService.start(HomeActivity.this);
                    else { StatusBarService.setSuppressed(false); StatusBarService.stop(HomeActivity.this); }
                }
                if (Blocks.CAPS_KEY.equals(key) && blocks != null) { showSettings(); changed(); }   // small English captions: block pages must be rebuilt
            }
        };
        ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, prefs.getBoolean(key, def), tl) : new Icons.Toggle(this, prefs.getBoolean(key, def), tl));
    }

    /** A setting the host applies at once: tap the value for the next one. */
    private void hostChoice(LinearLayout list, Map<String, String> host, String title, String desc, final String key,
                            final String[] labels, final String[] values, String def) {
        LinearLayout r = row(list, title, desc);
        String cur = host.get(key);
        if (cur == null) cur = def;
        if (values == ONOFF_V) {
            Icons.Toggle.Listener tl = new Icons.Toggle.Listener() {
                @Override public void onToggle(boolean on) { if (!HostLink.settings(key + "=" + (on ? "1" : "0") + "\n")) say(L.s("Save failed", "保存失败")); }
            };
            ((LinearLayout) r.getTag()).addView(bs ? new Blocks.Switch(this, "1".equals(cur), tl) : new Icons.Toggle(this, "1".equals(cur), tl));
            return;
        }
        int idx = 0;
        for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) idx = i;
        if (bs) {
            ((LinearLayout) r.getTag()).addView(bStepper(labels, idx, new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { if (!HostLink.settings(key + "=" + values[i] + "\n")) say(L.s("Save failed", "保存失败")); }
            }));
            return;
        }
        final int[] at = { idx };
        final ValueButton b = valueButton(labels[idx], null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                at[0] = (at[0] + 1) % values.length;
                b.setText(labels[at[0]]);
                if (!HostLink.settings(key + "=" + values[at[0]] + "\n")) say(L.s("Save failed", "保存失败"));
            }
        });
        ((LinearLayout) r.getTag()).addView(b);
    }
}
