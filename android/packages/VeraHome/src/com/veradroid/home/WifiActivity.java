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
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Wi-Fi：进页面就自动准备并扫描，直接列出附近的网络；已保存的网络由宿主自动连接。
 * 没有“刷新 / 附近”按钮——列表本身就是结果，空白处点一下就是重试。
 */
public class WifiActivity extends Activity {
    private final Handler handler = new Handler();
    private LinearLayout list;
    private PageScrollView scroll;
    private Button refresh;

    private CtlWatch.Listener watch;
    private String pending;      // 正在连接的网络
    private String newNet;       // 刚输入密码的网络
    private String current;      // 当前连着的
    private boolean scanning;
    private int autoRetries;     // 扫描结果为空时的自动重试次数（唤醒后射频可能还没就绪）
    private final List<String[]> nets = new ArrayList<String[]>();
    private Map<String, String> st = new HashMap<String, String>();
    private Map<String, String> meta = new HashMap<String, String>();
    private long lastScanAt;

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
        root.setPadding(dp(16), dp(10), dp(16), dp(8));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Icons.bar(this, Icons.Kind.BACK, 28, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        }));
        TextView t = Ui.text(this, "Wi-Fi", 24, true);
        t.setPadding(dp(10), 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        refresh = Ui.button(this, "刷新", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { rescan(); }
        });
        refresh.setMinWidth(dp(80));
        refresh.setMinimumWidth(dp(80));
        refresh.setMinHeight(dp(36));
        refresh.setMinimumHeight(dp(36));
        refresh.setPadding(dp(18), dp(5), dp(18), dp(5));
        // 全圆角（胶囊形），高度比默认小一点
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        pill.setColor(Color.WHITE);
        pill.setStroke(dp(2), Color.BLACK);
        pill.setCornerRadius(dp(100));
        refresh.setBackground(pill);
        head.addView(refresh);
        head.setPadding(0, 0, 0, dp(8));
        root.addView(head);
        root.addView(Ui.rule(this, 2, Color.BLACK));

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll = new PageScrollView(this);
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        Ui.noOverlay(this);
        startWatch();
        openFlow();
    }

    /** 进页面：宿主先确保 supplicant 可用、自动连上可见的已保存网络，然后扫一次。 */
    private void openFlow() {
        scanning = true;
        autoRetries = 0;
        render();
        HostLink.cmd("wifiopen");
        // 唤醒后宿主有时要修一下射频/驱动，扫描可能超过 30 秒；别太早判“没有网络”
        handler.postDelayed(new Runnable() { @Override public void run() {
            if (scanning && !isFinishing()) { scanning = false; render(); }
        } }, 75000);
    }

    private void rescan() {
        if (pending != null || scanning) return;
        scanning = true;
        render();
        HostLink.cmd("wifiscan");
        handler.postDelayed(new Runnable() { @Override public void run() {
            if (scanning && !isFinishing()) { scanning = false; render(); }
        } }, 75000);
    }

    private void startWatch() {
        watch = new CtlWatch.Listener() {
            @Override public void onCtl(String path) {
                if (!"wifi.state".equals(path) && !"wifi.list".equals(path)
                    && !"wifi.result".equals(path) && !"wifi.scan".equals(path)
                    && !"wifi.scan.meta".equals(path)) return;
                handler.post(new Runnable() { @Override public void run() {
                    if ("wifi.result".equals(path)) { result(); return; }
                    if ("wifi.state".equals(path)) st = HostLink.kv(HostLink.CTL + "wifi.state");
                    if ("wifi.scan.meta".equals(path)) {
                        meta = HostLink.kv(HostLink.CTL + "wifi.scan.meta");
                        String ms = meta.get("state");
                        if ("scanning".equals(ms)) scanning = true;
                        else {
                            scanning = false;
                            if ("busy".equals(ms)) handler.postDelayed(new Runnable() { @Override public void run() {
                                if (!isFinishing() && pending == null) rescan();
                            } }, 1500);
                        }
                    }
                    if ("wifi.list".equals(path)) current = readCurrent();
                    if ("wifi.scan".equals(path)) {
                        scanning = false;
                        lastScanAt = System.currentTimeMillis();
                        parseScan(read("wifi.scan"));
                        String ip0 = st.get("ip");
                        boolean online0 = ip0 != null && ip0.trim().length() > 0;
                        if (nets.isEmpty() && !online0 && autoRetries < 3 && !isFinishing()) {
                            // 刚唤醒时射频可能还没就绪，空结果自动再试几次，不用用户一直点
                            autoRetries++;
                            handler.postDelayed(new Runnable() { @Override public void run() {
                                if (!isFinishing() && nets.isEmpty()) rescan();
                            } }, 5000);
                        } else if (!nets.isEmpty()) {
                            autoRetries = 0;
                        }
                    }
                    render();
                } });
            }
        };
        CtlWatch.add(watch);
        current = readCurrent();
        st = HostLink.kv(HostLink.CTL + "wifi.state");
    }

    @Override public boolean onKeyDown(int code, android.view.KeyEvent e) {
        int dir = 0;
        if (code == android.view.KeyEvent.KEYCODE_PAGE_DOWN || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
            || code == android.view.KeyEvent.KEYCODE_DPAD_DOWN) dir = 1;
        else if (code == android.view.KeyEvent.KEYCODE_PAGE_UP || code == android.view.KeyEvent.KEYCODE_VOLUME_UP
            || code == android.view.KeyEvent.KEYCODE_DPAD_UP) dir = -1;
        if (dir != 0 && scroll != null) {
            if (e.getRepeatCount() == 0 && scroll.page(dir)) scroll.postInvalidate();
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override protected void onDestroy() {
        if (watch != null) CtlWatch.remove(watch);
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 数据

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

    private String readCurrent() {
        for (String l : read("wifi.list").split("\n")) {
            if (l.length() > 1 && l.charAt(0) == '*') return unescape(l.substring(1));
        }
        return null;
    }

    private void parseScan(String raw) {
        nets.clear();
        for (String l : raw.split("\n")) {
            String[] f = l.split("\t", 5);
            if (f.length == 5) f[4] = unescape(f[4]);
            if (f.length == 5 && f[4].length() > 0) nets.add(f);
        }
    }

    // ------------------------------------------------------------------ 绘制

    private void render() {
        if (list == null) return;
        if (refresh != null) {
            refresh.setText(scanning ? "刷新中…" : "刷新");
            refresh.setEnabled(!scanning);
        }
        list.removeAllViews();
        if (nets.isEmpty()) {
            String state = st.get("state"), err = st.get("err");
            String ms = meta.get("state");
            String msg;
            if (scanning || "scanning".equals(ms)) msg = "正在搜索附近的网络…";
            else if ("busy".equals(ms)) msg = "正在处理上一个操作\n稍后自动重试…";
            else if ("connecting".equals(state)) msg = "正在连接已保存的网络…";
            else if ("nodev".equals(state)) msg = "Wi-Fi 模块没就绪\n请先在 Kobo 系统里打开 Wi-Fi，点这里重新检测";
            else if ("nosupp".equals(state)) msg = "Wi-Fi 服务没起来\n点这里自动修复（约 20 秒）";
            else if ("off".equals(state)) msg = "Wi-Fi 已关闭\n点这里重试";
            else if (err != null && err.length() > 0) msg = connectError(err) + "\n点这里重新扫描";
            else msg = "附近没有找到网络\n点这里重新扫描（会自动修复）";
            TextView e = Ui.text(this, msg, 16, false);
            e.setGravity(Gravity.CENTER);
            e.setPadding(dp(12), dp(36), dp(12), dp(36));
            if (!scanning) e.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { rescan(); } });
            list.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        // 只有“真实在线”（宿主给了 IP）才认当前网络；断开时 supplicant 还会留着旧 ssid
        String ip = st.get("ip");
        String conn = st.get("ssid");
        boolean online = ip != null && ip.trim().length() > 0;
        final String connectedName = online && conn != null && conn.length() > 0 ? conn : null;

        boolean haveCurrent = false;
        if (connectedName != null) for (String[] f : nets) if (f[4].equals(connectedName)) { haveCurrent = true; break; }
        if (connectedName != null && !haveCurrent) {
            list.addView(row(new String[] { "y", "y", "5", "WPA2", connectedName }, true, false));
            list.addView(Ui.rule(this, 1, Color.LTGRAY));
        }
        for (int pass = 0; pass < 2; pass++) {
            for (String[] f : nets) {
                boolean on = connectedName != null && f[4].equals(connectedName);
                if ((pass == 0) != on) continue;
                list.addView(row(f, on, pending != null && pending.equals(f[4])));
                list.addView(Ui.rule(this, 1, Color.LTGRAY));
            }
        }
    }

    private View row(final String[] f, boolean on, boolean connecting) {
        final String name = f[4];
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(4), dp(14), dp(4), dp(14));

        int sig = 0;
        try { sig = Integer.parseInt(f[2]); } catch (NumberFormatException ignored) { }
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(18), dp(20));
        bp.rightMargin = dp(8);
        r.addView(new SignalBars(this, Math.max(1, Math.min(5, sig))), bp);

        // 名字占满中间剩下的宽度（右边是「忽略」/ 状态/锁），只有真的放不下才省略
        TextView tn = Ui.text(this, name, 17, true);
        tn.setSingleLine(true);
        tn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(2);
        r.addView(tn, tp);

        if (!on && "y".equals(f[0])) {
            TextView fg = Ui.text(this, "忽略", 15, true);
            fg.setTextColor(Palette.TEAL);
            fg.getPaint().setFlags(android.graphics.Paint.UNDERLINE_TEXT_FLAG);
            fg.setPadding(dp(10), dp(6), dp(12), dp(6));
            fg.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { forget(name); } });
            r.addView(fg);
        }

        if (on || connecting) {
            TextView stv = Ui.text(this, on ? "已连接" : "正在连接", 12, on || connecting);
            stv.setTextColor(on ? Palette.GREEN : Color.DKGRAY);
            r.addView(stv);
        } else {
            // 已保存 / 需要密码统一用锁图标；开放网络用开锁
            boolean locked = "y".equals(f[0]) || "y".equals(f[1]);
            Icons.IconView lock = new Icons.IconView(this, locked ? Icons.Kind.LOCK : Icons.Kind.UNLOCK);
            lock.setColor(Color.GRAY);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(15), dp(15));
            lp.leftMargin = dp(6);
            r.addView(lock, lp);
        }

        if (!on) {
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                if ("y".equals(f[0]) || !"y".equals(f[1])) connect(name);
                else askPassword(name, f[3]);
            } });
        }
        return r;
    }

    // ------------------------------------------------------------------ 连接

    private void result() {
        Map<String, String> m = HostLink.kv(HostLink.CTL + "wifi.result");
        String name = unhex(m.get("essid"));
        if (name == null) name = pending == null ? "" : pending;
        pending = null;
        newNet = null;
        if ("1".equals(m.get("ok"))) {
            handler.postDelayed(new Runnable() { @Override public void run() {
                if (!isFinishing() && pending == null) { scanning = true; render(); HostLink.cmd("wifiscan"); }
            } }, 800);
        } else {
            String e = m.get("error");
            String why = connectError(e);
            st.put("err", e == null ? "" : e);
            VeraToast.show(this, name + " 连接失败：" + why);
            st = HostLink.kv(HostLink.CTL + "wifi.state");
        }
        render();
    }

    private String connectError(String e) {
        if ("auth".equals(e)) return "密码不对，路由器拒绝了连接";
        if ("noip".equals(e)) return "已连上路由器，但没拿到地址（DHCP 没回应）";
        if ("nogw".equals(e)) return "已连上路由器，但网关不通（可能这个网络没有外网，或需要网页认证）";
        if ("notfound".equals(e)) return "附近没有找到这个网络";
        if ("busy".equals(e)) return "上一次操作还没结束，等几秒再试";
        if ("nodev".equals(e)) return "Wi-Fi 模块没就绪（需要重启机器）";
        if ("create".equals(e)) return "Wi-Fi 服务没有接受这个网络";
        if ("timeout".equals(e)) return "没有连上（信号弱或密码不对）";
        if ("wifioff".equals(e)) return "Wi-Fi 已关闭";
        return e == null || e.length() == 0 ? "连接失败" : e;
    }

    private void connect(String name) {
        if (pending != null) return;
        String hex = hex(name);
        if (hex == null) { VeraToast.show(this, "这个网络名太长或含有特殊字符"); return; }
        pending = name;
        render();
        sendConnect(name, hex);
    }

    private void sendConnect(String name, String hex) {
        HostLink.cmd("wificonnect " + hex);
        final String asked = name;
        handler.postDelayed(new Runnable() { @Override public void run() {
            if (isFinishing() || pending == null || !pending.equals(asked)) return;
            pending = null;
            render();
        } }, 150000);
    }

    private void forget(final String name) {
        new VeraDialog.Builder(this).title("忽略网络")
            .message("删除「" + name + "」保存的密码？下次连接需要重新输入。")
            .negative("取消", null)
            .positive("忽略", new Runnable() { @Override public void run() {
                String hn = hex(name);
                if (hn == null) return;
                HostLink.cmd("wififorget " + hn);
                handler.postDelayed(new Runnable() { @Override public void run() { if (!isFinishing()) HostLink.cmd("wifiscan"); } }, 1200);
            } })
            .show();
    }

    private void askPassword(final String name, String mgmt) {
        if (mgmt != null && mgmt.toUpperCase(java.util.Locale.US).contains("WEP")) {
            VeraToast.show(this, name + " 用的是 WEP 加密，请在 Kobo 设置里连接");
            return;
        }
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        in.setHint("密码");
        new VeraDialog.Builder(this).title("连接 " + name)
            .message("输入这个网络的密码。连上以后 Kobo 会把它存为已保存的网络（密码不上传）。")
            .view(in).negative("取消", null).positive("连接", new Runnable() { @Override public void run() {
                final String pw = in.getText().toString();
                if (pw.length() < 8 || pw.length() > 63) { VeraToast.show(WifiActivity.this, "密码要 8–63 个字符"); return; }
                if (pw.indexOf('"') >= 0 || pw.indexOf('\\') >= 0) {
                    VeraToast.show(WifiActivity.this, "密码里有英文引号或反斜杠，请在 Kobo 设置里连接");
                    return;
                }
                final String hn = hex(name);
                if (hn == null) { VeraToast.show(WifiActivity.this, "这个网络名无法连接"); return; }
                pending = name;
                newNet = name;
                render();
                new Thread(new Runnable() { @Override public void run() {
                    String hp = hexAny(pw);
                    byte[] r = HostReq.run(WifiActivity.this, "wifipsk", hn, hp, 8000);
                    final boolean ok = r != null && new String(r).contains("ok=1");
                    handler.post(new Runnable() { @Override public void run() {
                        if (isFinishing()) return;
                        if (!ok) { pending = null; newNet = null; render(); VeraToast.show(WifiActivity.this, "没能把密码交给系统，请再试一次"); return; }
                        sendConnect(name, hn);
                    } });
                } }, "wifi-psk").start();
            } }).show();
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

    private static String hexAny(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (byte x : s.getBytes("UTF-8")) { int v = x & 0xff; sb.append(Character.forDigit(v >> 4, 16)).append(Character.forDigit(v & 15, 16)); }
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
