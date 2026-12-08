package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Map;

/**
 * On-device entry for settings that used to be changeable only from the host / the Transfer web page. Two pages, Intent extra "page":
 *   display  Display & refresh: rotation (KFB_ROTATE), display preset (KFB_SMOOTH), partial refresh (KFB_MODE), fast scrolling (KFB_SCROLLDU),
 *            image greys (KFB_IMG), full-page refresh (KFB_REAGL_MIN), full-screen flash (KFB_FLASH), light filter (KFB_LIGHTF), darken (KFB_DARKEN)
 *   system   System & performance: Wi-Fi power saving (WIFI_PS), low-memory mode (LOWMEM), Kobo UI (KINDLE_UI), app precompile (APP_COMPILE + ctl/compile.status + optimise all)
 * Each item is a "< value >" stepper row: a tap changes only that row's text (one small refresh) and writes it to the host via
 * HostLink.settings (ctl/settings.new + apply → settings.conf).
 * No list, no scrolling: it fits on one page; on small screens PageScrollView turns whole pages.
 */
public class HostSettingsActivity extends Activity {
    static void open(Context c, String page) {
        c.startActivity(new Intent(c, HostSettingsActivity.class).putExtra("page", page).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    private final Handler handler = new Handler();
    private Map<String, String> host;
    private LinearLayout list;
    private TextView compileView, smoothNote;
    private CtlWatch.Listener compileWatch;
    private boolean system;
    private boolean rotatePending;
    private Runnable pendingRotate = new Runnable() { @Override public void run() { } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        system = "system".equals(getIntent().getStringExtra("page"));
        host = HostLink.kv(HostLink.KFB + "settings");
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);
        TextView title = Ui.text(this, system ? L.s("System & performance", "系统与性能") : L.s("Display & refresh", "显示与刷新"), 30, true);
        title.setPadding(0, dp(8), 0, dp(4));
        page.addView(title);
        final PageScrollView sv = new PageScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout nav = new LinearLayout(this);
        nav.addView(Ui.button(this, L.s("Back", "返回"), 17, false, new View.OnClickListener() { @Override public void onClick(View v) { finish(); } }), weight());
        nav.addView(Ui.button(this, L.s("Previous", "上一屏"), 17, false, new View.OnClickListener() { @Override public void onClick(View v) { sv.page(-1); } }), weight());
        nav.addView(Ui.button(this, L.s("Next", "下一屏"), 17, false, new View.OnClickListener() { @Override public void onClick(View v) { sv.page(1); } }), weight());
        page.addView(nav);
        if (Blocks.on(this)) {   // Blocks style: blocks page header; "Previous / Next / Back" become a pager bar (Back is at the right of the header)
            Blocks.restyle(this, page, title, null, system ? "System / performance" : "Display / host");
            page.removeView(nav);
            page.removeView(sv);
            sv.removeView(list);
            page.addView(Blocks.paged(this, list), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }
        if (system) buildSystem(); else buildDisplay();
    }

    private int dp(int v) { return Ui.dp(this, v); }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); }

    private void section(String s) {
        if (Blocks.on(this)) { list.addView(Blocks.sectionTitle(this, s, 15)); return; }
        TextView h = Ui.text(this, s, 15, true);
        h.setPadding(0, dp(16), 0, dp(4));
        list.addView(h);
        list.addView(Ui.rule(this, 2, Color.BLACK));
    }

    interface OnSet { void set(String v); }

    /** One row: title, description, and "< value >" below. A value not among the options (settings.conf edited by hand) is shown raw; ‹ › jumps to the nearest option. */
    private void stepper(String title, String desc, final String key, final String[] labels, final String[] values, String def, final OnSet after) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        row.addView(Ui.text(this, title, 20, true));
        if (desc != null) {
            TextView d = Ui.text(this, desc, 15, false);
            d.setPadding(0, dp(2), 0, dp(6));
            row.addView(d);
        }
        String cur = host.get(key);
        if (cur == null || cur.length() == 0) cur = def;
        int at = -1;
        for (int i = 0; i < values.length; i++) if (values[i].equals(cur)) at = i;
        final int[] idx = { at };
        final TextView val = Ui.text(this, at >= 0 ? labels[at] : cur, 20, false);
        val.setGravity(Gravity.CENTER);
        final boolean blk = Blocks.on(this);
        if (blk) {   // Blocks style: the value is a white-on-black block with boxed arrows on both sides (like the stepper)
            Fonts.apply(val, true);
            val.setTextSize(17);
            val.setTextColor(Color.WHITE);
            val.setBackground(Blocks.plainFilled(this));
            val.setSingleLine(true);
            val.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        View.OnClickListener step = null;
        for (int dir = -1; dir <= 1; dir += 2) {
            final int d = dir;
            View.OnClickListener l = new View.OnClickListener() {
                @Override public void onClick(View v) {
                    int n = idx[0] < 0 ? (d > 0 ? 0 : values.length - 1) : idx[0] + d;
                    if (n < 0 || n >= values.length) return;   // at the end: don't wrap around, so it never jumps to the other end
                    idx[0] = n;
                    val.setText(labels[n]);
                    host.put(key, values[n]);
                    if (after != null) after.set(values[n]);
                    final String line = key + "=" + values[n] + "\n";
                    // Rotation: landscape needs an Android restart, so options passed while tapping "›" several times must not all take effect; send only the last one, 2.5 s after the taps stop
                    if (key.equals("KFB_ROTATE")) {
                        handler.removeCallbacks(pendingRotate);
                        rotatePending = true;
                        pendingRotate = new Runnable() { @Override public void run() { rotatePending = false; HostLink.settings(line); } };
                        handler.postDelayed(pendingRotate, 2500);
                    } else HostLink.settings(line);
                }
            };
            if (dir < 0) {
                line.addView(Ui.button(this, "<", 26, false, l), new LinearLayout.LayoutParams(dp(72), dp(56)));
                LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, blk ? dp(56) : ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                if (blk) { vp.leftMargin = dp(6); vp.rightMargin = dp(6); }
                line.addView(val, vp);
            } else {
                line.addView(Ui.button(this, ">", 26, false, l), new LinearLayout.LayoutParams(dp(72), dp(56)));
            }
        }
        row.addView(line);
        list.addView(row);
    }

    // ---- Display & refresh ----------------------------------------------------------------------------------------------

    private void buildDisplay() {
        section(L.s("Preset", "档位"));
        stepper(L.s("Display preset", "显示档位"), L.s("Sets the refresh modes below in one go: Smooth (fast refresh first, greys filled in after stopping), Balanced, Quality (the driver picks the waveform and merges intermediate frames). Choose \"Custom\" to set the items below individually.",
                "一次定好下面的刷新方式：流畅（先快刷、停下再补灰度）、均衡、画质（驱动自动选波形，合并中间帧）。选“自定义”时按下面几项单独设。"),
            "KFB_SMOOTH", L.a(new String[] { "Custom", "Smooth", "Balanced", "Quality" }, new String[] { "自定义", "流畅", "均衡", "画质" }), new String[] { "0", "1", "2", "3" }, "0",
            new OnSet() { @Override public void set(String v) { smoothNote(v); } });
        smoothNote = Ui.text(this, "", 15, false);
        list.addView(smoothNote);
        smoothNote(host.get("KFB_SMOOTH"));
        section(L.s("Partial refresh (small changes on screen: tapping buttons, scrolling lists)", "局部刷新（屏幕上一小块变化：点按钮、翻列表）"));
        stepper(L.s("Partial refresh mode", "局部刷新方式"), L.s("Balanced: fast, little ghosting; Best greys: most accurate greys, a bit slower; Fastest: black and white only, most responsive, more ghosting; Auto: the driver chooses, like Kobo itself.",
                "均衡：快，残影少；灰度最准：颜色最准，稍慢；最快：只有黑白，最灵敏，残影多；自动：和 Kobo 自己一样由驱动选。"),
            "KFB_MODE", L.a(new String[] { "Balanced", "Best greys", "Fastest", "Auto (like Kobo)" }, new String[] { "均衡", "灰度最准", "最快", "自动（同 Kobo）" }), new String[] { "0", "1", "2", "3" }, "0", null);
        stepper(L.s("Fast scrolling", "快速滑动"), L.s("While scrolling or dragging a list, a fast black-and-white refresh follows your finger; about 0.3 s after stopping, a 16-level grey refresh redraws it (clearing ghosting). Text looks a bit rough while scrolling.",
                "滚动、拖动列表时先用黑白快刷跟上手指，停下约 0.3 秒后再用 16 级灰度补刷一遍（清掉残影）。滑动时字会粗糙一点。"),
            "KFB_SCROLLDU", L.a(new String[] { "Off (default)", "On" }, new String[] { "关（默认）", "开" }), new String[] { "0", "300" }, "0", null);
        stepper(L.s("Image greys", "图片灰度"), L.s("In Balanced mode, images (covers, avatars, photos) within small changes are refreshed with 16 grey levels instead of black-and-white dots; text still uses the fast refresh. Images take about 70 ms longer.",
                "均衡方式下，小块变化里是图片（封面、头像、照片）的部分用 16 级灰度刷，不再变成黑白点阵；文字照旧快刷。图片会慢约 70 毫秒。"),
            "KFB_IMG", L.a(new String[] { "Off (default)", "On" }, new String[] { "关（默认）", "开" }), new String[] { "0", "25" }, "0", null);
        section(L.s("Full-page refresh (turning pages, switching screens)", "整页刷新（翻页、换页面）"));
        stepper(L.s("Full-page threshold", "多大算整页"), L.s("When a change covers more than this much of the screen, the 16-level grey full-page waveform is used (clears ghosting, about 70 ms slower); smaller changes use partial refresh.",
                "一次变化超过屏幕的这么多，就用 16 级灰度的整页波形（清残影，约慢 70 毫秒）；小于它按局部刷新。"),
            "KFB_REAGL_MIN", L.a(new String[] { "30%", "Page turn (default)", "Half", "70%", "Almost full screen" }, new String[] { "三成", "翻页（默认）", "一半", "七成", "接近整屏" }), new String[] { "30", "35", "50", "70", "85" }, "35", null);
        stepper(L.s("Full refresh", "整屏闪刷"), L.s("Every this many pages, the whole screen flashes black and white to clear ghosting completely (like Kobo's \"Page refresh\").",
                "每翻这么多页，整个屏幕黑白闪一下，彻底清掉残影（和 Kobo 的“页面刷新”一样）。"),
            "KFB_FLASH", L.a(new String[] { "Not by page count", "Every page", "Every 3 pages", "Every 6 pages", "Every 8 pages", "Every 10 pages", "Every 20 pages" }, new String[] { "不按页数闪", "每页", "每 3 页", "每 6 页", "每 8 页", "每 10 页", "每 20 页" }),
            new String[] { "0", "1", "3", "6", "8", "10", "20" }, "6", null);
        if (HostLink.isKobo()) {
            section(L.s("Night mode & ghosting (e-ink)", "夜间与残影（墨水屏）"));
            stepper(L.s("Native night waveform (Eclipse)", "夜间原生波形（Eclipse）"), L.s("With system invert or an app's dark mode, switch automatically to the hardware GLKW16 / GCK16 waveforms: more even black backgrounds, sharper white text, and a gentle dark flash on full refresh.",
                    "在系统反色或应用深色模式下自动切换硬件 GLKW16 / GCK16 波形：黑底更匀、白字更锐利，全刷暗闪不刺眼。"),
                "KFB_ECLIPSE", L.a(new String[] { "Off", "On (default)" }, new String[] { "关", "开（默认）" }), new String[] { "0", "1" }, "1", null);
            stepper(L.s("Crush dark backgrounds to black", "暗底压纯黑"), L.s("On dark pages, push dark grey backgrounds (e.g. #181818) to pure black and slightly raise white-text contrast, removing blotchy ghosting on dark grey; turn off for dark comics.",
                    "暗色页面中把深灰背景（如 #181818）压成纯黑并轻提白字对比度，消除深灰底斑驳残影；看暗色漫画可设为关。"),
                "KFB_DARKCRUSH", L.a(new String[] { "Off", "Light", "Standard (default)", "Strong" }, new String[] { "关", "轻", "标准（默认）", "强" }), new String[] { "0", "24", "36", "48" }, "36", null);
            stepper(L.s("Clear ghosting after large images", "大图后自动清残影"), L.s("When leaving a page with large illustrations or dark blocks, do one full refresh to clear ghosting (also disabled when \"Not by page count\" is chosen).",
                    "离开包含大面积插图或深色块的页面时，自动做一次整屏全刷清残影（开启“不按页数闪”时同步停用）。"),
                "KFB_HEAVY_FLASH", L.a(new String[] { "Off", "On (default)" }, new String[] { "关", "开（默认）" }), new String[] { "0", "1" }, "1", null);
            stepper(L.s("Full refresh after other updates", "非翻页定时全刷"), L.s("After this many non-page-turn partial refreshes (opening the contents, pop-ups, text selection, etc.), do a full refresh to clear ghosting.",
                    "开关目录、弹窗、划词等非翻页局部刷新累计达到此次数后自动整屏清残影。"),
                "KFB_GCN", L.a(new String[] { "Off (default)", "Every 20", "Every 30", "Every 50" }, new String[] { "关（默认）", "每 20 次", "每 30 次", "每 50 次" }), new String[] { "0", "20", "30", "50" }, "0", null);
            stepper(L.s("Full refresh on app switch", "切换应用首屏全刷"), L.s("Do one full refresh on the first screen after switching to another app, so ghosting from the previous screen does not carry over.",
                    "切换到新应用的第一屏自动全刷一次，防止上一个界面的底影带入新页面。"),
                "KFB_NEWWIN", L.a(new String[] { "Off (default)", "On" }, new String[] { "关（默认）", "开" }), new String[] { "0", "1" }, "0", null);
            stepper(L.s("NEON text & glyph acceleration for all apps", "全局 NEON 文字与字形加速"), L.s("Also enable ARM NEON text/rectangle blending acceleration and an 8 MB glyph cache for apps other than WeRead (WeRead always uses 16 MB).",
                    "为微信读书以外的其他应用也启用 ARM NEON 文字/矩形混合加速与 8 MB 字形缓存（微信读书始终启用 16 MB）。"),
                "KFB_SKIA_OPT", L.a(new String[] { "WeRead only", "All apps (default)" }, new String[] { "仅微信读书", "所有应用（默认）" }), new String[] { "0", "1" }, "1", null);
            stepper(L.s("Darken text strokes", "文字笔锋加黑"), L.s("Apply an e-ink gamma boost to anti-aliased text edges in the Skia glyph blending layer, making thin serif strokes fuller and sharper without affecting the greys of covers and illustrations (takes effect on the next page turn).",
                    "在 Skia 字形混合层对文字抗锯齿边缘做 E-Ink Gamma 加黑，让宋体细横画与笔锋更饱满锐利，且完全不影响封面与插图灰阶（翻页即时生效）。"),
                "KFB_FONT_GAMMA", L.a(new String[] { "Off", "Light", "Medium (default)", "Strong" }, new String[] { "关", "轻度", "适中（默认）", "浓郁" }), new String[] { "0", "1", "2", "3" }, "2", null);
            stepper(L.s("Smart image dithering", "插图智能抖动"), L.s("With global dithering off, apply 4×4 Bayer ordered dithering only to grey illustrations / bookshelf covers on the page; body text keeps sharp, dither-free edges.",
                    "关闭全局抖动时，仅对页面中的灰度插图/书架封面块自动做 4×4 Bayer 有序抖动，正文文字区保持零抖动锐利边缘。"),
                "KFB_IMG_DITHER", L.a(new String[] { "Off", "On (default)" }, new String[] { "关", "开（默认）" }), new String[] { "0", "1" }, "1", null);
        }
        section(L.s("Image", "画面"));
        stepper(L.s("Light filter", "浅色过滤"), Panel.LIGHTF_DESC, "KFB_LIGHTF", Panel.LIGHTF_L, Panel.LIGHTF_V, "0", null);
        stepper(L.s("Darken", "深色加深"), Panel.DARKEN_DESC, "KFB_DARKEN", L.a(new String[] { "Off", "On" }, new String[] { "关", "开" }), new String[] { "0", "1" }, "0", null);
        LinearLayout r = new LinearLayout(this);
        r.setPadding(0, dp(12), 0, 0);
        r.addView(Ui.button(this, L.s("Full refresh now", "立即整屏刷新一次"), 17, false, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("clear"); }
        }), weight());
        list.addView(r);
    }

    private void smoothNote(String v) {
        if (smoothNote == null) return;
        boolean preset = v != null && !v.equals("0") && v.length() > 0;
        smoothNote.setText(preset ? L.s("The preset now decides the partial / full-page refresh modes, so changing the items below has no effect; set the preset to \"Custom\" to set them individually.",
            "现在由档位决定局部 / 整页刷新方式，下面两项改了也不起作用；要单独设先把档位改成“自定义”。") : "");
        smoothNote.setVisibility(preset ? View.VISIBLE : View.GONE);
    }

    // ---- System & performance ----------------------------------------------------------------------------------------------

    private void buildSystem() {
        boolean kobo = HostLink.isKobo();
        if (!kobo) {
            section("Wi-Fi");
            stepper(L.s("Wi-Fi power saving", "Wi-Fi 省电"), L.s("Auto: saves power normally, turned off temporarily while Transfer is on or during large downloads; Always: slow downloads, lowest power; Off while running: fast downloads, more power. Back in Kobo and on the screensaver, control always returns to Kobo.",
                    "自动：平时省电，传书开着或大量下载时临时关掉省电；始终省电：下载慢、最省电；运行时关闭：下载快、耗电多。回到 Kobo 和屏保时一律还给 Kobo。"),
                "WIFI_PS", L.a(new String[] { "Auto", "Always", "Off while running" }, new String[] { "自动", "始终省电", "运行时关闭" }), new String[] { "auto", "on", "off" }, "auto", null);
        }
        section(L.s("Memory", "内存"));
        stepper(L.s("Low-memory mode", "小内存模式"), kobo
                ? L.s("Auto: turned on for low-memory models (512 MB class); stops unneeded background services and tunes memory thresholds. Takes effect the next time Android starts.",
                    "自动：小内存机型（512 MB 级）自动开启，停掉不需要的后台服务并优化内存阈值。下次启动 Android 生效。")
                : L.s("Auto: turned on for models with less than about 700 MB of memory. When on, Kobo's library program is stopped to free memory, and returning to Kobo exits completely (coming back needs a reboot). Takes effect the next time Android starts.",
                    "自动：内存不到约 700 MB 的机型自动开。开着时 Kobo 的书库程序停掉腾内存、回 Kobo 完全退出（再进要重新开机）。下次启动 Android 生效。"),
            "LOWMEM", L.a(new String[] { "Auto", "On", "Off" }, new String[] { "自动", "开", "关" }), new String[] { "auto", "on", "off" }, "auto", null);
        if (!kobo) {
            stepper(L.s("Kobo UI while Android runs", "Android 运行时 Kobo 界面"), L.s("Pause only: fastest return to Kobo; Freeze: also freezes Kobo's background programs; Stop: frees the most memory, returning to Kobo takes about a minute. Auto: \"Stop\" in low-memory mode, otherwise \"Freeze\". Takes effect the next time Android starts.",
                    "只暂停：回 Kobo 最快；冻结：再把 Kobo 的后台程序冻住；停掉：腾出最多内存，回 Kobo 约一分钟。自动：小内存模式用“停掉”，否则“冻结”。下次启动 Android 生效。"),
                "KINDLE_UI", L.a(new String[] { "Auto", "Pause only", "Freeze", "Stop" }, new String[] { "自动", "只暂停", "冻结", "停掉" }), new String[] { "auto", "keep", "freeze", "stop" }, "auto", null);
        }
        section(L.s("App precompile", "应用预编译"));
        stepper(L.s("Optimise newly installed apps", "自动优化新装的应用"), L.s("After install, apps are compiled to machine code in the background so they open faster (WeRead cold start about twice as fast). Automatic optimisation starts after 5 minutes without touching the screen; "
                + "tap \"Optimise now\" below to start at once. It waits while the battery is low, memory is short, the app is in front, or Android is frozen.",
                "装好后在后台把应用编译成机器码，打开更快（微信读书冷启动约快一倍）。自动优化等你 5 分钟不碰屏幕才开始；"
                + "点下面的“立即优化”马上开始。电量低、内存不够、应用在前台、Android 冻结时都会先等。"),
            "APP_COMPILE", L.a(new String[] { "On", "Off" }, new String[] { "开", "关" }), new String[] { "auto", "off" }, "auto", null);
        compileView = Ui.text(this, "", 17, false);
        compileView.setPadding(0, dp(6), 0, dp(6));
        list.addView(compileView);
        LinearLayout r = new LinearLayout(this);
        r.addView(Ui.button(this, L.s("Optimise now", "立即优化"), 17, true, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("compile all"); compileView.setText(L.s("Got it, checking which apps need optimising…", "已收到，正在检查要优化的应用…")); }
        }), weight());
        list.addView(r);
        showCompile();
        // Update that line whenever the progress file changes (inotify, no polling)
        compileWatch = new CtlWatch.Listener() {
            @Override public void onCtl(final String path) {
                if ("compile.status".equals(path)) handler.post(new Runnable() { @Override public void run() { showCompile(); } });
            }
        };
        CtlWatch.add(compileWatch);
    }

    @Override protected void onPause() {
        super.onPause();
        if (rotatePending) { handler.removeCallbacks(pendingRotate); pendingRotate.run(); }
    }

    @Override protected void onDestroy() {
        if (compileWatch != null) CtlWatch.remove(compileWatch);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private String appName(String pkg) {
        try { return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)).toString(); }
        catch (Exception e) { return pkg; }
    }

    private void showCompile() {
        if (compileView == null) return;
        Map<String, String> m = HostLink.kv(HostLink.CTL + "compile.status");
        String st = m.get("state");
        String s;
        if (st == null) s = L.s("Status: nothing recorded yet (checks start 1 minute after boot)", "状态：还没有记录（开机 1 分钟后开始检查）");
        else if (st.equals("running")) s = L.s("Optimising ", "正在优化 ") + appName(String.valueOf(m.get("pkg"))) + L.s(" (", "（") + m.get("index") + " / " + m.get("total") + L.s(")", "）");
        else if (st.equals("waiting") || st.equals("paused")) {
            String r = m.get("reason"), msg = m.get("msg"), code = m.get("code"), pkg = m.get("pkg");
            String why = "battery".equals(r) ? L.s("battery low", "电量低") : "memory".equals(r) ? L.s("not enough memory", "内存不够") : "frozen".equals(r) ? L.s("Android is frozen", "Android 冻结中") : "off".equals(r) ? L.s("turned off", "已关闭") : String.valueOf(r);
            // Name the app being waited on (in front / still running in the background)
            String who = pkg != null && ("foreground".equals(code) || "running".equals(code)) ? appName(pkg) + (("foreground".equals(code)) ? L.s(" is in front, ", " 在前台，") : " ") : "";
            String head = "starting".equals(code) ? "" : st.equals("paused") ? L.s("Paused: ", "暂停：") : L.s("Waiting: ", "等待：");
            // If the host gave a ready-made sentence (what it waits for, when it starts), use it as is
            if (msg != null && msg.length() > 0) s = head + who + msg;
            else s = head + why + L.s("; continues when conditions are met", "，条件满足后继续");
            if ("1".equals(m.get("manual")) && !"starting".equals(code)) s = L.s("\"Optimise now\" pressed. ", "已按“立即优化”。") + s;
            long n = HostLink.num(m, "total", 0);
            if (n > 0) s += L.s("\n", "\n还有 ") + Math.max(1, n - HostLink.num(m, "index", 0)) + L.s(" apps left to optimise", " 个应用要优化");
        } else {
            String msg = m.get("msg");
            s = msg != null && msg.length() > 0 ? msg : L.s("Idle: no apps to optimise", "空闲：没有要优化的应用");
        }
        String last = m.get("last");
        if (last != null && last.length() > 0) {
            String[] a = last.split(" ");
            if (a.length >= 2) s += L.s("\nLast: ", "\n上一个：") + appName(a[0]) + (a[1].equals("ok") ? L.s(" done", " 完成") : L.s(" failed", " 失败")) + (a.length >= 3 ? L.s(" (", "（") + a[2] + L.s(" s)", " 秒）") : "");
        }
        compileView.setText(s);
    }
}
