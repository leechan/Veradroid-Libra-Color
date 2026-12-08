// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Map;

/**
 * Persistent state for VeraHome that survives reboots.
 *
 * Why: the container runs without an SELinux policy, so installd's create_app_data() fails on every
 * boot (getfilecon -> ENODATA). For *system* apps PackageManager then "recovers" by DESTROYING the
 * app data and creating it again. VeraHome is a system app, so its /data/data directory was wiped on
 * every boot: settings, reading progress and the cover cache were all lost.
 *
 * Everything that must survive now lives in /data/media/0/.vdhome/state, a directory created and owned by
 * VeraHome's uid with mode 0700 (no sdcardfs in this container, so Unix permissions really apply and
 * other apps cannot read it). Old values from the internal location are copied over once.
 */
final class Store {
    // Not under /data/media/0/.veradroid: the installer creates that one as root with mode 0700.
    static final String DIR = "/data/media/0/.vdhome/state";

    private Store() { }

    private static volatile boolean ready;

    /** Google Drive was removed by user request; erase any refresh/access token left by an older build. */
    static void purgeLegacyCloud() {
        try { new File(DIR, "cloud.json").delete(); } catch (Throwable ignored) { }
    }

    /** Creates DIR once with mode 0700 in one step (Os.chmod), never touches permissions again:
     *  toggling them on every call let another thread see "not writable" in between. */
    static synchronized File dir(String sub) {
        File root = new File(DIR);
        if (!ready) {
            if (!root.isDirectory() && root.mkdirs()) {
                try { android.system.Os.chmod(root.getAbsolutePath(), 0700); } catch (Exception ignored) { }
            }
            ready = root.isDirectory() && root.canWrite();
        }
        File d = sub == null ? root : new File(root, sub);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    @SuppressWarnings("unchecked")
    /**
     * The prefs already migrated under DIR: the same object, kept in-process and handed out directly (the system caches it anyway). Each call used to
     * check the directory (stat + access), take the system's sync lock and read __migrated again; building one Home page calls it hundreds of times.
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, SharedPreferences> PREFS = new java.util.concurrent.ConcurrentHashMap<String, SharedPreferences>();

    static SharedPreferences prefs(Context c, String name) {
        SharedPreferences hit = PREFS.get(name);
        if (hit != null) return hit;
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        File d = dir(null);
        if (!d.canWrite()) return app.getSharedPreferences(name, Context.MODE_PRIVATE);   // fallback: never crash
        SharedPreferences sp;
        try {
            sp = (SharedPreferences) Context.class.getMethod("getSharedPreferences", File.class, int.class)
                .invoke(app, new File(d, name + ".xml"), Context.MODE_PRIVATE);
        } catch (Throwable t) {
            sp = app.getSharedPreferences(name, Context.MODE_PRIVATE);
        }
        if (!sp.getBoolean("__migrated", false)) {
            SharedPreferences old = app.getSharedPreferences(name, Context.MODE_PRIVATE);
            SharedPreferences.Editor e = sp.edit();
            for (Map.Entry<String, ?> en : old.getAll().entrySet()) {
                if (sp.contains(en.getKey())) continue;
                Object v = en.getValue();
                if (v instanceof Boolean) e.putBoolean(en.getKey(), (Boolean) v);
                else if (v instanceof Integer) e.putInt(en.getKey(), (Integer) v);
                else if (v instanceof Long) e.putLong(en.getKey(), (Long) v);
                else if (v instanceof Float) e.putFloat(en.getKey(), (Float) v);
                else if (v instanceof String) e.putString(en.getKey(), (String) v);
                else if (v instanceof java.util.Set) e.putStringSet(en.getKey(), (java.util.Set<String>) v);
            }
            e.putBoolean("__migrated", true).commit();
        }
        PREFS.put(name, sp);
        return sp;
    }

    /**
     * The device name is also stored as plain text (DIR/name.txt): in rare cases the prefs file gets corrupted after an abnormal reboot,
     * or early at boot the directory is not writable and it falls back to internal storage (cleared on reboot), and the name "reverts to default". If it cannot be read here, restore it once.
     */
    static String savedName(Context c) {
        SharedPreferences sp = prefs(c, "home");
        String n = sp.getString("name", "");
        if (n.length() > 0) return n;
        try {
            File f = new File(dir(null), "name.txt");
            if (f.isFile() && f.length() > 0 && f.length() < 256) {
                byte[] b = new byte[(int) f.length()];
                java.io.InputStream in = new FileInputStream(f);
                int r = in.read(b);
                in.close();
                String s = r > 0 ? new String(b, 0, r, "UTF-8").trim() : "";
                if (s.length() > 0) {
                    sp.edit().putString("name", s).commit();
                    return s;
                }
            }
        } catch (Throwable ignored) { }
        return "";
    }

    static void saveName(Context c, String n) {
        prefs(c, "home").edit().putString("name", n).commit();
        try {
            File d = dir(null);
            File t = new File(d, "name.tmp");
            FileOutputStream out = new FileOutputStream(t);
            out.write(n.getBytes("UTF-8"));
            out.flush();
            out.close();
            t.renameTo(new File(d, "name.txt"));
        } catch (Throwable ignored) { }
    }

    /** Replacement for getFilesDir(); copies an old internal file over the first time it is asked for. */
    static File file(Context c, String name) {
        File d = dir("files");
        if (!d.canWrite()) return new File(c.getFilesDir(), name);
        File f = new File(d, name);
        if (!f.exists()) {
            File old = new File(c.getFilesDir(), name);
            if (old.isFile()) copy(old, f);
        }
        return f;
    }

    /** Replacement for getCacheDir() for caches that are expensive to rebuild (book covers). */
    static File cache(String sub) { return dir("cache/" + sub); }

    private static void copy(File from, File to) {
        try {
            FileInputStream in = new FileInputStream(from);
            FileOutputStream out = new FileOutputStream(to);
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            in.close(); out.close();
            to.setReadable(false, false); to.setReadable(true, true);
        } catch (Exception ignored) { }
    }
}
