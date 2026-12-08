package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.util.DisplayMetrics;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.OutputStream;
import java.util.Set;

/**
 * Converts screensaver images to greyscale PNGs for this screen (fix/saver-formats; format detection and PNG encoding are in SaverFormat).
 *
 * Done when the launcher's screensaver page opens and when an image is imported: Android can decode jpg / png / webp / bmp / gif (including progressive and CMYK JPEGs), while the host's fbink
 * only knows PNG / JPEG / BMP / GIF, and decoding a photo of tens of MB at the moment of sleeping is slow too. The converted image is scaled proportionally to the panel size (the host writes
 * /dev/kfb/saver/.panel = width height as fbink sees it), photos are uprighted per EXIF, and stored in Screensaver/.vd-cache/, with a .src next to it recording the original's "size mtime".
 */
final class SaverImage {
    private SaverImage() {}

    static final String CACHE = ScreensaverActivity.SD_DIR + "/.vd-cache";
    /** Files that are too big are not converted (the host's limit for exporting veradroid/screensaver is 32 MB; files inside Android use the same rule). */
    static final long MAX_BYTES = 32L * 1024 * 1024;

    /** The screen size the screensaver is drawn on (portrait: width ≤ height). Tries the host's .panel first, then /dev/kfb/info, finally the display size. */
    static int[] panel(Context c) {
        int[] p = readPair(new File(HostLink.KFB + "saver/.panel"));
        if (p == null) p = readPair(new File(HostLink.KFB + "info"));
        if (p == null) {
            DisplayMetrics m = new DisplayMetrics();
            ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
            p = new int[] { m.widthPixels, m.heightPixels };
        }
        return new int[] { Math.min(p[0], p[1]), Math.max(p[0], p[1]) };
    }

    private static int[] readPair(File f) {
        try {
            java.util.Scanner s = new java.util.Scanner(f);
            try {
                int a = s.nextInt(), b = s.nextInt();
                return a >= 200 && b >= 200 && a <= 8192 && b <= 8192 ? new int[] { a, b } : null;
            } finally { s.close(); }
        } catch (Exception e) { return null; }
    }

    /** Quick check whether this image is usable (only reads the header and size): null = usable, otherwise a reason to show the user. */
    static String check(File f) {
        if (f == null || !f.isFile()) return L.s("File is gone", "文件不在了");
        if (f.length() == 0) return L.s("Empty file (0 bytes)", "是空文件（0 字节）");
        if (f.length() > MAX_BYTES) return L.s("Too large (", "太大（") + (f.length() >> 20) + L.s(" MB): please shrink it below 32 MB", " MB）：请缩小到 32 MB 以内");
        String kind = SaverFormat.sniff(f);
        String why = SaverFormat.unsupportedReason(kind, f.getName());
        if (why != null) return why;
        if (!SaverFormat.androidDecodes(kind)) return L.s("Format not supported: please convert to JPG or PNG", "这种格式用不了：请转成 JPG 或 PNG");
        // Colour screens skip the cache and draw the original when sleeping: formats fbink can't draw (Android can decode but fbink can't) are rejected explicitly
        if (colorPanel() && !fbinkNative(kind)) return L.s("Can't draw this format: colour screens show the original directly, please convert to JPG or PNG", "彩屏直接用原图显示，这种格式画不出来：请转成 JPG 或 PNG");
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try { BitmapFactory.decodeFile(f.getPath(), o); } catch (Throwable t) { o.outWidth = -1; }
        if (o.outWidth <= 0 || o.outHeight <= 0) return L.s("Can't open image (the file may be damaged or not fully copied)", "图片打不开（文件可能坏了，或者没传完整）");
        if (!SaverFormat.complete(kind, tail(f, 4096))) return L.s("Incomplete image (not fully copied or damaged): please copy it again", "图片不完整（没传完或文件坏了）：请重新拷一次");
        return null;
    }

    private static byte[] tail(File f, int n) {
        try {
            java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "r");
            try {
                long len = r.length(); int k = (int) Math.min(n, len);
                byte[] b = new byte[k]; r.seek(len - k); r.readFully(b); return b;
            } finally { r.close(); }
        } catch (Exception e) { return null; }
    }

    /** Whether this screen is colour (Kaleido): the host writes 0/1 to /dev/kfb/color (FB_COLOR in container.sh). */
    static boolean colorPanel() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/dev/kfb/color"));
            try {
                String s = r.readLine();
                return s != null && "1".equals(s.trim());
            } finally { r.close(); }
        } catch (Throwable t) {
            // Old host without the color file: fall back to the model name (/dev/kfb/model = libracolour / libra2)
            try {
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/dev/kfb/model"));
                try {
                    String s = r.readLine();
                    return s != null && s.toLowerCase(java.util.Locale.ROOT).contains("colour");
                } finally { r.close(); }
            } catch (Throwable ignored) { return false; }
        }
    }

    /** Formats fbink can draw itself (colour screens draw the original without conversion). */
    private static boolean fbinkNative(String kind) {
        return "png".equals(kind) || "jpeg".equals(kind) || "gif".equals(kind) || "bmp".equals(kind);
    }

    static File cacheFile(String key) { return SaverFormat.cacheFile(CACHE, key); }

    static boolean cacheValid(String key, File src) {
        File c = cacheFile(key), s = new File(c.getPath() + ".src");
        if (!c.isFile() || c.length() == 0 || !s.isFile()) return false;
        return SaverFormat.stamp(src.length(), src.lastModified()).equals(readLine(s));
    }

    private static String readLine(File f) {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            try { String l = r.readLine(); return l == null ? "" : l.trim(); } finally { r.close(); }
        } catch (Exception e) { return ""; }
    }

    /** Decode + upright per EXIF + scale to the panel + rotate to the screen orientation; the caller recycles the returned Bitmap. */
    private static Bitmap loadRotated(File src, int pw, int ph, int rot) {
        Bitmap b = null, rb = null;
        try {
            String kind = SaverFormat.sniff(src);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getPath(), o);
            int exif = "jpeg".equals(kind) ? exif(src) : 1;
            boolean swapExif = exif >= 5 && exif <= 8;
            int ow = swapExif ? o.outHeight : o.outWidth;
            int oh = swapExif ? o.outWidth : o.outHeight;
            boolean swapOut = rot == 90 || rot == 270;
            int[] t = SaverFormat.fit(ow, oh, swapOut ? ph : pw, swapOut ? pw : ph);
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = SaverFormat.sampleSize(ow, oh, t[0], t[1]);
            d.inPreferredConfig = Bitmap.Config.ARGB_8888;
            b = BitmapFactory.decodeFile(src.getPath(), d);
            if (b == null) return null;
            b = rotate(b, exif);
            if (b.getWidth() != t[0] || b.getHeight() != t[1]) {
                Bitmap sc = Bitmap.createScaledBitmap(b, t[0], t[1], true);
                if (sc != b) { b.recycle(); b = sc; }
            }
            Matrix m = new Matrix();
            m.setRotate(rot);
            rb = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            return rb;
        } catch (Throwable e) {
            return null;
        } finally {
            if (b != null && b != rb) b.recycle();
        }
    }

    /** Compress to out: PNG keeps transparency, photos use JPEG (fast, small file). */
    private static boolean writeImage(File src, Bitmap b, File out) throws java.io.IOException {
        String kind = SaverFormat.sniff(src);
        boolean png = b.hasAlpha() || "png".equals(kind) || "gif".equals(kind) || "webp".equals(kind);
        OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 65536);
        try {
            return b.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG,
                    png ? 100 : 92, os);
        } finally { os.close(); }
    }

    /** Rotate one image to out on the spot (for the host's request before locking; doesn't use the .vd-cache naming). */
    static String rotateTo(Context c, File src, int rot, File out) {
        Bitmap rb = null;
        try {
            int[] p = panel(c);
            rb = loadRotated(src, p[0], p[1], rot);
            if (rb == null) return "decode failed";
            if (!writeImage(src, rb, out)) return "compress failed";
            return null;
        } catch (OutOfMemoryError e) {
            return "out of memory";
        } catch (Throwable e) {
            noteError("rotateTo: " + e);
            return String.valueOf(e);
        } finally {
            if (rb != null) rb.recycle();
        }
    }

    /** Convert one image. null = done (or already up to date), otherwise the reason. Call on a background thread. */
    static synchronized String convert(String key, File src, int pw, int ph) {   // one at a time (import and the page's conversion thread may arrive together)
        String why = check(src);
        if (why != null) return why;
        // Colour screen: no converted image at all; the original is drawn directly when sleeping (most accurate colour, no greyscale cache layer)
        if (colorPanel()) return null;
        if (cacheValid(key, src)) return null;
        String kind = SaverFormat.sniff(src);
        Bitmap b = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(src.getPath(), o);
            int rot = "jpeg".equals(kind) ? exif(src) : 1;
            boolean swap = rot >= 5 && rot <= 8;                 // 6 / 8 = rotate 90°, 5 / 7 = rotate 90° then mirror
            int ow = swap ? o.outHeight : o.outWidth, oh = swap ? o.outWidth : o.outHeight;
            int[] t = SaverFormat.fit(ow, oh, pw, ph);
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = SaverFormat.sampleSize(ow, oh, t[0], t[1]);
            d.inPreferredConfig = Bitmap.Config.ARGB_8888;
            b = BitmapFactory.decodeFile(src.getPath(), d);
            if (b == null) return L.s("Can't decode image (the file may be damaged)", "图片解不开（文件可能坏了）");
            b = rotate(b, rot);
            if (b.getWidth() != t[0] || b.getHeight() != t[1]) {
                Bitmap s = Bitmap.createScaledBitmap(b, t[0], t[1], true);
                if (s != b) { b.recycle(); b = s; }
            }
            int w = b.getWidth(), h = b.getHeight();
            boolean keepAlpha = "png".equals(kind) && b.hasAlpha();   // transparent PNGs are still overlaid on the current page; other formats get a white background
            byte[] g = new byte[w * h], a = keepAlpha ? new byte[w * h] : null;
            int[] row = new int[w];
            boolean anyClear = false;
            for (int y = 0; y < h; y++) {
                b.getPixels(row, 0, w, 0, y, w, 1);
                for (int x = 0; x < w; x++) {
                    int p = row[x], al = p >>> 24, v = SaverFormat.gray(p);
                    if (keepAlpha) { a[y * w + x] = (byte) al; if (al < 255) anyClear = true; }
                    else if (al < 255) v = (v * al + 255 * (255 - al) + 127) / 255;
                    g[y * w + x] = (byte) v;
                }
            }
            b.recycle(); b = null;
            if (keepAlpha && !anyClear) a = null;
            File dir = new File(CACHE);
            dir.mkdirs();
            dir.setReadable(true, false); dir.setExecutable(true, false);
            File out = cacheFile(key), tmp = new File(out.getPath() + ".tmp");
            OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), 65536);
            try { SaverFormat.writePng(os, w, h, g, a); } finally { os.close(); }
            File stamp = new File(out.getPath() + ".src"), stmp = new File(stamp.getPath() + ".tmp");
            FileWriter fw = new FileWriter(stmp);
            try { fw.write(SaverFormat.stamp(src.length(), src.lastModified()) + "\n"); } finally { fw.close(); }
            stamp.delete();                                  // invalidate the old .src first so the host never pairs a new original with an old converted image
            if (!tmp.renameTo(out)) throw new java.io.IOException("rename");
            out.setReadable(true, false);
            if (!stmp.renameTo(stamp)) throw new java.io.IOException("rename");
            stamp.setReadable(true, false);
            return null;
        } catch (OutOfMemoryError e) {
            return L.s("Resolution too high, not enough memory to convert: please shrink it first", "分辨率太高，内存不够转换：请缩小一些再放进来");
        } catch (Throwable e) {
            noteError(key + ": " + e);
            return L.s("Conversion failed: ", "转换失败：") + e.getMessage();
        } finally {
            if (b != null) b.recycle();
        }
    }

    /** Write conversion exceptions to /dev/kfb/ctl/saver-error; the host logs it to veradroid.log on `saver list` (the reason on the page gets truncated). */
    private static void noteError(String s) {
        try {
            FileWriter w = new FileWriter("/dev/kfb/ctl/saver-error");
            try { w.write(s + "\n"); } finally { w.close(); }
        } catch (Throwable ignored) { }
    }

    /** Upright per EXIF orientation 1–8 (when a new bitmap is returned the old one is already recycled). */
    static Bitmap rotate(Bitmap b, int rot) {
        if (rot <= 1 || rot > 8) return b;
        Matrix m = new Matrix();
        switch (rot) {
            case 2: m.setScale(-1, 1); break;
            case 3: m.setRotate(180); break;
            case 4: m.setScale(1, -1); break;
            case 5: m.setRotate(90); m.postScale(-1, 1); break;
            case 6: m.setRotate(90); break;
            case 7: m.setRotate(-90); m.postScale(-1, 1); break;
            case 8: m.setRotate(-90); break;
        }
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    /** For thumbnails: upright JPEGs per EXIF. */
    static Bitmap upright(Bitmap b, File f) {
        return "jpeg".equals(SaverFormat.sniff(f)) ? rotate(b, exif(f)) : b;
    }

    private static int exif(File f) {
        try {
            return new android.media.ExifInterface(f.getPath()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
        } catch (Throwable t) { return 1; }
    }

    /** Delete converted images whose original is gone (keys = all "sd/name", "vd/name" now in the two folders). When the host didn't export veradroid/screensaver
     *  (host too old, no reply within 4 s) we don't know which images are there, so vd- ones are not deleted (withVd = false).
     *  Colour screens generate no cache at all: here all leftover greyscale cache is cleared. */
    static void prune(Set<String> keys, boolean withVd) {
        File[] l = new File(CACHE).listFiles();
        if (l == null) return;
        boolean color = colorPanel();
        for (File f : l) {
            String n = f.getName();
            if (n.endsWith(".tmp")) { f.delete(); continue; }
            if (n.endsWith(".src") || !n.endsWith(".png")) continue;
            String base = n.substring(0, n.length() - 4);
            if (!(base.startsWith("sd-") || base.startsWith("vd-"))) continue;
            if (base.matches(".*\\.r(90|180|270)$")) continue;   // rotation caches are stored per angle, not cleaned by the original list
            String k = base.substring(0, 2) + "/" + base.substring(3);
            boolean orphan = (base.startsWith("sd-") || withVd) && !keys.contains(k);
            if (color || orphan) { f.delete(); new File(f.getPath() + ".src").delete(); }
        }
        for (File f : l) {   // also clear .src files with no matching .png
            if (!f.getName().endsWith(".src")) continue;
            if (!new File(f.getPath().substring(0, f.getPath().length() - 4)).isFile()) f.delete();
        }
    }
}
