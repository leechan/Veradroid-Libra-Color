// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Map;

/**
 * Settings → Device & updates → Storage: how big the Android system disk (an image file on Kobo storage) is,
 * how much is used, and grow or shrink it.
 * Host side is boot/lib/storage.sh: `storage info` writes the numbers to ctl/storage (st.key=value, in MB);
 * the reply to `storage resize N` goes to ctl/storage.result. PW6 has no image (shares space with Kobo), so
 * only free space is shown here.
 */
public class StorageActivity extends Activity {
    private static final String INFO = HostLink.CTL + "storage", RESULT = HostLink.CTL + "storage.result";
    private final Handler handler = new Handler();
    private LinearLayout list;
    private Map<String, String> st;
    private int target = -1;
    private TextView targetView, hintView;
    private Button applyBtn;
    private long asked;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);
        TextView title = Ui.text(this, L.s("Storage", "存储空间"), 30, true);
        title.setPadding(0, dp(8), 0, dp(8));
        page.addView(title);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(Ui.button(this, L.s("Back", "返回"), 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(Ui.button(this, L.s("Refresh", "刷新"), 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { ask(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(actions);
        Blocks.restyle(this, page, title, actions, "Storage / space");
        line(L.s("Reading…", "正在读取…"), 18, false);
    }

    /** Ask the host for the numbers once; redraw when the reply file appears (or is updated). No reply in 5 s means the host is too old. */
    private void ask() {
        asked = System.currentTimeMillis();
        final long before = new File(INFO).lastModified();
        HostLink.cmd("storage info");
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(new Runnable() {
            int n = 0;
            @Override public void run() {
                File f = new File(INFO);
                if (f.isFile() && f.lastModified() != before || (f.isFile() && n >= 12)) { st = HostLink.kv(INFO); render(); return; }
                if (++n > 25) { list.removeAllViews(); line(L.s("Can't read storage info. This system version doesn't support resizing; please update VeraDroid first.", "读不到存储信息。这一版的系统不支持调整，请先更新 VeraDroid。"), 18, false); return; }
                handler.postDelayed(this, 200);
            }
        }, 200);
    }

    private int n(String k) { return HostLink.num(st, "st." + k, 0); }

    static String size(int mb) {
        if (mb < 1024) return mb + " MB";
        return String.format(java.util.Locale.US, "%.1f GB", mb / 1024f);
    }

    private void render() {
        list.removeAllViews();
        targetView = null; applyBtn = null; hintView = null;
        if ("shared".equals(st.get("st.mode"))) {
            line(L.s("Shares space with Kobo, no resizing needed", "与 Kobo 共用空间，无需调整"), 22, true);
            bar(L.s("Kobo storage", "Kobo 存储"), n("kindle_total") - n("kindle_free"), n("kindle_total"),
                L.s("Free ", "剩余 ") + size(n("kindle_free")) + L.s(" of ", " / 共 ") + size(n("kindle_total")));
            line(L.s("On this device Android uses Kobo's free space directly: books and apps take what they need and give it back when deleted.",
                "这台机器上 Android 直接用 Kobo 的剩余空间：书和应用占多少就用多少，删掉就还回去。"), 16, false);
            return;
        }
        if (!"image".equals(st.get("st.mode"))) { line(L.s("Can't read storage info.", "读不到存储信息。"), 18, false); return; }
        final int image = n("image"), min = n("min"), max = n("max");
        bar(L.s("Android storage (system, apps and books)", "Android 存储（系统、应用和书）"), n("used"), Math.max(1, n("total")),
            L.s("Used ", "已用 ") + size(n("used")) + L.s(", free ", "，剩余 ") + size(n("free")) + L.s(" of ", " / 共 ") + size(image));
        bar(L.s("Kobo side", "Kobo 这边"), Math.max(0, n("kindle_total") - n("kindle_free")), Math.max(1, n("kindle_total")),
            L.s("Free ", "剩余 ") + size(n("kindle_free")) + L.s(" of ", " / 共 ") + size(n("kindle_total")));
        list.addView(Ui.rule(this, 2, Color.BLACK));

        if ("1".equals(st.get("st.busy"))) { line(L.s("Resizing, please wait…", "正在调整，请稍候…"), 18, true); return; }
        if (target < 0) target = image;
        target = Math.max(min, Math.min(max, target));
        list.addView(Blocks.sectionTitle(this, L.s("Resize", "调整大小"), 20));
        String range = L.s("Range ", "可调范围 ") + size(min) + " – " + size(max) + L.s(". ", "。");
        if ("fat".equals(st.get("st.cap"))) range += L.s("Kobo storage is FAT, so a single file is at most 4 GB.", "Kobo 存储是 FAT 格式，单个文件最大 4 GB。");
        else range += L.s("Always leaves Kobo at least ", "始终给 Kobo 留至少 ") + n("keep") + L.s(" MB.", " MB。");
        line(range, 15, false);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(4));
        row.addView(Ui.button(this, "－256", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { pick(target - 256, min, max, image); }
        }));
        targetView = Ui.text(this, "", 24, true);
        targetView.setGravity(Gravity.CENTER);
        row.addView(targetView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(Ui.button(this, "＋256", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { pick(target + 256, min, max, image); }
        }));
        list.addView(row);

        // A few common sizes: only those within range, plus "Min" and "Max"
        ArrayList<Integer> c = new ArrayList<Integer>();
        if (min < image) c.add(min);
        for (int v : new int[] { 1536, 2048, 3072, 4096, 6144, 8192 }) if (v > min && v < max && Math.abs(v - image) >= 16 && !c.contains(v)) c.add(v);
        if (max > image && !c.contains(max)) c.add(max);
        LinearLayout presets = new LinearLayout(this);
        presets.setPadding(0, dp(4), 0, dp(4));
        for (final int v : c) {
            String label = v == min ? L.s("Min ", "最小 ") + size(v) : v == max ? L.s("Max ", "最大 ") + size(v) : size(v);
            Button pb = Ui.button(this, label, 14, false, new View.OnClickListener() {
                @Override public void onClick(View x) { pick(v, min, max, image); }
            });
            presets.addView(pb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (presets.getChildCount() == 4) { list.addView(presets); presets = new LinearLayout(this); presets.setPadding(0, dp(4), 0, dp(4)); }
        }
        if (presets.getChildCount() > 0) list.addView(presets);

        hintView = Ui.text(this, "", 15, false);
        hintView.setPadding(0, dp(6), 0, dp(6));
        list.addView(hintView);
        applyBtn = Ui.button(this, L.s("Resize", "调整"), 18, true, new View.OnClickListener() {
            @Override public void onClick(View v) { confirmResize(image); }
        });
        list.addView(applyBtn);
        pick(target, min, max, image);
        list.addView(Ui.rule(this, 1, Color.BLACK));

        final boolean auto = !"0".equals(st.get("st.auto"));
        LinearLayout ar = new LinearLayout(this);
        ar.setGravity(Gravity.CENTER_VERTICAL);
        ar.setPadding(0, dp(10), 0, dp(10));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Ui.text(this, L.s("Grow automatically when nearly full", "快满时自动扩大"), 20, true));
        col.addView(Ui.text(this, L.s("When less than 200 MB is free and Kobo has room, grows by 512 MB each time.", "剩余不到 200 MB、Kobo 还有地方时，每次扩大 512 MB。"), 14, false));
        ar.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ar.addView(Ui.button(this, auto ? L.s("On", "开") : L.s("Off", "关"), 16, auto, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("storage auto " + (auto ? "off" : "on")); handler.postDelayed(new Runnable() { @Override public void run() { ask(); } }, 300); }
        }));
        list.addView(ar);
        list.addView(Ui.rule(this, 1, Color.BLACK));
        String last = lastLine();
        if (last != null) line(last, 14, false);
        if (st.get("st.pending") != null) line(L.s("Will grow to ", "下次启动 VeraDroid 时会自动扩大到 ") + size(n("pending")) + L.s(" the next time VeraDroid starts.", "。"), 14, false);
    }

    private void pick(int v, int min, int max, int image) {
        target = Math.max(min, Math.min(max, v));
        if (targetView == null) return;
        targetView.setText(size(target) + (target == image ? L.s(" (current)", "（现在）") : ""));
        boolean change = Math.abs(target - image) >= 16;
        applyBtn.setVisibility(change ? View.VISIBLE : View.INVISIBLE);   // pure black and white: don't draw a grey "disabled" button
        String hint;
        if (!change) hint = max <= image && min >= image ? L.s("Can't resize now: already at the smallest / largest usable size.", "现在不能调整：已经是能用的最小 / 最大值。") : L.s("Pick a size, then tap \"Resize\".", "选一个大小，再点“调整”。");
        else if (target > image && "1".equals(st.get("st.online"))) hint = L.s("Grow by ", "扩大 ") + size(target - image) + L.s(": done in place, no Android restart needed.", "：直接完成，不用重启 Android。");
        else if (target > image) hint = L.s("Grow by ", "扩大 ") + size(target - image) + L.s(": Android has to shut down and restart, takes a few minutes.", "：Android 要关闭再重新启动，约几分钟。");
        else hint = L.s("Shrink by ", "缩小 ") + size(image - target) + L.s(" and give the space back to Kobo: Android has to shut down and restart, takes a few minutes.", "，这些空间还给 Kobo：Android 要关闭再重新启动，约几分钟。");
        hintView.setText(hint);
    }

    private void confirmResize(final int image) {
        final int to = target;
        boolean online = to > image && "1".equals(st.get("st.online"));
        String msg = online
            ? L.s("Grow Android storage from ", "把 Android 存储从 ") + size(image) + L.s(" to ", " 扩大到 ") + size(to) + L.s(". No restart; takes a few seconds to a minute.", "。不用重启，几秒到一分钟完成。")
            : L.s("Resize Android storage from ", "把 Android 存储从 ") + size(image) + (to > image ? L.s(" to ", " 扩大到 ") : L.s(" to ", " 缩小到 ")) + size(to) + L.s(".\n\n", "。\n\n")
              + L.s("Android will shut down, show progress on screen and restart automatically when done (a few minutes). Running apps will be closed.\n",
                    "Android 会关闭，屏幕上显示进度，完成后自动重新启动（约几分钟）。正在运行的应用会被关掉。\n")
              + L.s("Don't power off or restart the Kobo meanwhile; charge first if the battery is low. Books and app data are not affected.",
                    "期间请不要关机或重启 Kobo；电量低时请先充电。书和应用数据不受影响。");
        new VeraDialog.Builder(this).title(L.s("Resize storage?", "调整存储空间？")).message(msg).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Resize", "调整"), new Runnable() { @Override public void run() { send(to); } }).show();
    }

    private void send(final int to) {
        new File(RESULT).delete();
        HostLink.cmd("storage resize " + to);
        list.removeAllViews();
        line(L.s("Resizing, please wait…", "正在调整，请稍候…"), 20, true);
        line(L.s("Growing in place can stay here for tens of seconds (on FAT Kobo storage the new space has to be actually written).",
            "在线扩大时这里会停留几十秒（Kobo 存储是 FAT 格式时要真的写满新增的空间）。"), 14, false);
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(new Runnable() {
            int n = 0;
            @Override public void run() {
                File f = new File(RESULT);
                if (f.isFile()) {
                    Map<String, String> r = HostLink.kv(RESULT);
                    if ("1".equals(r.get("ok")) && "offline".equals(r.get("mode"))) return;   // Android is about to be shut down
                    if ("1".equals(r.get("ok"))) VeraToast.show(StorageActivity.this, L.s("Resized to ", "已调整为 ") + size(to));
                    else VeraToast.show(StorageActivity.this, L.s("Not resized: ", "没有调整：") + reason(r.get("error")));
                    target = -1; ask(); return;
                }
                if (++n > 1500) { ask(); return; }
                handler.postDelayed(this, 400);
            }
        }, 400);
    }

    static String reason(String e) {
        if (e == null) return L.s("no reply from the host", "宿主没有答复");
        if (e.equals("small")) return L.s("smaller than the space already used plus a safety margin", "比已经用掉的空间加安全余量还小");
        if (e.equals("nospace")) return L.s("not enough free space on Kobo (256 MB must stay free for Kobo)", "Kobo 剩余空间不够（要给 Kobo 留 256 MB）");
        if (e.equals("fatlimit")) return L.s("Kobo storage is FAT, a single file is at most 4 GB", "Kobo 存储是 FAT 格式，单个文件最大 4 GB");
        if (e.equals("toobig")) return L.s("over the limit", "超过上限");
        if (e.equals("same")) return L.s("same as the current size", "和现在一样大");
        if (e.equals("busy")) return L.s("the previous resize hasn't finished", "上一次调整还没结束");
        if (e.equals("battery")) return L.s("battery too low, please charge first", "电量太低，请先充电");
        if (e.equals("shared")) return L.s("this device shares space with Kobo, no resizing needed", "这台机器与 Kobo 共用空间，无需调整");
        if (e.equals("notool")) return L.s("resize tool missing", "缺少调整工具");
        if (e.equals("extend")) return L.s("can't write to Kobo storage (not enough space?)", "Kobo 存储写不进去（空间不够？）");
        if (e.equals("fsck") || e.equals("fsck-after")) return L.s("file system check failed", "文件系统检查没通过");
        if (e.equals("interrupted")) return L.s("interrupted last time, restored to the original", "上次被中断，已恢复原样");
        return e;
    }

    private String lastLine() {
        String r = st.get("st.last.result");
        if (r == null) return null;
        String op = "grow".equals(st.get("st.last.op")) ? L.s("grow", "扩大") : "shrink".equals(st.get("st.last.op")) ? L.s("shrink", "缩小") : L.s("resize", "调整");
        String when = st.get("st.last.time") == null ? "" : st.get("st.last.time") + " ";
        if (r.equals("ok")) return L.s("Last: ", "上次：") + when + op + L.s(" to ", "到 ") + size(n("last.to")) + L.s(", succeeded.", "，成功。");
        if (r.equals("rolledback")) return L.s("Last: ", "上次：") + when + op + L.s(" was interrupted and rolled back (", "被中断，已恢复原样（") + size(n("last.to")) + L.s("); data unchanged.", "），数据没有变化。");
        return L.s("Last: ", "上次：") + when + op + L.s(" didn't finish (", "没有完成（") + reason(st.get("st.last.reason")) + L.s("); data unchanged.", "），数据没有变化。");
    }

    private void line(String s, float sp, boolean bold) {
        TextView t = Ui.text(this, s, sp, bold);
        t.setPadding(0, dp(6), 0, dp(6));
        list.addView(t);
    }

    private void bar(String name, int used, int total, String detail) {
        TextView h = Ui.text(this, name, 18, true);
        h.setPadding(0, dp(10), 0, dp(4));
        list.addView(h);
        if (Blocks.on(this)) {   // Blocks style: 20-cell block level bar (display only)
            Blocks.BlockBar bb = new Blocks.BlockBar(this, 20);
            bb.setMax(Math.max(1, total));
            bb.setValue(Math.max(0, used));
            list.addView(bb, Blocks.match());
        } else {
        LevelBar lb = new LevelBar(this);
        lb.setEnabled(false);
        lb.setMax(Math.max(1, total));
        lb.setValue(Math.max(0, used));
        list.addView(lb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));
        }
        TextView d = Ui.text(this, detail, 15, false);
        d.setPadding(0, dp(4), 0, dp(8));
        list.addView(d);
    }

    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onResume() {
        super.onResume();
        StatusBarService.setSuppressed(true);
        StatusBarService.refresh(this);
        ask();
    }
    @Override protected void onPause() {
        handler.removeCallbacksAndMessages(null);
        StatusBarService.setSuppressed(false);
        StatusBarService.refresh(this);
        super.onPause();
    }
}
