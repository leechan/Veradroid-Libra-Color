package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-app display settings; the host half is host/{pw6,k49,legacy}/boot/lib/appprof.sh (three identical copies).
 *
 * The host owns the settings: built-in recommendations (boot/appprofiles.conf) + the user's own ($SYS/settings.apps, next to settings.conf, untouched by upgrades);
 * the merged table is published at /dev/kfb/appprof ("package b|u|ub spec": b built-in, u user, ub user overriding built-in; spec "-" = all follow global).
 * The launcher only: tells the host when the foreground app changes ("fg package"), announces before opening an app ("fg" + the display bridge's LAUNCH), and passes on what the user changed ("appset").
 *
 * Old hosts have no /dev/kfb/appprof: fall back to the old way (the launcher stores appdisp_<package> itself and sends appdisp when opening the app).
 */
final class AppProf {
    private AppProf() { }

    static final String TABLE = HostLink.KFB + "appprof";
    /** How long at most the display bridge hides an app's solid-colour starting window on cold start (epd.c LAUNCH) */
    static final int LAUNCH_MS = 5000;

    /** The host understands per-app display settings (appprof.sh). */
    static boolean host() { return new File(TABLE).exists(); }

    /** Merged table: package (may end with * = prefix) → {source b|u, spec} */
    static Map<String, String[]> table() {
        Map<String, String[]> m = new LinkedHashMap<String, String[]>();
        try {
            BufferedReader r = new BufferedReader(new FileReader(TABLE));
            String line;
            while ((line = r.readLine()) != null) {
                String[] a = line.trim().split("\\s+");
                if (a.length >= 3) m.put(a[0], new String[] { a[1], a[2] });
            }
            r.close();
        } catch (Exception ignored) { }
        return m;
    }

    /** This app's current settings: {source b|u|"", spec ("" = follow global)}; user > built-in exact > built-in prefix (longest) */
    static String[] lookup(Map<String, String[]> t, String pkg) {
        String[] hit = t.get(pkg);
        if (hit == null) {
            int best = -1;
            for (Map.Entry<String, String[]> e : t.entrySet()) {
                String k = e.getKey();
                if (!k.endsWith("*")) continue;
                String pre = k.substring(0, k.length() - 1);
                if (pkg.startsWith(pre) && pre.length() > best) { best = pre.length(); hit = e.getValue(); }
            }
        }
        if (hit == null) return new String[] { "", "" };
        return new String[] { hit[0], "-".equals(hit[1]) ? "" : hit[1] };
    }

    /** Whether the built-in recommendations include this app (when the user sets everything to "Default" it must be saved as "-", otherwise the built-in one comes back) */
    static boolean builtin(Map<String, String[]> t, String pkg) {
        String[] b = t.get(pkg);
        if (b != null && b[0].indexOf('b') >= 0) return true;
        for (Map.Entry<String, String[]> e : t.entrySet()) {
            String k = e.getKey();
            if (k.endsWith("*") && e.getValue()[0].indexOf('b') >= 0 && pkg.startsWith(k.substring(0, k.length() - 1))) return true;
        }
        return false;
    }

    static Map<String, String> parse(String spec) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (spec == null) return m;
        for (String p : spec.split(";")) {
            int eq = p.indexOf('=');
            if (eq > 0) m.put(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
        }
        return m;
    }

    /** One-line description: Best greyscale · Full refresh every 6 pages · Fast scrolling */
    static String summary(String spec) {
        Map<String, String> m = parse(spec);
        List<String> l = new ArrayList<String>();
        String md = m.get("KFB_MODE");
        if (md != null) l.add("0".equals(md) ? L.s("Balanced", "均衡") : "1".equals(md) ? L.s("Best greyscale", "灰度最准") : "2".equals(md) ? L.s("Fastest", "最快") : L.s("Auto", "自动"));
        String f = m.get("KFB_FLASH");
        if (f != null) l.add("0".equals(f) ? L.s("No full refresh", "不全刷") : "1".equals(f) ? L.s("Full refresh every page", "每页全刷") : L.s("Full refresh every ", "每 ") + f + L.s(" pages", " 页全刷"));
        if (m.containsKey("KFB_CONTRAST")) l.add(L.s("Contrast ", "对比度 ") + m.get("KFB_CONTRAST"));
        String s = m.get("KFB_SCROLLDU");
        if (s != null) l.add("0".equals(s) ? L.s("Fast scrolling off", "快速滑动关") : L.s("Fast scrolling", "快速滑动"));
        String im = m.get("KFB_IMG");
        if (im != null) l.add("0".equals(im) ? L.s("Image greyscale off", "图片灰度关") : L.s("Image greyscale", "图片灰度"));
        if (m.containsKey("KFB_LIGHTF")) l.add(L.s("Light filter", "浅色过滤"));
        if (m.containsKey("KFB_DARKEN")) l.add(L.s("Darken", "深色加深"));
        if (m.containsKey("KFB_ANIM_MODE")) l.add("0".equals(m.get("KFB_ANIM_MODE")) ? L.s("No page-turn animation", "无翻页动画") : L.s("Page-turn animation", "翻页动画"));
        if (m.containsKey("KFB_ECLIPSE")) l.add("0".equals(m.get("KFB_ECLIPSE")) ? L.s("Night waveform off", "夜间波形关") : L.s("Night waveform", "夜间波形"));
        if (m.containsKey("KFB_DARKCRUSH")) l.add("0".equals(m.get("KFB_DARKCRUSH")) ? L.s("Dark crush off", "暗底压黑关") : L.s("Dark crush ", "暗底压黑 ") + m.get("KFB_DARKCRUSH"));
        if (m.containsKey("KFB_HEAVY_FLASH")) l.add("0".equals(m.get("KFB_HEAVY_FLASH")) ? L.s("Full refresh for large images off", "大图全刷关") : L.s("Full refresh for large images", "大图全刷"));
        if (m.containsKey("KFB_GCN") && !"0".equals(m.get("KFB_GCN"))) l.add(L.s("Clear screen every ", "每 ") + m.get("KFB_GCN") + L.s(" partial refreshes", " 次局刷清屏"));
        if ("1".equals(m.get("KFB_NEWWIN"))) l.add(L.s("Clear on window switch", "切窗清屏"));
        if (l.isEmpty()) return L.s("Follow global", "跟随全局");
        StringBuilder b = new StringBuilder();
        for (String x : l) { if (b.length() > 0) b.append(" · "); b.append(x); }
        return b.toString();
    }

    static void fg(String pkg) { HostLink.cmd("fg " + pkg); }

    /** The launcher itself is opening an app (icon tap / app switcher / host's ctl/app): switch the display parameters first, then let the display bridge hide the solid-colour starting window. */
    static void launching(String pkg) {
        if (!host()) return;
        HostLink.epd("LAUNCH " + LAUNCH_MS);
        fg(pkg);
        // Record which app the host is now configured for: if the task-stack notification is missed (or the app exits instantly), going home still sends "fg home" to restore the density
        // (this wasn't recorded before, so profPkg stayed "home", returning looked unchanged, and Duokan's density lingered for 30 s)
        HostService.profPkg = pkg;
        if (wantsDensity(pkg)) awaitHost(pkg);
    }

    /** The host wants to change the display density for this app (density.apps published by appprof.sh: packages with DENSITY in the built-in table, may end with *). Old hosts lack this file. */
    static boolean wantsDensity(String pkg) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(HostLink.KFB + "density.apps"));
            try {
                String k;
                while ((k = r.readLine()) != null) {
                    k = k.trim();
                    if (k.equals(pkg) || (k.endsWith("*") && pkg.startsWith(k.substring(0, k.length() - 1)))) return true;
                }
            } finally { r.close(); }
        } catch (Exception ignored) { }
        return false;
    }

    /**
     * Wait until the host has handled this "fg" (it writes the package name to density.fg) before startActivity: the system density is switched before the app's Activity is created,
     * otherwise the Activity is built at the old density and immediately rebuilt (Duokan cold start got an extra black frame and was 1–2 s slower, measured on PW6). Usually about 0.1 s, waits at most 0.5 s.
     */
    static void awaitHost(String pkg) {
        long end = android.os.SystemClock.uptimeMillis() + 500;
        File f = new File(HostLink.KFB + "density.fg");
        while (android.os.SystemClock.uptimeMillis() < end) {
            try {
                BufferedReader r = new BufferedReader(new FileReader(f));
                String v = r.readLine();
                r.close();
                if (v != null && v.trim().equals(pkg)) return;
            } catch (Exception ignored) { }
            android.os.SystemClock.sleep(10);
        }
    }

    /** spec: "" = delete the user's (back to built-in recommendation / global), "-" = all follow global, otherwise KEY=v;KEY=v */
    static void save(String pkg, String spec) { HostLink.cmd("appset " + pkg + "|" + spec); }

    /** appdisp_<package> stored in the prefs by old launcher versions: hand it to the host once, then delete it (the host's file survives upgrades and clearing the launcher's data) */
    static void migrate(Context c) {
        if (!host()) return;
        try {
            SharedPreferences p = Store.prefs(c, "home");
            SharedPreferences.Editor e = p.edit();
            int n = 0;
            for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
                String k = en.getKey();
                if (!k.startsWith("appdisp_")) continue;
                Object v = en.getValue();
                String spec = v == null ? "" : String.valueOf(v);
                if (spec.length() > 0) { save(k.substring(8), spec); n++; }
                e.remove(k);
            }
            if (n > 0 || p.getAll().size() > 0) e.commit();
            if (n > 0) android.util.Log.i("VeraHome", "appprof: moved " + n + " per-app display settings to the host");
        } catch (Throwable t) { android.util.Log.w("VeraHome", "appprof migrate: " + t); }
    }
}
