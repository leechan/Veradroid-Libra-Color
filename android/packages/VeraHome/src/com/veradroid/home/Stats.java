// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Small local usage ledger: battery samples and reading time/pages. */
final class Stats {
    private static final String P = "usage_stats";

    private Stats() { }

    private static SharedPreferences p(Context c) { return Store.prefs(c, P); }
    private static String day() { return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()); }

    static void sampleBattery(Context c) {
        int pct = -1; boolean charging = false;
        try {
            BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                charging = bm.isCharging();
            }
        } catch (Throwable ignored) { }
        sampleBattery(c, pct, charging);
    }

    static void sampleBattery(Context c, int pct, boolean charging) {
        if (pct < 0) return;
        if (pct > 100) pct = 100;
        SharedPreferences sp = p(c);
        String d = day();
        long now = System.currentTimeMillis();
        int start = sp.getInt("batt." + d + ".start", -1);
        long startTs = sp.getLong("batt." + d + ".startTs", 0);
        if (charging) {
            start = -1;
            startTs = 0;
        } else if (start < 0) {
            start = pct;
            startTs = now;
        }
        sp.edit()
          .putInt("batt." + d + ".start", start)
          .putLong("batt." + d + ".startTs", startTs)
          .putInt("batt." + d + ".last", pct)
          .putLong("batt." + d + ".lastTs", now)
          .putBoolean("batt." + d + ".charging", charging)
          .apply();
    }

    static String[] batteryLines(Context c) {
        int pct = -1; boolean charging = false;
        try {
            BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                charging = bm.isCharging();
            }
        } catch (Throwable ignored) { }
        sampleBattery(c, pct, charging);
        SharedPreferences sp = p(c);
        String d = day();
        int start = sp.getInt("batt." + d + ".start", -1);
        long startTs = sp.getLong("batt." + d + ".startTs", 0);
        int last = sp.getInt("batt." + d + ".last", pct);
        long lastTs = sp.getLong("batt." + d + ".lastTs", 0);
        String drain = L.s("No battery usage recorded today yet", "今天还没有耗电记录");
        String rate = L.s("Paused while plugged in", "插电时暂停统计");
        if (!charging && start >= 0 && last >= 0 && lastTs > startTs) {
            int used = Math.max(0, start - last);
            double hours = (lastTs - startTs) / 3600000.0;
            drain = L.s("Used today ", "今日耗电 ") + used + L.s("% (from ", "%（从 ") + start + L.s("% to ", "% 到 ") + last + L.s("%)", "%）");
            if (hours >= 0.15) rate = L.s("About ", "约 ") + String.format(Locale.US, "%.1f", used / hours) + L.s("% / h", "% / 小时");
        }
        return new String[] {
            pct >= 0 ? L.s("Battery now ", "当前电量 ") + pct + "%" : L.s("Battery level unknown", "当前电量未知"),
            charging ? L.s("Charging · usage tracking paused", "正在充电 · 耗电统计暂停") : L.s("In use", "使用中"),
        };
    }

    static void addReading(Context c, long ms, int pages) {
        if (ms <= 0 && pages <= 0) return;
        addAppReading(c, "builtin", ms, pages);
    }

    static void addAppReading(Context c, String pkg, long ms, int pages) {
        if (ms <= 0 && pages <= 0) return;
        long addMs = Math.max(0L, ms);
        int addPg = Math.max(0, pages);
        SharedPreferences sp = p(c);
        String d = day();
        SharedPreferences.Editor ed = sp.edit()
            .putLong("read." + d + ".ms", sp.getLong("read." + d + ".ms", 0) + addMs)
            .putInt("read." + d + ".pages", sp.getInt("read." + d + ".pages", 0) + addPg)
            .putLong("read.total.ms", sp.getLong("read.total.ms", 0) + addMs)
            .putInt("read.total.pages", sp.getInt("read.total.pages", 0) + addPg);
        if (pkg != null && pkg.length() > 0 && addMs > 0) {
            String ak = "read.app." + pkg + ".ms";
            ed.putLong(ak, sp.getLong(ak, 0) + addMs);
        }
        ed.apply();
    }

    /** Tracks the active foreground time of third-party reading apps (uses uptimeMillis to skip deep sleep automatically, and checks the host's sleep marker). */
    private static final String[] READER_APPS = {
        "com.tencent.weread.eink", "com.tencent.weread",
        "org.koreader.launcher", "org.koreader.launcher.fdroid",
        "com.duokan.reader", "com.duokan.einkreader",
        "com.dragon.read", "com.qidian.QDReader", "com.jjwxc.reader",
        "com.jd.app.reader", "com.jd.app.reader.pro", "com.gongzicp.loves",
        "com.chaozh.iReader", "com.chaozh.iReaderFree", "com.chaozh.iReader.dj",
        "com.flyersoft.moonreader", "com.flyersoft.moonreaderp",
        "io.legado.app.release", "io.legado.app", "io.legado.ink", "com.legado.app.eink.release", "com.gedoor.monkeybook",
        "com.amazon.kindle", "com.douban.book.reader", "com.netease.pris", "com.kmxs.reader", "com.shuqi.controller",
        "org.readera", "com.foobnix.pdf.reader", "com.foobnix.pro.pdf.reader", "com.neverland.alreader"
    };
    private static String fgReaderPkg = null;
    private static long fgReaderStartUp = 0L;
    private static long fgReaderStartWall = 0L;

    static boolean isReaderApp(String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        if (pkg.startsWith("com.zhangyue.")) return true;
        for (String r : READER_APPS) if (r.equals(pkg)) return true;
        return false;
    }

    static synchronized void trackForeground(Context c, String pkg) {
        long nowUp = android.os.SystemClock.uptimeMillis();
        long nowWall = System.currentTimeMillis();
        if (fgReaderPkg != null && fgReaderStartUp > 0 && c != null) {
            long dur = nowUp - fgReaderStartUp;
            boolean sleeping = new java.io.File(HostLink.CTL + "sleep").exists();
            // Combined with the host's /dev/kfb/lasttouch touch timestamp: if the device was left idle for over 5 min mid-reading, only count up to 5 min after the last touch
            long lastTouch = new java.io.File(HostLink.KFB + "lasttouch").lastModified();
            if (lastTouch > 0 && fgReaderStartWall > 0 && nowWall > lastTouch + 5L * 60000L) {
                long activeEnd = Math.max(fgReaderStartWall, lastTouch) + 5L * 60000L;
                long touchDur = Math.max(0L, activeEnd - fgReaderStartWall);
                if (touchDur < dur) dur = touchDur;
            }
            if (!sleeping && dur >= 5000L) {
                if (dur > 30L * 60000L) dur = 30L * 60000L;   // fallback cap of 30 min for a single stretch without switching
                addAppReading(c, fgReaderPkg, dur, 0);
            }
        }
        if (isReaderApp(pkg)) {
            fgReaderPkg = pkg;
            fgReaderStartUp = nowUp;
            fgReaderStartWall = nowWall;
        } else {
            fgReaderPkg = null;
            fgReaderStartUp = 0L;
            fgReaderStartWall = 0L;
        }
    }

    static String[] appReadingLines(Context c) {
        SharedPreferences sp = p(c);
        java.util.List<java.util.Map.Entry<String, Long>> list = new java.util.ArrayList<java.util.Map.Entry<String, Long>>();
        for (java.util.Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            String k = en.getKey();
            if (!k.startsWith("read.app.") || !k.endsWith(".ms") || !(en.getValue() instanceof Long)) continue;
            long ms = (Long) en.getValue();
            if (ms < 60000L) continue;
            String pkg = k.substring(9, k.length() - 3);
            list.add(new java.util.AbstractMap.SimpleEntry<String, Long>(pkg, ms));
        }
        if (list.isEmpty()) return new String[0];
        java.util.Collections.sort(list, new java.util.Comparator<java.util.Map.Entry<String, Long>>() {
            @Override public int compare(java.util.Map.Entry<String, Long> a, java.util.Map.Entry<String, Long> b) {
                return Long.compare(b.getValue(), a.getValue());
            }
        });
        android.content.pm.PackageManager pm = c.getPackageManager();
        int n = Math.min(8, list.size());
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            String pkg = list.get(i).getKey();
            String label = "builtin".equals(pkg) ? L.s("Built-in reader", "内置阅读器") : pkg;
            if (!"builtin".equals(pkg)) {
                try { label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0))); } catch (Throwable ignored) { }
            }
            out[i] = label + "  ·  " + duration(list.get(i).getValue());
        }
        return out;
    }

    static synchronized void resetReading(Context c) {
        SharedPreferences sp = p(c);
        SharedPreferences.Editor ed = sp.edit();
        for (String k : new java.util.ArrayList<String>(sp.getAll().keySet())) {
            if (k.startsWith("read.")) ed.remove(k);
        }
        ed.apply();
        READ_MEMO.clear();
        fgReaderStartUp = fgReaderPkg != null ? android.os.SystemClock.uptimeMillis() : 0L;
    }

    static String[] readingLines(Context c) {
        SharedPreferences sp = p(c);
        String d = day();
        long todayMs = sp.getLong("read." + d + ".ms", 0);
        int todayPages = sp.getInt("read." + d + ".pages", 0);
        long weekMs = 0; int weekPages = 0;
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        long now = System.currentTimeMillis();
        for (int i = 0; i < 7; i++) {
            String k = f.format(new Date(now - i * 86400000L));
            weekMs += sp.getLong("read." + k + ".ms", 0);
            weekPages += sp.getInt("read." + k + ".pages", 0);
        }
        return new String[] {
            L.s("Today ", "今日 ") + duration(todayMs) + " · " + todayPages + L.s(" pages", " 页"),
            L.s("This week ", "本周 ") + duration(weekMs) + " · " + weekPages + L.s(" pages", " 页"),
            L.s("Total ", "累计 ") + duration(sp.getLong("read.total.ms", 0)) + " · " + sp.getInt("read.total.pages", 0) + L.s(" pages", " 页")
        };
    }

    static String duration(long ms) {
        long min = Math.max(0, ms) / 60000L;
        if (min < 60) return min + L.s(" min", " 分钟");
        return (min / 60) + L.s(" h ", " 小时 ") + (min % 60) + L.s(" min", " 分");
    }

    /** Reading milliseconds over the last days days (including today) (Blocks home "Reading this week", the Me page this month). */
    static long readingMs(Context c, int days) {
        SharedPreferences sp = p(c);
        // The Blocks home / "Me" signature is computed on every page switch and return to foreground (up to 31 date formats for this month): reuse the last result for the same day if reading records haven't changed
        if (readL == null) {
            readL = new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(SharedPreferences p, String k) { if (k == null || k.startsWith("read.")) READ_MEMO.clear(); }
            };
            sp.registerOnSharedPreferenceChangeListener(readL);
        }
        String key = days + "|" + (System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())) / 86400000L;
        Long memo = READ_MEMO.get(key);
        if (memo != null) return memo;
        long ms = readingMs0(sp, days);
        if (READ_MEMO.size() > 8) READ_MEMO.clear();
        READ_MEMO.put(key, ms);
        return ms;
    }
    private static final java.util.Map<String, Long> READ_MEMO = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static SharedPreferences.OnSharedPreferenceChangeListener readL, bmL;
    private static volatile int bmMemo = -1;

    private static long readingMs0(SharedPreferences sp, int days) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        long now = System.currentTimeMillis(), ms = 0;
        for (int i = 0; i < days; i++) ms += sp.getLong("read." + f.format(new Date(now - i * 86400000L)) + ".ms", 0);
        return ms;
    }

    /** Reading milliseconds this week (from Monday). */
    static long weekMs(Context c) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int dow = (cal.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7;   // Monday = 0
        return readingMs(c, dow + 1);
    }

    /** Reading milliseconds this month. */
    static long monthMs(Context c) { return readingMs(c, java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_MONTH)); }

    /** Short form like "12h 19m" (Blocks style stat cells). */
    static String shortDuration(long ms) {
        long min = Math.max(0, ms) / 60000L;
        return min < 60 ? min + "m" : (min / 60) + "h " + (min % 60) + "m";
    }

    /** Total bookmarks across all books (the reader stores bm:<path> in the reader prefs, separated by semicolons). */
    static int bookmarkCount(Context c) {
        // This used to copy the whole reader prefs every time (several entries per book): it's used in the signature and called repeatedly on page switch, return to foreground and pre-build. Only recount when bookmarks change
        SharedPreferences rp = Store.prefs(c, "reader");
        if (bmL == null) {
            bmL = new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override public void onSharedPreferenceChanged(SharedPreferences p, String k) { if (k == null || k.startsWith("bm:")) bmMemo = -1; }
            };
            rp.registerOnSharedPreferenceChangeListener(bmL);
        }
        int memo = bmMemo;
        if (memo >= 0) return memo;
        int n = 0;
        try {
            for (java.util.Map.Entry<String, ?> e : rp.getAll().entrySet())
                if (e.getKey().startsWith("bm:") && e.getValue() instanceof String)
                    for (String x : ((String) e.getValue()).split(";")) if (x.length() > 0) n++;
        } catch (Throwable ignored) { }
        bmMemo = n;
        return n;
    }

    // ------------------------------------------------------------------ pruning
    // Both pref files used to only grow: reader leaves a dozen keys for every book ever opened (p: t: s: c: o: e: ch: st: fl: r: bm: d:), even after the book is deleted;
    // usage_stats gets 5 batt.<date>.* and 2 read.<date>.* per day. SharedPreferences rewrites the whole file on every apply(), and an Activity's
    // onPause / onStop and service start wait for those writes: the bigger the file, the longer saving progress on page turn and leaving the reader / home stalls. At most once a day, on a background thread:
    //  - batt.<date>.*, read.<date>.* keep only the last 62 days (only today's battery and the last 31 days of reading time are used; totals in read.total.* are untouched);
    //  - reader keys for books that are gone: the path is absolute, the file doesn't exist, its folder exists and isn't empty (when the library isn't mounted the mount point is empty,
    //    and nothing is deleted then), and it hasn't been opened for 60 days. Not a single key of an existing book's progress is touched.
    private static final String READER_PFX[] = { "p:", "t:", "s:", "c:", "o:", "e:", "ch:", "st:", "fl:", "r:", "bm:", "d:" };

    static void pruneAsync(final Context c) {
        final Context a = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            try { prune(a); } catch (Throwable t) { android.util.Log.w("VeraHome", "prefs prune failed", t); }
        } }, "prefs-prune").start();
    }

    static synchronized void prune(Context c) {
        SharedPreferences sp = p(c);
        String today = day();
        if (today.equals(sp.getString("__pruned", ""))) return;
        long t0 = android.os.SystemClock.uptimeMillis();
        String cut = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(System.currentTimeMillis() - 62L * 86400000L));
        SharedPreferences.Editor e = sp.edit();
        int nu = 0;
        for (String k : new java.util.ArrayList<String>(sp.getAll().keySet())) {
            if (!(k.startsWith("batt.") || k.startsWith("read."))) continue;
            int a = k.indexOf('.') + 1, b = k.indexOf('.', a);
            if (b - a != 8) continue;                               // leave non-date keys like read.total.* alone
            String d = k.substring(a, b);
            if (d.compareTo(cut) < 0) { e.remove(k); nu++; }
        }
        e.putString("__pruned", today).apply();

        SharedPreferences rp = Store.prefs(c, "reader");
        java.util.Map<String, ?> all = rp.getAll();
        java.util.Map<String, java.util.List<String>> byPath = new java.util.HashMap<String, java.util.List<String>>();
        for (String k : all.keySet())
            for (String px : READER_PFX)
                if (k.startsWith(px)) {
                    String path = k.substring(px.length());
                    java.util.List<String> l = byPath.get(path);
                    if (l == null) { l = new java.util.ArrayList<String>(); byPath.put(path, l); }
                    l.add(k);
                    break;
                }
        long old = System.currentTimeMillis() - 60L * 86400000L;
        SharedPreferences.Editor re = rp.edit();
        int nb = 0, nk = 0;
        for (java.util.Map.Entry<String, java.util.List<String>> en : byPath.entrySet()) {
            String path = en.getKey();
            if (!path.startsWith("/")) continue;
            java.io.File f = new java.io.File(path);
            if (f.exists()) continue;
            java.io.File dir = f.getParentFile();
            String[] sib = dir == null ? null : dir.list();
            if (sib == null || sib.length == 0) continue;            // folder missing / empty (library not mounted): can't conclude the book is gone
            Object r = all.get("r:" + path);
            if (r instanceof Long && (Long) r > old) continue;        // read recently: may just have been moved away temporarily
            for (String k : en.getValue()) { re.remove(k); nk++; }
            nb++;
        }
        if (nk > 0) re.apply();
        android.util.Log.i("VeraHome", "prefs prune: " + nu + " old daily stats keys, " + nb + " missing books (" + nk + " keys), "
            + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
    }
}
