package com.veradroid.home;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

/**
 * "Blocks" progress cards built from the host's progress status files (/dev/kfb/ctl/*.status, KEY=value, written by host/pw6/boot/lib/progress.sh and cmd.sh):
 *   update.status   system update (installer bootstrap.sh, offline update localupdate.sh, launcher "Check and update")
 *   apkinst.status  APK install (Transfer page / store / OTA via the host install command; the veradroid/apps folder via after_boot)
 *   compile.status  background app optimisation (compile.sh)
 * Learns about file changes only through {@link CtlWatch} (the single FileObserver on the ctl directory), no extra watchers. E-ink: a card redraws at most once
 * every 2 s and only setText()s text that changed; a running card advances its "elapsed" time every 5 s (only that line changes).
 */
final class TaskCards {
    static final String UPDATE = "update.status", APK = "apkinst.status", COMPILE = "compile.status";

    private TaskCards() { }

    static Map<String, String> read(String name) {
        Map<String, String> m = HostLink.kv(HostLink.CTL + name);
        Map<String, String> r = new HashMap<String, String>();
        for (Map.Entry<String, String> e : m.entrySet()) r.put(e.getKey(), e.getValue().replace("\\n", "\n"));
        return r;
    }

    static long num(Map<String, String> m, String k, long def) {
        try { return Long.parseLong(m.get(k).trim()); } catch (Exception e) { return def; }
    }

    static String mmss(long s) {
        if (s < 0) s = 0;
        return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
                         : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }

    static long now() { return System.currentTimeMillis() / 1000; }

    static boolean active(String state) {
        return state != null && !"done".equals(state) && !"error".equals(state) && !"paused".equals(state) && state.length() > 0;
    }

    static String stepShort(String id) {
        if ("net".equals(id)) return L.s("Network", "网络");
        if ("dl".equals(id)) return L.s("Download", "下载");
        if ("copy".equals(id)) return L.s("Read", "读取");
        if ("verify".equals(id)) return L.s("Verify", "校验");
        if ("unpack".equals(id)) return L.s("Unpack", "解压");
        if ("backup".equals(id)) return L.s("Backup", "备份");
        if ("disk".equals(id)) return L.s("Disk", "建盘");
        if ("install".equals(id)) return L.s("Install", "安装");
        if ("boot".equals(id)) return L.s("Boot", "开机");
        return id;
    }

    static String stepCaps(String id) {
        if ("net".equals(id)) return "Network check";
        if ("dl".equals(id)) return "Download";
        if ("copy".equals(id)) return "Offline package";
        if ("verify".equals(id)) return "Verify";
        if ("unpack".equals(id)) return "Unpack";
        if ("backup".equals(id)) return "Backup";
        if ("disk".equals(id)) return "System disk";
        if ("install".equals(id)) return "Install";
        if ("boot".equals(id)) return "First boot";
        return "System update";
    }

    /** One line of the step list: finished ones as "■ Download", the current one white on black, pending ones as "□ Verify", separated by "→". */
    static CharSequence stepLine(String steps, String cur, boolean finished) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        if (steps == null || steps.length() == 0) return b;
        String[] s = steps.split(",");
        boolean past = !finished;
        for (int i = 0; i < s.length; i++) {
            if (i > 0) b.append("  →  ");
            boolean isCur = !finished && s[i].equals(cur);
            if (isCur) past = false;
            int st = b.length();
            if (isCur) {
                b.append(" ").append(stepShort(s[i])).append(" ");
                b.setSpan(new BackgroundColorSpan(Color.BLACK), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new ForegroundColorSpan(Color.WHITE), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                b.setSpan(new StyleSpan(Typeface.BOLD), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                boolean done = finished || (past && cur != null && cur.length() > 0 && steps.indexOf(cur) >= 0);
                b.append(done ? "■ " : "□ ").append(stepShort(s[i]));
            }
        }
        return b;
    }

    static void set(TextView t, CharSequence s) {
        CharSequence o = t.getText();
        if (o == null || !o.toString().equals(s == null ? "" : s.toString())) t.setText(s);
        int v = s == null || s.length() == 0 ? View.GONE : View.VISIBLE;
        if (t.getVisibility() != v) t.setVisibility(v);
    }

    /** Small English caption: never shown if the user turned off "English captions". */
    static void setCaps(TextView t, String en) {
        if (!Blocks.caps(t.getContext())) { if (t.getVisibility() != View.GONE) t.setVisibility(View.GONE); return; }
        set(t, en == null ? "" : en.toUpperCase(java.util.Locale.US));
    }

    /** Common skeleton: shadowed frame, black title bar, English caption + elapsed time, bold title + percentage, block bar, two description lines, step line. */
    abstract static class Base extends LinearLayout implements CtlWatch.Listener {
        final String file;
        final Handler h = new Handler(Looper.getMainLooper());
        final TextView head, caps, elapsed, title, pct, l1, l2, steps;
        final Blocks.BlockBar bar;
        final LinearLayout extra;
        long lastDraw;
        boolean pending, attached;
        Map<String, String> m = new HashMap<String, String>();

        Base(Context c, String file, int blocks, boolean compact) {
            super(c);
            this.file = file;
            setOrientation(VERTICAL);
            setBackground(Blocks.frame(c));
            int st = Blocks.stroke(c), sh = Blocks.shade(c);
            setPadding(st, st, st + sh, st + sh);
            head = Blocks.header(c, "");
            addView(head, Blocks.match());
            LinearLayout in = new LinearLayout(c);
            in.setOrientation(VERTICAL);
            int p = Ui.dp(c, compact ? 10 : 14);
            in.setPadding(p, Ui.dp(c, 8), p, Ui.dp(c, 10));
            LinearLayout r0 = new LinearLayout(c);
            r0.setGravity(Gravity.CENTER_VERTICAL);
            caps = Blocks.cap(c, "");
            r0.addView(caps, Blocks.weight(1));
            elapsed = Ui.text(c, "", 12, true);
            r0.addView(elapsed);
            in.addView(r0, Blocks.match());
            LinearLayout r1 = new LinearLayout(c);
            r1.setGravity(Gravity.CENTER_VERTICAL);
            title = Ui.text(c, "", compact ? 17 : 22, true);
            r1.addView(title, Blocks.weight(1));
            pct = Ui.text(c, "", compact ? 18 : 26, true);
            r1.addView(pct);
            in.addView(r1, Blocks.match());
            bar = new Blocks.BlockBar(c, blocks);
            bar.noPercent();
            bar.setMax(100);
            LinearLayout.LayoutParams bp = Blocks.match(); bp.topMargin = Ui.dp(c, 6);
            in.addView(bar, bp);
            l1 = Ui.text(c, "", compact ? 14 : 16, true);
            l1.setPadding(0, Ui.dp(c, 6), 0, 0);
            in.addView(l1, Blocks.match());
            l2 = Ui.text(c, "", compact ? 12 : 14, false);
            l2.setPadding(0, Ui.dp(c, 4), 0, 0);
            in.addView(l2, Blocks.match());
            steps = Ui.text(c, "", compact ? 12 : 14, false);
            steps.setPadding(0, Ui.dp(c, 8), 0, 0);
            in.addView(steps, Blocks.match());
            extra = new LinearLayout(c);
            extra.setGravity(Gravity.CENTER_VERTICAL);
            in.addView(extra, Blocks.match());
            addView(in, Blocks.match());
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            attached = true;
            CtlWatch.add(this);
            refresh();
        }

        @Override protected void onDetachedFromWindow() {
            attached = false;
            CtlWatch.remove(this);
            h.removeCallbacksAndMessages(null);
            pending = false;
            super.onDetachedFromWindow();
        }

        @Override public void onCtl(String name) {
            if (!file.equals(name)) return;
            h.post(new Runnable() { @Override public void run() { schedule(); } });
        }

        private final Runnable redraw = new Runnable() { @Override public void run() { pending = false; refresh(); } };
        private final Runnable tick = new Runnable() { @Override public void run() { if (attached) { tickElapsed(); h.postDelayed(this, 5000); } } };

        /** Draw at most every 2 s: the file is written once a second (while downloading); the e-ink screen doesn't refresh every second with it. */
        void schedule() {
            if (pending) return;
            long wait = 2000 - (System.currentTimeMillis() - lastDraw);
            if (wait <= 0) refresh();
            else { pending = true; h.postDelayed(redraw, wait); }
        }

        void refresh() {
            lastDraw = System.currentTimeMillis();
            m = read(file);
            bind(m);
            h.removeCallbacks(tick);
            if (attached && getVisibility() == VISIBLE && active(m.get("state"))) h.postDelayed(tick, 5000);
        }

        /** Elapsed time: the elapsed (or start) the host last wrote, plus the seconds since it was written. */
        long elapsedNow(Map<String, String> m) {
            long t = num(m, "time", 0), st = num(m, "start", 0), e = num(m, "elapsed", -1);
            if (e >= 0 && t > 0) return e + Math.max(0, now() - t);
            if (st > 0) return now() - st;
            return -1;
        }

        void tickElapsed() {
            long e = elapsedNow(m);
            set(elapsed, e >= 0 ? L.s("Elapsed ", "已用 ") + mmss(e) : "");
            long age = now() - num(m, "time", now());
            if (age > 90 && active(m.get("state"))) set(l2, staleText(age));
        }

        String staleText(long age) {
            return L.s("No new progress for ", "已经 ") + (age / 60) + L.s(" min: it may have been interrupted. You can try again in a while; the log is in veradroid/logs/install.log on the Kobo (older versions: veradroid-install.log in the root folder).", " 分钟没有新的进度：可能已经中断。可以过一会儿再试一次，日志在 Kobo 的 veradroid/logs/install.log（老版本在根目录的 veradroid-install.log）。"); // root-legacy
        }

        void showIf(boolean v) { int x = v ? VISIBLE : GONE; if (getVisibility() != x) setVisibility(x); }

        abstract void bind(Map<String, String> m);
    }

    /** System update (full card on the About page; compact = small card on the Me page). */
    static final class Update extends Base {
        final boolean compact;
        Update(Context c, boolean compact) { super(c, UPDATE, 20, compact); this.compact = compact; setVisibility(GONE); }

        @Override void bind(Map<String, String> m) {
            String state = m.get("state");
            long age = now() - num(m, "time", 0);
            boolean act = active(state) && age < 3600;
            boolean recent = ("done".equals(state) || "error".equals(state)) && age < (compact ? 600 : 1800);
            showIf(act || recent);
            if (!(act || recent)) return;
            String mode = m.get("mode");
            String who = "auto".equals(mode) ? L.s("Background auto-update", "后台自动更新") : "local".equals(mode) ? L.s("Offline update", "离线更新") : L.s("System update", "系统更新");
            String stepsCsv = m.get("steps");
            String step = m.get("step");
            int idx = (int) num(m, "index", 0), n = stepsCsv == null ? 0 : stepsCsv.split(",").length;
            if ("error".equals(state)) set(head, who + L.s(" didn't finish · code ", "没有完成 · 代码 ") + (m.get("code") == null ? "?" : m.get("code")));
            else if ("done".equals(state)) set(head, "latest".equals(m.get("result")) ? who + L.s(" · Up to date", " · 已是最新") : who + L.s(" · Done", " · 完成"));
            else set(head, who + (idx > 0 && n > 0 ? L.s(" · Step ", " · 第 ") + idx + L.s(" of ", " 步 / 共 ") + n + L.s("", " 步") : ""));
            setCaps(caps, stepCaps(step));
            String label = m.get("label");
            set(title, label == null ? L.s("Preparing", "正在准备") : label);
            long p = num(m, "pct", -1);
            set(pct, act && p >= 0 ? p + "%" : "");
            bar.setValue(p >= 0 ? (int) p : "done".equals(state) ? 100 : 0);
            bar.setVisibility(act || "done".equals(state) ? VISIBLE : GONE);
            set(l1, m.get("line1"));
            String two = m.get("line2");
            if (act && age > 90) two = staleText(age);
            if (compact && two != null && two.indexOf('\n') > 0) two = two.substring(0, two.indexOf('\n'));
            set(l2, two);
            set(steps, compact ? "" : stepLine(stepsCsv, step, "done".equals(state)));
            long e = elapsedNow(m);
            set(elapsed, act && e >= 0 ? L.s("Elapsed ", "已用 ") + mmss(e) : "");
        }
    }

    /** APK install: which one is being installed and for how long; done / failed stays for 10 minutes. */
    static final class Apk extends Base {
        Apk(Context c) { super(c, APK, 12, true); setVisibility(GONE); bar.setVisibility(GONE); }
        @Override void bind(Map<String, String> m) {
            String state = m.get("state");
            long age = now() - num(m, "time", 0);
            boolean act = "installing".equals(state) && age < 1800;
            boolean recent = ("done".equals(state) || "error".equals(state)) && age < 600;
            showIf(act || recent);
            if (!(act || recent)) return;
            String name = m.get("name") == null ? "" : m.get("name");
            set(head, act ? L.s("Installing app", "正在安装应用") : "done".equals(state) ? L.s("App installed", "应用已装好") : L.s("App not installed", "应用没有装上"));
            setCaps(caps, "Install app");
            set(title, name);
            set(pct, "");
            long e = elapsedNow(m);
            set(elapsed, act && e >= 0 ? L.s("Elapsed ", "已用 ") + mmss(e) : "");
            set(l1, act ? L.s("Large apps take a few minutes (the system is optimising them); it appears on the Apps page when done", "大的应用要装几分钟（系统在优化它），装好会自动出现在应用页") : "");
            String r = m.get("result");
            set(l2, "error".equals(state) ? r : "");
            set(steps, "");
        }
        @Override String staleText(long age) { return ""; }
    }

    /** Background app optimisation (compile.sh): number done / total, app name. */
    static final class Compile extends Base {
        Compile(Context c) { super(c, COMPILE, 12, true); setVisibility(GONE); }
        @Override void bind(Map<String, String> m) {
            String state = m.get("state");
            long age = now() - num(m, "time", now());
            boolean run = "running".equals(state);
            // The user tapped "Optimise now" (host writes manual=1) and it's still waiting: show it too, with what it's waiting for, so it doesn't look unresponsive
            boolean wait = !run && "1".equals(m.get("manual")) && ("waiting".equals(state) || "paused".equals(state));
            showIf(run || wait);
            if (!run && !wait) return;
            long i = num(m, "index", 0), n = num(m, "total", 0);
            if (wait) {
                String msg = m.get("msg");
                set(head, L.s("Waiting to optimise apps", "等待优化应用") + (n > 0 ? L.s(" · ", " · 还有 ") + Math.max(1, n - i) + L.s(" left", "") : ""));
                setCaps(caps, "Optimizing apps · waiting");
                String code = m.get("code");
                set(title, ("foreground".equals(code) || "running".equals(code)) ? label(getContext(), m.get("pkg")) : "");
                set(pct, "");
                bar.setValue(n > 0 ? (int) (i * 100 / n) : 0);
                set(l1, msg != null && msg.length() > 0 ? msg : L.s("Starts as soon as conditions are met", "条件满足后马上开始"));
                set(l2, ""); set(steps, ""); set(elapsed, "");
                return;
            }
            set(head, L.s("Optimising apps", "正在优化应用") + (n > 0 ? " " + i + " / " + n : ""));
            setCaps(caps, "Optimizing apps");
            set(title, label(getContext(), m.get("pkg")));
            set(pct, n > 0 ? (i * 100 / n) + "%" : "");
            bar.setValue(n > 0 ? (int) (i * 100 / n) : 0);
            set(l1, L.s("Optimised apps open faster; done slowly in the background without getting in your way", "优化好的应用打开更快；在后台慢慢做，不影响使用"));
            set(l2, "");
            set(steps, "");
            set(elapsed, "");
        }
        @Override String staleText(long age) { return ""; }
        static String label(Context c, String pkg) {
            if (pkg == null) return "";
            try {
                android.content.pm.PackageManager pm = c.getPackageManager();
                return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (Throwable t) { return pkg; }
        }
    }

    /** Me page: what's running in the background (update / app install / app optimisation), one small card each; the whole strip is hidden when there's nothing. */
    static LinearLayout strip(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(new Update(c, true), Blocks.gap(c, 8));
        l.addView(new Apk(c), Blocks.gap(c, 8));
        l.addView(new Compile(c), Blocks.gap(c, 8));
        return l;
    }
}
