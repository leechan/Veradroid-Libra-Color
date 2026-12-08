// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * App optimisation (long-press app → refresh mode, full-refresh interval, contrast, font size, keep in background): a separate set of settings per app; "Default" = use the global one.
 *
 * The options are a table ({@link Knob}): key, title, possible values. The host can add options or replace built-in ones (same key) in /dev/kfb/appknobs,
 * so the launcher shows new host settings without changes. One per line:
 * <pre>KEY|title|label=value,label=value…</pre>
 * "Default" is added automatically in front; lines starting with "#" are ignored. Saving only changes keys shown on this page; keys in the profile this page doesn't know are left as they are.
 * Keep in background is not a display setting; it's stored in the launcher's own prefs (Cleaner.keepAlive), this page is just another entry point;
 * if the host declares a KEEPALIVE key in appknobs, it's handed to the host (stored in the profile) and the launcher's pref is no longer used.
 */
public class AppDisplayActivity extends Activity {
    static final String KNOBS = HostLink.KFB + "appknobs";
    static final String KEEP_KEY = "KEEPALIVE";

    /** One option: labels[0] / values[0] is "Default" (value null = don't write this key). */
    static final class Knob {
        final String key, title;
        final String[] labels, values;
        Seg seg;
        Knob(String key, String title, String[] labels, String[] values) { this.key = key; this.title = title; this.labels = labels; this.values = values; }

        int index(String v) {
            if (v == null) return 0;
            for (int i = 1; i < values.length; i++) if (values[i].equals(v)) return i;
            return 0;
        }

        /** "KEY|title|label=value,label=value"; returns null if the format is wrong. */
        static Knob parse(String line) {
            if (line == null) return null;
            line = line.trim();
            if (line.length() == 0 || line.startsWith("#")) return null;
            String[] a = line.split("\\|", 3);
            if (a.length < 3 || !a[0].trim().matches("[A-Z][A-Z0-9_]{0,31}") || a[1].trim().length() == 0) return null;
            List<String> l = new ArrayList<String>(), v = new ArrayList<String>();
            l.add(L.s("Default", "跟随")); v.add(null);
            for (String o : a[2].split(",")) {
                int eq = o.lastIndexOf('=');
                if (eq <= 0 || eq == o.length() - 1) continue;
                String val = o.substring(eq + 1).trim();
                if (!val.matches("[0-9A-Za-z._-]{1,16}")) continue;
                l.add(o.substring(0, eq).trim()); v.add(val);
            }
            if (l.size() < 2) return null;
            return new Knob(a[0].trim(), a[1].trim(), l.toArray(new String[0]), v.toArray(new String[0]));
        }
    }

    static String[] withFollow(String... a) { String[] r = new String[a.length + 1]; r[0] = L.s("Default", "跟随"); System.arraycopy(a, 0, r, 1, a.length); return r; }
    static String[] vals(String... a) { String[] r = new String[a.length + 1]; System.arraycopy(a, 0, r, 1, a.length); return r; }

    /** Built-in options (KFB_* keys the host has always understood). hasScroll: the display bridge on old models has no fast scrolling / image greyscale. */
    static List<Knob> builtinKnobs(boolean hasScroll) {
        List<Knob> k = new ArrayList<Knob>();
        k.add(new Knob("KFB_MODE", L.s("Refresh mode", "刷新方式"), withFollow(L.s("Balanced", "均衡"), L.s("Best greyscale", "灰度最准"), L.s("Fastest", "最快")), vals("0", "1", "2")));
        k.add(new Knob("KFB_FLASH", L.s("Full refresh every N pages", "每几页全刷"), withFollow(L.s("Every page", "每页"), "3", "6", "10"), vals("1", "3", "6", "10")));
        if (hasScroll) {
            k.add(new Knob("KFB_SCROLLDU", L.s("Fast scrolling (quick black-and-white refresh while scrolling, greyscale filled in when it stops)", "快速滑动（滚动时先黑白快刷，停下再补灰度）"), withFollow(L.s("On", "开"), L.s("Off", "关")), vals("300", "0")));
            k.add(new Knob("KFB_IMG", L.s("Image greyscale (comics / images use 16 grey levels instead of black-and-white dithering)", "图片灰度（漫画 / 图片用 16 级灰，不用黑白点阵）"), withFollow(L.s("On", "开"), L.s("Off", "关")), vals("25", "0")));
        }
        k.add(new Knob("KFB_CONTRAST", L.s("Contrast", "对比度"), withFollow("1.0", "1.3", "1.5", "2.0", "2.5"), vals("1.0", "1.3", "1.5", "2.0", "2.5")));
        k.add(new Knob("KFB_LIGHTF", L.s("Light filter (light grey / beige backgrounds become pure white, fewer flashes)", "浅色过滤（浅灰 / 米色底变纯白，闪刷少）"), withFollow(L.s("Off", "关"), L.s("Weak", "弱"), L.s("Medium", "中"), L.s("Strong", "强")), vals("0", "1", "2", "3")));
        k.add(new Knob("KFB_DARKEN", L.s("Darken (light grey text becomes black)", "深色加深（浅灰字变黑）"), withFollow(L.s("Off", "关"), L.s("On", "开")), vals("0", "1")));
        k.add(new Knob("KFB_ANIM_MODE", L.s("Page-turn animation", "翻页动画"), withFollow(L.s("On", "开"), L.s("Off", "关")), vals("1", "0")));
        return k;
    }

    /** Built-in + host-declared (for the same key the host's replaces the built-in one; new keys go at the end). */
    static List<Knob> knobs(boolean hasScroll, List<String> hostLines) {
        List<Knob> k = builtinKnobs(hasScroll);
        if (hostLines != null) for (String line : hostLines) {
            Knob h = Knob.parse(line);
            if (h == null) continue;
            int at = -1;
            for (int i = 0; i < k.size(); i++) if (k.get(i).key.equals(h.key)) at = i;
            if (at >= 0) k.set(at, h); else k.add(h);
        }
        return k;
    }

    /** Write the values chosen on this page back into the spec: keys on this page are written per the choice ("Default" = removed), keys this page doesn't know are left as they are. */
    static String merge(String oldSpec, List<Knob> ks, int[] picked) {
        java.util.Map<String, String> m = AppProf.parse(oldSpec);
        for (int i = 0; i < ks.size(); i++) {
            Knob k = ks.get(i);
            int p = picked[i];
            if (p <= 0 || p >= k.values.length || k.values[p] == null) m.remove(k.key); else m.put(k.key, k.values[p]);
        }
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    static List<String> readLines(String path) {
        List<String> out = new ArrayList<String>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path));
            try { String l; while ((l = r.readLine()) != null && out.size() < 64) out.add(l); } finally { r.close(); }
        } catch (Exception ignored) { }
        return out;
    }

    private String pkg, label;
    private Seg font, keep;
    private List<Knob> knobs;
    private boolean newHost, hasScroll, hostKeep;
    private java.util.Map<String, String[]> table;
    private TextView status;
    private PageScrollView scroll;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        pkg = getIntent().getStringExtra("pkg");
        label = getIntent().getStringExtra("label");
        if (pkg == null) pkg = "";
        if (label == null || label.length() == 0) label = pkg;
        Window w = getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        w.setWindowAnimations(0);
        w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);

        newHost = AppProf.host();
        // The display bridge on old (legacy) models has no fast scrolling / image greyscale: hide them if the host's published settings lack these keys
        hasScroll = HostLink.kv(HostLink.KFB + "settings").containsKey("KFB_SCROLLDU");
        if (newHost) table = AppProf.table();
        knobs = knobs(hasScroll, newHost ? readLines(KNOBS) : null);
        for (Knob k : knobs) if (KEEP_KEY.equals(k.key)) hostKeep = true;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // Fixed header: back + title + restore default / done (buttons no longer scroll away with the list)
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.setPadding(dp(16), dp(10), dp(16), dp(8));
        hd.addView(Icons.bar(this, Icons.Kind.BACK, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        TextView t = Ui.text(this, label + L.s(" · App optimization", " · 应用优化"), 21, true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(10), 0, dp(8), 0);
        hd.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button restore = Ui.button(this, newHost ? L.s("Restore default", "恢复默认") : L.s("Reset to default", "恢复跟随"), 14, false, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Store.prefs(AppDisplayActivity.this, "home").edit().remove("appdisp_" + pkg).commit();
                AppFont.set(AppDisplayActivity.this, pkg, 0f);
                if (newHost) AppProf.save(pkg, ""); else HostLink.cmd("appdisp home");
                finish();
            }
        });
        restore.setMinWidth(0); restore.setMinimumWidth(0);
        restore.setPadding(dp(12), dp(4), dp(12), dp(4));
        hd.addView(restore);
        Button done = Ui.button(this, L.s("Done", "完成"), 14, true, new View.OnClickListener() {
            @Override public void onClick(View v) { save(); finish(); }
        });
        done.setMinWidth(0); done.setMinimumWidth(0);
        done.setPadding(dp(16), dp(4), dp(16), dp(4));
        hd.addView(done);
        root.addView(hd);
        root.addView(Ui.rule(this, 2, Color.BLACK));

        // Only the list area scrolls
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(4), dp(18), dp(16));
        String src = newHost ? AppProf.lookup(table, pkg)[0] : "";
        TextView hint = Ui.text(this, (newHost
            ? (src.startsWith("u") ? L.s("This app has its own settings. ", "已为这个应用单独设置。") : src.equals("b") ? L.s("Currently using the built-in recommendation (", "现在用的是内置推荐（") + AppProf.summary(AppProf.lookup(table, pkg)[1]) + L.s("). ", "）。") : L.s("Currently following the global settings. ", "现在跟随全局设置。"))
              + L.s("\"Default\" uses the global settings; changes apply as soon as you save, and are switched in automatically when you go to this app. \"Restore default\" goes back to the built-in recommendation. ", "“跟随”用全局设置；保存后马上生效，切到这个应用时自动换上。“恢复默认”回到内置推荐。")
            : L.s("\"Default\" uses the global settings; changes apply the next time this app opens. ", "“跟随”用全局设置；改完下次打开这个应用时生效。")) + L.s("The font size is only used while this app is in front; the global font size returns on the launcher.", "字号只在这个应用在前台时用，回到桌面恢复全局字号。"), 14, false);
        hint.setTextColor(Blocks.on(this) ? Color.BLACK : Color.DKGRAY);
        hint.setPadding(0, dp(8), 0, dp(8));
        content.addView(hint);

        for (Knob k : knobs) {
            if (!newHost && !k.key.startsWith("KFB_")) continue;   // old hosts only know appdisp's KFB_* keys
            k.seg = seg(content, k.title, k.labels);
        }
        font = seg(content, L.s("Font size (Small 0.85× · Normal · Large 1.4× · Extra large 2×)", "字号（小 0.85 倍 · 标准 · 大 1.4 倍 · 特大 2 倍）"), AppFont.LABELS);
        if (!hostKeep && Cleaner.userApp(this, pkg))
            keep = seg(content, L.s("Keep in background (not closed by automatic cleanup or \"Close all\"; same switch as the lock in the app switcher)", "保持后台（不被自动清理和“全部关闭”关掉；切换应用里的锁是同一个开关）"), L.a(new String[] { "Off", "On" }, new String[] { "关", "开" }));

        status = Ui.text(this, "", 13, false); status.setTextColor(Blocks.on(this) ? Color.BLACK : Color.DKGRAY);
        status.setPadding(0, dp(10), 0, dp(6)); content.addView(status);

        scroll = new PageScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        load();
        // Occasionally the first frame isn't refreshed by the display bridge, so the UI is "there but not on screen": force a full redraw once after opening (no flash)
        getWindow().getDecorView().postDelayed(new Runnable() { @Override public void run() { HostLink.epd("REDRAW"); } }, 450);
    }

    /** Hardware page keys: page through the list (same as other pages). */
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        int dir = 0;
        if (code == KeyEvent.KEYCODE_PAGE_DOWN || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_DPAD_DOWN) dir = 1;
        else if (code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_DPAD_UP) dir = -1;
        if (dir != 0 && scroll != null) {
            if (e.getRepeatCount() == 0 && scroll.page(dir)) scroll.postInvalidate();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    private Seg seg(LinearLayout root, String title, String[] labels) {
        TextView h = Ui.text(this, title, 14, true); h.setTextColor(Blocks.on(this) ? Color.BLACK : Color.DKGRAY);
        h.setPadding(0, dp(10), 0, dp(4)); root.addView(h);
        Seg s = new Seg(this, labels, 13, null);
        root.addView(s, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    private String currentSpec() {
        return newHost ? AppProf.lookup(table, pkg)[1] : Store.prefs(this, "home").getString("appdisp_" + pkg, "");
    }

    private void load() {
        java.util.Map<String, String> m = AppProf.parse(currentSpec());
        for (Knob k : knobs) if (k.seg != null) k.seg.select(k.index(m.get(k.key)));
        font.select(AppFont.index(AppFont.get(this, pkg)));
        if (keep != null) keep.select(Cleaner.keepAlive(this, pkg) ? 1 : 0);
    }

    private void save() {
        int[] picked = new int[knobs.size()];
        for (int i = 0; i < picked.length; i++) picked[i] = knobs.get(i).seg == null ? -1 : knobs.get(i).seg.selected();
        // Keys not shown on this page (seg == null) are left alone: merge would remove them for -1, so take them out of the list first
        List<Knob> shown = new ArrayList<Knob>();
        List<Integer> sp = new ArrayList<Integer>();
        for (int i = 0; i < picked.length; i++) if (picked[i] >= 0) { shown.add(knobs.get(i)); sp.add(picked[i]); }
        int[] p2 = new int[sp.size()];
        for (int i = 0; i < p2.length; i++) p2[i] = sp.get(i);
        String spec = merge(currentSpec(), shown, p2);
        AppFont.set(this, pkg, AppFont.VALUES[Math.max(0, font.selected())]);
        if (keep != null) Cleaner.setKeepAlive(this, pkg, keep.selected() == 1);
        if (newHost) {
            // Everything set to "Default": apps with a built-in recommendation are saved as "-" (otherwise the built-in one comes back), others have their line deleted
            AppProf.save(pkg, spec.length() > 0 ? spec : AppProf.builtin(table, pkg) ? "-" : "");
            return;
        }
        Store.prefs(this, "home").edit().putString("appdisp_" + pkg, spec).commit();
        HostLink.cmd(spec.length() == 0 ? "appdisp home" : "appdisp " + pkg + "|" + spec);
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
