package com.veradroid.home;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.Map;

/**
 * Wireless debugging (adb over Wi-Fi): off by default; while on, a computer connects to Android with `adb connect <Kobo address>:5555` to manage files and apps
 * (adb push / pull / install / shell). Only the adb public key of the user's own computer is accepted (~/.android/adbkey.pub, added in the Transfer web page's "SSH & diagnostics",
 * or copied over USB as the Kobo's veradroid/adb/adb_keys); turns off automatically when time is up. The real switch, keys and port all live on the host (adb* in webadmin.sh).
 * On old models whose kernel has no IPv6, Android 7.1's adbd cannot listen; the host replies noipv6.
 */
final class AdbWifi {
    private AdbWifi() { }

    static final int PORT = 5555;
    static final int[] MINUTES = { 15, 30, 60, 120 };

    static int minutes(int m) { return Math.max(5, Math.min(240, m)); }

    /** /dev/kfb/ctl/adb.on written by the host ("expiry uptime minutes"): only used to show the switch state. */
    static boolean on() { return new File(HostLink.CTL + "adb.on").exists(); }

    static String error(String e) {
        if (e.equals("noipv6")) return L.s("This Kobo's kernel has no IPv6, so Android 7.1's adb cannot do wireless debugging on it; use the Transfer web page or USB to manage files", "这台 Kobo 的内核没有 IPv6，Android 7.1 的 adb 在它上面开不了无线调试；请用传书网页或 USB 管理文件");
        if (e.equals("nokey")) return L.s("No adb public key yet: first add the contents of ~/.android/adbkey.pub from your computer under \"SSH & diagnostics\" in the Transfer web page", "还没有 adb 公钥：先在传书网页的“SSH 与诊断”里添加电脑上 ~/.android/adbkey.pub 的内容");
        if (e.equals("notbooted")) return L.s("Android has not finished booting, try again shortly", "Android 还没开机完成，请稍后再试");
        if (e.equals("badkey")) return L.s("Wrong key format: paste the whole line from ~/.android/adbkey.pub on your computer (starts with QAAAA)", "公钥格式不对：要的是电脑上 ~/.android/adbkey.pub 里那一整行（QAAAA 开头）");
        if (e.equals("toomany")) return L.s("Too many public keys (10 at most)", "公钥太多了（最多 10 把）");
        if (e.equals("symlink")) return L.s("The key file is a link; refusing to write it", "公钥文件是一个链接，拒绝写入");
        if (e.equals("fwd") || e.equals("noslirp")) return L.s("Port 5555 could not be forwarded to Android (network forwarding failed)", "端口 5555 没能放行到 Android（网络转发失败）");
        if (e.equals("start")) return L.s("adbd did not start (see the VeraDroid run log)", "adbd 没有起来（看 VeraDroid 运行日志）");
        if (e.equals("insecure")) return L.s("Could not turn on adb key verification; wireless debugging stays off for safety", "没能打开 adb 的公钥验证，为了安全不打开无线调试");
        return L.s("Failed: ", "失败：") + e;
    }

    /** One line of adbkey.pub: exactly 700 base64 characters (524 bytes, starting with a 64-bit-word RSA public key), optionally followed by a simple comment. Returns the normalized line or null. */
    static String checkKey(String s, String[] why) {
        why[0] = L.s("Wrong key format: paste the whole line from ~/.android/adbkey.pub on your computer (starts with QAAAA)", "公钥格式不对：要的是电脑上 ~/.android/adbkey.pub 里那一整行（QAAAA 开头）");
        if (s == null) return null;
        if (s.contains("PRIVATE KEY")) { why[0] = L.s("This is the private key (adbkey)! Use adbkey.pub from the same folder instead", "这是私钥（adbkey）！请改用同一个文件夹里的 adbkey.pub"); return null; }
        s = s.replace("﻿", "").trim();
        if (s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) { why[0] = L.s("Only one public key (one line) at a time", "一次只能添加一把公钥（一行）"); return null; }
        String[] f = s.split("[ \t]+");
        if (f.length < 1 || f[0].length() != 700 || !f[0].matches("QAAAA[A-Za-z0-9+/]+={0,2}")) return null;
        byte[] blob;
        try { blob = android.util.Base64.decode(f[0], android.util.Base64.NO_WRAP); } catch (Exception e) { return null; }
        if (blob.length != 524 || blob[0] != 64 || blob[1] != 0 || blob[2] != 0 || blob[3] != 0) return null;
        StringBuilder c = new StringBuilder();
        for (int i = 1; i < f.length; i++) {
            String w = f[i].replaceAll("[^A-Za-z0-9@._+:=-]", "");
            if (w.length() == 0) continue;
            if (c.length() > 0) c.append('_');
            c.append(w);
        }
        String comment = c.length() > 60 ? c.substring(0, 60) : c.toString();
        return f[0] + (comment.length() > 0 ? " " + comment : "");
    }

    /** The switch in Settings: asks the host in the background and reports the result in a toast; done runs on the main thread. The on-device switch no longer needs a PIN (the person is right at the Kobo). */
    static void set(final Context c, final boolean on, final int min, final Runnable done) {
        new Thread(new Runnable() { @Override public void run() {
            final Map<String, String> kv = HostReq.kv(HostReq.run(c, on ? "adbstart" : "adbstop", on ? String.valueOf(minutes(min)) : null, null, 30000));
            new Handler(Looper.getMainLooper()).post(new Runnable() { @Override public void run() {
                String err = kv.get("adb.error");
                if (kv.isEmpty()) VeraToast.show(c, L.s("No reply from the host (is the VeraDroid host program an old version?)", "宿主没有回应（VeraDroid 宿主程序是不是旧版本？）"));
                else if (err != null) VeraToast.show(c, error(err));
                else if (on) {
                    String ip = kv.get("adb.ip");
                    VeraToast.show(c, String.format(L.s("Wireless debugging on: on your computer run adb connect %s:%d; turns off automatically in %s min", "无线调试已打开：电脑上 adb connect %s:%d，%s 分钟后自动关闭"), ip == null || ip.length() == 0 ? L.s("<Kobo address>", "<Kobo 的地址>") : ip, PORT, minutes(min)));
                } else VeraToast.show(c, L.s("Wireless debugging off", "无线调试已关闭"));
                if (done != null) done.run();
            } });
        } }, "adb-wifi").start();
    }

    /** Description text of the settings row. */
    static final String DESC = L.s("Put the computer and the Kobo on the same Wi-Fi and use adb connect to reach Android, transfer files and install apps (adb push / pull / install). "
        + "Only computer keys you added in the Transfer web page are accepted; once on, that computer has full control of Android. Turn it off when done; it also turns off by itself when time is up.",
        "电脑和 Kobo 连同一个 Wi-Fi，用 adb connect 连进 Android 传文件、装应用（adb push / pull / install）。"
        + "只认你在传书网页里添加过的电脑公钥；打开后这台电脑能完全控制 Android，用完请关，到时间也会自动关。");
}
