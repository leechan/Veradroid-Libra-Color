package com.veradroid.home;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * EPUB parsing for the built-in reader (plain Java, no Android classes: runs directly in tests-jvm).
 *
 * Chapters = every content file in the spine; pagination, resume position and bookmarks are all recorded as
 * "file index + char offset".
 * The table of contents (toc) is a separate list: each entry = title + level + which char of which file it lands on.
 * Sources, in order: EPUB3 nav.xhtml / EPUB2 toc.ncx (nested navPoint / ol become levels; the #id in href lands on
 * that char in the file). When the book has no contents or they are clearly incomplete (far more "第X章" headings in
 * the text than entries), they are generated from headings in the text (h1~h6, paragraphs with title/chapter in the
 * class, short lines starting with "第X章 / 第X卷 / 序章 / 番外…"), like KOReader uses the NCX and falls back to headings.
 *
 * Previously: at most the first 120 spine files and 6 million chars were read, the contents were simply those files,
 * titles came from &lt;title&gt; first (in web-novel EPUBs every file's title is the book name), and a book with
 * several chapters per file got a single contents entry.
 */
final class Epub {
    private Epub() { }

    static class Chapter {
        String title; String text; String entry;
        /** EPUB id -> position in text; for block elements (p / li / aside…) also the end position and tag name (for note text). */
        Map<String, int[]> ids = java.util.Collections.emptyMap();   // {start, end (-1 = unknown), is note element 1/0, is block 1/0, is h1~h6 1/0}
        List<Link> links = java.util.Collections.emptyList();
        /** Headings in this file: {position in text, level}; level 1~6 = h1~h6, 3 = paragraph with title / chapter in the class, PAT_* = short "第X章"-style lines. */
        List<int[]> heads = java.util.Collections.emptyList();
    }
    /** An in-book link in the text: text[start, end) is the link text, target = "chapter-file#id" or "chapter-file". */
    static final class Link {
        int start, end; String target; boolean noteref, back;
        /** The link contains an image (Duokan's note-marker icon) */
        boolean img;
        /** The note is written directly in the image alt (QQ Reader / WeRead's &lt;img class="qqreader-footnote" alt="note text"&gt;, and Duokan's equivalent): this is what pops up */
        String inline;
    }

    /** One contents entry. chapter = index into chapters, offset = char offset in that file's text. */
    static final class TocItem {
        final String title; final int depth, chapter, offset;
        TocItem(String title, int depth, int chapter, int offset) { this.title = title; this.depth = depth; this.chapter = chapter; this.offset = offset; }
        @Override public String toString() { return depth + "|" + chapter + ":" + offset + "|" + title; }
    }

    static final class Book {
        final List<Chapter> chapters = new ArrayList<Chapter>();
        final List<TocItem> toc = new ArrayList<TocItem>();
        /** Where the contents came from: nav / ncx / headings / files (for debugging and tests) */
        String tocSource = "files";
        /** Book too big (over MAX_CHARS chars): the rest was not read */
        boolean truncated;
    }

    /** Max chars read for the whole book (UTF-16 chars): 16 million chars ≈ 32 MB of memory. Previously 6 million chars, 120 files. */
    static final long MAX_CHARS = 16L * 1024 * 1024;
    /** Max bytes read per file (books with several chapters per file have files of several MB). Previously 2 MB. */
    static final int MAX_ENTRY = 8 * 1024 * 1024;

    static final int PAT_VOLUME = 10, PAT_CHAPTER = 11;

    // Regexes are compiled once (on ART String.replaceAll recompiles every time: a book with 1000+ files spent over ten seconds just compiling regexes)
    private static final Map<String, Pattern[]> ATTR = new HashMap<String, Pattern[]>();
    private static final Map<String, Pattern> CLOSE = new HashMap<String, Pattern>();
    private static final Pattern P_COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern P_STRIP0 = Pattern.compile("(?is)<head[^>]*>.*?</head>");
    private static final Pattern P_STRIP1 = Pattern.compile("(?is)<script[^>]*>.*?</script>");
    private static final Pattern P_STRIP2 = Pattern.compile("(?is)<style[^>]*>.*?</style>");
    private static final Pattern P_STRIP3 = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern P_STRIP4 = Pattern.compile("(?i)</p\\s*>");
    private static final Pattern P_STRIP5 = Pattern.compile("(?i)</div\\s*>");
    private static final Pattern P_STRIP6 = Pattern.compile("(?i)</h[1-6]\\s*>");
    private static final Pattern P_STRIP7 = Pattern.compile("(?i)<li[^>]*>");
    private static final Pattern P_STRIP8 = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern P_STRIP9 = Pattern.compile("[ \\t\\x0B\\f]+");
    private static final Pattern P_STRIP10 = Pattern.compile("\\n[ \\t]+");
    private static final Pattern P_STRIP11 = Pattern.compile("\\n{3,}");
    private static final Pattern P_ANYTAG = Pattern.compile("<[^>]+>");
    private static final Pattern P_SCHEME = Pattern.compile("(?i)^[a-z][a-z0-9+.-]*:.*");
    private static final Pattern P_HTMLEXT = Pattern.compile("(?i).*\\.(x?html?|htm)$");
    private static final Pattern P_NUMENT = Pattern.compile("&#(x?)([0-9a-fA-F]+);");
    private static final Pattern P_ITEM = Pattern.compile("(?is)<(?:[a-zA-Z0-9_-]+:)?item\\b[^>]*>");
    private static final Pattern P_SPINE = Pattern.compile("(?is)<(?:[a-zA-Z0-9_-]+:)?spine\\b[^>]*>");
    private static final Pattern P_ITEMREF = Pattern.compile("(?is)<(?:[a-zA-Z0-9_-]+:)?itemref\\b[^>]*>");

    static Book load(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            String opf = null;
            String container = readEntry(z, "META-INF/container.xml");
            if (container != null) opf = attr(container, "rootfile", "full-path");
            if (opf == null) {
                Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    String n = en.nextElement().getName();
                    if (n.toLowerCase(Locale.US).endsWith(".opf")) { opf = n; break; }
                }
            }
            if (opf == null) throw new Exception("EPUB 缺少 OPF");
            String opfXml = readEntry(z, opf);
            if (opfXml == null) throw new Exception("EPUB 的 OPF 读不到");
            String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";

            Map<String, String> items = new HashMap<String, String>();
            String ncxHref = null, navHref = null;
            List<String> htmlItems = new ArrayList<String>();
            Matcher im = P_ITEM.matcher(opfXml);
            while (im.find()) {
                String tag = im.group();
                String id = attr(tag, "id"), href = attr(tag, "href");
                if (href == null) continue;
                if (id != null) items.put(id, href);
                String mt = String.valueOf(attr(tag, "media-type")).toLowerCase(Locale.US);
                String props = String.valueOf(attr(tag, "properties")).toLowerCase(Locale.US);
                if (mt.contains("dtbncx") && ncxHref == null) ncxHref = href;
                if ((" " + props + " ").contains(" nav ") && navHref == null) navHref = href;
                if (P_HTMLEXT.matcher(href).matches()) htmlItems.add(href);
            }
            Matcher spineTag = P_SPINE.matcher(opfXml);
            if (spineTag.find()) { String tocId = attr(spineTag.group(), "toc"); if (tocId != null && items.containsKey(tocId)) ncxHref = items.get(tocId); }
            List<String> order = new ArrayList<String>();
            Matcher sp = P_ITEMREF.matcher(opfXml);
            while (sp.find()) {
                String idref = attr(sp.group(), "idref");
                if (idref != null && items.containsKey(idref)) order.add(items.get(idref));
            }
            if (order.isEmpty()) order.addAll(htmlItems);
            String bookTitle = null;
            Matcher dt = Pattern.compile("(?is)<dc:title[^>]*>(.*?)</dc:title>").matcher(opfXml);
            if (dt.find()) bookTitle = clean(htmlToText(dt.group(1)));

            Book book = new Book();
            // Each spine file -> index of the loaded chapter (files skipped as too short, e.g. a volume page with just "第一卷", map to the following chapter)
            Map<String, Integer> spineAt = new HashMap<String, Integer>();
            List<String> skipped = new ArrayList<String>();
            List<String> rawTitles = new ArrayList<String>();
            long total = 0;
            for (String href : order) {
                // Chapter file names are always stored decoded (the OPF often has %E7%AC%AC1.xhtml): in-book link targets are decoded too, and both must match to jump
                String name = resolve(base, pctDecode(href));
                String html = readEntry(z, name);
                if (html == null) { String raw = resolve(base, href); html = readEntry(z, raw); if (html != null) name = raw; }
                if (html == null) { html = readEntry(z, href); name = href; }
                if (html == null) continue;
                Chapter c = parseChapter(html, name);
                if (c.text.length() < 8) { skipped.add(name); continue; }
                if (total + c.text.length() > MAX_CHARS && !book.chapters.isEmpty()) { book.truncated = true; break; }
                total += c.text.length();
                int idx = book.chapters.size();
                for (String s : skipped) spineAt.put(s, idx);
                skipped.clear();
                spineAt.put(name, idx);
                rawTitles.add(titleTag(html));
                book.chapters.add(c);
            }
            nameTitles(book.chapters, rawTitles, bookTitle);

            // The book's own contents: if both nav and ncx exist, use the one with more entries
            List<TocItem> nav = null, ncx = null;
            if (navHref != null) {
                String name = resolve(base, pctDecode(navHref));
                String xml = readEntry(z, name);
                if (xml != null) nav = resolveToc(parseNav(xml), dirOf(name), spineAt, book.chapters);
            }
            if (ncxHref != null) {
                String name = resolve(base, pctDecode(ncxHref));
                String xml = readEntry(z, name);
                if (xml != null) ncx = resolveToc(parseNcx(xml), dirOf(name), spineAt, book.chapters);
            }
            List<TocItem> given = null; String src = null;
            if (nav != null && !nav.isEmpty() && (ncx == null || nav.size() >= ncx.size())) { given = nav; src = "nav"; }
            else if (ncx != null && !ncx.isEmpty()) { given = ncx; src = "ncx"; }
            buildToc(book, given, src);
            return book;
        } finally {
            try { z.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * First open: read only the first long-enough spine file (chapter 0 in load()) and show it, reading the whole book in
     * the background. The first page used to wait for the whole book (half a minute for a 1200-chapter book on a 1 GHz Kobo).
     */
    static Chapter firstChapter(File f) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            String container = readEntry(z, "META-INF/container.xml");
            String opf = container != null ? attr(container, "rootfile", "full-path") : null;
            String opfXml = opf != null ? readEntry(z, opf) : null;
            if (opfXml == null) return null;
            String base = opf.contains("/") ? opf.substring(0, opf.lastIndexOf('/') + 1) : "";
            Map<String, String> items = new HashMap<String, String>();
            Matcher im = P_ITEM.matcher(opfXml);
            while (im.find()) { String id = attr(im.group(), "id"), href = attr(im.group(), "href"); if (id != null && href != null) items.put(id, href); }
            Matcher sp = P_ITEMREF.matcher(opfXml);
            for (int tries = 0; sp.find() && tries < 12; tries++) {
                String href = items.get(attr(sp.group(), "idref"));
                if (href == null) continue;
                String name = resolve(base, pctDecode(href));
                String html = readEntry(z, name);
                if (html == null) { String raw = resolve(base, href); html = readEntry(z, raw); if (html != null) name = raw; }
                if (html == null) { html = readEntry(z, href); name = href; }
                if (html == null) continue;
                Chapter c = parseChapter(html, name);
                if (c.text.length() < 8) continue;
                c.title = "";
                return c;
            }
            return null;
        } finally {
            try { z.close(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ contents cache

    /** Contents cache: on the next open the contents are usable before the whole book is read (jumping to a chapter reads only that file). */
    static final class Cached { final List<String> entries = new ArrayList<String>(); final List<TocItem> toc = new ArrayList<TocItem>(); String source; }

    private static final String CACHE_VER = "vdtoc1";

    /** Cache file name: path + size + mtime, so a changed book gets a different file. */
    static String cacheName(File book) {
        return Integer.toHexString(book.getAbsolutePath().hashCode()) + "-" + Long.toHexString(book.length()) + "-" + Long.toHexString(book.lastModified()) + ".toc";
    }

    static void saveCache(Book b, File to) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(CACHE_VER).append('\t').append(b.chapters.size()).append('\t').append(b.toc.size()).append('\t').append(b.tocSource).append('\n');
            for (Chapter c : b.chapters) sb.append(c.entry.replace('\n', ' ')).append('\n');
            for (TocItem t : b.toc) sb.append(t.depth).append('\t').append(t.chapter).append('\t').append(t.offset).append('\t').append(t.title.replace('\n', ' ')).append('\n');
            File tmp = new File(to.getPath() + ".tmp");
            java.io.FileOutputStream o = new java.io.FileOutputStream(tmp);
            try { o.write(sb.toString().getBytes("UTF-8")); } finally { o.close(); }
            if (!tmp.renameTo(to)) tmp.delete();
        } catch (Throwable ignored) { }
    }

    static Cached readCache(File from) {
        if (from == null || !from.isFile() || from.length() > 16 * 1024 * 1024) return null;
        try {
            byte[] buf = new byte[(int) from.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(from);
            try { int n = 0; while (n < buf.length) { int r = in.read(buf, n, buf.length - n); if (r < 0) break; n += r; } } finally { in.close(); }
            String[] lines = new String(buf, "UTF-8").split("\n", -1);
            String[] h = lines[0].split("\t");
            if (h.length < 4 || !CACHE_VER.equals(h[0])) return null;
            int nc = Integer.parseInt(h[1]), nt = Integer.parseInt(h[2]);
            if (lines.length < 1 + nc + nt) return null;
            Cached c = new Cached();
            c.source = h[3];
            for (int i = 0; i < nc; i++) c.entries.add(lines[1 + i]);
            for (int i = 0; i < nt; i++) {
                String[] f = lines[1 + nc + i].split("\t", 4);
                int ch = Integer.parseInt(f[1]);
                if (ch < 0 || ch >= nc) return null;
                c.toc.add(new TocItem(f.length > 3 ? f[3] : "", Integer.parseInt(f[0]), ch, Integer.parseInt(f[2])));
            }
            return c;
        } catch (Throwable t) { return null; }
    }

    /** When resuming, read only the last chapter first (without parsing the whole book). */
    static Chapter loadChapter(File f, String entry) throws Exception {
        ZipFile z = new ZipFile(f);
        try {
            String html = readEntry(z, entry);
            if (html == null) return null;
            Chapter c = parseChapter(html, entry);
            c.title = "";
            return c;
        } finally {
            try { z.close(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ contents

    /** One entry from the contents file, not yet mapped to a chapter. */
    static final class RawToc { String title; String href; int depth; }

    /** toc.ncx: navPoints in navMap in file order (nesting gives the level); navLabel/text is the title, content/@src the position. pageList / navList are ignored. */
    static List<RawToc> parseNcx(String xml) {
        List<RawToc> out = new ArrayList<RawToc>();
        List<RawToc> stack = new ArrayList<RawToc>();
        Matcher m = TAG.matcher(xml);
        boolean inMap = false, inLabel = false;
        while (m.find()) {
            String name = m.group(2).toLowerCase(Locale.US);
            int colon = name.indexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);    // <ncx:navPoint>
            boolean close = m.group(1).length() > 0, empty = m.group(3).trim().endsWith("/");
            if ("navmap".equals(name)) { inMap = !close; continue; }
            if (!inMap) continue;
            if ("navpoint".equals(name)) {
                if (close) { if (!stack.isEmpty()) stack.remove(stack.size() - 1); }
                else {
                    RawToc r = new RawToc(); r.depth = stack.size();
                    out.add(r);
                    if (!empty) stack.add(r);
                }
            } else if ("navlabel".equals(name)) inLabel = !close && !empty;
            else if ("text".equals(name) && !close && inLabel && !stack.isEmpty()) {
                RawToc r = stack.get(stack.size() - 1);
                int e = indexOfClose(xml, m.end(), "text");
                if (e > m.end() && r.title == null) r.title = clean(htmlToText(P_ANYTAG.matcher(xml.substring(m.end(), e)).replaceAll(" ")));
            } else if ("content".equals(name) && !close && !stack.isEmpty()) {
                RawToc r = stack.get(stack.size() - 1);
                if (r.href == null) r.href = attr(m.group(3), "src");
            }
        }
        return out;
    }

    /** EPUB3 nav.xhtml: ol/li in the nav with epub:type="toc" (else the first nav); an a in an li is an entry, an li with only a span is a group heading (lands on its first child entry). */
    static List<RawToc> parseNav(String xml) {
        List<RawToc> out = new ArrayList<RawToc>();
        Matcher nm = Pattern.compile("(?is)<(?:\\w+:)?nav\\b([^>]*)>").matcher(xml);
        int from = -1, firstNav = -1;
        while (nm.find()) {
            if (firstNav < 0) firstNav = nm.end();
            String a = nm.group(1).toLowerCase(Locale.US);
            if (a.matches("(?s).*(epub:type|role)\\s*=\\s*[\"'][^\"']*\\b(doc-)?toc\\b.*")) { from = nm.end(); break; }
        }
        if (from < 0) from = firstNav;
        if (from < 0) return out;
        int to = indexOfClose(xml, from, "nav");
        if (to < 0) to = xml.length();
        String s = xml.substring(from, to);
        Matcher m = TAG.matcher(s);
        int depth = -1;
        RawToc li = null;
        while (m.find()) {
            String name = m.group(2).toLowerCase(Locale.US);
            boolean close = m.group(1).length() > 0;
            if ("ol".equals(name) || "ul".equals(name)) { depth += close ? -1 : 1; li = null; }
            else if ("li".equals(name)) {
                if (close) li = null;
                else { li = new RawToc(); li.depth = Math.max(0, depth); out.add(li); }
            } else if (("a".equals(name) || "span".equals(name)) && !close && li != null && li.title == null) {
                int e = indexOfClose(s, m.end(), name);
                if (e < 0) continue;
                li.title = clean(htmlToText(P_ANYTAG.matcher(s.substring(m.end(), e)).replaceAll(" ")));
                if ("a".equals(name)) li.href = attr(m.group(3), "href");
            }
        }
        return out;
    }

    /** Map contents entries to chapters: file -> chapter index, #id -> char offset in that chapter. Entries whose file doesn't match are dropped; group headings without a position land on the next entry. */
    static List<TocItem> resolveToc(List<RawToc> raw, String dir, Map<String, Integer> spineAt, List<Chapter> chs) {
        Map<String, Integer> lower = new HashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : spineAt.entrySet()) lower.put(e.getKey().toLowerCase(Locale.US), e.getValue());
        int n = raw.size();
        int[] ch = new int[n], off = new int[n];
        for (int i = 0; i < n; i++) {
            ch[i] = -1;
            String href = raw.get(i).href;
            if (href == null || href.length() == 0 || P_SCHEME.matcher(href).matches()) continue;
            int hash = href.indexOf('#');
            String file = pctDecode(hash >= 0 ? href.substring(0, hash) : href), frag = hash >= 0 ? pctDecode(href.substring(hash + 1)) : "";
            if (file.length() == 0) continue;
            String name = resolve(dir, file);
            Integer at = spineAt.get(name);
            if (at == null) at = lower.get(name.toLowerCase(Locale.US));
            if (at == null) continue;
            ch[i] = at;
            int[] info = frag.length() > 0 ? chs.get(at).ids.get(frag) : null;
            // Skipped short files (volume pages) land at the start of the next chapter; #id is looked up only in its own file
            off[i] = info != null && name.equals(chs.get(at).entry) ? info[0] : 0;
        }
        for (int i = n - 2; i >= 0; i--) if (ch[i] < 0 && raw.get(i).href == null && ch[i + 1] >= 0) { ch[i] = ch[i + 1]; off[i] = off[i + 1]; }
        List<TocItem> out = new ArrayList<TocItem>();
        for (int i = 0; i < n; i++) {
            if (ch[i] < 0) continue;
            String t = raw.get(i).title;
            if (t == null || t.length() == 0) t = headAt(chs.get(ch[i]), off[i]);
            if (t == null || t.length() == 0) t = chs.get(ch[i]).title;
            out.add(new TocItem(t, raw.get(i).depth, ch[i], off[i]));
        }
        return out;
    }

    /**
     * Decide the contents: use the book's own contents, unless there are far more "第X章"-style headings in the text (contents list only
     * the first part / only files, with several chapters per file) -- then use the text headings. When at least 3 files with their own
     * headings are not covered (spine longer than the contents), add those files' headings. No contents: text headings, else one entry per file.
     */
    static void buildToc(Book b, List<TocItem> given, String src) {
        List<TocItem> heads = headings(b.chapters);
        int pat = 0;
        for (Chapter c : b.chapters) for (int[] h : c.heads) if (h[1] >= PAT_VOLUME) pat++;
        b.toc.clear();
        if (given != null && given.size() >= 2 && !(pat >= 3 && pat > given.size() * 3 / 2 + 2 && heads.size() > given.size())) {
            b.toc.addAll(given); b.tocSource = src;
            fillGaps(b, heads);
        } else if (heads.size() >= 2) { b.toc.addAll(heads); b.tocSource = "headings"; }
        else if (given != null && !given.isEmpty()) { b.toc.addAll(given); b.tocSource = src; }
        else {
            for (int i = 0; i < b.chapters.size(); i++) b.toc.add(new TocItem(b.chapters.get(i).title, 0, i, 0));
            b.tocSource = "files";
        }
    }

    private static void fillGaps(Book b, List<TocItem> heads) {
        boolean[] covered = new boolean[b.chapters.size()];
        for (TocItem t : b.toc) covered[t.chapter] = true;
        List<TocItem> add = new ArrayList<TocItem>();
        int last = -1;
        for (TocItem h : heads) {
            if (covered[h.chapter] || h.chapter == last) continue;   // Add only the first heading of each uncovered file
            add.add(h); last = h.chapter;
        }
        if (add.size() < 3) return;
        int minDepth = Integer.MAX_VALUE;
        for (TocItem t : b.toc) minDepth = Math.min(minDepth, t.depth);
        List<TocItem> out = new ArrayList<TocItem>(b.toc.size() + add.size());
        int j = 0;
        for (TocItem t : b.toc) {
            while (j < add.size() && before(add.get(j), t)) { TocItem h = add.get(j++); out.add(new TocItem(h.title, minDepth, h.chapter, h.offset)); }
            out.add(t);
        }
        while (j < add.size()) { TocItem h = add.get(j++); out.add(new TocItem(h.title, minDepth, h.chapter, h.offset)); }
        b.toc.clear(); b.toc.addAll(out);
    }

    private static boolean before(TocItem a, TocItem b) { return a.chapter < b.chapter || a.chapter == b.chapter && a.offset < b.offset; }

    /**
     * Contents generated from text headings. If there are "第X章"-style short lines (3 or more), use only those (volume -> level 0,
     * chapter -> level 1): in web novels h tags are often the book name, author, "正文". Otherwise use the top two levels (occurring
     * more than once) of h1~h6 / paragraphs with title in the class.
     */
    static List<TocItem> headings(List<Chapter> chs) {
        int pat = 0, vol = 0;
        int[] perLevel = new int[8];
        for (Chapter c : chs) for (int[] h : c.heads) {
            if (h[1] >= PAT_VOLUME) { pat++; if (h[1] == PAT_VOLUME) vol++; }
            else perLevel[h[1]]++;
        }
        // Tag headings: the top two levels occurring more than once (an h1 occurring once is usually the book name)
        int l1 = -1, l2 = -1;
        for (int lv = 1; lv <= 6; lv++) if (perLevel[lv] >= 2) { if (l1 < 0) l1 = lv; else if (l2 < 0) l2 = lv; }
        List<TocItem> out = new ArrayList<TocItem>();
        for (int ci = 0; ci < chs.size(); ci++) {
            Chapter c = chs.get(ci);
            for (int[] h : c.heads) {
                int depth;
                if (pat >= 3) {
                    if (h[1] < PAT_VOLUME) continue;
                    depth = h[1] == PAT_VOLUME || vol == 0 ? 0 : 1;
                } else {
                    if (h[1] != l1 && h[1] != l2) continue;
                    depth = h[1] == l1 ? 0 : 1;
                }
                String t = lineAt(c.text, h[0]);
                if (t.length() > 0) out.add(new TocItem(t, depth, ci, h[0]));
            }
        }
        return out;
    }

    /** A line of at most 40 chars starting with "第一章 / 第12章 / 第一百零三回 / 第三卷 / 序章 / 楔子 / 番外…". 卷, 部, 集, 篇 count as volumes. */
    private static final Pattern CHAP = Pattern.compile(
        "^(?:第\\s*[0-9０-９零〇一二三四五六七八九十百千万两]{1,9}\\s*([章节回卷部集篇幕话])|(序章|序言|序幕|楔子|引子|尾声|后记|终章|番外|大结局)|(?:chapter|CHAPTER|Chapter)\\s*[0-9]+)");

    /** Whether a line is a chapter heading: PAT_VOLUME / PAT_CHAPTER, or 0 if not. */
    static int patLevel(String line) {
        if (line.length() == 0 || line.length() > 40) return 0;
        char c0 = line.charAt(0);
        if (c0 != '第' && "序楔引尾后终番大Cc".indexOf(c0) < 0) return 0;
        Matcher m = CHAP.matcher(line);
        if (!m.find()) return 0;
        String k = m.group(1);
        if (k != null && "卷部集篇".contains(k)) return PAT_VOLUME;
        // Sentences don't count ("第一章就写到这里了，……"): headings normally don't have a full stop / comma followed by a long run
        if (line.length() > 24 && (line.indexOf('。') >= 0 || line.indexOf('，') > 0 && line.indexOf('，') < 12)) return 0;
        return PAT_CHAPTER;
    }

    /** The line starting at pos (trimmed); too-long lines are not headings. */
    static String lineAt(String text, int pos) {
        int i = Math.max(0, Math.min(text.length(), pos));
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
        int e = text.indexOf('\n', i);
        if (e < 0) e = text.length();
        String t = clean(text.substring(i, e));
        return t.length() > 60 ? t.substring(0, 60) + "…" : t;
    }

    /** TXT: "第X章"-style lines in the text (3 or more) become the contents; otherwise null (no contents, as before). */
    static List<TocItem> txtToc(Chapter c) {
        c.heads = findHeads(c.text, java.util.Collections.<Object[]>emptyList());
        int pat = 0;
        for (int[] h : c.heads) if (h[1] >= PAT_VOLUME) pat++;
        if (pat < 3) return null;
        List<Chapter> one = new ArrayList<Chapter>();
        one.add(c);
        return headings(one);
    }

    /** A contents entry without a title: use the heading right after the position it lands on. */
    private static String headAt(Chapter c, int off) {
        for (int[] h : c.heads) if (h[0] >= off && h[0] - off < 200) return lineAt(c.text, h[0]);
        return null;
    }

    /** Collapse whitespace (incl. ideographic and no-break spaces) into one space and trim. */
    static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        boolean sp = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isWhitespace(ch) || ch == '\u3000' || ch == '\u00a0') { sp = b.length() > 0; continue; }
            if (sp) { b.append(' '); sp = false; }
            b.append(ch);
        }
        return b.toString();
    }

    private static String dirOf(String entry) { return entry.contains("/") ? entry.substring(0, entry.lastIndexOf('/') + 1) : ""; }

    private static int indexOfClose(String s, int from, String name) {
        Pattern p;
        synchronized (ATTR) {
            p = CLOSE.get(name);
            if (p == null) { p = Pattern.compile("(?i)</(?:\\w+:)?" + Pattern.quote(name) + "\\s*>"); CLOSE.put(name, p); }
        }
        Matcher m = p.matcher(s);
        return m.find(from) ? m.start() : -1;
    }

    private static String titleTag(String html) {
        Matcher m = TITLE.matcher(html);
        return m.find() ? clean(htmlToText(m.group(1))) : "";
    }
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

    /**
     * Each file's own title (these are the contents when the book has none and no text headings are found): first heading in the
     * file; then &lt;title&gt;, unless it is the book name or more than half the files share the same &lt;title&gt; (common in web-novel
     * EPUBs); then a short first line; finally "第 N 节".
     */
    static void nameTitles(List<Chapter> chs, List<String> rawTitles, String bookTitle) {
        Map<String, Integer> count = new HashMap<String, Integer>();
        for (String t : rawTitles) if (t.length() > 0) { Integer n = count.get(t); count.put(t, n == null ? 1 : n + 1); }
        for (int i = 0; i < chs.size(); i++) {
            Chapter c = chs.get(i);
            String t = c.heads.isEmpty() ? "" : lineAt(c.text, c.heads.get(0)[0]);
            if (t.length() == 0) {
                String r = rawTitles.get(i);
                Integer n = count.get(r);
                if (r.length() > 0 && !r.equals(bookTitle) && (chs.size() < 4 || n == null || n * 2 <= chs.size())) t = r;
            }
            if (t.length() == 0) { String l = lineAt(c.text, 0); if (l.length() > 0 && l.length() <= 30) t = l; }
            if (t.length() == 0) t = "第 " + (i + 1) + " 节";
            c.title = t;
        }
    }

    // ------------------------------------------------------------------ reading files

    static String readEntry(ZipFile z, String name) {
        try {
            ZipEntry e = z.getEntry(name);
            if (e == null) {
                String decoded = pctDecode(name);
                e = z.getEntry(decoded);
            }
            if (e == null) return null;
            InputStream in = z.getInputStream(e);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > MAX_ENTRY) break; }
            in.close();
            return new String(bo.toByteArray(), Charset.forName("UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    /** Percent-decode (UTF-8), leaving + alone; returns the input unchanged if it can't be decoded. */
    static String pctDecode(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            for (int i = 0; i < s.length(); ) {
                char ch = s.charAt(i);
                if (ch == '%' && i + 3 <= s.length()) {
                    int v = Integer.parseInt(s.substring(i + 1, i + 3), 16);
                    b.write(v); i += 3;
                } else { b.write(String.valueOf(ch).getBytes("UTF-8")); i++; }
            }
            return new String(b.toByteArray(), "UTF-8");
        } catch (Throwable t) { return s; }
    }

    static String resolve(String base, String href) {
        String p = base + href;
        p = p.replace("%20", " ");
        String[] parts = p.split("/");
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        for (String part : parts) {
            if (part.length() == 0 || part.equals(".")) continue;
            if (part.equals("..")) { if (!out.isEmpty()) out.remove(out.size() - 1); }
            else out.add(part);
        }
        StringBuilder sb = new StringBuilder();
        for (String part : out) { if (sb.length() > 0) sb.append('/'); sb.append(part); }
        return sb.toString();
    }

    static String attr(String tag, String name, String attrName) {
        if (tag.indexOf(attrName.charAt(0)) < 0 && tag.indexOf(Character.toUpperCase(attrName.charAt(0))) < 0) return null;
        Pattern[] ps;
        synchronized (ATTR) {
            ps = ATTR.get(attrName);
            if (ps == null) {
                ps = new Pattern[] { Pattern.compile("(?is)" + Pattern.quote(attrName) + "\\s*=\\s*\"([^\"]*)\""),
                    Pattern.compile("(?is)" + Pattern.quote(attrName) + "\\s*=\\s*'([^']*)'") };
                ATTR.put(attrName, ps);
            }
        }
        Matcher m = ps[0].matcher(tag);
        if (m.find()) return m.group(1);
        m = ps[1].matcher(tag);
        if (m.find()) return m.group(1);
        return null;
    }
    static String attr(String tag, String attrName) { return attr(tag, null, attrName); }



    /** Marker chars: private use area, never in books. Markers travel inside the original text through all of stripHtml's replacements, then are removed and their positions recorded. */
    private static final char MK = '\uE000', MK_END = '\uE001';
    private static final Pattern TAG = Pattern.compile("<(/?)([A-Za-z][\\w:.-]*)([^>]*)>");
    private static final java.util.Set<String> BLOCKS = new java.util.HashSet<String>(java.util.Arrays.asList(
        "p", "li", "div", "aside", "section", "dd", "dt", "td", "blockquote", "ol", "ul", "dl", "table", "body", "h1", "h2", "h3", "h4", "h5", "h6"));

    /**
     * One chapter's HTML -> text + id positions + in-book links. The text is exactly what the old stripHtml produced (resume
     * positions and bookmarks are char offsets and must not change); additionally it records where each element with an id starts
     * (and ends, for block elements), and which chars each &lt;a href&gt; covers and where it points.
     */
    static Chapter parseChapter(String html, String entry) {
        Chapter c = new Chapter();
        c.entry = entry;
        String s = html;
        s = P_STRIP0.matcher(s).replaceAll(" ");
        s = P_STRIP1.matcher(s).replaceAll(" ");
        s = P_STRIP2.matcher(s).replaceAll(" ");
        if (s.indexOf(MK) >= 0 || s.indexOf(MK_END) >= 0) { s = s.replace(MK, ' ').replace(MK_END, ' '); }
        List<int[]> tags = new ArrayList<int[]>();          // {start, end, is closing tag 1/0}
        List<String> names = new ArrayList<String>(), attrsL = new ArrayList<String>();
        Matcher m = TAG.matcher(s);
        while (m.find()) {
            tags.add(new int[] { m.start(), m.end(), m.group(1).length() > 0 ? 1 : 0 });
            names.add(m.group(2).toLowerCase(Locale.US));
            attrsL.add(m.group(3));
        }
        if (tags.isEmpty()) { c.text = stripHtml(s); return c; }
        String dir = entry.contains("/") ? entry.substring(0, entry.lastIndexOf('/') + 1) : "";
        List<String> idNames = new ArrayList<String>();
        List<int[]> idInfo = new ArrayList<int[]>();             // {is note 1/0, is block 1/0, is heading 1/0}
        List<Link> links = new ArrayList<Link>();
        List<Object[]> headRaw = new ArrayList<Object[]>();     // {level, HTML inside the heading tag}
        java.util.Map<Integer, List<Integer>> closeAt = new java.util.HashMap<Integer, List<Integer>>();
        StringBuilder out = new StringBuilder(s.length() + 64);
        int last = 0, open = -1;
        for (int i = 0; i < tags.size(); i++) {
            int[] t = tags.get(i);
            String name = names.get(i), at = attrsL.get(i);
            out.append(s, last, t[0]);
            List<Integer> ends = closeAt.get(i);
            if (ends != null) for (int n : ends) out.append(MK).append('X').append(n).append(MK_END);
            if (t[2] == 1) {
                if ("a".equals(name) && open >= 0) { out.append(MK).append('E').append(MK_END); open = -1; }
            } else {
                int hl = headLevel(name, at);
                if (hl > 0 && !at.trim().endsWith("/")) {
                    int e = indexOfClose(s, t[1], name);
                    if (e > t[1]) headRaw.add(new Object[] { hl, s.substring(t[1], Math.min(e, t[1] + 4000)) });
                }
                String id = attr(at, "id");
                if (id == null && "a".equals(name)) id = attr(at, "name");
                if (id != null && id.length() > 0) {
                    int n = idNames.size();
                    String type = (String.valueOf(attr(at, "epub:type")) + " " + String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "role"))).toLowerCase(Locale.US);
                    // Note element: aside, or epub:type / class / role containing note (footnote, endnote, rearnote…).
                    // But the note marker itself (noteref, <a> with href) and back links (backlink, footnote-back) are not: "back to text"
                    // from a note must jump back; in pandoc-style books (<a id="fnref1" class="footnote-ref">) back links used to pop up a note box too
                    boolean note = "aside".equals(name) || type.contains("note") && !type.contains("noteref") && !type.contains("back")
                        && !type.contains("-ref") && !("a".equals(name) && attr(at, "href") != null);
                    boolean block = BLOCKS.contains(name);
                    boolean head = name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6';
                    idNames.add(id); idInfo.add(new int[] { note ? 1 : 0, block ? 1 : 0, head ? 1 : 0 });
                    out.append(MK).append('I').append(n).append(MK_END);
                    if (block && !at.trim().endsWith("/")) {   // Find the matching closing tag (count nesting of same-name tags)
                        int depth = 0;
                        for (int j = i + 1; j < tags.size(); j++) {
                            if (!name.equals(names.get(j))) continue;
                            if (tags.get(j)[2] == 0) { if (!attrsL.get(j).trim().endsWith("/")) depth++; }
                            else if (depth == 0) {
                                List<Integer> l = closeAt.get(j);
                                if (l == null) { l = new ArrayList<Integer>(); closeAt.put(j, l); }
                                l.add(n);
                                break;
                            } else depth--;
                        }
                    }
                }
                if (("img".equals(name) || "image".equals(name)) && at.indexOf('=') >= 0) {
                    if (open >= 0) links.get(open).img = true;
                    String alt = attr(at, "alt");
                    String ty = (String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "epub:type"))).toLowerCase(Locale.US);
                    if (alt != null && ty.contains("note")) {
                        alt = clean(htmlToText(alt));
                        if (alt.length() >= 2) {
                            if (open >= 0) { if (links.get(open).inline == null) links.get(open).inline = alt; }
                            else {   // A note image outside a link is a note marker itself (tapping pops up its alt text)
                                Link k = new Link();
                                k.target = entry; k.noteref = true; k.img = true; k.inline = alt;
                                int ln = links.size();
                                links.add(k);
                                out.append(MK).append('L').append(ln).append(MK_END).append(MK).append('E').append(MK_END);
                            }
                        }
                    }
                }
                String href = "a".equals(name) ? attr(at, "href") : null;
                if (href != null && href.length() > 0 && !P_SCHEME.matcher(href).matches()) {
                    if (open >= 0) out.append(MK).append('E').append(MK_END);
                    Link k = new Link();
                    int hash = href.indexOf('#');
                    String file = hash >= 0 ? href.substring(0, hash) : href, frag = hash >= 0 ? href.substring(hash + 1) : "";
                    file = pctDecode(file); frag = pctDecode(frag);   // Not URLDecoder: it turns + into a space (file names with + would no longer match)
                    String target = file.length() == 0 ? entry : resolve(dir, file);
                    k.target = frag.length() > 0 ? target + "#" + frag : target;
                    String type = (String.valueOf(attr(at, "epub:type")) + " " + String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "role"))).toLowerCase(Locale.US);
                    k.back = type.contains("back") || type.contains("return");   // backlink、footnote-back、doc-backlink、returnlink……
                    k.noteref = !k.back && (type.contains("noteref") || type.contains("footnote") || type.contains("endnote") || type.contains("-ref"));
                    k.img = type.contains("note");   // Duokan's class="duokan-footnote": a link with no text is still a note marker
                    open = links.size();
                    links.add(k);
                    out.append(MK).append('L').append(open).append(MK_END);
                }
            }
            out.append(s, t[0], t[1]);
            last = t[1];
        }
        out.append(s, last, s.length());
        if (open >= 0) out.append(MK).append('E').append(MK_END);
        String marked = stripHtml(out.toString());
        // Remove markers and record positions. Only at markers redo the whitespace collapsing stripHtml would have done (the marker
        // separated two spaces / newlines); nothing else changes: books without links get exactly the same text as before
        StringBuilder t = new StringBuilder(marked.length());
        int[] idStart = new int[idNames.size()], idEnd = new int[idNames.size()];
        java.util.Arrays.fill(idStart, -1); java.util.Arrays.fill(idEnd, -1);
        int[] linkStart = new int[links.size()], linkEnd = new int[links.size()];
        java.util.Arrays.fill(linkStart, -1); java.util.Arrays.fill(linkEnd, -1);
        int cur = -1;
        boolean afterMark = false;
        for (int i = 0; i < marked.length(); i++) {
            char ch = marked.charAt(i);
            if (ch == MK) {
                int e = marked.indexOf(MK_END, i);
                if (e < 0) break;
                char kind = marked.charAt(i + 1);
                int n = -1;
                try { if (e > i + 2) n = Integer.parseInt(marked.substring(i + 2, e)); } catch (NumberFormatException ignored) { }
                int pos = t.length();
                if (kind == 'I' && n >= 0 && n < idStart.length) idStart[n] = pos;
                else if (kind == 'X' && n >= 0 && n < idEnd.length) idEnd[n] = pos;
                else if (kind == 'L' && n >= 0 && n < linkStart.length) { linkStart[n] = pos; cur = n; }
                else if (kind == 'E' && cur >= 0) { linkEnd[cur] = pos; cur = -1; }
                i = e;
                afterMark = true;
                continue;
            }
            if (afterMark) {
                int len = t.length();
                char prev = len > 0 ? t.charAt(len - 1) : '\n';
                boolean ws = ch == ' ' || ch == '\t';
                if (len == 0 && (ws || ch == '\n')) continue;
                if (ws && (prev == ' ' || prev == '\n')) continue;
                if (ch == '\n' && prev == '\n' && len > 1 && t.charAt(len - 2) == '\n') continue;
                if (ch == '\n' && prev == ' ') { t.setLength(len - 1); }
                if (!ws && ch != '\n') afterMark = false;
            }
            t.append(ch);
        }
        int n = t.length();
        while (n > 0 && Character.isWhitespace(t.charAt(n - 1))) n--;
        t.setLength(n);
        c.text = t.toString();
        java.util.Map<String, int[]> ids = new java.util.HashMap<String, int[]>();
        for (int i = 0; i < idNames.size(); i++) {
            if (idStart[i] < 0 || ids.containsKey(idNames.get(i))) continue;
            int st = Math.min(idStart[i], n), en = idEnd[i] < 0 ? -1 : Math.min(idEnd[i], n);
            ids.put(idNames.get(i), new int[] { st, en, idInfo.get(i)[0], idInfo.get(i)[1], idInfo.get(i)[2] });
        }
        c.ids = ids;
        List<Link> kept = new ArrayList<Link>();
        for (int i = 0; i < links.size(); i++) {
            Link k = links.get(i);
            k.start = Math.min(linkStart[i], n); k.end = Math.min(linkEnd[i] < 0 ? linkStart[i] : linkEnd[i], n);
            if (k.start < 0) continue;
            while (k.start < k.end && Character.isWhitespace(c.text.charAt(k.start))) k.start++;
            while (k.end > k.start && Character.isWhitespace(c.text.charAt(k.end - 1))) k.end--;
            if (k.end <= k.start && !k.back && (k.img || k.inline != null) && (k.target.indexOf('#') > 0 || k.inline != null)) {
                // A link with no text: the note marker is a small image (Duokan's <a class="duokan-footnote"><img/></a> is common). These used to be
                // dropped entirely, so such notes couldn't be opened. Attach only if the link really has an image (or note in the class): the empty back
                // link <a href="#…-back"></a> in Duokan note boxes used to get attached to the last char of the text too.
                // No chars may be added to the text (resume and bookmarks are char offsets): attach the link to the preceding char (the following one at
                // line start); that char gets a dashed underline and pops up the note when tapped
                int p = Math.min(k.start, n);
                while (p > 0 && Character.isWhitespace(c.text.charAt(p - 1))) p--;
                if (p > 0) { k.start = p - 1; k.end = p; }
                else { p = Math.min(k.start, n); while (p < n && Character.isWhitespace(c.text.charAt(p))) p++; if (p < n) { k.start = p; k.end = p + 1; } }
                k.noteref = true;
            }
            if (k.end > k.start) kept.add(k);
        }
        c.links = kept;
        c.heads = findHeads(c.text, headRaw);
        return c;
    }

    /** h1~h6 -> 1~6; p / div with title, chapter or heading in class / epub:type -> 3 (note, subtitle don't count). */
    private static int headLevel(String name, String at) {
        if (name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6') return name.charAt(1) - '0';
        if (!"p".equals(name) && !"div".equals(name)) return 0;
        if (at.indexOf('=') < 0) return 0;
        String type = (String.valueOf(attr(at, "class")) + " " + String.valueOf(attr(at, "epub:type"))).toLowerCase(Locale.US);
        if (type.contains("note") || type.contains("subtitle")) return 0;
        return type.contains("title") || type.contains("chapter") || type.contains("heading") ? 3 : 0;
    }

    /**
     * Positions of this file's headings in text: tag headings are found by searching forward in text for their first line (no markers are
     * inserted: resume positions are char offsets, so not a single char may change); plus "第X章"-style short lines. Sorted by position.
     */
    static List<int[]> findHeads(String text, List<Object[]> headRaw) {
        List<int[]> hs = new ArrayList<int[]>();
        int from = 0;
        for (Object[] r : headRaw) {
            String line = lineAt(stripHtml((String) r[1]), 0);
            if (line.endsWith("…")) line = line.substring(0, line.length() - 1);
            if (line.length() == 0) continue;
            int p = text.indexOf(line, from);
            if (p < 0 && line.length() > 6) p = text.indexOf(line.substring(0, 6), from);
            if (p < 0) { String first = line.split(" ")[0]; if (first.length() >= 2) p = text.indexOf(first, from); }
            if (p < 0) continue;
            hs.add(new int[] { p, (Integer) r[0] });
            from = p + 1;
        }
        int n = text.length();
        for (int i = 0; i < n; ) {
            int e = text.indexOf('\n', i);
            if (e < 0) e = n;
            int a = i;
            while (a < e && (text.charAt(a) == ' ' || text.charAt(a) == '\u3000' || text.charAt(a) == '\t')) a++;
            if (a < e && e - a <= 60) {
                char c0 = text.charAt(a);
                if (c0 == '第' || "序楔引尾后终番大Cc".indexOf(c0) >= 0) {
                    int lv = patLevel(clean(text.substring(a, e)));
                    if (lv > 0) hs.add(new int[] { a, lv });
                }
            }
            i = e + 1;
        }
        if (hs.size() > 1) java.util.Collections.sort(hs, new java.util.Comparator<int[]>() {
            @Override public int compare(int[] x, int[] y) { return x[0] != y[0] ? (x[0] < y[0] ? -1 : 1) : 0; }
        });
        return hs;
    }

    // ------------------------------------------------------------------ notes

    /** A popped-up note: text (at most NOTE_MAX chars), more = there is more (the popup shows "Full text") */
    static final class Note {
        final String text; final boolean more;
        Note(String text, boolean more) { this.text = text; this.more = more; }
        @Override public String toString() { return (more ? "+" : "") + text; }
    }
    static final int NOTE_MAX = 1500;

    /** Link text that looks like a note marker: [1], (2), 〔3〕, 注1, [注], ①, ¹, *, †, a… */
    private static final String NOTE_NUM = "(?:[0-9０-９]{1,3}|[a-zA-Z]|[*＊†‡§※]{1,3}|[①-⑳⑴-⒇㈠-㈩]|[¹²³⁴-⁹⁰]{1,3}|[ⅰ-ⅹⅠ-Ⅹ]|[一二三四五六七八九十]{1,3})";
    private static final Pattern NOTE_MARK = Pattern.compile("^[\\[(（〔【<［⁽]?\\s*(?:(?:注|註|note|Note|NOTE)\\s*" + NOTE_NUM + "?|" + NOTE_NUM + ")\\s*[\\])）〕】>］⁾]?$");
    /** A note marker at the start of a line in note text ([5], （5）, 注5, 5.): without element boundaries the next note starts here */
    private static final Pattern NOTE_LEAD = Pattern.compile("^[ \\u3000\\t·]*(?:[\\[［(（〔【⁽]\\s*(?:注|註)?\\s*[0-9０-９]{1,3}\\s*[\\]］)）〕】⁾]|(?:注|註)\\s*[0-9０-９]{1,3}|[①-⑳⑴-⒇]|[0-9]{1,3}[.、．])");
    /** Back-link text: ↩ ↑ ^ 返回 / 回到正文… */
    private static final Pattern BACK_MARK = Pattern.compile("^[\\[(（〔【［]?\\s*(?:[↩↑⏎↵⤴⬆^︿]|返回|回到正文|返回正文|回正文|back|Back|return)[\\uFE0E\\uFE0F]?\\s*[\\])）〕】］]?$");

    static boolean noteMark(String label) { return label != null && label.length() > 0 && label.length() <= 8 && NOTE_MARK.matcher(label).matches(); }

    /** Only whitespace, an li's "· " or an opening bracket precede this position on its line: it starts a line (a note) */
    static boolean lineStart(String t, int pos) {
        for (int i = Math.min(pos, t.length()) - 1; i >= 0; i--) {
            char ch = t.charAt(i);
            if (ch == '\n') return true;
            if (ch != ' ' && ch != '　' && ch != '\t' && ch != '·' && "[［(（〔【⁽".indexOf(ch) < 0) return false;
        }
        return true;
    }

    /**
     * Link k in the text (link text label) was tapped; it points to frag in chapter target. If it's a note, return the note text;
     * if not (contents, back link, anchor in the middle of the text) or no text can be extracted, return null -- the caller jumps
     * straight there without an intermediate box.
     *
     * Counts as a note: the target is an aside / an element with note in epub:type or class (footnote, endnote, rearnote…), or the
     * link looks like a note marker (noteref, Duokan note image, text like [5]) and the target starts a note (a block: p / li / div,
     * or an anchor at the start of a line). A link to an anchor mid-paragraph is a back link ([5] in a note jumping back to the
     * text): jump. A note written in an image alt pops up the alt.
     */
    static Note note(Link k, String label, Chapter target, String frag) {
        if (k == null || k.back) return null;
        int[] info = target == null || frag == null || frag.length() == 0 ? null : target.ids.get(frag);
        Note n = null;
        if (info != null) {
            boolean heading = info.length > 4 && info[4] == 1;
            boolean entry = info[3] == 1 && !heading || lineStart(target.text, info[0]);
            boolean marker = k.noteref || k.img || noteMark(label) || info[3] == 1 && !heading && label != null && label.length() <= 6;
            if (info[2] == 1 || marker && entry) n = noteAt(target, info, label);
        }
        if ((n == null || n.text.length() == 0) && k.inline != null) n = new Note(k.inline.length() > NOTE_MAX ? k.inline.substring(0, NOTE_MAX) + "…" : k.inline, false);
        return n == null || n.text.length() == 0 ? null : n;
    }

    /**
     * Note text: for a block element (aside / li / p / div), up to its end; for an anchor in a paragraph (end unknown), to the end of
     * the paragraph (blank line). Both stop where the next note starts: another anchor / note-marker link / text like "[6]" at the start
     * of a later line (a run of divs or notes separated by a single newline used to pull in dozens of following notes). A leading back
     * link ("[5]", ↩) and an li's "· " are removed, as is a trailing back link (↩, 返回).
     */
    static Note noteAt(Chapter c, int[] info, String label) {
        if (c == null || info == null) return null;
        String t = c.text;
        int L = t.length();
        int st = Math.max(0, Math.min(L, info[0]));
        int en = info[1] > st ? Math.min(info[1], L) : -1;
        if (en < 0) { en = t.indexOf("\n\n", st + 1); if (en < 0) en = L; }
        int b = st;
        while (b < en && (Character.isWhitespace(t.charAt(b)) || t.charAt(b) == '　' || t.charAt(b) == '·')) b++;
        // Next note: an anchor / link / note marker at the start of a line after this note's first line (an li starts with "\n· ": count from the first char)
        int nl = t.indexOf('\n', b);
        if (nl >= 0 && nl < en) {
            int next = en;
            for (int[] v : c.ids.values()) if (v[0] > nl && v[0] < next && lineStart(t, v[0])) next = v[0];
            for (Link k : c.links) if (k.start > nl && k.start < next && lineStart(t, k.start) && noteMark(t.substring(k.start, k.end).trim())) next = k.start;
            for (int i = nl; i >= 0 && i < next; i = t.indexOf('\n', i + 1)) {
                Matcher m = NOTE_LEAD.matcher(t.substring(i + 1, Math.min(next, i + 24)));
                if (m.lookingAt()) { next = i + 1; break; }
            }
            // Back up to the start of that line ("· " and brackets don't stay at the end of the previous note)
            while (next > b && next < en && t.charAt(next - 1) != '\n') next--;
            if (next > b) en = Math.min(en, next);
        }
        // Start: whitespace, "· " (skipped above), then a back link / note marker
        st = b;
        for (Link k : c.links) {
            if (k.start > b || k.end <= b || k.end > en) continue;
            String l = t.substring(k.start, k.end).trim();
            if (k.back || noteMark(l) || BACK_MARK.matcher(l).matches() || l.equals(label)) { b = k.end; break; }
        }
        String lab = label == null ? "" : label.trim();
        if (b == st || b < en && lineStart(t, b)) {
            String rest = t.substring(b, Math.min(en, b + 24));
            if (lab.length() > 0 && rest.startsWith(lab)) b += lab.length();
            else if (noteMark(lab)) {
                String core = lab.replaceAll("[\\[\\]()（）〔〕【】<>［］⁽⁾\\s]|注|註", "");
                if (core.length() > 0) {
                    Matcher m = Pattern.compile("^[\\[［(（〔【<⁽]?\\s*(?:注|註)?\\s*" + Pattern.quote(core) + "\\s*[\\]］)）〕】>⁾]?").matcher(rest);
                    if (m.lookingAt() && m.end() > 0) b += m.end();
                }
            }
        }
        while (b < en && (Character.isWhitespace(t.charAt(b)) || "\u3000·.．、:：]］)）〕】⁾".indexOf(t.charAt(b)) >= 0)) b++;
        // Trailing back link
        int e = en;
        while (e > b && Character.isWhitespace(t.charAt(e - 1))) e--;
        for (Link k : c.links) {
            if (k.start < b || k.end > e || k.end < e - 1) continue;
            String l = t.substring(k.start, k.end).trim();
            if (k.back || BACK_MARK.matcher(l).matches()) { e = k.start; break; }
        }
        boolean more = e - b > NOTE_MAX;
        if (more) e = b + NOTE_MAX;
        if (e <= b) return new Note("", false);
        String s = t.substring(b, e).trim();
        if (s.startsWith("· ")) s = s.substring(2).trim();
        if (more) s += "…";
        return new Note(s, more);
    }

    static String stripHtml(String html) {
        String s = P_COMMENT.matcher(html).replaceAll("");
        s = P_STRIP0.matcher(s).replaceAll(" ");
        s = P_STRIP1.matcher(s).replaceAll(" ");
        s = P_STRIP2.matcher(s).replaceAll(" ");
        s = P_STRIP3.matcher(s).replaceAll("\n");
        s = P_STRIP4.matcher(s).replaceAll("\n\n");
        s = P_STRIP5.matcher(s).replaceAll("\n");
        s = P_STRIP6.matcher(s).replaceAll("\n\n");
        s = P_STRIP7.matcher(s).replaceAll("\n· ");
        s = P_STRIP8.matcher(s).replaceAll(" ");
        s = htmlToText(s);
        s = P_STRIP9.matcher(s).replaceAll(" ");
        s = P_STRIP10.matcher(s).replaceAll("\n");
        s = P_STRIP11.matcher(s).replaceAll("\n\n");
        return s.trim();
    }

    static String htmlToText(String s) {
        if (s.indexOf('&') < 0) return s;
        // Decode numeric entities first (Matcher.quoteReplacement guards against &#36;($) / &#92;(\) crashes), decode &amp; last to avoid double unescaping
        Matcher m = P_NUMENT.matcher(s);
        if (m.find()) {
            StringBuffer sb = new StringBuffer(s.length());
            do {
                try {
                    int cp = Integer.parseInt(m.group(2), m.group(1).length() > 0 ? 16 : 10);
                    String rep = Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : "";
                    m.appendReplacement(sb, Matcher.quoteReplacement(rep));
                } catch (Exception e) {
                    m.appendReplacement(sb, "");
                }
            } while (m.find());
            m.appendTail(sb);
            s = sb.toString();
        }
        return s.replace("&nbsp;", " ").replace("&ensp;", " ").replace("&emsp;", "\u3000")
             .replace("&lt;", "<").replace("&gt;", ">")
             .replace("&quot;", "\"").replace("&apos;", "'")
             .replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
             .replace("&ldquo;", "“").replace("&rdquo;", "”").replace("&lsquo;", "‘").replace("&rsquo;", "’")
             .replace("&bull;", "•").replace("&middot;", "·").replace("&laquo;", "«").replace("&raquo;", "»")
             .replace("&copy;", "©").replace("&reg;", "®").replace("&trade;", "™")
             .replace("&times;", "×").replace("&divide;", "÷").replace("&deg;", "°").replace("&plusmn;", "±")
             .replace("&amp;", "&");
    }
}
