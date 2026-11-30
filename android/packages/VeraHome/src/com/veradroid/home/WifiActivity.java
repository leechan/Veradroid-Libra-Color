// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 无线网络：Kobo（com.lab126.wifid）里存过的网络，点一个就切过去；“附近的网络”扫一遍，没连过的输入密码就能连。
 * 列表、扫描和切换都交给宿主（wifilist / wifiscan / wificonnect），这里只显示：ctl/wifi.list 一行一个，第一个字符 '*' = 当前连着的；
 * ctl/wifi.scan 一行一个（已保存 y/n、要密码 y/n、信号、加密、名字，用 TAB 分开）。
 * 网络名以 UTF-8 十六进制发给宿主。新网络的密码不走命令通道（所有应用都能写、会进日志），用 HostReq 的 wifipsk 交给宿主。
 * 不轮询：用 inotify 等文件出现。
 */
public class WifiActivity extends Activity {
    private static final String LOADING = "正在读取…";
    private final Handler handler = new Handler();
    private LinearLayout list;
    private TextView status;
    private CtlWatch.Listener watch;
    private String pending;            // 正在切换的网络名
    private String lastList = null;    // 上次画出来的列表原文：没变就不重画（墨水屏）

    static void open(Context c) {
        Intent i = new Intent(c, WifiActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        c.startActivity(i);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Window w = getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        w.setWindowAnimations(0);
        w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(18), dp(12), dp(18), dp(12));
        blk = Blocks.on(this);
        if (blk) { buildBlocks(root); return; }

        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL); hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(Icons.bar(this, Icons.Kind.BACK, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        TextView t = Ui.text(this, "Wi-Fi 网络", 24, true); t.setPadding(dp(10), 0, 0, 0);
        hd.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        hd.addView(Ui.button(this, "附近的网络", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { scan(); }
        }));
        hd.addView(Ui.button(this, "刷新", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { status.setText(LOADING); HostLink.cmd("wifilist"); }
        }));
        root.addView(hd);
        root.addView(Ui.rule(this, 2, Color.BLACK));

        TextView hint = Ui.text(this, "下面是在 Kobo 上连过并保存的网络，点一个就切换过去。要连新的网络，点“附近的网络”，选一个输入密码。", 14, false);
        hint.setTextColor(Color.DKGRAY); hint.setPadding(0, dp(8), 0, dp(4));
        root.addView(hint);
        status = Ui.text(this, LOADING, 15, false); status.setPadding(0, dp(6), 0, dp(6));
        root.addView(status);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        PageScrollView sv = new PageScrollView(this);
        sv.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.noOverlay(this);
        startWatch();
    }

    /** 方块风格：页头 + 说明 + 分页列表（一页整数行，翻页条），每行一个已保存的网络。 */
    private boolean blk;
    private Blocks.PagedList paged;
    private final List<String> names = new ArrayList<String>();
    private String current;

    private void buildBlocks(LinearLayout root) {
        root.setPadding(0, Blocks.statusInset(this), 0, dp(10));
        LinearLayout btns = new LinearLayout(this);
        btns.addView(Blocks.button(this, "附近", false, new View.OnClickListener() {
            @Override public void onClick(View v) { scan(); }
        }));
        View gap = new View(this);
        btns.addView(gap, new LinearLayout.LayoutParams(dp(8), 1));
        btns.addView(Blocks.button(this, "刷新", false, new View.OnClickListener() {
            @Override public void onClick(View v) { status.setText(LOADING); HostLink.cmd("wifilist"); }
        }));
        root.addView(Blocks.activityHead(this, "Network / Wi-Fi", "Wi-Fi 网络", btns));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), 0, dp(16), 0);
        TextView hint = Ui.text(this, "下面是在 Kobo 上连过并保存的网络，点一个就切换过去。要连新的网络，点右上角“附近”，选一个输入密码。", 13, false);
        body.addView(hint);
        status = Ui.text(this, LOADING, 15, true);
        status.setPadding(0, dp(8), 0, dp(8));
        body.addView(status);
        paged = new Blocks.PagedList(this, 64, new Blocks.PagedList.Rows() {
            @Override public int count() { return names.size(); }
            @Override public View row(int i) {
                final String n = names.get(i);
                boolean on = n.equals(current);
                View right = on ? Blocks.chip(WifiActivity.this, "已连接") : Blocks.button(WifiActivity.this, "切换", false, new View.OnClickListener() {
                    @Override public void onClick(View v) { connect(n); }
                });
                return Blocks.listRow(WifiActivity.this, Icons.Kind.WIFI, 22, n, on ? "当前网络" : null, right);
            }
        });
        paged.setEmpty(Blocks.empty(this, Icons.Kind.WIFI, 20, "没有读到已保存的网络", "点右上角“附近”，选一个网络输入密码", false));
        body.addView(paged, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        Ui.noOverlay(this);
        startWatch();
    }

    private void startWatch() {
        watch = new CtlWatch.Listener() {
            @Override public void onCtl(final String path) {
                if (!"wifi.list".equals(path) && !"wifi.result".equals(path) && !"wifi.scan".equals(path)) return;
                handler.post(new Runnable() { @Override public void run() { changed(path); } });
            }
        };
        CtlWatch.add(watch);
        new java.io.File(HostLink.CTL + "wifi.result").delete();
        HostLink.cmd("wifilist");
        // 宿主没回（旧版宿主没有这条命令）：几秒后就按“没有列表”显示，不让人一直等
        handler.postDelayed(new Runnable() { @Override public void run() { if (lastList == null) render(read("wifi.list")); } }, 5000);
    }

    @Override protected void onDestroy() {
        if (watch != null) CtlWatch.remove(watch);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void changed(String file) {
        if (isFinishing()) return;
        if ("wifi.list".equals(file)) { render(read("wifi.list")); return; }
        if ("wifi.scan".equals(file)) { showScan(read("wifi.scan")); return; }   // 慢一点的结果也要显示，别因为超时就丢掉
        if (pending == null) return;   // 忽略进入页面前残留的旧 wifi.result
        Map<String, String> m = HostLink.kv(HostLink.CTL + "wifi.result");
        String name = unhex(m.get("essid"));
        if (name == null) name = pending == null ? "" : pending;
        if ("1".equals(m.get("ok"))) status.setText("已连接：" + name);
        else {
            String e = m.get("error");
            boolean fresh = newNet != null && newNet.equals(name);
            String why = "timeout".equals(e) ? (fresh ? "没有连上：密码可能不对，或者信号太弱" : "没有连上：可能不在信号范围内，或者路由器的密码改过（改过的话请在 Kobo 设置里重新连一次）")
                : "auth".equals(e) ? "密码不对，路由器拒绝了连接，请重新输入"
                : "noip".equals(e) ? "已经连上路由器，但没拿到地址（路由器的 DHCP 没回应）。等几秒再试一次"
                : "busy".equals(e) ? "上一次操作还没结束，等几秒再试"
                : "notfound".equals(e) ? "附近没有找到这个网络，靠近路由器后再试"
                : "needpsk".equals(e) ? "这个网络需要密码"
                : "badpsk".equals(e) ? "密码要 8–63 个字符，不能含有英文引号 \" 或反斜杠 \\"
                : "nodev".equals(e) ? "Wi-Fi 模块没有就绪（休眠后可能卡住了）：重启机器（长按电源键）后再连"
                : "create".equals(e) ? "Wi-Fi 服务没有接受这个网络，重启机器后再试"
                : "wifioff".equals(e) ? "Wi-Fi 打不开（飞行模式是不是开着？）"
                : "not saved".equals(e) ? "Kobo 里没有这个已保存的网络"
                : "网络名里有特殊字符，请在 Kobo 设置里连接";
            String back = unhex(m.get("restored")), kept = unhex(m.get("kept"));
            status.setText("连接 " + name + " 失败：" + why + (back != null && back.length() > 0 ? "。已回到原来的网络 " + back + "。"
                : kept != null && kept.length() > 0 ? "。仍连着原来的网络 " + kept + "。" : "。"));
        }
        pending = null; newNet = null;
    }

    private String read(String name) {
        StringBuilder sb = new StringBuilder();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(HostLink.CTL + name), "UTF-8"));
            String l;
            while ((l = r.readLine()) != null) sb.append(l).append('\n');
            r.close();
        } catch (Exception ignored) { }
        return sb.toString();
    }

    private void render(String raw) {
        // 只清掉“正在读取…”；切换结果（宿主先写结果、再重写列表）要留着给人看
        if (LOADING.equals(status.getText().toString())) status.setText("");
        if (raw.equals(lastList)) return;
        lastList = raw;
        if (blk) {
            names.clear(); current = null;
            for (String l : raw.split("\n")) {
                if (l.length() < 2) continue;
                String n = unescape(l.substring(1));
                if (l.charAt(0) == '*') current = n;
                if (!names.contains(n)) names.add(n);
            }
            paged.refresh();
            return;
        }
        list.removeAllViews();
        List<String> names = new ArrayList<String>();
        current = null;
        for (String l : raw.split("\n")) {
            if (l.length() < 2) continue;
            String n = unescape(l.substring(1));
            if (l.charAt(0) == '*') current = n;
            if (!names.contains(n)) names.add(n);
        }
        if (names.isEmpty()) {
            TextView e = Ui.text(this, "没有读到已保存的网络。", 17, false);
            e.setPadding(0, dp(16), 0, dp(16));
            list.addView(e);
            return;
        }
        for (final String n : names) {
            final boolean on = n.equals(current);
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(4), dp(14), dp(4), dp(14));
            r.addView(new Icons.IconView(this, Icons.Kind.WIFI), new LinearLayout.LayoutParams(dp(22), dp(22)));
            TextView tn = Ui.text(this, n, 19, on);
            tn.setPadding(dp(12), 0, dp(8), 0);
            tn.setSingleLine(true);
            tn.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(tn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView st = Ui.text(this, on ? "已连接" : "切换", 16, on);
            r.addView(st);
            if (!on) r.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { connect(n); }
            });
            list.addView(r);
            list.addView(Ui.rule(this, 1, Color.LTGRAY));
        }
    }

    // ------------------------------------------------------------------ 附近的网络

    private boolean scanning;
    private String newNet;   // 刚输入密码的新网络（连不上时提示可能是密码不对）

    private void scan() {
        if (pending != null) { status.setText("正在切换到 " + pending + "，请稍等…"); return; }
        if (scanning) return;            // 已经在扫：宿主那边一次扫描要等 dwel，连点只会互相打断
        scanning = true;
        status.setText("正在搜索附近的网络…（最多 1 分钟）");
        new java.io.File(HostLink.CTL + "wifi.scan").delete();
        new java.io.File(HostLink.CTL + "wifi.scan.meta").delete();
        HostLink.cmd("wifiscan");
        handler.postDelayed(new Runnable() { @Override public void run() {
            if (scanning && !isFinishing()) { scanning = false; status.setText("还在搜索：Wi-Fi 可能在恢复，稍等一下或再点一次「附近」"); }
        } }, 90000);
    }

    /** wpa_supplicant 有时把非 ASCII 字符输出成 \xNN：还原成 UTF-8，中文网络名才能正常显示/连接 */
    static String unescape(String s) {
        if (s == null || s.indexOf("\\x") < 0) return s;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < s.length(); ) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 3 < s.length() && s.charAt(i + 1) == 'x') {
                int v = -1;
                try { v = Integer.parseInt(s.substring(i + 2, i + 4), 16); } catch (Exception ignored) { }
                if (v >= 0) { out.write(v); i += 4; continue; }
            }
            byte[] b = String.valueOf(ch).getBytes(java.nio.charset.Charset.forName("UTF-8"));
            out.write(b, 0, b.length);
            i++;
        }
        try { return new String(out.toByteArray(), "UTF-8"); } catch (Exception e) { return s; }
    }

    private void showScan(String raw) {
        scanning = false;
        final List<String[]> nets = new ArrayList<String[]>();
        for (String l : raw.split("\n")) {
            String[] f = l.split("\t", 5);
            if (f.length == 5) f[4] = unescape(f[4]);
            if (f.length == 5 && f[4].length() > 0) nets.add(f);
        }
        if (nets.isEmpty()) {
            Map<String, String> meta = HostLink.kv(HostLink.CTL + "wifi.scan.meta");
            String st = meta.get("state");
            status.setText("busy".equals(st) ? "上一次操作还没结束，等几秒再点「附近」"
                : "nosupp".equals(st) ? "Wi-Fi 还没就绪，正在恢复：再点一次「附近」"
                : "附近没有搜到网络。走到窗边、或者再点一次「附近」重试。");
            return;
        }
        status.setText("");
        showNearby(nets);
    }

    /** 附近的网络：每行 名字 + 状态 + 手机那种阶梯信号条（红/黄/绿），标题栏固定，中间整页滑动。 */
    private void showNearby(final List<String[]> nets) {
        final android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCanceledOnTouchOutside(true);
        final int screenW = getResources().getDisplayMetrics().widthPixels;
        final int screenH = getResources().getDisplayMetrics().heightPixels;
        final int boxW = (int) (screenW * 0.90);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(2, Color.BLACK);
        bg.setCornerRadius(dp(4));
        box.setBackground(bg);
        box.setPadding(dp(18), dp(12), dp(18), dp(14));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.text(this, "附近的网络", 22, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView close = Ui.text(this, "取消", 16, false);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(14), dp(6), dp(6), dp(6));
        close.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { d.dismiss(); } });
        head.addView(close);
        box.addView(head);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView hint = Ui.text(this, "共 " + nets.size() + " 个网络 · 上下划动翻页", 12, false);
        hint.setTextColor(Color.DKGRAY);
        hint.setPadding(0, dp(2), 0, dp(6));
        body.addView(hint);
        for (int i = 0; i < nets.size(); i++) {
            body.addView(nearbyRow(nets.get(i), d));
            if (i + 1 < nets.size()) body.addView(Ui.rule(this, 1, Color.LTGRAY));
        }

        final int innerW = Math.max(1, boxW - dp(36));
        body.measure(View.MeasureSpec.makeMeasureSpec(innerW, View.MeasureSpec.AT_MOST),
                     View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int cap = Math.max(dp(180), (int) (screenH * 0.62f));
        int bodyH = Math.max(1, Math.min(body.getMeasuredHeight(), cap));
        PageScrollView sv = new PageScrollView(this);
        sv.setBackgroundColor(Color.TRANSPARENT);
        sv.addView(body, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, bodyH));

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
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            w.setWindowAnimations(0);
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setGravity(Gravity.CENTER);
        }
        Ui.pageKeys(d, sv);
    }

    private View nearbyRow(final String[] f, final android.app.Dialog d) {
        final String name = f[4];
        boolean on = name.equals(current);
        String kind = on ? "已连接" : "y".equals(f[0]) ? "已保存" : "y".equals(f[1]) ? "需要密码" : "开放网络";
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(2), dp(10), dp(2), dp(10));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView tn = Ui.text(this, name, 17, true);
        tn.setSingleLine(true);
        tn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(tn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView ts = Ui.text(this, kind, 12, false);
        ts.setTextColor(Color.DKGRAY);
        col.addView(ts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        int sig = 0;
        try { sig = Integer.parseInt(f[2]); } catch (NumberFormatException ignored) { }
        r.addView(new SignalBars(this, Math.max(1, Math.min(5, sig))), new LinearLayout.LayoutParams(dp(42), dp(26)));

        if (!on) {
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                d.dismiss();
                if ("y".equals(f[0]) || !"y".equals(f[1])) connect(name);
                else askPassword(name, f[3]);
            } });
        }
        return r;
    }

    /** 手机那种四级阶梯信号条：弱=红、中=黄、强=绿。 */
    static final class SignalBars extends View {
        private final int level;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        SignalBars(Context c, int level) { super(c); this.level = level; }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            int n = 4;
            float gap = w * 0.10f;
            float bw = (w - gap * (n - 1)) / n;
            float[] hh = { 0.32f, 0.54f, 0.76f, 1.0f };
            int active = level <= 1 ? 1 : level == 2 ? 2 : level == 3 ? 3 : 4;
            int color = level <= 2 ? 0xFFC0362C : level == 3 ? 0xFFC08A1B : 0xFF2F7D4F;
            for (int i = 0; i < n; i++) {
                p.setColor(i < active ? color : 0xFFDCDCDC);
                float left = i * (bw + gap);
                float top = h - hh[i] * h;
                c.drawRoundRect(new RectF(left, top, left + bw, h), bw * 0.25f, bw * 0.25f, p);
            }
        }
    }

    private void askPassword(final String name, String mgmt) {
        if (mgmt != null && mgmt.toUpperCase(java.util.Locale.US).contains("WEP")) { status.setText(name + " 用的是 WEP 加密，请在 Kobo 设置里连接"); return; }
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        // 墨水屏上看不见输入的字很容易输错：密码直接显示（Kobo 自己的“显示密码”也是这样）
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        in.setHint("密码");
        new VeraDialog.Builder(this).title("连接 " + name).message("输入这个网络的密码。连上以后 Kobo 会把它存为已保存的网络（密码不上传）。")
            .view(in).negative("取消", null).positive("连接", new Runnable() { @Override public void run() {
                final String pw = in.getText().toString();
                if (pw.length() < 8 || pw.length() > 63) { status.setText("密码要 8–63 个字符"); return; }
                if (pw.indexOf('"') >= 0 || pw.indexOf('\\') >= 0) { status.setText("密码里有英文引号 \" 或反斜杠 \\：这种密码请在 Kobo 设置里连接"); return; }
                final String hn = hex(name);
                if (hn == null) { status.setText("这个网络名太长或含有特殊字符，无法连接"); return; }
                pending = name; newNet = name;
                status.setText("正在连接 " + name + "…（最多 2 分钟）");
                new Thread(new Runnable() { @Override public void run() {
                    String hp = hexAny(pw);
                    byte[] r = HostReq.run(WifiActivity.this, "wifipsk", hn, hp, 8000);
                    final boolean ok = r != null && new String(r).contains("ok=1");
                    handler.post(new Runnable() { @Override public void run() {
                        if (isFinishing()) return;
                        if (!ok) { pending = null; newNet = null; status.setText("没能把密码交给系统（宿主没有回应），请再试一次"); return; }
                        sendConnect(name, hn);
                    } });
                } }, "wifi-psk").start();
            } }).show();
    }

    private static String hexAny(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte x : s.getBytes("UTF-8")) { int v = x & 0xff; sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16)); }
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private void connect(String name) {
        if (pending != null) { status.setText("正在切换到 " + pending + "，请稍等…"); return; }
        String hex = hex(name);
        if (hex == null) { status.setText("这个网络名太长或含有特殊字符，无法切换"); return; }
        pending = name;
        status.setText("正在切换到 " + name + "…（最多 2 分钟）");
        sendConnect(name, hex);
    }

    private void sendConnect(String name, String hex) {
        HostLink.cmd("wificonnect " + hex);
        // 宿主没写回 wifi.result（老宿主、宿主出错）时别一直卡在“请稍等”：90 秒后放开
        final String asked = name;
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing() || pending == null || !pending.equals(asked)) return;
                pending = null;
                status.setText("切换到 " + asked + " 没有回音，可以再试一次");
            }
        }, 150000);
    }

    /** UTF-8 字节的小写十六进制；宿主最多接受 32 字节（SSID 上限），控制字符不发。 */
    static String hex(String s) {
        try {
            byte[] b = s.getBytes("UTF-8");
            if (b.length == 0 || b.length > 32) return null;
            StringBuilder sb = new StringBuilder();
            for (byte x : b) {
                int v = x & 0xff;
                if (v < 0x20 || v == 0x7f) return null;
                sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16));
            }
            return sb.toString();
        } catch (Exception e) { return null; }
    }

    static String unhex(String h) {
        if (h == null || h.length() % 2 != 0) return null;
        try {
            byte[] b = new byte[h.length() / 2];
            for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
            return new String(b, "UTF-8");
        } catch (Exception e) { return null; }
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
