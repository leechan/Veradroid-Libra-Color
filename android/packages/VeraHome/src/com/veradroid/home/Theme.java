// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Custom look of the launcher: wallpaper, app icons, status bar.
 *
 *   /sdcard/.vdhome/theme/                 (= /data/media/0/.vdhome/theme, VeraHome's own directory)
 *     wallpaper.png|jpg|jpeg|webp          current wallpaper (images picked in Settings are copied here; so are uploads from the Transfer page's "Theme" tab)
 *     icons/<package>.png                  replacement icon for an app (long-press app → Change icon; or upload icon-<package>.png on the web page)
 *     statusbar.json                       {"clock":true,"battery":true,"clock_format":"HH:mm","text":"My Kobo"}
 *   /sdcard/VeraDroid/wallpaper/           place for images: listed first when picking a wallpaper / icon (fill it via the web page or USB)
 *   /sdcard/VeraDroid/icons/<package>.png  drop a file here to replace that app's icon (lower priority than theme/icons above)
 *   /sdcard/Icons/<package>.png            old location, still honoured
 *
 * The wallpaper is decoded only once: scaled to the screen, converted to greyscale, lightened per "Wallpaper
 * strength", and stored as an 8-bit "ink" map (ALPHA_8, 2 MB on PW6 vs 4 MB for the old RGB_565); drawing paints
 * black on white by ink amount. The processed result is also saved in cache/wall/ and read back at boot, so a
 * multi-MB JPEG is not decoded on every boot. The original image never stays in memory.
 */
final class Theme {
    static final String DIR = "/data/media/0/.vdhome/theme";   // owned by VeraHome (.veradroid is root 0700)
    static final String USER_DIR = "/data/media/0/VeraDroid";
    static final String USER_WALL = USER_DIR + "/wallpaper";
    static final String USER_ICONS = USER_DIR + "/icons";
    static final String LEGACY_ICONS = "/data/media/0/Icons";
    private static final long MAX_FILE = 8L * 1024 * 1024;
    private static final String[] WALL_NAMES = { "wallpaper.png", "wallpaper.jpg", "wallpaper.jpeg", "wallpaper.webp" };

    /** How the wallpaper is laid out: fill (centre-crop the excess), whole (white margins), original size centred. Pref key wallmode. */
    static final int FIT_FILL = 0, FIT_WHOLE = 1, FIT_CENTER = 2;
    /** How thick the white veil is for "Wallpaper strength" (pref key wallpaperdim, 0..4 = 20% / 30% / 50% / 70% / original). */
    private static final int[] VEIL_ALPHA = { 180, 160, 128, 77, 0 };

    private static volatile Bitmap wall;   // ALPHA_8, ink amount
    private static volatile String wallKey = "";
    private static volatile int bump;      // theme changed from inside the app: version() changes with it
    private static Context app;
    private static int lastW, lastH;

    private Theme() { }

    private static File dir() { File d = new File(DIR); d.mkdirs(); return d; }
    private static File icons() { File d = new File(dir(), "icons"); d.mkdirs(); return d; }

    /**
     * Whether the theme changed. Only looks at the modification times of a few directories (renaming / adding / deleting
     * a file changes the directory time; we and the Transfer page always write a temp file and rename it), instead of listing them every time.
     */
    static long version() {
        long v = bump;
        for (String d : new String[] { DIR, DIR + "/icons", USER_ICONS, LEGACY_ICONS }) v = v * 31 + new File(d).lastModified();
        return v;
    }

    static void touched() { bump++; }

    static File wallFile() {
        for (String n : WALL_NAMES) {
            File f = new File(DIR, n);
            if (f.isFile()) return f;
        }
        return null;
    }

    static boolean hasWallpaper() { return wallFile() != null; }

    private static int dimOf(Context c) {
        int dim = Store.prefs(c, "home").getInt("wallpaperdim", 2);
        return dim < 0 || dim >= VEIL_ALPHA.length ? 2 : dim;
    }

    private static int fitOf(Context c) {
        int m = Store.prefs(c, "home").getInt("wallmode", FIT_FILL);
        return m < FIT_FILL || m > FIT_CENTER ? FIT_FILL : m;
    }

    private static String keyFor(File f, int w, int h, int fit, int dim) {
        return f.getName() + "|" + f.lastModified() + "|" + f.length() + "|" + w + "x" + h + "|" + fit + "|" + dim;
    }

    private static File cacheDir() { return Store.cache("wall"); }
    private static File cacheFile(String key) { return new File(cacheDir(), Integer.toHexString(key.hashCode()) + ".a8"); }

    /**
     * Home background, or null (no wallpaper). Uses the in-memory copy if there is one; otherwise reads the processed cache
     * (tens of ms); only if neither exists decodes the original (first time after changing the image / layout / strength — and
     * Settings already does that in the background as soon as they change).
     */
    static synchronized Drawable wallpaper(Context c, int w, int h) {
        app = c.getApplicationContext();
        lastW = w; lastH = h;
        Bitmap b = wallBitmap(c, w, h);
        return b == null ? null : new WallDrawable(b);
    }

    /**
     * For the main thread: returns the processed image already in memory (matching the current image, layout, strength and
     * screen size), otherwise null — never waits. wallpaper() is synchronized: while a new wallpaper is being processed in the
     * background (image changed via the Transfer page, strength changed in Settings → prepareAsync / setWallpaper), returning
     * home on the main thread would wait for decoding + per-pixel processing (1–5 s on Kobo), and with no cache the main thread
     * would decode the original itself. If it gets null the caller shows a white background first, calls prepareAsync and applies the image when ready.
     */
    static Drawable wallpaperIfReady(Context c, int w, int h) {
        app = c.getApplicationContext();
        lastW = w; lastH = h;
        File f = wallFile();
        if (f == null || w <= 0 || h <= 0) return null;
        Bitmap b = wall; String k = wallKey;
        if (b == null || b.isRecycled() || !keyFor(f, w, h, fitOf(c), dimOf(c)).equals(k)) return null;
        return new WallDrawable(b);
    }

    private static synchronized Bitmap wallBitmap(Context c, int w, int h) {
        File f = wallFile();
        if (f == null || w <= 0 || h <= 0) { dropWall(); return null; }
        String key = keyFor(f, w, h, fitOf(c), dimOf(c));
        if (wall != null && key.equals(wallKey)) return wall;
        Bitmap b = readCache(key, w, h);
        if (b == null) b = build(f, w, h, fitOf(c), dimOf(c), key);
        if (b == null) return null;
        dropWall();
        wall = b; wallKey = key;
        return wall;
    }

    private static void dropWall() {
        if (wall != null && !wall.isRecycled()) wall.recycle();
        wall = null; wallKey = "";
    }

    /** Process the wallpaper for the current settings in the background (called when the image, layout or strength changes). done runs on the main thread. */
    static void prepareAsync(Context c, final Runnable done) {
        final Context a = c.getApplicationContext();
        final int w = lastW > 0 ? lastW : a.getResources().getDisplayMetrics().widthPixels;
        final int h = lastH > 0 ? lastH : a.getResources().getDisplayMetrics().heightPixels;
        new Thread(new Runnable() {
            @Override public void run() {
                Ui.lowPriority();
                try { wallBitmap(a, w, h); } catch (Throwable ignored) { }
                if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
            }
        }, "wall-prepare").start();
    }

    private static Bitmap readCache(String key, int w, int h) {
        File f = cacheFile(key);
        if (!f.isFile()) return null;
        try {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
            if (f.length() != b.getByteCount()) { b.recycle(); return null; }
            byte[] buf = new byte[b.getByteCount()];
            FileInputStream in = new FileInputStream(f);
            int n = 0;
            try { while (n < buf.length) { int r = in.read(buf, n, buf.length - n); if (r < 0) break; n += r; } }
            finally { in.close(); }
            if (n != buf.length) { b.recycle(); return null; }
            b.copyPixelsFromBuffer(ByteBuffer.wrap(buf));
            return b;
        } catch (Throwable t) { return null; }
    }

    /** Decode the original (no larger than needed) → draw to screen size per layout → greyscale, lighten → 8-bit ink map, and save a cache copy. */
    private static Bitmap build(File f, int w, int h, int fit, int dim, String key) {
        return buildInk(f, w, h, fit, 255 - VEIL_ALPHA[dim], cacheFile(key), true, false);
    }

    /**
     * Any image → screen-size 8-bit ink map (black drawn on white paper by ink amount): keep = ink at the darkest point (255 = original, lower = lighter).
     * The reader's "Reading background" uses the same path (like the wallpaper: decoded once, cached, original not kept in memory). Call on a background thread.
     */
    static Bitmap inkImage(File f, int w, int h, int keep, File cache) {
        Bitmap b = readInk(cache, w, h);
        return b != null ? b : buildInk(f, w, h, FIT_FILL, keep, cache, false, true);
    }

    /** Thresholds (0..15) for Bayer 4×4 ordered dithering. */
    static final int[] BAYER = { 0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5 };

    private static Bitmap readInk(File f, int w, int h) {
        if (f == null || !f.isFile()) return null;
        try {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
            if (f.length() != b.getByteCount()) { b.recycle(); return null; }
            byte[] buf = new byte[b.getByteCount()];
            FileInputStream in = new FileInputStream(f);
            int n = 0;
            try { while (n < buf.length) { int r = in.read(buf, n, buf.length - n); if (r < 0) break; n += r; } }
            finally { in.close(); }
            if (n != buf.length) { b.recycle(); return null; }
            b.copyPixelsFromBuffer(ByteBuffer.wrap(buf));
            return b;
        } catch (Throwable t) { return null; }
    }

    private static Bitmap buildInk(File f, int w, int h, int fit, int keep, File cache, boolean wallCache, boolean dots) {
        Bitmap src = null, rgb = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sw = o.outWidth, sh = o.outHeight;
            if (sw <= 0 || sh <= 0) return null;
            boolean png = o.outMimeType != null && o.outMimeType.contains("png");
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inPreferredConfig = png ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;   // decode JPEG straight to 565, half the memory
            if (fit == FIT_CENTER && (sw > w || sh > h)) {
                // Original size centred and the image is larger than the screen: decode only the screen-sized middle part
                BitmapRegionDecoder rd = BitmapRegionDecoder.newInstance(f.getAbsolutePath(), false);
                int cw = Math.min(sw, w), chh = Math.min(sh, h);
                src = rd.decodeRegion(new Rect((sw - cw) / 2, (sh - chh) / 2, (sw + cw) / 2, (sh + chh) / 2), d);
                rd.recycle();
            } else {
                int s = 1;
                if (fit != FIT_CENTER) {
                    // Fill: both sides no smaller than the screen; whole: the longer side no smaller than the screen
                    if (fit == FIT_FILL) while (sw / (s * 2) >= w && sh / (s * 2) >= h) s *= 2;
                    else while (sw / (s * 2) >= w || sh / (s * 2) >= h) s *= 2;
                }
                d.inSampleSize = s;
                src = BitmapFactory.decodeFile(f.getAbsolutePath(), d);
            }
            if (src == null) return null;
            rgb = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            Canvas cv = new Canvas(rgb);
            cv.drawColor(Color.WHITE);
            float bw = src.getWidth(), bh = src.getHeight(), k;
            if (fit == FIT_FILL) k = Math.max(w / bw, h / bh);
            else if (fit == FIT_WHOLE) k = Math.min(w / bw, h / bh);
            else k = 1f;
            float dw = bw * k, dh = bh * k;
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            cv.drawBitmap(src, null, new RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p);
            src.recycle(); src = null;
            // Greyscale + white veil → ink: ink = (255 - luminance) * (255 - veil) / 255
            Bitmap a8 = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
            int stride = a8.getRowBytes();
            byte[] out = new byte[stride * h];
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                rgb.getPixels(row, 0, w, 0, y, w, 1);
                int base = y * stride;
                for (int x = 0; x < w; x++) {
                    int c = row[x];
                    int lum = (((c >> 16) & 0xff) * 77 + ((c >> 8) & 0xff) * 150 + (c & 0xff) * 29) >> 8;
                    int ink = (255 - lum) * keep / 255;
                    // Halftone (reading background): only pure black dots and white paper. The e-ink "contrast" setting turns very
                    // light grey straight into white, but pure black dots are unaffected; Bayer 4×4 ordered dither, more ink = denser dots
                    if (dots) ink = ink * 16 / 256 > BAYER[(y & 3) * 4 + (x & 3)] ? 255 : 0;
                    out[base + x] = (byte) ink;
                }
            }
            rgb.recycle(); rgb = null;
            a8.copyPixelsFromBuffer(ByteBuffer.wrap(out));
            if (wallCache) writeCache(cache, out);
            else if (cache != null) writeFile(cache, out);
            return a8;
        } catch (Throwable t) {
            android.util.Log.w("VeraHome", "wallpaper: " + t);
            return null;
        } finally {
            if (src != null && !src.isRecycled()) src.recycle();
            if (rgb != null && !rgb.isRecycled()) rgb.recycle();
        }
    }

    private static void writeCache(File f, byte[] data) {
        File d = cacheDir();
        File[] old = d.listFiles();
        if (old != null) for (File o : old) o.delete();   // keep only the current one
        writeFile(f, data);
    }

    private static void writeFile(File f, byte[] data) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream o = new FileOutputStream(tmp);
            try { o.write(data); } finally { o.close(); }
            tmp.renameTo(f);
        } catch (Throwable t) { tmp.delete(); }
    }

    /** Draw black on white paper by ink amount: one 8-bit image, about as fast to draw as a solid colour. */
    static final class WallDrawable extends Drawable {
        private final Bitmap ink;
        private final Paint paint = new Paint();
        WallDrawable(Bitmap b) { ink = b; paint.setColor(Color.BLACK); }
        @Override public void draw(Canvas c) {
            // The white paper underneath is the window background (HomeActivity's window background is white); don't paint white again here: draw the screen only once
            Rect r = getBounds();
            if (ink.isRecycled()) return;
            if (r.width() == ink.getWidth() && r.height() == ink.getHeight()) c.drawBitmap(ink, r.left, r.top, paint);
            else c.drawBitmap(ink, null, r, paint);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Set an image as the wallpaper: copy it into the theme directory (so deleting the original doesn't matter), then process it in the background. */
    static void setWallpaper(Context c, final File src, final Done done) {
        final Context a = c.getApplicationContext();
        final int w = lastW > 0 ? lastW : a.getResources().getDisplayMetrics().widthPixels;
        final int h = lastH > 0 ? lastH : a.getResources().getDisplayMetrics().heightPixels;
        final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                Ui.lowPriority();
                String err = null;
                String n = src.getName().toLowerCase(Locale.US);
                String ext = n.endsWith(".png") ? "png" : n.endsWith(".webp") ? "webp" : "jpg";
                try {
                    place("wallpaper." + ext, new FileInputStream(src), src.length());
                    touched();
                    if (wallBitmap(a, w, h) == null) { clearWallpaper(); err = L.s("Can't open this image", "这张图打不开"); }
                } catch (Throwable t) { err = L.s("Failed to set: ", "设置失败：") + t.getMessage(); }
                final String e = err;
                ui.post(new Runnable() { @Override public void run() { done.done(e); } });
            }
        }, "wall-set").start();
    }

    interface Done { void done(String error); }

    static void clearWallpaper() {
        for (String o : WALL_NAMES) new File(DIR, o).delete();
        synchronized (Theme.class) { dropWall(); }
        File[] old = cacheDir().listFiles();
        if (old != null) for (File o : old) o.delete();
        touched();
    }

    // ------------------------------------------------------------------ icons

    /** This app's custom icon file (theme directory → /sdcard/VeraDroid/icons → old /sdcard/Icons), or null. Safe on background threads. */
    static File iconFile(String pkg) {
        if (pkg == null) return null;
        for (String d : new String[] { DIR + "/icons", USER_ICONS, LEGACY_ICONS }) {
            File f = new File(d, pkg + ".png");
            if (f.isFile()) return f;
        }
        return null;
    }

    /** The one set in the app (which "Restore default" can delete). */
    static boolean hasOwnIcon(String pkg) { return new File(DIR + "/icons", pkg + ".png").isFile(); }

    /** Decode to the smallest size not below size (not the original size), for icons. */
    static Bitmap decodeAtLeast(File f, int size) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int s = 1;
            while (o.outWidth / (s * 2) >= size && o.outHeight / (s * 2) >= size) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) { return null; }
    }

    /** Use an image as an app's icon: crop to a square, scale to 256 px and save as PNG. Returns null on success, otherwise the reason. */
    static String setIcon(String pkg, File src) {
        Bitmap b = decodeAtLeast(src, 256);
        if (b == null) return L.s("Can't open this image", "这张图打不开");
        Bitmap sq = null;
        try {
            int side = Math.min(b.getWidth(), b.getHeight()), out = Math.min(256, side);
            sq = Bitmap.createBitmap(out, out, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(sq);
            Rect from = new Rect((b.getWidth() - side) / 2, (b.getHeight() - side) / 2, (b.getWidth() + side) / 2, (b.getHeight() + side) / 2);
            cv.drawBitmap(b, from, new Rect(0, 0, out, out), new Paint(Paint.FILTER_BITMAP_FLAG));
            File dest = new File(icons(), pkg + ".png"), tmp = new File(icons(), "." + pkg + ".png.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            try { sq.compress(Bitmap.CompressFormat.PNG, 100, o); } finally { o.close(); }
            if (!tmp.renameTo(dest)) return L.s("Save failed", "保存失败");
            dest.setReadable(true, false);
            touched();
            return null;
        } catch (Throwable t) {
            return L.s("Save failed: ", "保存失败：") + t.getMessage();
        } finally {
            b.recycle();
            if (sq != null) sq.recycle();
        }
    }

    static void clearIcon(String pkg) {
        new File(DIR + "/icons", pkg + ".png").delete();
        touched();
    }

    // ------------------------------------------------------------------ picking images

    /** Images listed when picking a wallpaper / icon: the usual image folders (incl. Kobo's documents), newest first, at most 200. Call on a background thread. */
    static List<File> findImages() {
        final List<File> out = new ArrayList<File>();
        new File(USER_WALL).mkdirs();
        String[][] roots = {
            { USER_WALL, "2" }, { USER_DIR, "1" }, { "/data/media/0/Pictures", "2" }, { "/data/media/0/Download", "1" },
            { "/data/media/0/DCIM", "2" }, { Transfer.BOOKS, "1" }, { Transfer.KINDLE, "1" }, { "/data/media/0", "0" } };
        java.util.HashSet<String> seen = new java.util.HashSet<String>();
        for (String[] r : roots) collect(new File(r[0]), Integer.parseInt(r[1]), out, seen);
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                boolean ua = a.getPath().startsWith(USER_WALL), ub = b.getPath().startsWith(USER_WALL);
                if (ua != ub) return ua ? -1 : 1;                       // those in VeraDroid/wallpaper come first
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        return out.size() > 200 ? new ArrayList<File>(out.subList(0, 200)) : out;
    }

    private static void collect(File d, int depth, List<File> out, java.util.Set<String> seen) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) { if (depth > 0) collect(f, depth - 1, out, seen); continue; }
            String l = n.toLowerCase(Locale.US);
            if ((l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".bmp") || l.endsWith(".gif"))
                && f.length() > 0 && f.length() <= MAX_FILE && seen.add(f.getAbsolutePath())) out.add(f);
            if (out.size() > 600) return;
        }
    }

    /** Where an image comes from, as shown in the list. */
    static String placeLabel(File f) {
        String p = f.getParent() == null ? "" : f.getParent();
        if (p.startsWith(USER_WALL)) return "VeraDroid/wallpaper";
        if (p.startsWith(Transfer.KINDLE)) return L.s("Kobo documents", "Kobo 文档") + p.substring(Transfer.KINDLE.length());
        if (p.startsWith("/data/media/0/")) return p.substring("/data/media/0/".length());
        if (p.equals("/data/media/0")) return L.s("Internal storage", "内部存储");
        return p;
    }

    // ------------------------------------------------------------------ status bar / theme upload (transfer page)

    static JSONObject statusBar() {
        try {
            File f = new File(DIR, "statusbar.json");
            if (!f.isFile() || f.length() > 64 * 1024) return new JSONObject();
            byte[] b = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            in.close();
            return new JSONObject(new String(b, 0, n, "UTF-8"));
        } catch (Throwable t) { return new JSONObject(); }
    }

    /** Import an uploaded file. Returns a short message for the web page. */
    static String importFile(File f) {
        String n = f.getName().toLowerCase(Locale.US);
        // uniqueFile() may have added "(1)" etc.; strip it again
        n = n.replaceAll("\\s*\\(\\d+\\)(?=\\.[a-z0-9]+$)", "");
        try {
            String r;
            if (n.endsWith(".zip")) r = importZip(f);
            else {
                r = place(n, new FileInputStream(f), f.length());
                if (r == null) return L.s("Unrecognised file: use wallpaper.jpg, icon-<package>.png, statusbar.json or a .zip theme pack", "不认识这个文件：请用 wallpaper.jpg、icon-包名.png、statusbar.json 或 .zip 主题包");
            }
            // Wallpaper changed from the web page: process it in the background now, so returning home only reads a cache
            if (app != null && hasWallpaper()) prepareAsync(app, null);
            return r;
        } catch (Throwable t) {
            return L.s("Import failed: ", "导入失败：") + t.getMessage();
        } finally {
            f.delete();
        }
    }

    private static String importZip(File f) throws Exception {
        int ok = 0;
        ZipInputStream z = new ZipInputStream(new FileInputStream(f));
        try {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                if (name.contains("..")) continue;                 // no path traversal
                String base = name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.US);
                if (name.toLowerCase(Locale.US).startsWith("icons/") || name.toLowerCase(Locale.US).contains("/icons/")) base = "icon-" + base;
                if (place(base, z, -1) != null) ok++;
            }
        } finally { z.close(); }
        return ok == 0 ? L.s("No usable files in the theme pack", "主题包里没有可用的文件") : L.s("Theme imported (", "主题已导入（") + ok + L.s(" files)", " 个文件）");
    }

    /** Store one recognised file; null if the name is not part of a theme. Does not close {@code in} for zips. */
    private static String place(String name, InputStream in, long size) throws Exception {
        File dest; String msg;
        if (name.matches("wallpaper\\.(png|jpg|jpeg|webp)")) {
            dest = new File(dir(), name); msg = L.s("Wallpaper changed", "壁纸已更换");
        } else if (name.matches("icon-[a-z0-9_.]+\\.png")) {
            String pkg = name.substring(5, name.length() - 4);
            dest = new File(icons(), pkg + ".png"); msg = L.s("Replaced the icon of ", "已替换 ") + pkg + L.s("", " 的图标");
        } else if (name.equals("statusbar.json")) {
            dest = new File(dir(), "statusbar.json"); msg = L.s("Status bar settings updated", "状态栏设置已更新");
        } else { if (size >= 0) in.close(); return null; }   // size >= 0: the caller passed a file stream, closed here (unknown names / too-large files used to leak an fd)
        if (size > MAX_FILE) { in.close(); throw new Exception(L.s("File too large (max 8 MB)", "文件太大（最大 8 MB）")); }
        File tmp = new File(dest.getParentFile(), "." + dest.getName() + ".tmp");
        FileOutputStream out;
        try { out = new FileOutputStream(tmp); } catch (Exception e) { if (size >= 0) in.close(); throw e; }
        byte[] buf = new byte[65536]; long done = 0; int r;
        try {
            while ((r = in.read(buf)) > 0) {
                done += r;
                if (done > MAX_FILE) throw new Exception(L.s("File too large (max 8 MB)", "文件太大（最大 8 MB）"));
                out.write(buf, 0, r);
            }
        } catch (Exception e) { out.close(); tmp.delete(); throw e;
        } finally { out.close(); if (size >= 0) in.close(); }
        if (name.equals("statusbar.json")) new JSONObject(new String(readAll(tmp), "UTF-8"));   // must be valid JSON
        // Delete old wallpapers with other extensions only once the new one has arrived (it used to delete first, and a failed write left no wallpaper)
        if (name.startsWith("wallpaper.")) for (String o : WALL_NAMES) if (!o.equals(name)) new File(dir(), o).delete();
        if (!tmp.renameTo(dest)) throw new Exception(L.s("Save failed", "保存失败"));
        dest.setReadable(true, false);
        return msg;
    }

    private static byte[] readAll(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        int n = 0; while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
        in.close();
        return b;
    }

    /** Back to the built-in look. */
    static void reset() {
        File d = new File(DIR);
        File[] ic = new File(d, "icons").listFiles();
        if (ic != null) for (File f : ic) f.delete();
        for (String n : new String[] { "wallpaper.png", "wallpaper.jpg", "wallpaper.jpeg", "wallpaper.webp", "statusbar.json" }) new File(d, n).delete();
        new File(d, ".reset").delete();
        try { new FileOutputStream(new File(dir(), ".reset")).close(); } catch (Exception ignored) { }   // bumps version()
        touched();
    }

    /** True when an importFile/importZip result means failure (in either UI language); Transfer marks the upload as an error. */
    static boolean isError(String msg) {
        if (msg == null) return true;
        return msg.startsWith("Import failed") || msg.startsWith("Unrecognised file") || msg.startsWith("No usable files")
            || msg.startsWith("导入失败") || msg.startsWith("不认识") || msg.contains("没有可用");
    }
}
