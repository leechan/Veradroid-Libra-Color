package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Screensaver image formats (fix/saver-formats): plain Java only (testable in tests-jvm); Android decoding / conversion is in SaverImage.
 *
 * The host draws the screensaver with fbink, which reads PNG / JPEG / BMP / GIF; it cannot draw webp or phone heic. Home and the host used to accept
 * only the extensions png / jpg / jpeg, and anything else gave no error and showed nothing. Now Home converts each image to a grayscale PNG the size
 * of this screen (.vd-cache/) when the screensaver page opens, and the host prefers the converted one
 * (saver_cached in host/&#42;/boot/lib/saver.sh: used only if "bytes mtime" in .src matches the original).
 */
final class SaverFormat {
    private SaverFormat() {}

    /** Extensions treated as screensaver images (case-insensitive): same as SAVER_EXTS in the host's saver.sh. */
    static final String[] EXTS = { "png", "jpg", "jpeg", "jpe", "jfif", "bmp", "gif", "webp", "heic", "heif", "avif", "tif", "tiff" };

    static boolean isCandidate(String name) {
        if (name == null || name.startsWith(".")) return false;
        int d = name.lastIndexOf('.');
        if (d <= 0) return false;
        String e = name.substring(d + 1).toLowerCase(Locale.ROOT);
        for (String x : EXTS) if (x.equals(e)) return true;
        return false;
    }

    /** Sniff the file header: png / jpeg / gif / bmp / webp / heic / avif / tiff; null if not recognized. */
    static String sniff(byte[] h, int n) {
        if (n >= 8 && (h[0] & 0xff) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return "png";
        if (n >= 3 && (h[0] & 0xff) == 0xff && (h[1] & 0xff) == 0xd8 && (h[2] & 0xff) == 0xff) return "jpeg";
        if (n >= 6 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8') return "gif";
        if (n >= 2 && h[0] == 'B' && h[1] == 'M') return "bmp";
        if (n >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') return "webp";
        if (n >= 12 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') {
            String brand = new String(h, 8, 4, java.nio.charset.Charset.forName("ISO-8859-1"));
            if (brand.startsWith("avi")) return "avif";
            if (brand.startsWith("hei") || brand.startsWith("hev") || brand.equals("mif1") || brand.equals("msf1")) return "heic";
            return null;                                                     // videos such as mp4
        }
        if (n >= 4 && ((h[0] == 'I' && h[1] == 'I' && h[2] == 42 && h[3] == 0) || (h[0] == 'M' && h[1] == 'M' && h[2] == 0 && h[3] == 42))) return "tiff";
        return null;
    }

    static String sniff(File f) {
        byte[] h = new byte[16];
        int n = 0;
        try {
            InputStream in = new FileInputStream(f);
            try { int r; while (n < h.length && (r = in.read(h, n, h.length - n)) > 0) n += r; } finally { in.close(); }
        } catch (IOException e) { return null; }
        return sniff(h, n);
    }

    /**
     * Whether the file is complete (an unfinished / truncated JPEG or PNG still decodes to half an image, the rest black or gray): a JPEG needs the end marker
     * FF D9 in its last 4 KB, a PNG needs IEND. Other formats are not checked. tail = the last few KB of the file (null = unreadable, counts as complete). The host's saver_resolve uses the same rule.
     */
    static boolean complete(String kind, byte[] tail) {
        if (tail == null) return true;
        if ("jpeg".equals(kind)) {
            for (int i = tail.length - 2; i >= 0; i--) if ((tail[i] & 0xff) == 0xff && (tail[i + 1] & 0xff) == 0xd9) return true;
            return false;
        }
        if ("png".equals(kind)) {
            for (int i = tail.length - 4; i >= 0; i--) if (tail[i] == 'I' && tail[i + 1] == 'E' && tail[i + 2] == 'N' && tail[i + 3] == 'D') return true;
            return false;
        }
        return true;
    }

    /** What Android 7.1's BitmapFactory can decode (not heic / avif / tiff: heic only came with Android 8.1 / 9). */
    static boolean androidDecodes(String kind) {
        return "png".equals(kind) || "jpeg".equals(kind) || "gif".equals(kind) || "bmp".equals(kind) || "webp".equals(kind);
    }

    /** Message shown to the user for an unusable format (null = this format is fine). */
    static String unsupportedReason(String kind, String name) {
        if (kind == null) return s("Not a usable image (unreadable file header: maybe another file renamed, or the file is damaged)", "不是能用的图片（打不开文件头，可能是别的文件改了扩展名，或者文件坏了）");
        if ("heic".equals(kind)) return s("HEIC (phone photos) is not supported: convert it to JPG on your phone or computer first", "HEIC 格式（手机拍的照片）用不了：请先在手机或电脑上转成 JPG 再放进来");
        if ("avif".equals(kind)) return s("AVIF is not supported: convert it to JPG or PNG first", "AVIF 格式用不了：请先转成 JPG 或 PNG");
        if ("tiff".equals(kind)) return s("TIFF is not supported: convert it to JPG or PNG first", "TIFF 格式用不了：请先转成 JPG 或 PNG");
        return null;
    }

    /** L.s without a compile-time reference to L (which imports android.*): this class must stay plain Java for tests-jvm. English when L is absent. */
    private static String s(String en, String zh) {
        try {
            java.lang.reflect.Method m = Class.forName("com.veradroid.home.L").getDeclaredMethod("s", String.class, String.class);
            return (String) m.invoke(null, en, zh);
        } catch (Throwable t) {
            return en;
        }
    }

    /** Where the converted grayscale PNG goes: key = "sd/name" or "vd/name" → Screensaver/.vd-cache/sd-name.png (same rule as the host's saver_cached). */
    static File cacheFile(String cacheDir, String key) {
        int s = key.indexOf('/');
        return new File(cacheDir, key.substring(0, s) + "-" + key.substring(s + 1) + ".png");
    }

    /** The original's "bytes mtime (seconds)": same as the host's stat -c '%s %Y' output. */
    static String stamp(long length, long lastModifiedMs) {
        return length + " " + (lastModifiedMs / 1000);
    }

    /** Fit into pw × ph keeping the aspect ratio (scales up and down, like fbink's w=-2,h=-2); returns {width, height}. */
    static int[] fit(int w, int h, int pw, int ph) {
        if (w <= 0 || h <= 0) return new int[] { pw, ph };
        long a = (long) pw * h, b = (long) ph * w;   // compare pw/w with ph/h
        int tw, th;
        if (a <= b) { tw = pw; th = (int) Math.max(1, Math.round((double) h * pw / w)); }
        else { th = ph; tw = (int) Math.max(1, Math.round((double) w * ph / h)); }
        return new int[] { Math.min(tw, pw), Math.min(th, ph) };
    }

    /** BitmapFactory inSampleSize: a power of 2, still no smaller than the target after scaling (large images are coarsely downscaled first, saving memory). */
    static int sampleSize(int w, int h, int tw, int th) {
        int s = 1;
        while (w / (s * 2) >= tw && h / (s * 2) >= th) s *= 2;
        return s;
    }

    /** ARGB pixel → gray (BT.601). Transparent areas count as white background; alpha is given separately (with keepAlpha). */
    static int gray(int argb) {
        int r = (argb >> 16) & 0xff, g = (argb >> 8) & 0xff, b = argb & 0xff;
        return (r * 299 + g * 587 + b * 114 + 500) / 1000;
    }

    /**
     * Write an 8-bit grayscale PNG (colour type 0); with alpha != null, gray + alpha (type 4, the host overlays it on the page being read).
     * Android's Bitmap.compress only writes RGB(A), which fbink then has to convert to gray again; our own grayscale PNG is less than half the size.
     */
    static void writePng(OutputStream out, int w, int h, byte[] gray, byte[] alpha) throws IOException {
        int ch = alpha != null ? 2 : 1;
        out.write(new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' });
        ByteArrayOutputStream ih = new ByteArrayOutputStream();
        int32(ih, w); int32(ih, h);
        ih.write(8); ih.write(alpha != null ? 4 : 0); ih.write(0); ih.write(0); ih.write(0);
        chunk(out, "IHDR", ih.toByteArray(), ih.size());
        Deflater d = new Deflater(6);
        ByteArrayOutputStream z = new ByteArrayOutputStream(w * h / 3 + 1024);
        byte[] row = new byte[1 + w * ch], buf = new byte[65536];
        for (int y = 0; y < h; y++) {
            row[0] = 0;
            int o = y * w;
            if (ch == 1) System.arraycopy(gray, o, row, 1, w);
            else for (int x = 0; x < w; x++) { row[1 + 2 * x] = gray[o + x]; row[2 + 2 * x] = alpha[o + x]; }
            d.setInput(row);
            while (!d.needsInput()) { int k = d.deflate(buf); z.write(buf, 0, k); }
        }
        d.finish();
        while (!d.finished()) { int k = d.deflate(buf); z.write(buf, 0, k); }
        d.end();
        chunk(out, "IDAT", z.toByteArray(), z.size());
        chunk(out, "IEND", new byte[0], 0);
    }

    private static void int32(OutputStream o, int v) throws IOException {
        o.write(v >>> 24); o.write(v >>> 16); o.write(v >>> 8); o.write(v);
    }

    private static void chunk(OutputStream out, String type, byte[] data, int len) throws IOException {
        byte[] t = type.getBytes("ISO-8859-1");
        int32(out, len);
        out.write(t);
        out.write(data, 0, len);
        CRC32 c = new CRC32();
        c.update(t);
        c.update(data, 0, len);
        int32(out, (int) c.getValue());
    }
}
