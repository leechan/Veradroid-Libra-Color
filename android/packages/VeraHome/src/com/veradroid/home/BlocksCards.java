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
 * 方块风格主页上的卡片。主页上面是一列卡片，放哪几张、什么顺序在“我的 → 首页卡片”里定（偏好 blk_cards）。
 *
 * 墨水屏规则：每张卡片只在自己的内容变了时改自己的控件（时钟卡每分钟只改那一行字，不重搭整页）；
 * 所有卡片都只用本机数据；Android 小部件的更新合并成至多一分钟一次。
 */
final class BlocksCards {
    private BlocksCards() { }

    static final String KEY = "blk_cards";
    static final String DEFAULT = "continue,stats,recent";
    static final String[] IDS = { "continue", "stats", "recent", "clock", "calendar", "poem", "apps" };
    static final String[] NAMES = { "继续阅读", "阅读统计", "最近阅读", "时钟与日期", "日历", "每日诗词", "快捷应用" };
    static final String[] EN = { "Continue", "Reading stats", "Recent", "Clock", "Calendar", "Daily poem", "Quick apps" };

    static List<String> order(Context c) {
        List<String> out = new ArrayList<String>();
        for (String s : Store.prefs(c, "home").getString(KEY, DEFAULT).split(",")) {
            s = s.trim();
            if (s.length() == 0 || out.contains(s)) continue;
            boolean known = false;
            for (String id : IDS) if (id.equals(s)) { known = true; break; }
            if (known || isWidget(s)) out.add(s);   // 旧版本存下的卡片（如天气）自动忽略
        }
        return out;
    }

    static void save(Context c, List<String> l) { Store.prefs(c, "home").edit().putString(KEY, TextUtils.join(",", l)).apply(); }

    static String name(Context c, String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return NAMES[i];
        if (BlocksCards.isWidget(id)) {
            AppWidgetProviderInfo pi = widgetInfo(c, widgetId(id));
            return "小部件：" + (pi == null ? "（已失效）" : pi.loadLabel(c.getPackageManager()));
        }
        return id;
    }

    static String en(String id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return EN[i];
        return "Widget";
    }

    static int dp(Context c, int v) { return Ui.dp(c, v); }

    static String ago(long t) {
        if (t <= 1) return "很久以前";
        long d = System.currentTimeMillis() - t;
        if (d < 60000) return "刚刚";
        if (d < 3600000) return (d / 60000) + " 分钟前";
        Calendar now = Calendar.getInstance(), then = Calendar.getInstance();
        then.setTimeInMillis(t);
        int days = now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR) + 365 * (now.get(Calendar.YEAR) - then.get(Calendar.YEAR));
        if (days <= 0) return "今天";
        if (days == 1) return "昨天";
        return days + " 天前";
    }

    static String size(long b) { return b >= 1048576 ? (b * 10 / 1048576) / 10.0 + " MB" : Math.max(1, b / 1024) + " KB"; }

    // ------------------------------------------------------------------ 最近用过的第三方应用：上次的画面

    /**
     * 显示桥的共享缓冲（/dev/kfb/fb，两页 RGBX，Android 的逻辑尺寸）里留着刚离开的那个应用最后画的画面。
     * 主页恢复时（自己还没画）各页抽稀取一张小灰度图，和离开主页时取的那张比，变了的那一页就是应用的画面。
     * 只读像素、不碰别的应用的数据。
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
            // 一行一次整块拷出来再取点：以前每个点三次 get()（两页共五十多万次），单核的 PW4 上离开 / 回到主页各卡一两秒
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

    /** 离开主页去开应用时：记下主页自己的画面（两页），回来时用来认出哪一页是应用画的。 */
    static void onLeaveHome(Context c) {
        if (!wantsLastApp(c)) return;
        homeSample = sampleFb(c);
    }

    private static boolean wantsLastApp(Context c) { return Blocks.on(c) && order(c).contains("continue"); }

    /** 回到主页的那一刻（onResume，主页还没画）：前一个应用是第三方应用就存它的缩略图和时间。 */
    /** 算作“阅读应用”的包（继续阅读卡片只记这些）：默认一份常见的阅读器，用户可以在“首页卡片”里增减（键 blk_readers）。 */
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

    /** 首页上没有“继续阅读”卡片时连最近任务都不查（那是一次跨进程调用，单核机型上回到主页时要等它）。 */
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
            if (Math.max(d0, d1) == 0) return;   // 两页都还是主页的画面：应用没画过东西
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
     * 刚离开的是哪个应用：最近任务表里第一个不是 VeraHome 的（从自己的阅读器等页面回来的情况由 HomeActivity 的 ownStart 排除；返回手势把应用的最后一个页面关掉以后，它的任务已经不在运行中，
     * 但还在最近任务里，所以不用 getRunningTasks）。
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

    // ------------------------------------------------------------------ 日历（每月算一次，缓存）

    private static String calKey;
    private static String[] calCells;

    /** 这个月每一天格子里的小字（农历日 / 初一写月份 / 节气）。农历按天递推，只在月初和每月 29 日以后问 ICU。 */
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

    // ------------------------------------------------------------------ 每日诗词（assets/poems.txt，和开机画面同一份）

    private static List<String[]> poems;
    static String[] poemOfDay(Context c) {
        if (poems == null) {
            poems = new ArrayList<String[]>();
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(c.getAssets().open("poems.txt"), "UTF-8"));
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

    // ------------------------------------------------------------------ Android 小部件（AppWidgetHost）

    static final int HOST_ID = 0x5648;
    private static AppWidgetHost host;

    /** 墨水屏用的小部件外壳：应用推来的更新至多一分钟用一次（中间的合并掉），没有布局动画。 */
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
    /** 小部件卡片的 id 是 “w” + 数字。 */
    static boolean isWidget(String id) { return id != null && id.matches("w\\d+"); }
    static int widgetId(String card) { try { return Integer.parseInt(card.substring(1)); } catch (Throwable t) { return -1; } }

    static AppWidgetProviderInfo widgetInfo(Context c, int id) {
        try { return AppWidgetManager.getInstance(c).getAppWidgetInfo(id); } catch (Throwable t) { return null; }
    }

    /** 小部件卡片的高度：小 / 中 / 大。 */
    static final String[] WSIZE = { "小", "中", "大" };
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

    /** 选一个已安装应用提供的小部件放进卡片：列出全部、绑定（平台签名的系统应用有 BIND_APPWIDGET）、需要配置的先打开它的配置页。 */
    static void pickWidget(final HomeActivity a, final Runnable done) {
        final List<AppWidgetProviderInfo> all = AppWidgetManager.getInstance(a).getInstalledProviders();
        if (all.isEmpty()) {
            new VeraDialog.Builder(a).title("添加小部件").message("已安装的应用里没有提供小部件。").positive("知道了", null).show();
            return;
        }
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) {
            AppWidgetProviderInfo pi = all.get(i);
            String app = pi.provider.getPackageName();
            try { app = String.valueOf(a.getPackageManager().getApplicationLabel(a.getPackageManager().getApplicationInfo(app, 0))); } catch (Throwable ignored) { }
            float den = a.getResources().getDisplayMetrics().density;   // minWidth / minHeight 是像素
            names[i] = pi.loadLabel(a.getPackageManager()) + "\n" + app + " · " + Math.max(1, Math.round((pi.minWidth / den + 30) / 70)) + "×" + Math.max(1, Math.round((pi.minHeight / den + 30) / 70));
        }
        new VeraDialog.Builder(a).title("添加小部件").items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int w) {
                AppWidgetProviderInfo pi = all.get(w);
                int id = host(a).allocateAppWidgetId();
                boolean ok = false;
                try { ok = AppWidgetManager.getInstance(a).bindAppWidgetIdIfAllowed(id, pi.provider); } catch (Throwable t) { android.util.Log.w("VeraHome", "bind: " + t); }
                if (!ok) { host(a).deleteAppWidgetId(id); VeraToast.show(a, "绑定小部件失败"); return; }
                if (pi.configure != null) {
                    Intent ci = new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(pi.configure).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
                    a.pendingWidget = id; a.pendingWidgetDone = done;
                    try { a.startActivityForResult(ci, HomeActivity.REQ_WIDGET_CONFIG); return; }
                    catch (Throwable t) { a.pendingWidget = 0; }
                }
                addWidget(a, id);
                if (done != null) done.run();
            }
        }).negative("取消", null).show();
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

    static String weekday(Calendar cal) { return new String[] { "日", "一", "二", "三", "四", "五", "六" }[cal.get(Calendar.DAY_OF_WEEK) - 1]; }

    static String dateLine() {
        Calendar cal = Calendar.getInstance();
        int y = cal.get(Calendar.YEAR), m = cal.get(Calendar.MONTH) + 1, d = cal.get(Calendar.DAY_OF_MONTH);
        String[] l = Lunar.lunar(y, m, d);
        String t = Lunar.term(y, m, d);
        return m + "月" + d + "日  星期" + weekday(cal) + (l != null ? "  农历" + l[0] + l[1] : "") + (t != null ? "  " + t : "");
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
