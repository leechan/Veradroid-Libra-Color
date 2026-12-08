// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

/**
 * Per-app font size. Android 7.1 has only one global Settings.System.FONT_SCALE, so:
 * when an app with its own size comes to the front, set the global value to its size; back on Home (or in an app without one), restore the user's own global value.
 *
 * - The user's own global value is stored in the home pref font_user; read from the system before the first change.
 * - font_active = which app changed the current global value (empty = unchanged). After boot the system may still hold the last app's value;
 *   this marker keeps it from being recorded as the user's value.
 * - Write only when the value really changes: each write of FONT_SCALE re-lays out the whole foreground app, i.e. a full-screen redraw on e-ink.
 */
final class AppFont {
    static final String[] LABELS = L.a(new String[] { "Default", "Small", "Normal", "Large", "Extra large" }, new String[] { "跟随", "小", "标准", "大", "特大" });
    static final float[] VALUES = { 0f, 0.85f, 1.0f, 1.4f, 2.0f };

    /** Our own pages overlaid on other apps: the font size is not touched when they come to the front (otherwise opening the panel would make the app re-lay out). */
    private static final String[] OVERLAYS = { ".PanelActivity", ".SwitcherActivity", ".WifiActivity", ".BluetoothActivity", ".SettingsActivity", ".HostSettingsActivity", ".AppDisplayActivity" };

    private AppFont() { }

    /** cls is one of our own pages overlaid on other apps */
    static boolean overlay(String cls) {
        if (cls == null) return false;
        for (String o : OVERLAYS) if (cls.endsWith(o)) return true;
        return false;
    }

    private static SharedPreferences prefs(Context c) { return Store.prefs(c, "home"); }

    /** Font size set for this app; 0 = follow the global value. */
    static float get(Context c, String pkg) {
        try { return prefs(c).getFloat("appfont_" + pkg, 0f); } catch (Throwable t) { return 0f; }
    }

    static int index(float v) {
        for (int i = 1; i < VALUES.length; i++) if (Math.abs(VALUES[i] - v) < 0.01f) return i;
        return 0;
    }

    static void set(Context c, String pkg, float v) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (v <= 0f) e.remove("appfont_" + pkg); else e.putFloat("appfont_" + pkg, v);
        e.commit();
    }

    /** The user changed the global font size in the panel / settings: record it as the user's value and apply it at once. */
    static synchronized void setUser(Context c, float v) {
        prefs(c).edit().putFloat("font_user", v).putString("font_active", "").commit();
        write(c, v);
    }

    static float current(Context c) {
        try { return Settings.System.getFloat(c.getContentResolver(), Settings.System.FONT_SCALE, 1.0f); } catch (Throwable t) { return 1.0f; }
    }

    /** The user's own global font size. */
    static synchronized float user(Context c) {
        SharedPreferences p = prefs(c);
        if (p.contains("font_user")) return p.getFloat("font_user", 1.0f);
        float cur = current(c);
        if (p.getString("font_active", "").length() > 0) return 1.0f;   // the system holds some app's value, not the user's
        p.edit().putFloat("font_user", cur).commit();
        return cur;
    }

    /** Foreground changed: pkg / cls are the new foreground app and its top Activity. */
    static synchronized void forForeground(Context c, String pkg, String cls) {
        if (pkg == null || pkg.length() == 0) return;
        if (pkg.equals(c.getPackageName())) {
            if (cls != null) for (String o : OVERLAYS) if (cls.endsWith(o)) return;
            restore(c);
            return;
        }
        float want = get(c, pkg);
        if (want <= 0f) { restore(c); return; }
        user(c);                                        // record the user's value first (if not recorded yet)
        prefs(c).edit().putString("font_active", pkg).commit();
        write(c, want);
    }

    /** Restore the user's own global value (written only if an app changed it before). */
    static synchronized void restore(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getString("font_active", "").length() == 0) return;
        float u = user(c);
        p.edit().putString("font_active", "").commit();
        write(c, u);
    }

    private static void write(Context c, float v) {
        if (Math.abs(current(c) - v) < 0.001f) return;
        try {
            ContentResolver cr = c.getContentResolver();
            Settings.System.putFloat(cr, Settings.System.FONT_SCALE, v);
        } catch (Throwable t) { android.util.Log.w("VeraHome", "font scale: " + t); }
    }
}
