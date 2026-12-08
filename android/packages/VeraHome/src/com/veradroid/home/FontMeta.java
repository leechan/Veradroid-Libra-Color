// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import java.io.File;
import java.io.RandomAccessFile;

/**
 * Reads the font name from the name table inside TTF / OTF / TTC (full name first, then family name),
 * so the font dialog shows "font names" instead of file names (e.g. LXGW WenKai Mono rather than LXGWWenKaiMono.ttf).
 */
final class FontMeta {
    private FontMeta() { }

    static String of(File f) {
        RandomAccessFile r = null;
        try {
            r = new RandomAccessFile(f, "r");
            return read(r);
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (r != null) r.close(); } catch (Throwable ignored) { }
        }
    }

    private static String read(RandomAccessFile r) throws Exception {
        long len = r.length();
        if (len < 12) return null;
        r.seek(0);
        int tag = r.readInt();
        long base = 0;
        if (tag == 0x74746366) {                 // 'ttcf': font collection, read the first font
            r.skipBytes(4);
            long n = u32(r);
            if (n <= 0 || n > 256) return null;
            base = u32(r);
        } else if (!(tag == 0x00010000 || tag == 0x4F54544F || tag == 0x74727565)) {
            return null;                          // not an sfnt font
        }
        if (base < 0 || base + 12 > len) return null;
        r.seek(base);
        r.skipBytes(4);
        int numTables = u16(r);
        r.skipBytes(6);
        long nameOff = -1;
        for (int i = 0; i < numTables && i < 1024; i++) {
            long pos = base + 12 + (long) i * 16;
            if (pos + 16 > len) break;
            r.seek(pos);
            int t = r.readInt();
            r.skipBytes(4);
            long off = u32(r);
            u32(r);                               // length (unused)
            if (t == 0x6E616D65) { nameOff = off; break; }   // 'name'
        }
        if (nameOff < 0 || nameOff + 6 > len) return null;
        r.seek(nameOff);
        r.skipBytes(2);                           // format
        int count = u16(r);
        int strOff = u16(r);
        String famZh = null, famEn = null, famAny = null, fullZh = null, fullEn = null;
        for (int i = 0; i < count && i < 1024; i++) {
            long pos = nameOff + 6 + (long) i * 12;
            if (pos + 12 > len) break;
            r.seek(pos);
            int plat = u16(r);
            u16(r);                               // encoding
            int lang = u16(r);
            int nid = u16(r);
            int l = u16(r);
            int off = u16(r);
            if (nid != 1 && nid != 4) continue;
            long at = nameOff + strOff + off;
            if (l <= 0 || l > 512 || at + l > len) continue;
            byte[] b = new byte[l];
            r.seek(at);
            r.readFully(b);
            String v = clean(decode(b, plat));
            if (v == null) continue;
            boolean zh = (lang & 0x3FF) == 0x04;      // zh-CN / zh-TW / zh-HK / zh-SG
            boolean us = lang == 0x0409 || lang == 0x0000;
            boolean win = plat == 3 || plat == 0;
            if (nid == 4) {
                if (zh && win) { if (fullZh == null) fullZh = v; }
                else if (us && win) { if (fullEn == null) fullEn = v; }
            } else {
                if (zh && win) { if (famZh == null) famZh = v; }
                else if (us && win) { if (famEn == null) famEn = v; }
                else if (famAny == null) famAny = v;
            }
        }
        // matches what Windows shows: Chinese full name (including styles like "輕便版") first, then Chinese family name,
        // then English family name; English full name only if none of those exist.
        return fullZh != null ? fullZh
             : famZh != null ? famZh
             : famEn != null ? famEn
             : famAny != null ? famAny : fullEn;
    }

    private static String decode(byte[] b, int plat) {
        try {
            if (plat == 3 || plat == 0) return new String(b, "UTF-16BE");
            return new String(b, "ISO-8859-1");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String clean(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\u0000' || Character.isISOControl(ch)) continue;
            sb.append(ch == '\uFFFD' ? ' ' : ch);
        }
        String v = sb.toString().replaceAll("\\s+", " ").trim();
        if (v.length() == 0) return null;
        if (v.length() > 64) v = v.substring(0, 64).trim();
        return v;
    }

    private static int u16(RandomAccessFile r) throws Exception {
        return (r.readUnsignedByte() << 8) | r.readUnsignedByte();
    }

    private static long u32(RandomAccessFile r) throws Exception {
        return ((long) r.readUnsignedByte() << 24) | (r.readUnsignedByte() << 16)
             | (r.readUnsignedByte() << 8) | r.readUnsignedByte();
    }
}
