package com.veradroid.home;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Cards on the blocks-style home page. The home page is a column of cards; which ones and in what order is set in
 * "Me → Home cards" (pref blk_cards).
 *
 * E-ink rules: a card changes its own views only when its content changes (the clock card changes one line of text per
 * minute, no page rebuild); all cards use local data only; Android widget updates are merged to at most one per minute.
 */
final class BlocksCards {
    private BlocksCards() { }

    static final String KEY = "blk_cards";
    static final String DEFAULT = "continue,stats,recent";
    static final String[] IDS = { "continue", "stats", "recent", "clock", "calendar", "poem", "apps" };
    static final String[] NAMES = L.a(new String[] { "Continue reading", "Reading stats", "Recently read", "Clock & date", "Calendar", "Daily poem", "Quick apps" },
        new String[] { "继续阅读", "阅读统计", "最近阅读", "时钟与日期", "日历", "每日诗词", "快捷应用" });
    static final String[] EN = { "Continue", "Reading stats", "Recent", "Clock", "Calendar", "Daily poem", "Quick apps" };

    static List<String> order(Context c) {
        List<String> out = new ArrayList<String>();
        for (String s : Store.prefs(c, "home").getString(KEY, DEFAULT).split(",")) {
            s = s.trim();
            if (s.length() == 0 || out.contains(s)) continue;
            boolean known = false;
            for (String id : IDS) if (id.equals(s)) { known = true; break; }
            if (known || isWidget(s)) out.add(s);   // cards saved by older versions (e.g. weather) are ignored
        }
        return out;
    }

    static void save(Context c, List<String> l) { Store.prefs(c, "home").edit().putString(KEY, TextUtils.join(",", l)).apply(); }

    static String name(Context c, String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return NAMES[i];
        if (BlocksCards.isWidget(id)) {
            AppWidgetProviderInfo pi = widgetInfo(c, widgetId(id));
            return L.s("Widget: ", "小部件：") + (pi == null ? L.s("(unavailable)", "（已失效）") : pi.loadLabel(c.getPackageManager()));
        }
        return id;
    }

    static String en(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return EN[i];
        return "Widget";
    }

    static int dp(Context c, int v) { return Ui.dp(c, v); }

    static String ago(long t) {
        if (t <= 1) return L.s("Long ago", "很久以前");
        long d = System.currentTimeMillis() - t;
        if (d < 60000) return L.s("Just now", "刚刚");
        if (d < 3600000) return (d / 60000) + L.s(" min ago", " 分钟前");
        Calendar now = Calendar.getInstance(), then = Calendar.getInstance();
        then.setTimeInMillis(t);
        int days = now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) + 365 * (now.get(Calendar.YEAR) - then.get(Calendar.YEAR));
        if (days <= 0) return L.s("Today", "今天");
        if (days == 1) return L.s("Yesterday", "昨天");
        return days + L.s(" days ago", " 天前");
    }

    static String size(long b) { return b >= 1048576 ? (b * 10 / 1048576) / 10.0 + " MB" : Math.max(1, b / 1024) + " KB"; }

    // ------------------------------------------------------------------ recently used third-party app: its last screen

    /**
     * The display bridge's shared buffer (/dev/kfb/fb, two RGBX pages at Android's logical size) still holds the last frame
     * drawn by the app just left. When home resumes (before drawing itself) each page is subsampled into a small grayscale
     * image and compared with the one taken when leaving home; the page that changed is the app's screen.
     * Only reads pixels, never touches other apps' data.
     */
    private static byte[][] homeSample;
    private static int sampleW, sampleH;
    private static java.nio.MappedByteBuffer fbMap;
    private static long fbMapLen;

    private static synchronized java.nio.MappedByteBuffer getFbMap(File f, long mapLen) throws java.io.IOException {
        if (fbMap != null && fbMapLen == mapLen) return fbMap;
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        try {
            fbMap = raf.getChannel().map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, mapLen);
            fbMapLen = mapLen;
            return fbMap;
        } finally { raf.close(); }
    }

    private static byte[][] sampleFb(Context c) {
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            int w = dm.widthPixels, h = dm.heightPixels;
            File f = new File(HostLink.KFB + "fb");
            long page = (long) w * h * 4;
            if (f.length() < page * 2) return null;
            // framework project (KFB_ONEPAGE, docs/framework-project.md): SurfaceFlinger only ever uses page 0. Page 1 is a hole in
            // the tmpfs file; reading it through a mapping would allocate it (about half a page of RAM with this sampling), so
            // leave it alone: its sample stays all zero, the same on leaving and on coming back, and page 0 is picked.
            int pages = new File(HostLink.KFB + "onepage").exists() ? 1 : 2;
            java.nio.MappedByteBuffer mb = getFbMap(f, page * pages);
            if (mb == null) return null;
            int step = Math.max(2, w / 260);
            sampleW = w / step; sampleH = h / step;
            byte[][] out = new byte[2][sampleW * sampleH];
            // copy a whole line at once, then sample: three get() calls per point (over 500,000 for two pages) used to stall leaving / returning home by a second or two on the single-core PW4
            byte[] line = new byte[(sampleW - 1) * step * 4 + 3];
            synchronized (BlocksCards.class) {
                for (int pg = 0; pg < pages; pg++) {
                    for (int y = 0; y < sampleH; y++) {
                        mb.position((int) (pg * page + (long) (y * step) * w * 4));
                        mb.get(line, 0, line.length);
                        int base = y * sampleW;
                        for (int x = 0, o = 0; x < sampleW; x++, o += step * 4) {
                            int r = line[o] & 255, g = line[o + 1] & 255, b = line[o + 2] & 255;
                            out[pg][base + x] = (byte) ((r * 77 + g * 150 + b * 29) >> 8);
                        }
                    }
                }
            }
            return out;
        } catch (Throwable t) { return null; }
    }

    /** When leaving home to open an app: record home's own screen (both pages) to tell on return which page the app drew. */
    static void onLeaveHome(Context c) {
        if (!wantsLastApp(c)) return;
        homeSample = sampleFb(c);
    }

    private static boolean wantsLastApp(Context c) { return Blocks.on(c) && order(c).contains("continue"); }

    /** The moment home comes back (onResume, before home draws): if the previous app is third-party, save its thumbnail and time. */
    /** Packages counted as "reading apps" (the Continue reading card only records these): a default list of common readers; the user can edit it in "Home cards" (key blk_readers). */
    static final String READERS_DEFAULT = "com.tencent.weread.eink,com.tencent.weread,org.koreader.launcher,org.koreader.launcher.fdroid,com.flyersoft.moonreader,com.flyersoft.moonreaderp,"
        + "com.duokan.reader,com.duokan.einkreader,com.chaozh.iReaderFree,com.chaozh.iReader,com.chaozh.iReader.dj,com.amazon.kindle,com.dragon.read,com.jjwxc.reader,"
        + "com.qidian.QDReader,com.zhangyue.iReader.Eink,com.ss.android.lark.read,com.tadu.android,org.geometerplus.zlibrary.ui.android,com.ireadercity,"
        + "com.jd.app.reader,com.jd.app.reader.pro,com.gongzicp.loves,com.kmxs.reader,com.douban.book.reader,com.shuqi.controller,com.qq.reader,"
        + "io.legado.app.release,io.legado.app,io.legado.ink,com.legado.app.eink.release,com.gedoor.monkeybook";
    static List<String> readers(Context c) {
        List<String> l = new ArrayList<String>();
        for (String x : Store.prefs(c, "home").getString("blk_readers", READERS_DEFAULT).split(",")) if (x.trim().length() > 0) l.add(x.trim());
        return l;
    }

    /** Without a Continue reading card on home, don't even query recent tasks (a cross-process call that delays returning home on single-core models). */
    static void captureLastApp(HomeActivity a) {
        if (!wantsLastApp(a)) return;
        captureLastApp(a, lastForeground(a));
    }

    static void captureLastApp(HomeActivity a, String pkg) {
        if (pkg == null || !wantsLastApp(a) || a.findApp(pkg) == null || !readers(a).contains(pkg)) return;
        byte[][] now = sampleFb(a);
        if (now == null) return;
        int pick = 0;
        if (homeSample != null && homeSample[0].length == now[0].length) {
            long d0 = diff(now[0], homeSample[0]), d1 = diff(now[1], homeSample[1]);
            pick = d1 > d0 ? 1 : 0;
            if (Math.max(d0, d1) == 0) return;   // both pages still show home: the app drew nothing
        }
        final int w = sampleW, h = sampleH;
        short[] px565 = new short[w * h];
        byte[] src = now[pick];
        for (int i = 0; i < px565.length; i++) {
            int v = src[i] & 255;
            px565[i] = (short) (((v & 0xF8) << 8) | ((v & 0xFC) << 3) | ((v & 0xF8) >>> 3));
        }
        final Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        bm.copyPixelsFromBuffer(java.nio.ShortBuffer.wrap(px565));
        thumb = bm; thumbPkg = pkg;
        Store.prefs(a, "home").edit().putString("la_pkg", pkg).putLong("la_time", System.currentTimeMillis()).apply();
        final File out = new File(Store.cache("lastapp"), "thumb.png");
        new Thread(new Runnable() { @Override public void run() {
            Ui.lowPriority();
            try { FileOutputStream o = new FileOutputStream(out); bm.compress(Bitmap.CompressFormat.PNG, 100, o); o.close(); } catch (Throwable ignored) { }
        } }, "lastapp-thumb").start();
    }

    /**
     * Which app was just left: the first recent task that is not VeraHome (returns from our own pages such as the reader are
     * excluded by HomeActivity's ownStart; after the back gesture closes an app's last activity its task is no longer running
     * but is still in recents, so getRunningTasks is not used).
     */
    static String lastForeground(Context c) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            for (android.app.ActivityManager.RecentTaskInfo t : am.getRecentTasks(6, android.app.ActivityManager.RECENT_IGNORE_UNAVAILABLE)) {
                Intent i = t.baseIntent;
                String pkg = t.origActivity != null ? t.origActivity.getPackageName() : i != null && i.getComponent() != null ? i.getComponent().getPackageName() : null;
                if (pkg != null && !pkg.equals(c.getPackageName())) return pkg;
            }
        } catch (Throwable ignored) { }
        return Cleaner.previousApp(c);
    }

    private static long diff(byte[] a, byte[] b) {
        long s = 0;
        for (int i = 0; i < a.length; i += 3) s += Math.abs((a[i] & 255) - (b[i] & 255));
        return s;
    }

    private static Bitmap thumb;
    private static String thumbPkg;

    static Bitmap lastAppThumb(Context c, String pkg) {
        if (thumb != null && pkg.equals(thumbPkg)) return thumb;
        File f = new File(Store.cache("lastapp"), "thumb.png");
        if (!f.isFile()) return null;
        thumb = BitmapFactory.decodeFile(f.getAbsolutePath());
        thumbPkg = pkg;
        return thumb;
    }

    // ------------------------------------------------------------------ calendar (computed once per month, cached)

    private static String calKey;
    private static String[] calCells;

    /** Small text in each day cell of this month (lunar day / lunar month on the 1st / solar term). Lunar dates are stepped day by day; ICU is only asked at the start of the month and after the 29th. */
    static String[] monthLabels(int y, int m, int days) {
        String key = y + "-" + m;
        if (key.equals(calKey) && calCells != null) return calCells;
        String[] out = new String[days + 1];
        String[] lun = null; int ld = 0;
        for (int d = 1; d <= days; d++) {
            if (lun == null || ld >= 29) {
                lun = Lunar.lunar(y, m, d);
                ld = lun == null ? 0 : lunarDayIndex(lun[1]);
            } else {
                ld++;
                lun = new String[] { lun[0], Lunar.dayName(ld) };
            }
            String t = Lunar.term(y, m, d);
            out[d] = t != null ? t : lun == null ? "" : ld == 1 ? lun[0] : lun[1];
        }
        calKey = key; calCells = out;
        return out;
    }

    private static int lunarDayIndex(String name) {
        for (int i = 1; i <= 30; i++) if (Lunar.dayName(i).equals(name)) return i;
        return 1;
    }

    // ------------------------------------------------------------------ daily poem (same files as the boot screen)
    // English UI (default): assets/poems-en.txt, Shakespeare's sonnets. Chinese UI: assets/poems.txt.
    // Loaded once per process; changing the language restarts the process.

    private static List<String[]> poems;
    static String[] poemOfDay(Context c) {
        if (poems == null) {
            poems = new ArrayList<String[]>();
            try {
                String file = L.zh() ? "poems.txt" : "poems-en.txt";
                java.io.InputStream in;
                try { in = c.getAssets().open(file); } catch (java.io.IOException e) { in = c.getAssets().open("poems.txt"); }
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"));
                String line;
                while ((line = r.readLine()) != null) { String[] f = line.split("\\|"); if (f.length >= 4) poems.add(f); }
                r.close();
            } catch (Throwable ignored) { }
        }
        if (poems.isEmpty()) return null;
        int day = (int) ((System.currentTimeMillis() + TimeZoneOffset()) / 86400000L);
        return poems.get(Math.abs(day) % poems.size());
    }
    private static long TimeZoneOffset() { return java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()); }

    // ------------------------------------------------------------------ Android widgets (AppWidgetHost)

    static final int HOST_ID = 0x5648;
    private static AppWidgetHost host;

    /** Widget host view for e-ink: app updates are applied at most once a minute (the ones in between are merged), no layout animation. */
    static final class EinkHostView extends AppWidgetHostView {
        private long last;
        private RemoteViews pending;
        private final Runnable apply = new Runnable() { @Override public void run() {
            if (pending != null) { RemoteViews r = pending; pending = null; last = SystemClock.uptimeMillis(); EinkHostView.super.updateAppWidget(r); }
        } };
        EinkHostView(Context c) { super(c); setLayoutTransition(null); }
        @Override public void updateAppWidget(RemoteViews rv) {
            long now = SystemClock.uptimeMillis();
            if (last == 0 || now - last >= 60000) { last = now; pending = null; removeCallbacks(apply); super.updateAppWidget(rv); return; }
            pending = rv;
            removeCallbacks(apply);
            postDelayed(apply, 60000 - (now - last));
        }
    }

    static AppWidgetHost host(Context c) {
        if (host == null) host = new AppWidgetHost(c.getApplicationContext(), HOST_ID) {
            @Override protected AppWidgetHostView onCreateView(Context ctx, int id, AppWidgetProviderInfo info) { return new EinkHostView(ctx); }
        };
        return host;
    }

    static void startListening(Context c) { try { if (hasWidgets(c)) host(c).startListening(); } catch (Throwable t) { android.util.Log.w("VeraHome", "widget host: " + t); } }
    static void stopListening(Context c) { try { if (host != null) host.stopListening(); } catch (Throwable ignored) { } }

    static boolean hasWidgets(Context c) { for (String s : order(c)) if (BlocksCards.isWidget(s)) return true; return false; }
    /** A widget card's id is "w" + number. */
    static boolean isWidget(String id) { return id != null && id.matches("w\\d+"); }
    static int widgetId(String card) { try { return Integer.parseInt(card.substring(1)); } catch (Throwable t) { return -1; } }

    static AppWidgetProviderInfo widgetInfo(Context c, int id) {
        try { return AppWidgetManager.getInstance(c).getAppWidgetInfo(id); } catch (Throwable t) { return null; }
    }

    /** Widget card height: small / medium / large. */
    static final String[] WSIZE = L.a(new String[] { "Small", "Medium", "Large" }, new String[] { "小", "中", "大" });
    static int widgetHeightDp(Context c, int id) { return new int[] { 110, 190, 280 }[Math.max(0, Math.min(2, Store.prefs(c, "home").getInt("wsz_" + id, 1)))]; }

    static View widgetView(Context c, int id) {
        AppWidgetProviderInfo pi = widgetInfo(c, id);
        if (pi == null) return null;
        try {
            host(c).startListening();
            AppWidgetHostView v = host(c).createView(c, id, pi);
            v.setAppWidget(id, pi);
            return v;
        } catch (Throwable t) { android.util.Log.w("VeraHome", "widget " + id + ": " + t); return null; }
    }

    /** Pick a widget from an installed app for a card: list all, bind (platform-signed system app holds BIND_APPWIDGET), and open its configuration activity first if it needs one. */
    static void pickWidget(final HomeActivity a, final Runnable done) {
        final List<AppWidgetProviderInfo> all = AppWidgetManager.getInstance(a).getInstalledProviders();
        if (all.isEmpty()) {
            new VeraDialog.Builder(a).title(L.s("Add widget", "添加小部件")).message(L.s("None of the installed apps provide widgets.", "已安装的应用里没有提供小部件。")).positive(L.s("OK", "知道了"), null).show();
            return;
        }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) {
            AppWidgetProviderInfo pi = all.get(i);
            String app = pi.provider.getPackageName();
            try { app = String.valueOf(a.getPackageManager().getApplicationLabel(a.getPackageManager().getApplicationInfo(app, 0))); } catch (Throwable ignored) { }
            float den = a.getResources().getDisplayMetrics().density;   // minWidth / minHeight are in pixels
            names[i] = pi.loadLabel(a.getPackageManager()) + "\n" + app + " · " + Math.max(1, Math.round((pi.minWidth / den + 30) / 70)) + "×" + Math.max(1, Math.round((pi.minHeight / den + 30) / 70));
        }
        new VeraDialog.Builder(a).title(L.s("Add widget", "添加小部件")).items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int w) {
                AppWidgetProviderInfo pi = all.get(w);
                int id = host(a).allocateAppWidgetId();
                boolean ok = false;
                try { ok = AppWidgetManager.getInstance(a).bindAppWidgetIdIfAllowed(id, pi.provider); } catch (Throwable t) { android.util.Log.w("VeraHome", "bind: " + t); }
                if (!ok) { host(a).deleteAppWidgetId(id); VeraToast.show(a, L.s("Could not bind the widget", "绑定小部件失败")); return; }
                if (pi.configure != null) {
                    Intent ci = new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(pi.configure).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
                    a.pendingWidget = id; a.pendingWidgetDone = done;
                    try { a.startActivityForResult(ci, HomeActivity.REQ_WIDGET_CONFIG); return; }
                    catch (Throwable t) { a.pendingWidget = 0; }
                }
                addWidget(a, id);
                if (done != null) done.run();
            }
        }).negative(L.s("Cancel", "取消"), null).show();
    }

    static void addWidget(Context c, int id) {
        List<String> l = order(c);
        l.add("w" + id);
        save(c, l);
        startListening(c);
    }

    static void removeWidget(Context c, int id) {
        List<String> l = order(c);
        l.remove("w" + id);
        save(c, l);
        try { host(c).deleteAppWidgetId(id); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ helpers for the cards

    static TextView line(Context c, String s, float sp, boolean bold) {
        TextView t = Ui.text(c, s, sp, bold);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** Chinese weekday character (one character, Sunday to Saturday); the Chinese UI puts it after its "weekday" prefix. */
    static String weekday(Calendar cal) { return new String[] { "日", "一", "二", "三", "四", "五", "六" }[cal.get(Calendar.DAY_OF_WEEK) - 1]; }

    /** Weekday name in the UI language: "Monday" in English, the Chinese form in Chinese. */
    static String weekdayLabel(Calendar cal) {
        return L.zh() ? "星期" + weekday(cal) : new java.text.SimpleDateFormat("EEEE", Locale.US).format(cal.getTime());
    }

    static String dateLine() {
        Calendar cal = Calendar.getInstance();
        int y = cal.get(Calendar.YEAR), m = cal.get(Calendar.MONTH) + 1, d = cal.get(Calendar.DAY_OF_MONTH);
        String[] l = Lunar.lunar(y, m, d);
        String t = Lunar.term(y, m, d);
        String day = L.zh() ? m + "月" + d + "日  " + weekdayLabel(cal) : new java.text.SimpleDateFormat("EEEE, MMMM d", Locale.US).format(cal.getTime());
        return day + (l != null ? L.s("  Lunar ", "  农历") + l[0] + l[1] : "") + (t != null ? "  " + t : "");
    }

    static ImageView thumbView(Context c, Bitmap bm) {
        ImageView iv = new ImageView(c);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImageBitmap(bm);
        iv.setBackground(Blocks.plain(c));
        iv.setPadding(2, 2, 2, 2);
        return iv;
    }

}
