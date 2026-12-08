// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * UI language for VeraHome. English is the default; Chinese can be chosen in Settings → Language.
 *
 * Every user-visible string is written inline with both languages:
 *     L.s("Saved", "已保存")
 *     L.a(new String[] { "Off", "On" }, new String[] { "关", "开" })
 * so the two texts always stay next to each other and no key table can drift out of sync.
 *
 * The choice is a one-line file (Store.DIR/ui_lang = "en" | "zh") so that static initialisers can read
 * it before any Context exists. It is also sent to the host as UI_LANG, so the Kobo-side scripts
 * (splash screens, panel texts) use the same language.
 *
 * Changing the language restarts the VeraHome process (it is android:persistent, so the system brings it
 * straight back): many option lists are static final arrays built once per process.
 */
final class L {
    static final String EN = "en", ZH = "zh";
    private static final String FILE = "ui_lang";
    private static volatile String lang;

    private L() { }

    /** Current language code: "en" (default) or "zh". */
    static String code() {
        String l = lang;
        if (l == null) {
            l = read();
            lang = l;
        }
        return l;
    }

    static boolean zh() { return ZH.equals(code()); }

    /** Pick the text for the current language. */
    static String s(String en, String zh) { return zh() ? zh : en; }

    /** Pick a label array for the current language (both arrays must have the same length). */
    static String[] a(String[] en, String[] zh) { return zh() ? zh : en; }

    /** Display name of a language, in that language. */
    static String name(String code) { return ZH.equals(code) ? "中文" : "English"; }

    /** Save the language, tell the host, and restart VeraHome so every screen is rebuilt. */
    static void set(Context c, String code) {
        String want = ZH.equals(code) ? ZH : EN;
        if (want.equals(code())) return;
        write(want);
        lang = want;
        HostLink.settings("UI_LANG=" + want + "\n");
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage(c.getPackageName()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            c.startActivity(home);
        } catch (Throwable ignored) { }
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    private static String read() {
        FileInputStream in = null;
        try {
            File f = new File(Store.DIR, FILE);
            if (!f.isFile()) return EN;
            in = new FileInputStream(f);
            byte[] b = new byte[8];
            int n = in.read(b);
            String v = n > 0 ? new String(b, 0, n, "UTF-8").trim() : "";
            return ZH.equals(v) ? ZH : EN;
        } catch (Throwable t) {
            return EN;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    private static void write(String code) {
        FileOutputStream out = null;
        try {
            File d = Store.dir(null);
            File tmp = new File(d, FILE + ".tmp");
            out = new FileOutputStream(tmp);
            out.write((code + "\n").getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            out = null;
            tmp.renameTo(new File(d, FILE));
        } catch (Throwable ignored) {
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) { }
        }
    }
}
