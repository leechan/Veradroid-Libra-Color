package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings → Device & updates → Backed-up data: how much space the backups made by the installer before each update take
 * (in veradroid/backup on Kobo), with the option to delete unwanted ones.
 * Also handles the "Backup before update" setting ({@link #choose}): settings, reading progress and books (default) / settings and reading progress only / no backup.
 *
 * veradroid/ is not visible inside the container, so listing and deleting are done by the host (boot/lib/backup.sh) via the admin request {@link HostReq} (other apps cannot fake it):
 *   backups                 list (kv: i.N.where / name / kind / kb / time / light / lock, n, total_kb, free_kb, mode, busy, pending)
 *   backupdel new|root NAME  delete one; backupdel all deletes everything deletable. Names come from the host's list; the host builds the path itself and accepts only a fixed format
 *   updatebackup MODE        change the setting
 * While installing, or before this update's backup has been checked against the library on first boot, the host refuses deletion
 * (lock=install / verify); this page then shows "In use, cannot delete yet".
 */
public class BackupActivity extends Activity {
    static final String[] MODE_V = { "full", "light", "off" };
    static final String[] MODE_L = L.a(new String[] { "Settings, reading progress and books", "Settings and reading progress only", "No backup" },
        new String[] { "设置、阅读进度和书", "只备份设置和阅读进度", "不备份" });
    static final String OFF_WARN = L.s("Without a backup, books and reading progress cannot be restored if an update goes wrong.", "不备份时，更新出问题无法恢复书和阅读进度。");

    private final Handler handler = new Handler();
    private LinearLayout list;
    private PageScrollView sv;
    private TextView pageNo;
    private Map<String, String> st;
    private volatile boolean busy;

    // ------------------------------------------------------------------ setting: backup before update

    /** Current mode (published by the host in /dev/kfb/settings); default when an older host lacks it. */
    static int mode() {
        String v = HostLink.kv(HostLink.KFB + "settings").get("UPDATE_BACKUP");
        for (int i = 0; i < MODE_V.length; i++) if (MODE_V[i].equals(v)) return i;
        return 0;
    }
    static boolean off() { return mode() == 2; }

    /** Description for the row on the settings page. */
    static String desc() {
        String s = L.s("Back up on Kobo before a system update, restored automatically if the update goes wrong. By default backs up settings, reading progress and books up to 300 MB. Current: ",
            "更新系统前先在 Kobo 上备份，更新出问题时自动找回。默认备份设置、阅读进度和 300 MB 以内的书。当前：") + MODE_L[mode()] + L.s(".", "。");
        if (off()) s += L.s("\nNote: ", "\n注意：") + OFF_WARN;
        return s;
    }

    /** Choose the mode; "No backup" asks for confirmation first. done runs after the change (main thread). */
    static void choose(final Activity a, final Runnable done) {
        new VeraDialog.Builder(a).title(L.s("Backup before update", "更新前备份")).items(new String[] {
                MODE_L[0] + L.s(" (default)", "（默认）"), MODE_L[1] + L.s(" (no books, uses less space)", "（书不备份，占地方少）"), MODE_L[2] }, new VeraDialog.OnPick() {
            @Override public void onPick(final int which) {
                if (which != 2) { setMode(a, which, done); return; }
                new VeraDialog.Builder(a).title(L.s("Turn off backup before update?", "关闭更新前备份？"))
                    .message(L.s("Future system updates will not make a backup.\n\n", "以后更新系统时不再备份。\n\n") + OFF_WARN
                        + L.s("\n\nThe library is still checked after an update and missing files are recorded, but they cannot be recovered. Existing backups are not deleted.",
                            "\n\n更新后照样核对书库，少了文件会记下来，但找不回来。已经有的备份不会删。"))
                    .negative(L.s("Cancel", "取消"), null)
                    .positive(L.s("No backup", "不备份"), new Runnable() { @Override public void run() { setMode(a, 2, done); } }).show();
            }
        }).selected(mode()).negative(L.s("Cancel", "取消"), null).show();
    }

    private static void setMode(final Activity a, final int idx, final Runnable done) {
        new Thread(new Runnable() { @Override public void run() {
            byte[] r = HostReq.run(a, "updatebackup", MODE_V[idx], null, 15000);
            final Map<String, String> m = HostReq.kv(r);
            final boolean ok = "1".equals(m.get("ok")) && MODE_V[idx].equals(m.get("mode"));
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                VeraToast.show(a, ok ? L.s("Backup before update: ", "更新前备份：") + MODE_L[idx] : L.s("Could not change it (no response from the host; VeraDroid may need updating first)", "没能改（宿主没有回应，可能要先更新 VeraDroid）"));
                if (done != null) new Handler(Looper.getMainLooper()).postDelayed(done, 300);
            } });
        } }, "backup-mode").start();
    }

    // ------------------------------------------------------------------ page

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);
        TextView title = Ui.text(this, L.s("Backed-up data", "已备份的数据"), 30, true);
        title.setPadding(0, dp(8), 0, dp(8));
        page.addView(title);
        sv = new PageScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(Ui.button(this, L.s("Back", "返回"), 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(Ui.button(this, L.s("Previous", "上一页"), 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { if (sv.page(-1)) sv.firePage(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        pageNo = Ui.text(this, "", 14, false);
        pageNo.setGravity(Gravity.CENTER);
        actions.addView(pageNo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(Ui.button(this, L.s("Next", "下一页"), 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { if (sv.page(1)) sv.firePage(); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(Ui.button(this, L.s("Refresh", "刷新"), 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { ask(null, null); }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(actions);
        sv.setOnPage(new Runnable() { @Override public void run() { pages(); } });
        Blocks.restyle(this, page, title, actions, "Backups");
        line(L.s("Reading…", "正在读取…"), 18, false);
    }

    private void pages() {
        int n = sv.pages();
        pageNo.setText(n > 1 ? sv.currentPage() + " / " + n : "");
    }

    /** Ask the host (verb = null: list; otherwise backupdel arg); every reply carries the new list. */
    private void ask(final String verb, final String arg) {
        if (busy) return;
        busy = true;
        if (verb != null) { list.removeAllViews(); line(L.s("Deleting…", "正在删除…"), 20, true); }
        new Thread(new Runnable() { @Override public void run() {
            byte[] r = verb == null ? HostReq.run(BackupActivity.this, "backups", null, null, 30000)
                                    : HostReq.run(BackupActivity.this, verb, arg, null, 120000);
            final Map<String, String> m = HostReq.kv(r);
            handler.post(new Runnable() { @Override public void run() {
                busy = false;
                if (isFinishing()) return;
                if (verb != null) {
                    int n = HostLink.num(m, "deleted", 0);
                    if (n > 0) VeraToast.show(BackupActivity.this, L.s("Deleted ", "已删除 ") + n + L.s(", freed ", " 份，空出 ") + size(HostLink.num(m, "freed_kb", 0)));
                    else if ("inuse".equals(m.get("error"))) VeraToast.show(BackupActivity.this, L.s("In use, cannot delete yet", "正在使用，暂不能删"));
                    else VeraToast.show(BackupActivity.this, L.s("Nothing deleted (", "没有删除（") + (m.isEmpty() ? L.s("no response from the host", "宿主没有回应") : L.s("refused by the host", "宿主拒绝了")) + L.s(")", "）"));
                }
                st = m;
                render();
            } });
        } }, "backups").start();
    }

    private static final class Item {
        String where, name, kind, time, lock; int kb; boolean light;
        boolean locked() { return lock != null && lock.length() > 0; }
    }

    private List<Item> items() {
        List<Item> l = new ArrayList<Item>();
        int n = HostLink.num(st, "n", 0);
        for (int i = 1; i <= n && i <= 200; i++) {
            Item it = new Item();
            it.where = st.get("i." + i + ".where"); it.name = st.get("i." + i + ".name"); it.kind = st.get("i." + i + ".kind");
            it.time = st.get("i." + i + ".time"); it.lock = st.get("i." + i + ".lock");
            it.kb = HostLink.num(st, "i." + i + ".kb", 0); it.light = "1".equals(st.get("i." + i + ".light"));
            if (it.where == null || it.name == null) continue;
            l.add(it);
        }
        return l;
    }

    static String size(int kb) {
        if (kb < 1024) return kb + " KB";
        if (kb < 1024 * 1024) return String.format(Locale.US, "%.1f MB", kb / 1024f);
        return String.format(Locale.US, "%.2f GB", kb / (1024f * 1024f));
    }

    static String kindLabel(String kind, boolean light) {
        if ("user".equals(kind)) return light ? L.s("Pre-update backup (settings and reading progress)", "更新前备份（设置和阅读进度）") : L.s("Pre-update backup", "更新前备份");
        if ("cc".equals(kind)) return L.s("Kobo library index", "Kobo 书库索引");
        if ("docs".equals(kind)) return L.s("Old library backup", "旧版书库备份");
        if ("docsr".equals(kind)) return L.s("Old library backup (already restored once)", "旧版书库备份（已恢复过一次）");
        if ("media".equals(kind)) return L.s("Internal storage left after uninstall", "卸载时留下的内部存储");
        return L.s("Backup", "备份");
    }

    private static String what(Item it) {
        if ("user".equals(it.kind)) return it.light ? L.s("Settings, reading progress and notes, no books.", "设置、阅读进度和笔记，不含书。") : L.s("Settings, reading progress, notes and some books.", "设置、阅读进度、笔记和一部分书。");
        if ("cc".equals(it.kind)) return L.s("Kobo's own library catalogue database, used if the library has problems.", "Kobo 自己的书库目录数据库，书库出问题时用。");
        if ("docs".equals(it.kind)) return L.s("Library backup made by an older version; the next update uses it once to restore missing books.", "老版本做的书库备份，下次更新时会用它补回缺的书一次。");
        if ("docsr".equals(it.kind)) return L.s("Library backup made by an older version; already used to restore books.", "老版本做的书库备份，已经用来补过书。");
        if ("media".equals(it.kind)) return L.s("Android internal storage (books, downloaded files) left when VeraDroid was uninstalled; put back on reinstall.", "卸载 VeraDroid 时留下的 Android 内部存储（书、下载的文件），重新安装时放回去。");
        return "";
    }

    private void render() {
        list.removeAllViews();
        if (st == null || st.isEmpty() || !"1".equals(st.get("ok"))) {
            line(L.s("Cannot read backup information. This system version does not support it yet; please update VeraDroid first.", "读不到备份信息。这一版的系统还不支持，请先更新 VeraDroid。"), 18, false);
            return;
        }
        final List<Item> items = items();
        int deletable = 0, delKb = 0;
        for (Item it : items) if (!it.locked()) { deletable++; delKb += it.kb; }
        line(L.s("", "共 ") + items.size() + L.s(" backups, using ", " 份，占 ") + size(HostLink.num(st, "total_kb", 0)) + L.s("; Kobo free: ", "；Kobo 剩余 ") + size(HostLink.num(st, "free_kb", 0)) + L.s(".", "。"), 18, true);
        // current setting + change
        LinearLayout mr = new LinearLayout(this);
        mr.setGravity(Gravity.CENTER_VERTICAL);
        mr.setPadding(0, dp(4), 0, dp(4));
        int mi = 0;
        for (int i = 0; i < MODE_V.length; i++) if (MODE_V[i].equals(st.get("mode"))) mi = i;
        TextView mt = Ui.text(this, L.s("Backup before update: ", "更新前备份：") + MODE_L[mi] + (mi == 2 ? "\n" + OFF_WARN : ""), 15, mi == 2);
        mr.addView(mt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        mr.addView(Ui.button(this, L.s("Change", "更改"), 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { choose(BackupActivity.this, new Runnable() { @Override public void run() { ask(null, null); } }); }
        }));
        list.addView(mr);
        String last = lastLine();
        if (last != null) line(last, 14, false);
        if ("1".equals(st.get("busy"))) line(L.s("An update is being installed; delete after it finishes.", "正在安装更新，等装完再删。"), 15, true);
        else if ("1".equals(st.get("pending"))) line(L.s("This update's backup can be deleted only after the library has been checked on first boot.", "这次更新的备份要等第一次开机核对完书库才能删。"), 14, false);
        list.addView(Ui.rule(this, 2, Color.BLACK));
        if (items.isEmpty()) { line(L.s("No backups.", "没有备份。"), 18, false); pagesLater(); return; }
        for (final Item it : items) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(8), 0, dp(8));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(Ui.text(this, kindLabel(it.kind, it.light), 18, true));
            String sub = (it.time == null || it.time.length() == 0 ? "" : it.time + " · ") + size(it.kb);
            if ("root".equals(it.where)) sub += L.s(" · in the Kobo root folder (old location)", " · 在 Kobo 根目录（旧版位置）");
            col.addView(Ui.text(this, sub, 14, false));
            String w = what(it);
            if (w.length() > 0) col.addView(Ui.text(this, w, 13, false));
            r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (it.locked()) {
                TextView lk = Ui.text(this, L.s("In use\ncannot delete yet", "正在使用\n暂不能删"), 14, true);
                lk.setGravity(Gravity.CENTER);
                r.addView(lk);
            } else {
                r.addView(Ui.button(this, L.s("Delete", "删除"), 15, false, new View.OnClickListener() {
                    @Override public void onClick(View v) { confirmOne(it); }
                }));
            }
            list.addView(r);
            list.addView(Ui.rule(this, 1, Color.BLACK));
        }
        if (deletable > 0) {
            final int dn = deletable, dk = delKb;
            LinearLayout ar = new LinearLayout(this);
            ar.setPadding(0, dp(12), 0, dp(4));
            ar.addView(Ui.button(this, L.s("Delete all (", "全部删除（") + dn + L.s(", ", " 份，") + size(dk) + L.s(")", "）"), 16, true, new View.OnClickListener() {
                @Override public void onClick(View v) { confirmAll(items, dn, dk); }
            }), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            list.addView(ar);
        }
        pagesLater();
    }

    private void pagesLater() { sv.scrollTo(0, 0); handler.postDelayed(new Runnable() { @Override public void run() { pages(); } }, 100); }

    private String lastLine() {
        String r = st.get("last.result"), s = st.get("last.stamp");
        if (r == null || r.length() == 0) return null;
        String when = s != null && s.matches("\\d{8}-\\d{6}") ? s.substring(0, 4) + "-" + s.substring(4, 6) + "-" + s.substring(6, 8) + " " + s.substring(9, 11) + ":" + s.substring(11, 13) + " " : "";
        String lu = L.s("Last update (", "上次更新（") + when.trim() + L.s("): ", "）：");
        if (r.equals("ok")) return lu + L.s("backed up", "已备份") + ("light".equals(st.get("last.kind")) && !"light".equals(st.get("last.mode")) ? L.s("; not enough space, so only settings and reading progress", "，空间不够只备份了设置和阅读进度") : "") + L.s(".", "。");
        if (r.equals("off")) return lu + L.s("backup was off, no backup made.", "备份已关闭，没有备份。");
        if (r.equals("nospace")) return lu + L.s("not enough space, no backup made.", "空间不够，没有备份。");
        if (r.equals("failed")) return lu + L.s("backup failed, no backup made.", "备份失败，没有备份。");
        return null;
    }

    private void confirmOne(final Item it) {
        String msg = kindLabel(it.kind, it.light) + (it.time == null || it.time.length() == 0 ? "" : L.s(", ", "，") + it.time) + L.s(", ", "，") + size(it.kb) + L.s(".\n", "。\n")
            + what(it) + L.s("\n\nDeleted backups cannot be recovered.", "\n\n删除后不能恢复。");
        new VeraDialog.Builder(this).title(L.s("Delete this backup?", "删除这份备份？")).message(msg).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Delete", "删除"), new Runnable() { @Override public void run() { ask("backupdel", it.where + " " + it.name); } }).show();
    }

    private void confirmAll(List<Item> items, int n, int kb) {
        StringBuilder sb = new StringBuilder(L.s("These ", "会删除下面 ") + n + L.s(" backups will be deleted, ", " 份，共 ") + size(kb) + L.s(" in total:\n", "：\n"));
        int shown = 0, kept = 0;
        for (Item it : items) {
            if (it.locked()) { kept++; continue; }
            if (shown++ < 8) sb.append("· ").append(kindLabel(it.kind, it.light)).append(it.time == null || it.time.length() == 0 ? "" : " " + it.time).append(L.s(", ", "，")).append(size(it.kb)).append("\n");
        }
        if (shown > 8) sb.append(L.s("· ", "· 另外 ")).append(shown - 8).append(L.s(" more\n", " 份\n"));
        if (kept > 0) sb.append(L.s("", "正在使用的 ")).append(kept).append(L.s(" in use will not be deleted.\n", " 份不删。\n"));
        sb.append(L.s("\nDeleted backups cannot be recovered. If a later update goes wrong, these backups will not be there to restore data.", "\n删除后不能恢复。之后更新出问题时，就没有这些备份可以找回数据了。"));
        new VeraDialog.Builder(this).title(L.s("Delete all?", "全部删除？")).message(sb.toString()).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Delete all", "全部删除"), new Runnable() { @Override public void run() { ask("backupdel", "all"); } }).show();
    }

    private void line(String s, float sp, boolean bold) {
        TextView t = Ui.text(this, s, sp, bold);
        t.setPadding(0, dp(6), 0, dp(6));
        list.addView(t);
    }

    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onResume() {
        super.onResume();
        StatusBarService.setSuppressed(true);
        StatusBarService.refresh(this);
        ask(null, null);
    }
    @Override protected void onPause() {
        StatusBarService.setSuppressed(false);
        StatusBarService.refresh(this);
        super.onPause();
    }
}
