// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.veradroid.home.Epub.Chapter;
import com.veradroid.home.Epub.Link;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Built-in reader: TXT/EPUB shown as paged text, PDF page by page via the system PdfRenderer.
 * Turn pages by tapping left/right or with the bottom arrows; EPUB has a table of contents; text size is adjustable; progress is kept in the app's private prefs.
 */
public class ReaderActivity extends Activity {
    private String path, ext;
    private TextView title, pageInfo;
    private JustifiedText content;
    private ImageView pdfView;
    private LinearLayout textBox;
    private TextView footLeft;
    private View topBar, bottomBar, aaBtn, bookmarkBox;
    private Icons.IconView bookmarkIcon;
    private TextView pageOverlay;
    private boolean chromeVisible = false;

    private final List<Page> pages = new ArrayList<Page>();
    private final List<Chapter> chapters = new ArrayList<Chapter>();
    private final List<Integer> chapterStart = new ArrayList<Integer>();
    /** Table of contents (Epub.TocItem: title, level, file index + char offset) and the page of each entry (only once paginated). */
    private final List<Epub.TocItem> toc = new ArrayList<Epub.TocItem>();
    private int[] tocAt = new int[0];
    /** Chapters once the whole book is read but before pagination finishes (used for TOC jumps and paging forward meanwhile); per-chapter file names from the TOC cache (for chapter jumps before the whole book is read). */
    private List<Chapter> preChapters;
    private List<String> tocEntries;
    private int page, textSize = 22;
    private String fontPath, fontName = L.s("System default", "系统默认"), bookTitle = "";
    private float lineSpacing = 1.35f;
    /** Alignment: 0 left, 1 center, 2 justified (justified breaks lines exactly like left-aligned, only stretches each line when drawing; see JustifiedText). */
    private int marginDp = 24, align = 0;
    /** Paragraph spacing (multiple of text height, 0 = none), first-line indent (characters), minimal mode (no footer), tap mode (0 left = previous / 1 whole screen = next). */
    private float paraSpacing = 0f;
    private int indent = 0, tapMode = 0;
    /** Tap zones: 0 left quarter = previous (Kobo), 1 whole screen = next, 2 three columns (left previous / middle menu / right next). Kept in Chinese; TAP_SHOW is the displayed text. */
    static final String[] TAP_L = { "左边上一页", "全屏下一页", "三栏" };
    private static final String[] TAP_SHOW = L.a(new String[] { "Left: back", "All: next", "3 zones" }, TAP_L);
    private boolean minimal;
    /** Blocks style (the UI style chosen in Home settings): tapping the middle of the screen shows top and bottom toolbars; six buttons at the bottom each open a settings sheet. */
    private boolean blk;
    private View blkTop, blkBottom, openCard, footView;
    private LinearLayout sheetBox;
    private TextView blkTitle, blkClock;
    private View[] toolMarks;
    private int sheetOpen = -1;
    private boolean isPdf;
    private volatile PdfRenderer pdf;
    private volatile ParcelFileDescriptor pfd;
    private int pdfPages;
    private Bitmap pdfBitmap;
    private volatile int pdfGen;
    private volatile boolean gone;   // After onDestroy: queued PDF work is skipped
    private volatile boolean destroyed;
    private final java.util.concurrent.ExecutorService pdfWorker = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler();
    private long readStarted;
    private int readPages;
    /** The page shown before pagination finishes (laid out directly from the last position): chapter, start/end char offsets. */
    private Chapter provChapter;
    private int provIndex = -1, provStart, provEnd;
    private boolean firstShown;
    private int availH;
    private String leftBase = "";

    private static class Page { int chapter; int start, end; }   // [start, end) = this page's char range in the chapter text (no separate copy of the text: long web novels would cost tens of MB more)

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        // The theme is "translucent" only so the system doesn't draw a white starting window first (a blank flash on e-ink);
        // the window itself is opaque and becomes a normal full-screen Activity once the first page is drawn (see frameShown)
        getWindow().setFormat(android.graphics.PixelFormat.OPAQUE);
        openedAt = SystemClock.uptimeMillis();
        path = getIntent().getStringExtra("path");
        if (path == null) { finish(); return; }
        // Different spellings of the same file (/sdcard, /storage/emulated/0) are all keyed under /data/media/0, so progress matches the library entry
        for (String pre : new String[] { "/sdcard/", "/storage/emulated/0/", "/storage/self/primary/" })
            if (path.startsWith(pre)) { path = "/data/media/0/" + path.substring(pre.length()); break; }
        String name = new File(path).getName();
        int dot = name.lastIndexOf('.');
        ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.US) : "";
        loadStyle();
        blk = Blocks.on(this);

        // The page is one text layer with the toolbars on top (shown by tapping the top of the screen): showing them never re-lays out the text, and e-ink only refreshes the two toolbar strips.
        FrameLayout pageView = new FrameLayout(this);
        pageRoot = pageView;
        pageView.setBackgroundColor(Color.WHITE);
        if (bgMode != 3) applyBackground();   // An image background is read on the loader thread and appears together with the first page (see load)
        setContentView(pageView);
        Perf.measure(pageView, "reader");

        FrameLayout holder = new FrameLayout(this);
        pageView.addView(holder, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content = new JustifiedText(this);
        content.setTextSize(textSize);
        content.setTextColor(Color.BLACK);
        Fonts.apply(content, false);
        content.setLineSpacing(0, lineSpacing);
        content.setGravity(Gravity.TOP | Gravity.START);
        applyStyle();
        content.setClickable(true);
        content.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnAt(v); }
        });
        holder.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pdfView = new ImageView(this);
        pdfView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pdfView.setVisibility(View.GONE);
        // For PDF the text TextView is GONE: taps on the image must still turn pages and show the toolbars
        pdfView.setClickable(true);
        pdfView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnAt(v); }
        });
        holder.addView(pdfView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Footer (always shown): left "pages left in chapter", right "page / total · percent", same idea as Kobo's bottom-left reading progress
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setPadding(dp(marginDp), 0, dp(marginDp), dp(6));
        footLeft = Ui.text(this, "", 12, false);
        footLeft.setSingleLine(true);
        foot.addView(footLeft, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        pageOverlay = Ui.text(this, "", 12, false);
        foot.addView(pageOverlay);
        holder.addView(foot, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        footView = foot;
        if (minimal) foot.setVisibility(View.INVISIBLE);

        // Top toolbar: back, title, Aa (font and layout), go to (contents / bookmarks / position), bookmark
        LinearLayout topBox = new LinearLayout(this);
        topBox.setOrientation(LinearLayout.VERTICAL);
        topBox.setBackgroundColor(Color.WHITE);
        topBox.setClickable(true);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(22), dp(8), dp(6));   // The top 18dp is the status bar strip
        top.addView(Icons.bar(this, Icons.Kind.BACK, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); overridePendingTransition(0, 0); }
        }));
        title = Ui.text(this, dot > 0 ? name.substring(0, dot) : name, 18, true);
        title.setPadding(dp(8), 0, dp(6), 0);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        aaBtn = Icons.bar(this, Icons.Kind.FONT, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { displayDialog(); }
        });
        top.addView(aaBtn);
        top.addView(Icons.bar(this, Icons.Kind.TOC, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { gotoDialog(); }
        }));
        View bm = Icons.bar(this, Icons.Kind.BOOKMARK, 30, new View.OnClickListener() {
            @Override public void onClick(View v) { toggleBookmark(); }
        });
        bookmarkIcon = (Icons.IconView) ((ViewGroup) bm).getChildAt(0);
        bookmarkIcon.setDuplicateParentStateEnabled(false);
        bookmarkBox = bm;
        top.addView(bm);
        topBox.addView(top);
        topBox.addView(Ui.rule(this, 2, Color.BLACK));
        topBar = topBox;
        topBox.setVisibility(View.GONE);
        pageView.addView(topBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom toolbar: previous / position / next
        LinearLayout bottomBox = new LinearLayout(this);
        bottomBox.setOrientation(LinearLayout.VERTICAL);
        bottomBox.setBackgroundColor(Color.WHITE);
        bottomBox.setClickable(true);
        bottomBox.addView(Ui.rule(this, 2, Color.BLACK));
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(12), dp(4), dp(12), dp(8));
        bottom.addView(Icons.bar(this, Icons.Kind.BACK, 34, new View.OnClickListener() {
            @Override public void onClick(View v) { prev(); }
        }));
        pageInfo = Ui.text(this, "", 15, false);
        pageInfo.setGravity(Gravity.CENTER);
        bottom.addView(pageInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bottom.addView(Icons.bar(this, Icons.Kind.CHEV_R, 34, new View.OnClickListener() {
            @Override public void onClick(View v) { next(); }
        }));
        bottomBox.addView(bottom);
        bottomBar = bottomBox;
        bottomBox.setVisibility(View.GONE);
        pageView.addView(bottomBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        availH = prefs().getInt(availHKey(), 0);
        content.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int hh = b - t;
                if (hh <= 0 || hh == (availH > 0 ? availH : getResources().getDisplayMetrics().heightPixels)) return;
                android.util.Log.i("VeraHome", "reader: text area " + hh + " px, screen " + getResources().getDisplayMetrics().heightPixels);
                availH = hh;
                prefs().edit().putInt(availHKey(), hh).apply();
                if (!pages.isEmpty()) v.post(new Runnable() { @Override public void run() { rebuildKeepPosition(); } });
            }
        });
        if (blk) buildBlocksChrome(pageView, dot > 0 ? name.substring(0, dot) : name);
        // Blocks style: if the first page is slow (big book, emulator), don't leave the previous screen up; after at most 1.5 s show an "Opening" card
        holdFirstFrame(pageView, blk ? Math.min(1500, holdMs()) : holdMs());
        load();
    }

    /**
     * When opening a book, hold off drawing the window (up to ms milliseconds) until the first page's text is laid out:
     * one e-ink refresh, straight to text. It used to draw a blank page first and the text after pagination (over 1 s),
     * i.e. two refreshes.
     */
    private long holdUntil;
    private void holdFirstFrame(final View root, long ms) {
        holdUntil = SystemClock.uptimeMillis() + ms;
        ui.postDelayed(new Runnable() { @Override public void run() { firstShown = true; root.invalidate(); } }, ms + 50);
        Perf.whenAttached(root, new Runnable() { @Override public void run() {
            root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (!firstShown && SystemClock.uptimeMillis() < holdUntil) return false;
                    root.getViewTreeObserver().removeOnPreDrawListener(this);
                    frameShown();
                    return true;
                }
            });
        } });
    }

    /** Max wait for the first page (ms). Can be changed for debugging via the property debug.vd.readerhold (the emulator is several times slower than a device). */
    private static int holdMs() {
        try { return (Integer) Class.forName("android.os.SystemProperties").getMethod("getInt", String.class, int.class).invoke(null, "debug.vd.readerhold", 4000); }
        catch (Throwable t) { return 4000; }
    }

    /** The library is opening the reader: when Home pauses, hold back the status bar and draw it with the reader's first page (one less small refresh at the top edge on e-ink). */
    static volatile boolean opening;

    private long openedAt;
    private volatile String firstTiming = "";
    private boolean framed;

    /** The first page is about to be drawn: only now show the status bar (same refresh as the first page), then turn back into an opaque full-screen Activity so Home stops normally. */
    private void frameShown() {
        if (framed) return;
        framed = true;
        opening = false;
        android.util.Log.i("VeraPerf", "reader first page ready " + (SystemClock.uptimeMillis() - openedAt) + " ms after onCreate" + (firstShown ? "" : " (timed out)") + firstTiming);
        if (resumedNow) { StatusBarService.setSuppressed(false); StatusBarService.refresh(this); }
        ui.post(new Runnable() { @Override public void run() {
            try { Activity.class.getMethod("convertFromTranslucent").invoke(ReaderActivity.this); } catch (Throwable ignored) { }
        } });
    }
    private boolean resumedNow;

    /** Paint, width and height for pagination: taken on the main thread, read-only on background threads. */
    private static final class Geometry {
        android.text.TextPaint tp; int w, h; android.text.Layout.Alignment al; String sig; int indentPx, paraPx;
    }

    private String availHKey() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return "availH_" + dm.widthPixels + "x" + dm.heightPixels;
    }

    private Geometry geometry() {
        Geometry g = new Geometry();
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        g.tp = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        g.tp.setTypeface(typeface());
        g.tp.setTextSize(textSize * dm.scaledDensity);
        g.w = Math.max(200, dm.widthPixels - 2 * dp(marginDp));
        // Text area height: with toolbars hidden the text fills the screen (top padding dp(34) for the status bar, bottom dp(30) for the footer).
        // When opening, the text view isn't laid out yet, so compute from the screen height; change only if the real height differs after layout (see the listener in onCreate), so both use the same number.
        int viewH = availH > 0 ? availH : dm.heightPixels;
        g.h = Math.max(240, viewH - dp(34) - dp(30));
        g.al = align == 1 ? android.text.Layout.Alignment.ALIGN_CENTER : android.text.Layout.Alignment.ALIGN_NORMAL;
        g.sig = textSize + "|" + lineSpacing + "|" + marginDp + "|" + align + "|" + fontPath + "|" + g.w + "x" + g.h + (indent > 0 || paraSpacing > 0 ? "|" + indent + "|" + paraSpacing : "");
        g.indentPx = Math.round(indent * textSize * dm.scaledDensity);
        g.paraPx = Math.round(paraSpacing * textSize * dm.scaledDensity);
        return g;
    }

    /**
     * Load the book in the background. When resuming, first lay out only the page where reading stopped (TXT: read
     * the whole text and lay out one page from the saved char offset; EPUB: read only that chapter) and show it at once;
     * then paginate the whole book in the background. Afterwards page numbers line up and the text on screen stays.
     */
    private void load() {
        final File f = new File(path);
        final Geometry g = isPdfExt() ? null : geometry();
        final SharedPreferences p = prefs();
        final boolean hasPos = p.contains("c:" + path);
        final int c0 = p.getInt("c:" + path, 0), o0 = p.getInt("o:" + path, 0);
        final String entry0 = p.getString("e:" + path, null);
        final boolean fresh = !p.contains("p:" + path);          // Never opened: lay out the first page from the start
        final String savedSig = p.getString("st:" + path, ""), savedLeft = p.getString("fl:" + path, "");
        final int savedPg = p.getInt("p:" + path, 0), savedTotal = p.getInt("t:" + path, 0);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (bgMode == 3 && !isPdfExt()) {
                        // Image background: read before laying out the first page (cache file, tens of ms) so it appears in the same frame, no extra refresh
                        loadBgInk();
                        ui.post(new Runnable() { @Override public void run() { applyBackground(); } });
                    }
                    long t0 = SystemClock.uptimeMillis();
                    // The library already has the title (passed in the Intent); don't parse the EPUB's OPF just for it
                    String given = getIntent().getStringExtra("title");
                    if (given != null && given.trim().length() > 0) bookTitle = given.trim();
                    else { String bt = Books.info(f).title; if (bt != null && bt.trim().length() > 0) bookTitle = bt; }
                    if (isPdfExt()) {
                        // Open and render the first page on pdfWorker: onDestroy waits for this thread before closing the document.
                        // Rendering used to happen on this loader thread; going back right after opening a big PDF closed the document mid-render (native crash)
                        final Bitmap first;
                        try {
                            first = pdfWorker.submit(new java.util.concurrent.Callable<Bitmap>() {
                                @Override public Bitmap call() throws Exception {
                                    if (gone) throw new Exception(L.s("Closed", "已关闭"));
                                    openPdf(f);
                                    return renderPdf(page);
                                }
                            }).get();
                        } catch (java.util.concurrent.ExecutionException e) { throw e.getCause(); }
                        ui.post(new Runnable() { @Override public void run() { showPdfFirst(first); } });
                        return;
                    }
                    List<Chapter> all = null;
                    List<Epub.TocItem> bookToc = null;
                    Chapter first = null;
                    int firstIdx = 0, from = 0;
                    if ("epub".equals(ext)) {
                        if (hasPos && entry0 != null) { first = Epub.loadChapter(f, entry0); firstIdx = c0; from = o0; }
                        else if (fresh) {
                            first = Epub.firstChapter(f);
                            if (first == null) { Epub.Book b = loadBook(f); all = b.chapters; bookToc = b.toc; if (!all.isEmpty()) first = all.get(0); }
                        }
                        // TOC cache: the contents are usable before the whole book is read
                        final Epub.Cached cached = Epub.readCache(tocCache(f));
                        if (cached != null) ui.post(new Runnable() { @Override public void run() {
                            if (toc.isEmpty()) { toc.addAll(cached.toc); tocEntries = cached.entries; }
                        } });
                    } else {
                        Chapter c = new Chapter();
                        c.title = f.getName();
                        c.text = readText(f);
                        if (c.text.trim().length() == 0) throw new Exception(L.s("This file is empty", "这是一个空文件"));
                        all = new ArrayList<Chapter>();
                        all.add(c);
                        bookToc = Epub.txtToc(c);       // TXT web novels: collect "第X章" lines as the contents
                        if (hasPos || fresh) { first = c; from = hasPos ? o0 : 0; }
                    }
                    if (first != null && from >= 0 && from < first.text.length()) {
                        long t1 = SystemClock.uptimeMillis();
                        final Chapter fc = first; final int fi = firstIdx, start = skipBreaks(first.text, from);
                        final int end = pageEnd(first.text, start, g);
                        firstTiming = ": read " + (t1 - t0) + " ms, one page " + (SystemClock.uptimeMillis() - t1) + " ms";
                        // Same layout as when progress was last saved: use the saved page number and pages-left-in-chapter; pagination gives the same numbers, so the footer doesn't change again
                        final boolean same = g.sig.equals(savedSig) && start == o0 && fi == c0;
                        ui.post(new Runnable() { @Override public void run() {
                            showFirst(fc, fi, start, end, same ? savedPg : -1, same ? savedTotal : 0, same ? savedLeft : "");
                        } });
                    }
                    if (destroyed) return;
                    if (all == null) {
                        Epub.Book b = loadBook(f); all = b.chapters; bookToc = b.toc;
                        if (!b.chapters.isEmpty()) Epub.saveCache(b, tocCache(f));
                    }
                    if (destroyed) return;
                    if (all.isEmpty()) throw new Exception(L.s("No readable chapters in this EPUB", "EPUB 里没有可读的章节"));
                    final List<Chapter> chs = all;
                    final List<Epub.TocItem> tc = bookToc;
                    // Before pagination: switch the contents to the full-book version; page turns / chapter jumps use the loaded chapters meanwhile (big books take tens of seconds to paginate)
                    ui.post(new Runnable() { @Override public void run() {
                        if (destroyed || isDestroyed()) return;
                        preChapters = chs;
                        provBookReady();
                        if (tc != null) { toc.clear(); toc.addAll(tc); tocEntries = null; }
                    } });
                    final List<Page> pg = new ArrayList<Page>();
                    final List<Integer> starts = new ArrayList<Integer>();
                    long tp0 = SystemClock.uptimeMillis();
                    paginate(chs, g, pg, starts);
                    if (destroyed) return;
                    android.util.Log.i("VeraPerf", "reader whole book: " + pg.size() + " pages in " + (SystemClock.uptimeMillis() - tp0) + " ms (background)");
                    ui.post(new Runnable() { @Override public void run() { if (destroyed || isDestroyed()) return; if (tc != null) { toc.clear(); toc.addAll(tc); } installPages(chs, pg, starts, g.sig); } });
                } catch (Throwable t) {
                    if (destroyed) return;
                    final String msg = String.valueOf(t.getMessage());
                    ui.post(new Runnable() {
                        @Override public void run() {
                            opened();
                            content.setJustify(false);
                            content.setText(L.s("Can't open this book:\n\n", "打不开这本书：\n\n") + msg);
                            content.setVisibility(View.VISIBLE);
                            firstShown = true;
                        }
                    });
                }
            }
        }, "reader-load").start();
    }

    private boolean isPdfExt() { return "pdf".equals(ext); }

    private static File tocCache(File book) { return new File(Store.cache("readertoc"), Epub.cacheName(book)); }

    private static Epub.Book loadBook(File f) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        Epub.Book b = Epub.load(f);
        android.util.Log.i("VeraPerf", "reader epub: " + b.chapters.size() + " files, toc " + b.toc.size() + " (" + b.tocSource + ")"
            + (b.truncated ? ", truncated" : "") + " in " + (SystemClock.uptimeMillis() - t0) + " ms");
        return b;
    }

    /** The page shown before pagination. */
    private final List<int[]> provHist = new ArrayList<int[]>();
    private void showFirst(Chapter c, int idx, int start, int end, int savedPage, int savedTotal, String left) {
        if (isDestroyed() || !pages.isEmpty()) return;
        opened();
        provHist.clear();
        provChapter = c; provIndex = idx; provStart = start; provEnd = end;
        content.setVisibility(View.VISIBLE);
        pdfView.setVisibility(View.GONE);
        setPageText(styled(c.text, start, end), c.text, start, end);
        if (bookTitle.length() > 0) title.setText(bookTitle);
        if (savedPage >= 0 && savedTotal > 0) {
            int pg = Math.min(savedPage, savedTotal - 1);
            String right = (pg + 1) + " / " + savedTotal + " · " + Math.min(100, (pg + 1) * 100 / savedTotal) + "%";
            footLeft.setText(left);
            pageOverlay.setText(right);
            pageInfo.setText(right);
            firstShown = true;
        } else {
            // Page number unknown (first open, or text size changed): pagination usually finishes quickly, so wait briefly to show the page number with the text; if not, show the text first
            ui.postDelayed(new Runnable() { @Override public void run() { firstShown = true; content.invalidate(); } }, 300);
        }
    }

    /** Whole book paginated: install the real page table and find the page being shown. If the text is unchanged only the page number is updated (usually the same as shown, so the screen doesn't change). */
    private void installPages(List<Chapter> chs, List<Page> pg, List<Integer> starts, String sig) {
        if (isDestroyed()) return;
        opened();
        chapters.clear(); chapters.addAll(chs);
        pages.clear(); pages.addAll(pg);
        chapterStart.clear(); chapterStart.addAll(starts);
        isPdf = false;
        mapToc();
        if (pages.isEmpty()) { firstShown = true; return; }
        if (provIndex >= 0) page = pageAt(provIndex, provStart);
        else page = savedTextPage();
        boolean sameText = provIndex >= 0 && pages.get(page).chapter == provIndex && pages.get(page).start == provStart
            && pageText(pages.get(page)).equals(String.valueOf(content.getText()));
        provChapter = null; provIndex = -1; provHist.clear();
        if (!sig.equals(geometry().sig)) { rebuildKeepPosition(); firstShown = true; return; }   // Text size etc. changed during pagination
        if (sameText) { paintProgress(); savePage(); }
        else showText();
        firstShown = true;
    }

    // ------------------------------------------------------------------ turning

    private void prev() {
        turned(-1);
        if (isPdf) {
            if (page > 0) { page--; readPages++; showPdf(page); }
        } else if (pages.isEmpty() && provChapter != null) {
            provPrev();
        } else if (page > 0) { page--; readPages++; showText(); }
    }

    private void provPrev() {
        if (!provHist.isEmpty()) {
            int[] h = provHist.remove(provHist.size() - 1);
            Chapter c = (h[0] == provIndex || preChapters == null || h[0] < 0 || h[0] >= preChapters.size())
                ? provChapter : preChapters.get(h[0]);
            provChapter = c; provIndex = h[0]; provStart = h[1]; provEnd = h[2];
            readPages++;
            setPageText(styled(c.text, provStart, provEnd), c.text, provStart, provEnd);
            footLeft.setText(""); pageOverlay.setText(""); pageInfo.setText("");
            return;
        }
        final Geometry g = geometry();
        ReaderTurn.Cut cut = new ReaderTurn.Cut() { @Override public int end(String s, int from) { return pageEnd(s, from, g); } };
        int s = ReaderTurn.prevStart(provChapter.text, provStart, cut);
        if (s >= 0) { showProv(provChapter, provIndex, s); return; }
        if (provIndex <= 0) return;
        if (preChapters != null && provIndex - 1 < preChapters.size()) {
            Chapter c = preChapters.get(provIndex - 1);
            showProv(c, provIndex - 1, Math.max(0, ReaderTurn.prevStart(c.text, Integer.MAX_VALUE, cut)));
            return;
        }
        waitForBook(-1);
    }

    private int provPending;
    private void waitForBook(int dir) {
        provPending = dir;
        VeraToast.show(this, L.s("Still loading this book; will turn once ready", "还在读这本书，读好就翻"));
    }
    private void provBookReady() {
        int d = provPending;
        provPending = 0;
        if (d == 0 || !pages.isEmpty() || provChapter == null) return;
        if (d > 0) next(); else prev();
    }

    private void next() {
        turned(1);
        if (isPdf) {
            if (page < pdfPages - 1) { page++; readPages++; showPdf(page); }
        } else if (pages.isEmpty() && provChapter != null && !ReaderTurn.chapterHasMore(provChapter.text, provEnd)) {
            if (preChapters == null) waitForBook(1);
            else if (provIndex >= 0 && provIndex + 1 < preChapters.size()) {
                provHist.add(new int[] { provIndex, provStart, provEnd });
                showProv(preChapters.get(provIndex + 1), provIndex + 1, 0);
            }
        } else if (pages.isEmpty() && provChapter != null) {
            Geometry g = geometry();
            int start = skipBreaks(provChapter.text, provEnd);
            provHist.add(new int[] { provIndex, provStart, provEnd });
            provStart = start; provEnd = pageEnd(provChapter.text, start, g);
            readPages++;
            setPageText(styled(provChapter.text, provStart, provEnd), provChapter.text, provStart, provEnd);
            footLeft.setText(""); pageOverlay.setText(""); pageInfo.setText("");
        } else if (page < pages.size() - 1) { page++; readPages++; showText(); }
    }

    /**
     * Tap zones as on Kobo: top strip = show / hide toolbars; left quarter = previous page; elsewhere = next page.
     * While the toolbars are open, a tap anywhere on the text hides them.
     */
    private void turnAt(View v) {
        float w = v.getWidth(), h = v.getHeight();
        if (chromeVisible) { toggleChrome(); return; }
        if (v == content && lastX >= 0 && followLinkAt()) return;
        if (lastX < 0 || w <= 0) { next(); return; }
        // Blocks style: tapping the middle of the screen shows the toolbars (the top strip too)
        if (blk && lastX > w / 3f && lastX < w * 2 / 3f && lastY > h / 4f && lastY < h * 3 / 4f) { toggleChrome(); return; }
        if (tapMode == 1 && lastY >= h * 0.14f) { next(); return; }
        // Three columns: left third previous, middle shows / hides toolbars, right third next
        if (tapMode == 2) { if (lastX < w / 3f) prev(); else if (lastX > w * 2 / 3f) next(); else toggleChrome(); return; }
        if (lastY < h * 0.14f) toggleChrome();
        else if (lastX < w / 4f) prev();
        else next();
    }
    private float lastX = -1, lastY = -1;
    private boolean swiped;
    /** Swipe to turn: swipe left = next, swipe right = previous; turns once on lift, doesn't track the finger. */
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        Perf.touch(e);
        if (notePop != null) return super.dispatchTouchEvent(e);   // Note popup open: every tap belongs to the popup (close / full text), no page turns or swipes
        int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop() * 4;
        switch (e.getActionMasked()) {
        case android.view.MotionEvent.ACTION_DOWN: lastX = e.getX(); lastY = e.getY(); swiped = false; break;
        case android.view.MotionEvent.ACTION_MOVE:
            if (!swiped && !chromeVisible && Math.abs(e.getX() - lastX) > slop && Math.abs(e.getX() - lastX) > 2 * Math.abs(e.getY() - lastY)) {
                swiped = true;
                android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
                c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(c);
                c.recycle();
            }
            if (swiped) return true;
            break;
        case android.view.MotionEvent.ACTION_UP:
            if (swiped) { if (e.getX() < lastX) next(); else prev(); swiped = false; return true; }
            // A finger that moved is not a tap. The bottom-edge swipe-up "back" (host gesture, veradroid-input) passes the down event to Android
            // before it recognises the gesture, then withdraws the touch with an "up" -- Android sees an upward drag ending in a tap, and the text
            // used to turn a page before exiting. Vertical and diagonal drags don't turn pages; real tap jitter is far below this distance.
            if (!chromeVisible && (Math.abs(e.getX() - lastX) > slop / 2 || Math.abs(e.getY() - lastY) > slop / 2)) {
                android.view.MotionEvent c = android.view.MotionEvent.obtain(e);
                c.setAction(android.view.MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(c);
                c.recycle();
                return true;
            }
            break;
        case android.view.MotionEvent.ACTION_CANCEL: if (swiped) { swiped = false; return true; } break;
        }
        return super.dispatchTouchEvent(e);
    }

    private void toggleChrome() {
        chromeVisible = !chromeVisible;
        int v = chromeVisible ? View.VISIBLE : View.GONE;
        if (blk) {
            if (chromeVisible) paintBlocksTop(); else openSheet(-1);
            blkTop.setVisibility(v);
            blkBottom.setVisibility(v);
            return;
        }
        if (chromeVisible) paintBookmark();
        topBar.setVisibility(v);
        bottomBar.setVisibility(v);
    }

    /** Footer and bottom bar text: page / total · percent; pages left in chapter (after a few pages, a time estimate at this session's pace). */
    private void paintProgress() {
        int total = isPdf ? pdfPages : pages.size();
        if (total <= 0) return;
        int pct = Math.min(100, (page + 1) * 100 / total);
        String right = (page + 1) + " / " + total + " · " + pct + "%";
        String left = "";
        leftBase = "";
        if (!isPdf && !pages.isEmpty() && (chapterStart.size() > 1 || tocAt.length > 1)) {
            int ch = pages.get(Math.max(0, Math.min(pages.size() - 1, page))).chapter;
            int end = ch + 1 < chapterStart.size() ? chapterStart.get(ch + 1) : pages.size();
            if (tocAt.length > 1) {
                // "Chapter" follows the contents: correct both for several chapters in one file and one chapter split over several files (Calibre's index_split_*)
                end = pages.size();
                for (int at : tocAt) if (at > page && at < end) end = at;
            }
            int remain = Math.max(0, end - page - 1);
            left = remain == 0 ? L.s("Last page in chapter", "本章最后一页") : L.s(remain + (remain == 1 ? " page" : " pages") + " left in chapter", "本章还剩 " + remain + " 页");
            leftBase = left;
            long spent = readStarted > 0 ? SystemClock.elapsedRealtime() - readStarted : 0;
            if (remain > 0 && readPages >= 5 && spent > 0) {
                long mins = Math.round(remain * (spent / (double) readPages) / 60000.0);
                if (mins >= 1 && mins < 600) left += L.s(", about " + mins + " min", "，约 " + mins + " 分钟");
            }
        }
        if (!left.equals(String.valueOf(footLeft.getText()))) footLeft.setText(left);
        if (!right.equals(String.valueOf(pageOverlay.getText()))) pageOverlay.setText(right);
        if (!right.equals(String.valueOf(pageInfo.getText()))) pageInfo.setText(right);
        if (chromeVisible) paintBookmark();
    }

    // ------------------------------------------------------------------ bookmarks / go to

    /** Bookmarks are stored in the reader prefs under bm:<path>: "chapter:offset" for text books, page numbers for PDF, separated by semicolons. */
    private List<String> bookmarks() {
        List<String> out = new ArrayList<String>();
        for (String x : prefs().getString("bm:" + path, "").split(";")) if (x.length() > 0) out.add(x);
        return out;
    }

    private String bookmarkKey() {
        if (isPdf) return String.valueOf(page);
        if (pages.isEmpty()) return null;
        Page p = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        return p.chapter + ":" + p.start;
    }

    private int bookmarkPage(String key) {
        try {
            if (isPdf) return Math.max(0, Math.min(pdfPages - 1, Integer.parseInt(key)));
            String[] f = key.split(":");
            return pageAt(Integer.parseInt(f[0]), Integer.parseInt(f[1]));
        } catch (Throwable t) { return -1; }
    }

    private boolean bookmarkedHere() {
        for (String k : bookmarks()) if (bookmarkPage(k) == page) return true;
        return false;
    }

    /** When this page is bookmarked the icon is drawn white on black. */
    private void paintBookmark() {
        boolean on = bookmarkedHere();
        bookmarkIcon.setInverted(on);
        if (on) {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(Color.BLACK);
            g.setCornerRadius(dp(8));
            bookmarkBox.setBackground(g);
        } else bookmarkBox.setBackground(null);
    }

    private void toggleBookmark() {
        String key = bookmarkKey();
        if (key == null) return;
        List<String> l = bookmarks();
        boolean had = false;
        for (java.util.Iterator<String> it = l.iterator(); it.hasNext(); ) if (bookmarkPage(it.next()) == page) { it.remove(); had = true; }
        if (!had) l.add(key);
        StringBuilder sb = new StringBuilder();
        for (String k : l) { if (sb.length() > 0) sb.append(';'); sb.append(k); }
        prefs().edit().putString("bm:" + path, sb.toString()).apply();
        paintBookmark();
    }

    /**
     * Jump to page to (contents, bookmark, percent, page number). Like in-book links, remember the original page and
     * show "‹ Back to page N"; further jumps within a few seconds (stepping the percent stepper) keep only the earliest page.
     */
    private void jump(int to) {
        int total = isPdf ? pdfPages : pages.size();
        if (total <= 0) return;
        int from = page;
        page = Math.max(0, Math.min(total - 1, to));
        long now = android.os.SystemClock.uptimeMillis();
        boolean chain = now - lastJumpAt < 5000 && from == lastJumpTo;
        if (page != from && !chain) pushBack(from);
        lastJumpAt = now; lastJumpTo = page;
        if (chromeVisible) toggleChrome();
        if (isPdf) showPdf(page); else showText();
        paintBackChip();
    }
    private long lastJumpAt;
    private int lastJumpTo = -1;
    /** After jumping, the reader turned this many pages: "Back" is dismissed (the back key no longer returns first; it exits as usual). */
    private static final int BACK_KEEP_TURNS = 5;
    private int turnsSinceJump;

    private void pushBack(int from) {
        backStack.add(from);
        while (backStack.size() > 10) backStack.remove(0);
        turnsSinceJump = 0;
    }

    /** Turn the display bridge's page-count full-refresh counter on/off (the built-in reader shares the launcher's package, so it must send FLIPCOUNT 1 to have full refreshes counted). */
    private void flipCount(boolean on) { HostLink.epd(on ? "FLIPCOUNT 1" : "FLIPCOUNT 0"); }

    /** Page-turn animation: when global page animation is on, send a one-off SWIPE direction and step count. */
    private void slideTurn(int dir) {
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        int d = ReaderTurn.slideDir(HostLink.num(cfg, "KFB_ANIM_MODE", 0), "0".equals(cfg.get("KFB_SWIPE")), dir);
        if (d < 0) return;
        HostLink.epd("SWIPE " + d + " " + Math.max(1, Math.min(30, HostLink.num(cfg, "KFB_ANIM_STEPS", 12))));
    }

    /** Called on every page turn (dir 1 next / -1 previous): after BACK_KEEP_TURNS pages read since a jump, "Back" is dismissed. */
    private void turned(int dir) {
        flipCount(true);
        slideTurn(dir);
        if (backStack.isEmpty()) return;
        if (++turnsSinceJump >= BACK_KEEP_TURNS) { backStack.clear(); paintBackChip(); }
    }

    /** "Go to": contents, bookmarks, jump by position. */
    private void gotoDialog() {
        final int total = isPdf ? pdfPages : pages.size();
        if (total <= 0) return;
        final List<String> items = new ArrayList<String>();
        final List<Runnable> acts = new ArrayList<Runnable>();
        if (!isPdf && toc.size() > 1) { items.add(L.s("Contents (" + toc.size() + ")", "目录（" + toc.size() + " 条）")); acts.add(new Runnable() { @Override public void run() { showToc(); } }); }
        final List<String> bms = bookmarks();
        if (!bms.isEmpty()) { items.add(L.s("Bookmarks (" + bms.size() + ")", "书签（" + bms.size() + " 个）")); acts.add(new Runnable() { @Override public void run() { bookmarkDialog(); } }); }
        items.add(L.s("Beginning", "开头")); acts.add(new Runnable() { @Override public void run() { jump(0); } });
        for (final int pc : new int[] { 10, 25, 50, 75, 90 }) {
            items.add(L.s("Go to ", "跳到 ") + pc + "%"); acts.add(new Runnable() { @Override public void run() { jump(total * pc / 100); } });
        }
        new VeraDialog.Builder(this).title(L.s("Go to", "转到")).items(items.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { acts.get(which).run(); }
        }).negative(L.s("Cancel", "取消"), null).show();
    }

    private void bookmarkDialog() {
        final List<String> bms = bookmarks();
        final List<Integer> at = new ArrayList<Integer>();
        List<String> names = new ArrayList<String>();
        int total = isPdf ? pdfPages : pages.size();
        for (String k : bms) {
            int pg = bookmarkPage(k);
            if (pg < 0) continue;
            String label = L.s("Page " + (pg + 1), "第 " + (pg + 1) + " 页") + " · " + ((pg + 1) * 100 / Math.max(1, total)) + "%";
            if (!isPdf && pg < pages.size()) {
                String t = pageText(pages.get(pg)).replace('\n', ' ').trim();
                label += "  " + (t.length() > 18 ? t.substring(0, 18) + "…" : t);
            }
            names.add(label);
            at.add(pg);
        }
        new VeraDialog.Builder(this).title(L.s("Bookmarks", "书签")).items(names.toArray(new String[0]), new VeraDialog.OnPick() {
            @Override public void onPick(int which) { jump(at.get(which)); }
        }).negative(L.s("Cancel", "取消"), null).show();
    }

    private void showText() {
        if (pages.isEmpty()) return;
        Page p = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        applyStyle();
        String ch = chapters.get(p.chapter).text;
        setPageText(indent > 0 || paraSpacing > 0 ? styled(ch, p.start, p.end) : pageText(p), ch, p.start, p.end);
        paintProgress();
        if (blk && chromeVisible) paintBlocksTop();
        if (bookTitle.length() > 0 && !bookTitle.equals(String.valueOf(title.getText()))) title.setText(bookTitle);
        savePage();
    }

    // ------------------------------------------------------------------ In-book links: notes pop up, contents-type links jump (with "Back")

    private Chapter shownChap;
    private int shownStart;
    private final List<Link> shownLinks = new ArrayList<Link>();
    private final List<Integer> backStack = new ArrayList<Integer>();
    private TextView backChip;

    /** Hand this page's links to the text view for dashed underlines and tap hit-testing. */
    private void markLinks(String chapter, int start, int len) {
        Chapter c = null;
        if (provChapter != null && provChapter.text == chapter) c = provChapter;
        else for (Chapter x : chapters) if (x.text == chapter) { c = x; break; }
        shownChap = c; shownStart = start;
        shownLinks.clear();
        if (c == null || c.links.isEmpty()) { content.setLinks(null); return; }
        List<Integer> r = new ArrayList<Integer>();
        for (Link k : c.links) {
            if (k.end <= start || k.start >= start + len) continue;
            shownLinks.add(k);
            r.add(Math.max(0, k.start - start)); r.add(Math.min(len, k.end - start));
        }
        int[] a = new int[r.size()];
        for (int i = 0; i < a.length; i++) a[i] = r.get(i);
        content.setLinks(a);
    }

    private boolean followLinkAt() {
        if (isPdf || shownLinks.isEmpty()) return false;
        int[] loc = new int[2];
        content.getLocationInWindow(loc);
        int i = content.linkAt(lastX - loc[0], lastY - loc[1], dp(16));
        if (i < 0 || i >= shownLinks.size()) return false;
        // Top/bottom of the note marker's line (window coords): the popup sits against this line without cutting a line in half
        noteLineTop = noteLineBot = -1;
        android.text.Layout l = content.getLayout();
        if (l != null) {
            int off = Math.max(0, Math.min(l.getText().length(), shownLinks.get(i).start - shownStart));
            int line = l.getLineForOffset(off), y0 = loc[1] + content.getExtendedPaddingTop();
            noteLineTop = y0 + l.getLineTop(line); noteLineBot = y0 + l.getLineBottom(line);
        }
        follow(shownLinks.get(i));
        return true;
    }

    private void follow(final Link k) {
        int hash = k.target.indexOf('#');
        final String entry = hash >= 0 ? k.target.substring(0, hash) : k.target;
        final String frag = hash >= 0 ? k.target.substring(hash + 1) : "";
        final String label = shownChap == null ? "" : shownChap.text.substring(Math.max(0, k.start), Math.min(shownChap.text.length(), k.end)).trim();
        int ci = -1;
        Chapter ch = null;
        for (int i = 0; i < chapters.size(); i++) if (entry.equals(chapters.get(i).entry)) { ci = i; ch = chapters.get(i); break; }
        if (ch == null && provChapter != null && entry.equals(provChapter.entry)) ch = provChapter;
        if (ch != null) {
            // A note pops up its text; not a note (contents, back link) or no text: jump on the first tap (no more box with just "jump to note")
            Epub.Note n = Epub.note(k, label, ch, frag);
            int[] info = frag.length() > 0 ? ch.ids.get(frag) : null;
            int off = info == null ? 0 : info[0];
            if (n != null) showNote(n, ci, off);
            else jumpTo(ci, off);
            return;
        }
        // The note file is outside the reading order (or the book isn't fully read yet): read just that file and only pop up the note
        final File f = new File(path);
        new Thread(new Runnable() { @Override public void run() {
            Chapter c = null;
            try { c = Epub.loadChapter(f, entry); } catch (Throwable ignored) { }
            final Epub.Note n = Epub.note(k, label, c, frag);
            final boolean found = c != null;
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed()) return;
                if (n != null) { showNote(n, -1, 0); return; }
                VeraToast.show(ReaderActivity.this, found ? L.s("This link points outside the main text", "这个链接指向的内容不在正文里") : L.s("This link points outside the book", "这个链接指向的内容不在书里"));
            } });
        } }, "reader-note").start();
    }

    // ------------------------------------------------------------------ Note popup (like WeRead: tap a note marker, a small box with the note text appears next to it)
    //
    // Not a dialog: a dialog is another window with a dim layer and fades; on e-ink it got a partial DU refresh and the grey text overlapped
    // the page underneath (a KPW5 user's video). Now it's a layer in the reader window: white background, black border, black text, no
    // shadow / transparency / animation. Just before showing and just before closing, send the display bridge one line
    // "H R x y w h" (display/epd.c: next frame, redraw every pixel of this region with REAGL), so the region is clean with no ghosting of the page below.

    private FrameLayout notePop;
    private int noteLineTop = -1, noteLineBot = -1;
    private final int[] noteRect = new int[4];

    private void showNote(final Epub.Note n, final int ci, final int off) { showNote(n, ci, off, false); }

    private void showNote(final Epub.Note n, final int ci, final int off, final boolean tall) {
        closeNote(false);
        FrameLayout scrim = new FrameLayout(this);     // Full-screen and transparent (nothing changes, no refresh): tapping outside the box closes it without turning the page
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeNote(true); } });
        int W = pageRoot.getWidth() > 0 ? pageRoot.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int H = pageRoot.getHeight() > 0 ? pageRoot.getHeight() : getResources().getDisplayMetrics().heightPixels;
        int side = dp(8), pad = dp(14), st = Math.max(2, dp(2)), gap = dp(30);   // The box is a little wider than the text on both sides, so covered lines don't show half characters at the ends
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setStroke(st, Color.BLACK);
        box.setBackground(bg);
        box.setPadding(pad + st, pad + st, pad + st, pad + st);
        box.setClickable(true);   // Tapping inside the box closes it too
        box.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { closeNote(true); } });
        TextView tv = new TextView(this);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, Math.max(15, textSize - 3));
        Fonts.apply(tv, false);
        tv.setTextColor(Color.BLACK);
        tv.setLineSpacing(0, Math.min(lineSpacing, 1.4f));
        tv.setIncludeFontPadding(true);
        // The box goes below the marker's line (above it if the marker is in the lower half), at most half the screen; if it doesn't fit, truncate and show "Full text"
        boolean below = lastY < 0 || lastY < H / 2f;
        // Box top / bottom: below / above the marker's line (if the line can't be measured, keep one line's distance from the tap)
        int y = below ? (noteLineBot >= 0 ? noteLineBot + dp(4) : lastY < 0 ? H / 3 : (int) lastY + gap)
                      : (noteLineTop >= 0 ? noteLineTop - dp(4) : (int) lastY - gap);
        int room = tall ? H - 2 * dp(40) : below ? H - y - dp(12) : y - dp(12);
        room = Math.max(room, H / 4);
        if (!tall) room = Math.min(room, H / 2);
        int textW = W - 2 * side - 2 * (pad + st);
        int lineH = tv.getLineHeight();
        int btnH = dp(40);
        int maxLines = Math.max(2, (room - 2 * (pad + st)) / Math.max(1, lineH));
        android.text.StaticLayout sl = new android.text.StaticLayout(n.text, tv.getPaint(), Math.max(1, textW),
            android.text.Layout.Alignment.ALIGN_NORMAL, Math.min(lineSpacing, 1.4f), 0, true);
        boolean cut = sl.getLineCount() > maxLines;
        if (cut || n.more) maxLines = Math.max(2, (room - 2 * (pad + st) - btnH) / Math.max(1, lineH));
        cut = cut || n.more;
        if (sl.getLineCount() > maxLines) {   // Cut at the end of line maxLines and add "…"
            int end = sl.getLineEnd(maxLines - 1);
            tv.setText(n.text.substring(0, Math.max(0, Math.min(n.text.length(), end - 1))).trim() + "…");
        } else tv.setText(n.text);
        box.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (cut && (ci >= 0 && !pages.isEmpty() || !tall)) {
            TextView all = Ui.text(this, L.s("Full text ›", "全文 ›"), 15, true);
            all.setTextColor(Color.BLACK);
            all.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            all.setPadding(dp(12), 0, 0, 0);
            all.setClickable(true);
            all.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                // Note is in the main text: jump there (with "‹ Back to page N"); not in the main text (separate notes file): stretch the box to almost full screen
                if (ci >= 0 && !pages.isEmpty()) { closeNote(true); jumpTo(ci, off); }
                else { closeNote(true); showNote(n, ci, off, true); }
            } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnH);
            lp.gravity = Gravity.END;
            box.addView(all, lp);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            tall ? Gravity.CENTER_VERTICAL : below ? Gravity.TOP : Gravity.BOTTOM);
        lp.leftMargin = side; lp.rightMargin = side;
        if (!tall) { if (below) lp.topMargin = y; else lp.bottomMargin = H - y; }
        scrim.addView(box, lp);
        notePop = scrim;
        final View fbox = box;
        // Before the first frame is drawn: measure the box's screen position and tell the display bridge to flash-refresh this region
        box.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                fbox.getViewTreeObserver().removeOnPreDrawListener(this);
                int[] loc = new int[2];
                fbox.getLocationOnScreen(loc);
                int m = dp(4);
                noteRect[0] = Math.max(0, loc[0] - m); noteRect[1] = Math.max(0, loc[1] - m);
                noteRect[2] = fbox.getWidth() + 2 * m; noteRect[3] = fbox.getHeight() + 2 * m;
                epdClean();
                return true;
            }
        });
        pageRoot.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * Fully redraw the note popup region in the next frame (display/epd.c H hint, valid for the next frame within 500 ms; without the display bridge nothing happens).
     * Uses R (REAGL, FULL: every pixel in the region is driven again, 16 grey levels, no flash): H's F is a full-screen flash (force_full), and
     * blacking the whole screen on every note tap is too heavy; the bridge's own page-turn ghosting cleanup also uses REAGL. On i.MX models with
     * 4-bit waveforms the bridge uses GL16 FULL instead.
     */
    private void epdClean() {
        if (noteRect[2] <= 0 || noteRect[3] <= 0) return;
        HostLink.epd("H R " + noteRect[0] + " " + noteRect[1] + " " + noteRect[2] + " " + noteRect[3]);
    }

    /** Close the note popup. clean: flash-refresh its region once more (no ghost of the box when the text underneath reappears). */
    private boolean closeNote(boolean clean) {
        if (notePop == null) return false;
        if (clean) epdClean();
        pageRoot.removeView(notePop);
        notePop = null;
        return true;
    }

    /** Jump elsewhere in the book, remembering the current page: a "Back" chip appears; tapping it returns. */
    private void jumpTo(int ci, int off) {
        if (ci < 0) return;
        if (pages.isEmpty()) { VeraToast.show(this, L.s("Still paginating; try again in a moment", "还在分页，稍等一下再点")); return; }
        int to = pageAt(ci, off);
        if (to == page) return;
        pushBack(page);
        page = to;
        readPages++;
        showText();
        paintBackChip();
    }

    /**
     * Page turners / key paging (Bluetooth page turners are mapped by the host's vdbtkeys to Volume± / PageUp·Down / arrow keys, see
     * BT_PT_MAP; the host's tap gesture can also send Volume-). The built-in reader used to ignore these keys, so page turners didn't work here.
     * Next: Volume-, PageDown, →, ↓, Space; previous: Volume+, PageUp, ←, ↑.
     * Volume keys are consumed entirely (no system volume bar). Auto-repeat while held is ignored (several quick turns are unreadable on e-ink).
     */
    private static int keyDir(int code) {
        switch (code) {
        case android.view.KeyEvent.KEYCODE_VOLUME_DOWN: case android.view.KeyEvent.KEYCODE_PAGE_DOWN: case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
        case android.view.KeyEvent.KEYCODE_DPAD_DOWN: case android.view.KeyEvent.KEYCODE_SPACE: case android.view.KeyEvent.KEYCODE_MEDIA_NEXT:
            return 1;
        case android.view.KeyEvent.KEYCODE_VOLUME_UP: case android.view.KeyEvent.KEYCODE_PAGE_UP: case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
        case android.view.KeyEvent.KEYCODE_DPAD_UP: case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            return -1;
        }
        return 0;
    }

    @Override public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        int d = keyDir(keyCode);
        if (d == 0) return super.onKeyDown(keyCode, event);
        if (notePop != null) { if (event.getRepeatCount() == 0) closeNote(true); return true; }   // A page key closes the note popup first
        if (event.getRepeatCount() == 0) {
            if (chromeVisible) toggleChrome();
            if (d > 0) next(); else prev();
        }
        return true;
    }

    @Override public boolean onKeyUp(int keyCode, android.view.KeyEvent event) {
        return keyDir(keyCode) != 0 || super.onKeyUp(keyCode, event);
    }

    @Override public void onBackPressed() {
        if (closeNote(true)) return;
        if (!backStack.isEmpty() && !chromeVisible) { goBack(); return; }
        super.onBackPressed();
    }

    private void goBack() {
        if (backStack.isEmpty()) return;
        int total = isPdf ? pdfPages : pages.size();
        page = Math.max(0, Math.min(Math.max(0, total - 1), backStack.remove(backStack.size() - 1)));
        turnsSinceJump = 0;
        lastJumpTo = -1;
        if (chromeVisible) toggleChrome();
        if (isPdf) showPdf(page); else showText();
        paintBackChip();
    }

    private void paintBackChip() {
        if (backChip == null) {
            // Placed in the middle of the footer ("pages left" and page number are left and right, the middle is free), not covering the last text line
            backChip = Ui.text(this, L.s("‹ Back", "‹ 返回"), 14, true);
            backChip.setTextColor(Color.BLACK);
            backChip.setBackground(Blocks.plain(this));
            int st = Blocks.stroke(this);
            backChip.setPadding(dp(14) + st, dp(3) + st, dp(14) + st, dp(3) + st);
            backChip.setClickable(true);
            backChip.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { goBack(); } });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(2);
            ((FrameLayout) content.getParent()).addView(backChip, lp);
        }
        int vis = backStack.isEmpty() ? View.GONE : View.VISIBLE;
        if (!backStack.isEmpty()) {
            int backTo = backStack.get(backStack.size() - 1) + 1;
            String t = L.s("‹ Back to page " + backTo, "‹ 返回第 " + backTo + " 页");
            if (!t.contentEquals(backChip.getText())) backChip.setText(t);
        }
        if (backChip.getVisibility() != vis) backChip.setVisibility(vis);
    }

    /** Show this page's text; when justified, also tell whether the paragraph continues after the last line (if so, the last line is stretched too). */
    private void setPageText(CharSequence t, String chapter, int start, int end) {
        int i = start + trimEnd(chapter.substring(start, Math.min(chapter.length(), Math.max(start, end)))).length();
        while (i < chapter.length() && (chapter.charAt(i) == ' ' || chapter.charAt(i) == '\t')) i++;
        content.setContinues(i < chapter.length() && chapter.charAt(i) != '\n' && chapter.charAt(i) != '\r');
        markLinks(chapter, start, t.length());
        content.setText(t);
    }

    private void setTextSize(int v) {
        int n = Math.max(16, Math.min(34, v));
        if (n == textSize) return;
        // PDFs, books that failed to open and books still loading have no pages: just remember the text size. This used to call
        // chapterStart.get(-1) and take down the whole launcher process (status bar, navigation bar, Transfer) with it.
        if (isPdf || pages.isEmpty() || chapterStart.isEmpty()) { textSize = n; saveStyle(); return; }
        textSize = n;
        saveStyle();
        rebuildKeepPosition();
    }

    /** The page containing chapter + char offset (the same text after repagination). */
    private int pageAt(int chapter, int offset) {
        if (pages.isEmpty() || chapterStart.isEmpty()) return 0;
        chapter = Math.max(0, Math.min(chapterStart.size() - 1, chapter));
        int from = chapterStart.get(chapter);
        int to = chapter + 1 < chapterStart.size() ? chapterStart.get(chapter + 1) : pages.size();
        int best = Math.min(from, pages.size() - 1);
        for (int i = from; i < to; i++) { if (pages.get(i).start <= offset) best = i; else break; }
        return Math.max(0, Math.min(pages.size() - 1, best));
    }

    /** Repaginate the whole book on the main thread (after changing text size / line spacing / margins / font). */
    private void buildPages() {
        List<Page> pg = new ArrayList<Page>();
        List<Integer> starts = new ArrayList<Integer>();
        paginate(chapters, geometry(), pg, starts);
        pages.clear(); pages.addAll(pg);
        chapterStart.clear(); chapterStart.addAll(starts);
        mapToc();
    }

    /** Skip blank lines at the top of a page (no page starts with a blank line). */
    private static int skipBreaks(String s, int i) { return ReaderTurn.skipBreaks(s, i); }

    /**
     * Where the text that fits on a page starting at i ends: lay it out with the same paint, width and line spacing as the
     * text TextView and take the whole lines that fit. It used to estimate "characters per page" ignoring line breaks, so
     * books with short paragraphs / lots of dialogue lost the last few lines of each page.
     */
    private int pageEnd(String s, int i, Geometry g) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float px = textSize * dm.scaledDensity;
        int perLine = Math.max(6, (int) (g.w / (px * fontWidth())));
        int lines = Math.max(3, (int) (g.h / (px * lineSpacing)));
        int cpp = Math.max(220, Math.min(1400, perLine * lines));      // Only decides how long a chunk to lay out each time
        int win = cpp * 2;
        int end;
        while (true) {
            int stop = Math.min(s.length(), i + win);
            CharSequence src = s; int from = i, to = stop;
            if (g.indentPx > 0 || g.paraPx > 0) { src = spans(s, i, stop, g.indentPx, g.paraPx); from = 0; to = src.length(); }
            android.text.StaticLayout sl = android.text.StaticLayout.Builder.obtain(src, from, to, g.tp, g.w)
                .setAlignment(g.al).setLineSpacing(0f, lineSpacing).setIncludePad(true)
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE).build();
            int fit = 0;                                         // Number of lines that fit completely
            int lc = sl.getLineCount();
            while (fit < lc && sl.getLineBottom(fit) <= g.h) fit++;
            if (fit >= lc && stop < s.length() && win < 20000) { win *= 2; continue; }   // The whole chunk fit with room to spare: take a longer chunk and lay out again
            if (fit <= 0) fit = 1;                               // Not even one line fits (huge text size): still advance
            int le = sl.getLineEnd(fit - 1);
            if (sl.getLineStart(0) != i) le += i;                  // Whether line offsets are relative to the chunk or the full text, judged by the first line's start
            end = fit >= lc ? stop : le;
            break;
        }
        if (end <= i) end = Math.min(s.length(), i + 1);
        return end;
    }

    /** Paginate the whole book (callable from a background thread: reads only chs and g). */
    private void paginate(List<Chapter> chs, Geometry g, List<Page> out, List<Integer> starts) {
        for (int ci = 0; ci < chs.size(); ci++) {
            if (destroyed) return;
            String s = chs.get(ci).text;
            int i = 0;
            starts.add(out.size());
            while (i < s.length()) {
                if (destroyed) return;
                i = skipBreaks(s, i);
                if (i >= s.length()) break;
                int end = pageEnd(s, i, g);
                Page p = new Page();
                p.chapter = ci;
                p.start = i;
                int e = end;
                while (e > i && (s.charAt(e - 1) == '\n' || s.charAt(e - 1) == '\r' || s.charAt(e - 1) == ' ')) e--;   // Same as the old trimEnd
                p.end = e;
                if (e > i) out.add(p);
                i = end;
            }
        }
    }

    private static String trimEnd(String t) {
        int e = t.length();
        while (e > 0 && (t.charAt(e - 1) == '\n' || t.charAt(e - 1) == '\r' || t.charAt(e - 1) == ' ')) e--;
        return t.substring(0, e);
    }

    private String pageText(Page p) { return chapters.get(p.chapter).text.substring(p.start, p.end); }

    /**
     * The page of each contents entry (computed once after pagination / repagination). With empty contents (old books, TXT without "第X章") one entry per file, as before.
     */
    private void mapToc() {
        if (toc.isEmpty() && chapters.size() > 1)
            for (int i = 0; i < chapters.size(); i++) toc.add(new Epub.TocItem(String.valueOf(chapters.get(i).title), 0, i, 0));
        int[] at = new int[toc.size()];
        for (int i = 0; i < at.length; i++) at[i] = pageAt(toc.get(i).chapter, toc.get(i).offset);
        tocAt = at.length > 1 ? at : new int[0];
    }

    /** Which contents entry the current page belongs to (the last entry not after this page); -1 without contents. */
    private int curToc() {
        int ch, end;
        if (!pages.isEmpty()) { Page p = pages.get(Math.max(0, Math.min(pages.size() - 1, page))); ch = p.chapter; end = p.end; }
        else if (provIndex >= 0) { ch = provIndex; end = provEnd; }     // Not paginated yet: use the provisionally shown page
        else return -1;
        int best = -1;
        for (int i = 0; i < toc.size(); i++) {
            Epub.TocItem t = toc.get(i);
            if (t.chapter < ch || t.chapter == ch && t.offset < end) {
                if (best < 0) best = i;
                else { Epub.TocItem b = toc.get(best); if (t.chapter > b.chapter || t.chapter == b.chapter && t.offset >= b.offset) best = i; }
            }
        }
        return best;
    }

    /**
     * Jump to contents entry i. Once paginated, jump by page; otherwise, if the whole book is loaded, lay out that page of
     * the chapter directly, else read just that file using the name from the TOC cache (so apart from the first open of a
     * big book, the contents are usable immediately).
     */
    private void gotoToc(int i) {
        if (i < 0 || i >= toc.size()) return;
        final Epub.TocItem t = toc.get(i);
        if (!pages.isEmpty()) { jump(pageAt(t.chapter, t.offset)); return; }
        if (chromeVisible) toggleChrome();
        if (preChapters != null && t.chapter < preChapters.size()) { showProv(preChapters.get(t.chapter), t.chapter, t.offset); return; }
        if (tocEntries == null || t.chapter >= tocEntries.size() || !"epub".equals(ext)) { VeraToast.show(this, L.s("Still loading this book; try again in a moment", "还在读这本书，稍等一下再点")); return; }
        final String entry = tocEntries.get(t.chapter);
        final File f = new File(path);
        new Thread(new Runnable() { @Override public void run() {
            Chapter c = null;
            try { c = Epub.loadChapter(f, entry); } catch (Throwable ignored) { }
            final Chapter fc = c;
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed()) return;
                if (fc == null) { VeraToast.show(ReaderActivity.this, L.s("Can't read this chapter", "这一章读不出来")); return; }
                showProv(fc, t.chapter, t.offset);
            } });
        } }, "reader-tocjump").start();
    }

    /** Show a position in a chapter before pagination finishes (afterwards installPages finds this page again via provIndex / provStart). */
    private void showProv(Chapter c, int idx, int off) {
        if (!pages.isEmpty()) { jump(pageAt(idx, off)); return; }
        int start = skipBreaks(c.text, Math.max(0, Math.min(off, c.text.length())));
        if (start >= c.text.length()) start = skipBreaks(c.text, 0);
        if (start >= c.text.length()) return;
        int end = pageEnd(c.text, start, geometry());
        provChapter = c; provIndex = idx; provStart = start; provEnd = end;
        readPages++;
        applyStyle();
        content.setVisibility(View.VISIBLE);
        setPageText(styled(c.text, start, end), c.text, start, end);
        footLeft.setText(""); pageOverlay.setText(""); pageInfo.setText("");
        savePage();
    }

    /** Display text of a contents entry: chapters under a volume are indented by two. */
    private String tocLabel(int i) {
        Epub.TocItem t = toc.get(i);
        if (t.depth <= 0) return t.title;
        StringBuilder b = new StringBuilder();
        for (int d = 0; d < Math.min(4, t.depth); d++) b.append("\u3000");
        return b.append(t.title).toString();
    }

    /**
     * Classic-style contents: a few entries per page (based on screen height), page with ‹ › or swipes, tap the page number
     * in the middle to enter an entry number; opens at the chapter being read. It used to list every entry as a button in one
     * dialog: a web novel with over a thousand chapters built over a thousand views and scrolled screen by screen on e-ink.
     */
    private int tocDlgPage;
    private void showToc() {
        if (toc.size() <= 1) return;
        final int cur = curToc();
        final int per = Math.max(5, Math.min(14, (int) ((getResources().getDisplayMetrics().heightPixels * 0.62f) / dp(50))));
        final int pagesN = (toc.size() + per - 1) / per;
        tocDlgPage = cur >= 0 ? cur / per : 0;
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        final PagedBox rows = new PagedBox(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        body.addView(rows, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, per * dp(50)));
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        final TextView pageNo = Ui.text(this, "", 16, true);
        pageNo.setGravity(Gravity.CENTER);
        final Dialog[] dlg = new Dialog[1];
        final Runnable[] fill = new Runnable[1];
        fill[0] = new Runnable() { @Override public void run() {
            tocDlgPage = Math.max(0, Math.min(pagesN - 1, tocDlgPage));
            rows.removeAllViews();
            for (int n = tocDlgPage * per; n < Math.min(toc.size(), tocDlgPage * per + per); n++) {
                final int to = n;
                TextView t = Ui.text(ReaderActivity.this, tocLabel(n), 17, n == cur);
                t.setSingleLine(true);
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(12), 0, dp(12), 0);
                if (n == cur) { t.setBackgroundColor(Color.BLACK); t.setTextColor(Color.WHITE); }
                t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (dlg[0] != null) dlg[0].dismiss(); gotoToc(to); } });
                rows.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));
            }
            pageNo.setText((tocDlgPage + 1) + " / " + pagesN);
        } };
        rows.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { tocDlgPage += dir; fill[0].run(); } });
        nav.addView(Ui.button(this, "‹", 18, false, new View.OnClickListener() { @Override public void onClick(View v) { tocDlgPage--; fill[0].run(); } }));
        nav.addView(pageNo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nav.addView(Ui.button(this, "›", 18, false, new View.OnClickListener() { @Override public void onClick(View v) { tocDlgPage++; fill[0].run(); } }));
        pageNo.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
            tocNumberInput(new OnTocNumber() { @Override public void go(int n) { tocDlgPage = n / per; fill[0].run(); } });
        } });
        body.addView(nav, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fill[0].run();
        dlg[0] = new VeraDialog.Builder(this).title(L.s("Contents (" + toc.size() + ")", "目录（" + toc.size() + " 条）")).view(body).negative(L.s("Close", "关闭"), null).show();
    }

    private interface OnTocNumber { void go(int index); }

    /** Enter a contents entry number (from 1) and go to the contents page holding it. */
    private void tocNumberInput(final OnTocNumber cb) {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setSingleLine(true);
        in.setTextSize(22);
        in.setPadding(dp(12), dp(10), dp(12), dp(10));
        new VeraDialog.Builder(this).title(L.s("Go to entry", "翻到第几条")).message("1 – " + toc.size()).view(in).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Go", "翻过去"), new Runnable() { @Override public void run() {
                try { cb.go(Math.max(0, Math.min(toc.size() - 1, Integer.parseInt(in.getText().toString().trim()) - 1))); } catch (Throwable ignored) { }
            } }).show();
    }

    // ------------------------------------------------------------------ pdf

    private void openPdf(File f) throws Exception {
        pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        pdf = new PdfRenderer(pfd);
        pdfPages = pdf.getPageCount();
        page = Math.max(0, Math.min(pdfPages - 1, savedPage()));
    }

    /** Render one PDF page on a background thread (scaled to the screen, keeping the page's aspect ratio). */
    private Bitmap renderPdf(int index) {
        int w = getResources().getDisplayMetrics().widthPixels, h = getResources().getDisplayMetrics().heightPixels;
        PdfRenderer.Page p = pdf.openPage(index);
        try {
            float sc = Math.min(w / (float) p.getWidth(), h / (float) p.getHeight());
            Bitmap bm = Bitmap.createBitmap(Math.max(1, Math.round(p.getWidth() * sc)), Math.max(1, Math.round(p.getHeight() * sc)), Bitmap.Config.ARGB_8888);
            bm.eraseColor(Color.WHITE);
            p.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            return bm;
        } finally { p.close(); }
    }

    /** First PDF page: image and page number appear together. */
    private void showPdfFirst(Bitmap bm) {
        if (isDestroyed()) { bm.recycle(); return; }
        opened();
        isPdf = true;
        content.setVisibility(View.GONE);
        pdfView.setVisibility(View.VISIBLE);
        aaBtn.setVisibility(View.GONE);
        if (bookTitle.length() > 0) title.setText(bookTitle);
        pdfBitmap = bm;
        pdfView.setImageBitmap(bm);
        paintProgress();
        savePage();
        firstShown = true;
    }

    private void showPdf(final int index) {
        if (pdf == null) return;
        isPdf = true;
        paintProgress();
        final int gen = ++pdfGen;
        // One thread renders in order: PdfRenderer can only have one page open; two quick taps used to run openPage on two threads and the second reported "render failed".
        pdfWorker.execute(new Runnable() {
            @Override public void run() {
                if (gen != pdfGen) return;          // Already turned away: no need to render this page
                try {
                    // Scale with the page's own aspect ratio (it used to fill the screen, stretching pages that aren't 3:4)
                    final Bitmap bm = renderPdf(index);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (gen != pdfGen || isDestroyed()) { bm.recycle(); return; }
                            Bitmap old = pdfBitmap;
                            pdfBitmap = bm;
                            pdfView.setImageBitmap(bm);
                            if (old != null && old != bm && !old.isRecycled()) old.recycle();
                        }
                    });
                } catch (Throwable t) {
                    final String msg = String.valueOf(t.getMessage());
                    ui.post(new Runnable() { @Override public void run() { VeraToast.show(ReaderActivity.this, L.s("PDF render failed: ", "PDF 渲染失败：") + msg); } });
                }
            }
        });
        savePage();
    }

    // ------------------------------------------------------------------ text extraction

    private static String readText(File f) throws Exception {
        long len = f.length();
        if (len > 8 * 1024 * 1024) throw new Exception(L.s("File too large (over 8 MB)", "文件太大（超过 8 MB）"));
        byte[] b = new byte[(int) len];
        FileInputStream in = new FileInputStream(f);
        int n = 0;
        try {
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
        } finally { in.close(); }
        String s;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            s = new String(b, 3, n - 3, Charset.forName("UTF-8"));
        } else if (n >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            s = new String(b, 2, n - 2, Charset.forName("UTF-16LE"));
        } else if (n >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            s = new String(b, 2, n - 2, Charset.forName("UTF-16BE"));
        } else {
            // Strict UTF-8 validation: any invalid byte sequence falls back to GB18030 (fixes short GBK/GB18030 files being misdetected and garbled)
            try {
                java.nio.charset.CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
                s = dec.decode(java.nio.ByteBuffer.wrap(b, 0, n)).toString();
            } catch (Throwable notUtf8) {
                try { s = new String(b, 0, n, Charset.forName("GB18030")); }
                catch (Throwable ignored) { s = new String(b, 0, n, Charset.forName("GBK")); }
            }
        }
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }


    // ------------------------------------------------------------------ progress

    private SharedPreferences prefs() { return Store.prefs(this, "reader"); }

    private int savedPage() {
        try { return prefs().getInt("p:" + path, 0); } catch (Throwable t) { return 0; }
    }

    /**
     * Resume position for text books is stored as "chapter + char offset" (c: / o:), not page number. Text size is shared by all
     * books, so changing it in one book used to make other books resume by an old page number at the wrong place. Only old
     * progress without the new record falls back to the page number.
     */
    private int savedTextPage() {
        try {
            SharedPreferences p = prefs();
            if (p.contains("c:" + path)) return pageAt(p.getInt("c:" + path, 0), p.getInt("o:" + path, 0));
        } catch (Throwable ignored) { }
        return Math.max(0, Math.min(pages.size() - 1, savedPage()));
    }

    private void savePage() {
        try {
            int total = isPdf ? pdfPages : pages.size();
            if (total <= 0) {
                // Book not fully paginated (provisional page): save only the position, not the page number or total
                if (!isPdf && provIndex >= 0) {
                    SharedPreferences.Editor e = prefs().edit().putInt("c:" + path, provIndex).putInt("o:" + path, provStart)
                        .putLong("r:" + path, System.currentTimeMillis());
                    // Jumped to another chapter from the contents: the file read first on resume must change too (this used to assume paging within one chapter, so the file name never changed)
                    if (provChapter != null && provChapter.entry != null) e.putString("e:" + path, provChapter.entry);
                    e.apply();
                }
                return;
            }
            SharedPreferences.Editor e = prefs().edit().putInt("p:" + path, page).putInt("t:" + path, total)
                 .putInt("s:" + path, textSize);       // p: / t: are still used by the library to compute percent
            e.putLong("r:" + path, System.currentTimeMillis());   // Last read time: for the library's "Recent" sort
            if (!isPdf && !pages.isEmpty()) {
                Page cur = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
                e.putInt("c:" + path, cur.chapter).putInt("o:" + path, cur.start);
                // For laying out just this page on next open: this EPUB chapter's file name, layout signature, footer left text
                if (cur.chapter < chapters.size() && chapters.get(cur.chapter).entry != null) e.putString("e:" + path, chapters.get(cur.chapter).entry);
                int ti = curToc();
                if (ti >= 0) e.putString("ch:" + path, toc.get(ti).title);   // Chapter name shown in the Blocks home "Continue reading"
                else if (chapters.size() > 1 && cur.chapter < chapters.size()) e.putString("ch:" + path, String.valueOf(chapters.get(cur.chapter).title));
                e.putString("st:" + path, geometry().sig).putString("fl:" + path, leftBase);
            }
            e.apply();   // No synchronous disk write on the main thread when turning pages
        } catch (Throwable ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        Ui.noOverlay(this);
        flipCount(true);
        // Use uptimeMillis (stops during deep sleep) instead of elapsedRealtime, so time with the cover closed isn't counted as reading
        readStarted = SystemClock.uptimeMillis();
        readPages = 0;
        resumedNow = true;
        Stats.sampleBattery(this);
        if (framed) { StatusBarService.setSuppressed(false); StatusBarService.refresh(this); }
    }

    @Override protected void onPause() {
        resumedNow = false;
        flipCount(false);
        if (readStarted > 0) {
            long dur = Math.max(0L, SystemClock.uptimeMillis() - readStarted);
            // Avoid inflation when the screen is left on: at most 5 min without page turns, otherwise capped at 8 min per page
            long cap = (readPages <= 0 ? 5L : Math.min(240L, readPages * 8L + 5L)) * 60000L;
            if (dur > cap) dur = cap;
            Stats.addReading(this, dur, readPages);
            readStarted = 0;
            readPages = 0;
        }
        savePage();
        StatusBarService.setSuppressed(false);
        StatusBarService.refresh(this);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        pdfGen++;
        gone = true;
        ui.removeCallbacksAndMessages(null);
        // Closing the document is also queued on the PDF thread: close after the page being rendered is done. This used to wait at most 2 s,
        // but a big PDF page takes over 4 s, so close() failed with the page still open and the document was left to finalize; finalize then
        // waited on the global PDF lock, and after 10 s the whole launcher process was killed (measured: crashed after opening 4 times in a row).
        try {
            pdfWorker.execute(new Runnable() {
                @Override public void run() {
                    try { if (pdf != null) pdf.close(); } catch (Throwable ignored) { }
                    try { if (pfd != null) pfd.close(); } catch (Throwable ignored) { }
                }
            });
        } catch (Throwable ignored) { }
        pdfWorker.shutdown();
        if (pdfBitmap != null) pdfBitmap.recycle();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ display / fonts

    private void loadStyle() {
        try {
            SharedPreferences p = prefs();
            SharedPreferences home = Store.prefs(this, "home");
            textSize = p.getInt("size", 22);
            fontPath = p.getString("font", home.getString("reader_font_path", null));
            fontName = p.getString("fontName", home.getString("reader_font_name", L.s("System default", "系统默认")));
            lineSpacing = p.getFloat("line", 1.35f);
            marginDp = p.getInt("margin", 24);
            align = Math.max(0, Math.min(2, p.getInt("align", 0)));
            paraSpacing = p.getFloat("para", 0f);
            indent = p.getInt("indent", 0);
            minimal = p.getBoolean("minimal", false);
            tapMode = p.getInt("tapmode", 0);
            bgMode = Math.max(0, Math.min(BG_L.length - 1, p.getInt("bg", 0)));
            bgImg = p.getString("bgimg", null);
        } catch (Throwable ignored) { }
    }

    private void saveStyle() {
        try {
            prefs().edit().putInt("size", textSize).putString("font", fontPath).putString("fontName", fontName)
                .putFloat("line", lineSpacing).putInt("margin", marginDp).putInt("align", align)
                .putFloat("para", paraSpacing).putInt("indent", indent).putBoolean("minimal", minimal).putInt("tapmode", tapMode)
                .putInt("bg", bgMode).putString("bgimg", bgImg).commit();
            Store.prefs(this, "home").edit().putString("reader_font_path", fontPath)
                .putString("reader_font_name", fontName).commit();
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ Reading background: white / light grey / paper texture / own image

    static final String[] BG_L = L.a(new String[] { "White", "Light grey", "Paper", "Image" }, new String[] { "纯白", "浅灰", "纸张", "图片" });
    /** Max ink of an image background (255 = original): limited to 22% (densest dither 4 / 16), so black text keeps its contrast and it shows as a faint texture on e-ink. */
    private static final int BG_KEEP = 56;
    private int bgMode;
    private String bgImg;
    private FrameLayout pageRoot;
    /** Processed background (screen-sized 8-bit ink map), shared by reader windows; rebuilt only when the image / screen size changes. */
    private static Bitmap bgInk;
    private static String bgInkKey = "";

    private String bgKey(File f, int w, int h) { return f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length() + "|" + w + "x" + h + "|" + BG_KEEP + "|dots"; }

    /** Background thread: ink map for the image background (from memory if present, else the cache file, else decode the original). */
    private Bitmap loadBgInk() {
        if (bgImg == null) return null;
        File f = new File(bgImg);
        if (!f.isFile()) return null;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = dm.widthPixels, h = dm.heightPixels;
        String key = bgKey(f, w, h);
        synchronized (ReaderActivity.class) {
            if (bgInk != null && !bgInk.isRecycled() && key.equals(bgInkKey)) return bgInk;
            File dir = Store.cache("readerbg");
            File cf = new File(dir, Integer.toHexString(key.hashCode()) + ".a8");
            if (!cf.isFile()) { File[] old = dir.listFiles(); if (old != null) for (File o : old) o.delete(); }
            Bitmap b = Theme.inkImage(f, w, h, BG_KEEP, cf);
            if (b == null) return null;
            bgInk = b; bgInkKey = key;   // The old one may still be drawn in another reader window: don't recycle, leave it to GC
            return b;
        }
    }

    /**
     * Textures are drawn with pure black dots (dithering): the e-ink "contrast" setting turns very light grey into white (on a device at
     * contrast 2.2, #EAEAEA becomes all white), but pure black dots are unaffected.
     * Light grey = 2 dots per 4×4 (12%); paper = random sparse grain (about 3%). Both are small tiles, as fast to draw as a solid colour.
     */
    private static Bitmap greyTile, paperTile;
    private static synchronized Bitmap greyTile() {
        if (greyTile != null) return greyTile;
        byte[] px = new byte[16];
        for (int i = 0; i < 16; i++) px[i] = (byte) (Theme.BAYER[i] < 2 ? 255 : 0);
        Bitmap b = Bitmap.createBitmap(4, 4, Bitmap.Config.ALPHA_8);
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px));
        return greyTile = b;
    }
    private static synchronized Bitmap paperTile() {
        if (paperTile != null) return paperTile;
        int n = 256;
        byte[] px = new byte[n * n];
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < px.length; i++) if (r.nextInt(1000) < 22) px[i] = (byte) 255;
        // A few specks of two or three joined dots (impurities in pulp), no horizontal/vertical lines: tiled lines would form a visible grid
        for (int k = 0; k < 90; k++) {
            int x = r.nextInt(n), y = r.nextInt(n);
            px[y * n + x] = (byte) 255;
            px[((y + r.nextInt(2)) % n) * n + (x + 1) % n] = (byte) 255;
        }
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ALPHA_8);
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px));
        return paperTile = b;
    }

    /**
     * Reading background: the first draw expands the tiled dots into a screen-sized 8-bit ink map (tiling in software rendering takes
     * about 30 ms each time); after that it works like an image background: one 8-bit bitmap drawn by ink on white (measured 10–15 ms
     * on the test device; pre-compositing to RGB_565 takes 20 ms because of the format conversion).
     * The map is shared by reader windows and rebuilt only when the background / screen size changes.
     */
    private static Bitmap spread, spreadFrom;
    private static int spreadW, spreadH;

    private static synchronized Bitmap spread(Bitmap tile, int w, int h) {
        if (spread != null && !spread.isRecycled() && spreadFrom == tile && spreadW == w && spreadH == h) return spread;
        int tw = tile.getWidth(), th = tile.getHeight();
        byte[] t = new byte[tile.getRowBytes() * th];
        tile.copyPixelsToBuffer(java.nio.ByteBuffer.wrap(t));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
        int stride = b.getRowBytes(), trb = tile.getRowBytes();
        byte[] out = new byte[stride * h];
        for (int y = 0; y < h; y++) {
            int src = (y % th) * trb, dst = y * stride;
            for (int x = 0; x < w; x += tw) System.arraycopy(t, src, out, dst + x, Math.min(tw, w - x));
        }
        b.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(out));
        spread = b; spreadFrom = tile; spreadW = w; spreadH = h;
        return b;
    }

    private static final class BgDrawable extends android.graphics.drawable.Drawable {
        private final Bitmap ink; private final boolean tile;
        private final android.graphics.Paint p = new android.graphics.Paint();
        private int logged;
        BgDrawable(Bitmap ink, boolean tile) { this.ink = ink; this.tile = tile; p.setColor(Color.BLACK); }
        @Override public void draw(android.graphics.Canvas c) {
            long t0 = logged < 3 ? System.nanoTime() : 0;
            android.graphics.Rect r = getBounds();
            c.drawColor(Color.WHITE);
            if (ink.isRecycled() || r.width() <= 0 || r.height() <= 0) return;
            Bitmap b = tile ? spread(ink, r.width(), r.height()) : ink;
            if (r.width() == b.getWidth() && r.height() == b.getHeight()) c.drawBitmap(b, r.left, r.top, p);
            else c.drawBitmap(b, null, r, p);
            // Log how long the background took for the first few draws (that's the extra cost per page turn)
            if (logged < 3) { logged++; android.util.Log.i("VeraPerf", "reader bg " + (tile ? "tile" : "image") + " draw " + (System.nanoTime() - t0) / 1000 + " us"); }
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    /** Apply the background for bgMode. If the image background isn't processed yet, use white and apply it when ready (only happens the first time an image is chosen). */
    private void applyBackground() {
        if (pageRoot == null) return;
        // With a background, pageRoot draws the whole page (opaque), so the window's own white needn't be painted (saves a full-screen fill per page turn)
        getWindow().setBackgroundDrawable(bgMode == 0 ? new android.graphics.drawable.ColorDrawable(Color.WHITE) : null);
        if (bgMode == 1) pageRoot.setBackground(new BgDrawable(greyTile(), true));
        else if (bgMode == 2) pageRoot.setBackground(new BgDrawable(paperTile(), true));
        else if (bgMode == 3) {
            Bitmap b = bgInk;
            File f = bgImg == null ? null : new File(bgImg);
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            if (b != null && f != null && bgKey(f, dm.widthPixels, dm.heightPixels).equals(bgInkKey)) { pageRoot.setBackground(new BgDrawable(b, false)); return; }
            pageRoot.setBackgroundColor(Color.WHITE);
            new Thread(new Runnable() { @Override public void run() {
                final Bitmap nb = loadBgInk();
                ui.post(new Runnable() { @Override public void run() {
                    if (isDestroyed() || bgMode != 3) return;
                    if (nb == null) { VeraToast.show(ReaderActivity.this, L.s("Can't open the background image; using white for now", "背景图片打不开，先用白底")); return; }
                    pageRoot.setBackground(new BgDrawable(nb, false));
                } });
            } }, "reader-bg").start();
        } else pageRoot.setBackgroundColor(Color.WHITE);
    }

    private void setBg(int mode) {
        if (mode == 3 && (bgImg == null || !new File(bgImg).isFile())) { pickBgImage(); return; }
        bgMode = mode; saveStyle(); applyBackground();
    }

    /** Choose a background image: same folders as the home wallpaper (VeraDroid/wallpaper, Pictures, Download, Kobo's documents…). */
    private void pickBgImage() {
        new Thread(new Runnable() { @Override public void run() {
            final List<File> imgs = Theme.findImages();
            ui.post(new Runnable() { @Override public void run() {
                if (isDestroyed()) return;
                if (imgs.isEmpty()) {
                    new VeraDialog.Builder(ReaderActivity.this).title(L.s("Reading background", "阅读背景"))
                        .message(L.s("No images found.\n\nUpload some via the Transfer web page, or put jpg / png files in the VeraDroid/wallpaper folder on internal storage or the Kobo documents folder, then try again.",
                            "没有找到图片。\n\n用传书网页上传，或者把 jpg / png 放进内部存储的 VeraDroid/wallpaper 文件夹、Kobo 的 documents 文件夹，再来选。"))
                        .positive(L.s("OK", "知道了"), null).show();
                    return;
                }
                String[] names = new String[imgs.size()];
                for (int i = 0; i < names.length; i++) names[i] = imgs.get(i).getName() + "\n" + Theme.placeLabel(imgs.get(i)) + " · " + Math.max(1, imgs.get(i).length() / 1024) + " KB";
                new VeraDialog.Builder(ReaderActivity.this).title(L.s("Choose background image", "选择背景图片")).items(names, new VeraDialog.OnPick() {
                    @Override public void onPick(int which) {
                        bgImg = imgs.get(which).getAbsolutePath();
                        bgMode = 3; saveStyle();
                        VeraToast.show(ReaderActivity.this, L.s("Processing background image…", "正在处理背景图片…"));
                        applyBackground();
                        if (sheetOpen == 3) openSheet(3);
                    }
                }).negative(L.s("Cancel", "取消"), new Runnable() { @Override public void run() { if (sheetOpen == 3) openSheet(3); } }).show();
            } });
        } }, "reader-bg-pick").start();
    }

    private void applyStyle() {
        if (content == null) return;
        content.setTypeface(typeface());
        content.setTextSize(textSize);
        content.setLineSpacing(0, lineSpacing);
        content.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);          // Keep consistent with buildPages' layout
        content.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        content.setIncludeFontPadding(true);
        int m = dp(marginDp);
        content.setPadding(m, dp(34), m, dp(30));   // Bottom 30dp is for the footer
        content.setGravity(align == 1 ? (Gravity.TOP | Gravity.CENTER_HORIZONTAL) : (Gravity.TOP | Gravity.START));
        content.setJustify(align == 2);
    }

    // Reached on every page turn: the font file (18 MB LXGW WenKai) is parsed only once
    private String cachedFontPath;
    private Typeface cachedTypeface;
    private Typeface typeface() {
        if (fontPath != null && fontPath.length() > 0) {
            if (fontPath.equals(cachedFontPath) && cachedTypeface != null) return cachedTypeface;
            try {
                cachedTypeface = Typeface.createFromFile(fontPath);
                cachedFontPath = fontPath;
                return cachedTypeface;
            } catch (Throwable ignored) { }
        }
        return Typeface.DEFAULT;
    }

    private float fontWidth() {
        String n = fontName == null ? "" : fontName.toLowerCase(Locale.US);
        if (n.contains("bookerly") || n.contains("baskerville") || n.contains("英文")) return 0.58f;
        if (n.contains("等宽") || n.contains("mono")) return 0.62f;
        return 0.96f;
    }

    /**
     * Text size / line spacing / margins / font or the text area height changed: repaginate the whole book, staying on the same text.
     * This used to re-lay out the whole book on the main thread (buildPages): a big TXT took over ten seconds on a 512 MB PW5, and 5 s
     * without touch response is an ANR (user diagnostics: 5 "Input dispatching timed out", main thread always in rebuildKeepPosition →
     * paginate → StaticLayout).
     * Now it works like opening a book: lay out only the current page with the new layout and show it at once (showFirst's provisional
     * page, can page forward), paginate the whole book on a background thread, then install the page table (installPages finds this
     * page by char offset; if the layout changed again meanwhile, it sees the wrong sig and runs again). rebuildGen drops stale results.
     */
    private int rebuildGen;
    private void rebuildKeepPosition() {
        if (pages.isEmpty()) { applyStyle(); return; }
        Page cur = pages.get(Math.max(0, Math.min(pages.size() - 1, page)));
        final int chapter = cur.chapter, offset = cur.start;       // By char offset: stays on the same text after changing size / spacing / margins
        final List<Chapter> chs = new ArrayList<Chapter>(chapters);
        final Geometry g = geometry();
        if (chapter < 0 || chapter >= chs.size()) { buildPages(); page = pageAt(chapter, offset); showText(); return; }
        Chapter c = chs.get(chapter);
        int start = skipBreaks(c.text, Math.min(offset, c.text.length()));
        int end = start < c.text.length() ? pageEnd(c.text, start, g) : c.text.length();
        pages.clear(); chapterStart.clear();
        applyStyle();
        showFirst(c, chapter, start, end, -1, 0, "");
        footLeft.setText(""); pageOverlay.setText(""); pageInfo.setText("");
        final int gen = ++rebuildGen;
        new Thread(new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                final List<Page> pg = new ArrayList<Page>();
                final List<Integer> starts = new ArrayList<Integer>();
                long t0 = SystemClock.uptimeMillis();
                try { paginate(chs, g, pg, starts); } catch (Throwable t) { android.util.Log.w("VeraHome", "reader: repaginate failed", t); }
                if (destroyed) return;
                android.util.Log.i("VeraPerf", "reader repaginate: " + pg.size() + " pages in " + (SystemClock.uptimeMillis() - t0) + " ms (background)");
                ui.post(new Runnable() { @Override public void run() {
                    if (destroyed || gen != rebuildGen || isDestroyed() || !pages.isEmpty()) return;
                    installPages(chs, pg, starts, g.sig);
                } });
            }
        }, "reader-repaginate").start();
    }

    private void displayDialog() {
        final Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        PageScrollView sv = new PageScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(20));
        box.setBackgroundColor(Color.WHITE);
        sv.addView(box);

        TextView h = Ui.text(this, L.s("Layout & font", "排版与字体"), 24, true);
        box.addView(h);
        box.addView(Ui.rule(this, 1, Color.BLACK));

        // Fonts get their own level (tap to open the list): with many fonts the whole panel needn't scroll
        LinearLayout fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.HORIZONTAL);
        fontRow.setGravity(Gravity.CENTER_VERTICAL);
        fontRow.setPadding(0, dp(6), 0, dp(2));
        fontRow.addView(Ui.text(this, L.s("Font", "字体"), 17, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        fontRow.addView(Ui.button(this, fontName + "  ›", 15, false, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); fontList(); }
        }));
        box.addView(fontRow);

        box.addView(Ui.text(this, L.s("Font size", "字号"), 17, true));
        LinearLayout sizeRow = new LinearLayout(this);
        sizeRow.setOrientation(LinearLayout.HORIZONTAL);
        sizeRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView sizeVal = Ui.text(this, String.valueOf(textSize), 18, true);
        sizeVal.setGravity(Gravity.CENTER);
        sizeRow.addView(Ui.button(this, "A-", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { setTextSize(textSize - 2); sizeVal.setText(String.valueOf(textSize)); }
        }));
        sizeRow.addView(sizeVal, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sizeRow.addView(Ui.button(this, "A+", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { setTextSize(textSize + 2); sizeVal.setText(String.valueOf(textSize)); }
        }));
        box.addView(sizeRow);

        box.addView(Ui.text(this, L.s("Line spacing", "行距"), 17, true));
        LinearLayout lineRow = new LinearLayout(this);
        lineRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] lineNames = L.a(new String[] { "Tight", "Normal", "Loose", "Very loose" }, new String[] { "紧凑", "标准", "宽松", "很松" });
        float[] lineVals = { 1.2f, 1.4f, 1.6f, 1.8f };
        for (int i = 0; i < lineNames.length; i++) {
            final float lv = lineVals[i];
            View b = Ui.button(this, lineNames[i], 14, Math.abs(lineSpacing - lv) < 0.01f, new View.OnClickListener() {
                @Override public void onClick(View v) { lineSpacing = lv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
            });
            lineRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(lineRow);

        box.addView(Ui.text(this, L.s("Margins", "边距"), 17, true));
        LinearLayout marginRow = new LinearLayout(this);
        marginRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] marginNames = L.a(new String[] { "Small", "Medium", "Large" }, new String[] { "小", "中", "大" });
        int[] marginVals = { 12, 24, 36 };
        for (int i = 0; i < marginNames.length; i++) {
            final int mv = marginVals[i];
            View b = Ui.button(this, marginNames[i], 14, marginDp == mv, new View.OnClickListener() {
                @Override public void onClick(View v) { marginDp = mv; saveStyle(); rebuildKeepPosition(); d.dismiss(); }
            });
            marginRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(marginRow);

        box.addView(Ui.text(this, L.s("Alignment", "对齐"), 17, true));
        LinearLayout alignRow = new LinearLayout(this);
        alignRow.setOrientation(LinearLayout.HORIZONTAL);
        View left = Ui.button(this, L.s("Left", "左对齐"), 14, align == 0, new View.OnClickListener() {
            @Override public void onClick(View v) { align = 0; saveStyle(); applyStyle(); d.dismiss(); }
        });
        View center = Ui.button(this, L.s("Center", "居中"), 14, align == 1, new View.OnClickListener() {
            @Override public void onClick(View v) { align = 1; saveStyle(); applyStyle(); d.dismiss(); }
        });
        View both = Ui.button(this, L.s("Justify", "两端对齐"), 14, align == 2, new View.OnClickListener() {
            @Override public void onClick(View v) { align = 2; saveStyle(); applyStyle(); d.dismiss(); }
        });
        alignRow.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        alignRow.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        alignRow.addView(both, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(alignRow);

        box.addView(Ui.text(this, L.s("Tap zones", "点按翻页"), 17, true));
        LinearLayout tapRow = new LinearLayout(this);
        tapRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < TAP_L.length; i++) {
            final int m = i;
            tapRow.addView(Ui.button(this, TAP_SHOW[i], 14, tapMode == i, new View.OnClickListener() {
                @Override public void onClick(View v) { tapMode = m; saveStyle(); d.dismiss(); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(tapRow);

        box.addView(Ui.text(this, L.s("Background", "阅读背景"), 17, true));
        LinearLayout bgRow = new LinearLayout(this);
        bgRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < BG_L.length; i++) {
            final int m = i;
            bgRow.addView(Ui.button(this, i == 3 && bgMode == 3 ? L.s("Change image", "换图片") : BG_L[i], 14, bgMode == i, new View.OnClickListener() {
                @Override public void onClick(View v) { d.dismiss(); if (m == 3 && bgMode == 3) pickBgImage(); else setBg(m); }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        box.addView(bgRow);

        View close = Ui.button(this, L.s("Close", "关闭"), 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { d.dismiss(); }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(16);
        box.addView(close, clp);

        FrameLayout root = new FrameLayout(this);
        View scrim = new View(this);
        scrim.setBackgroundColor(0x40000000);
        scrim.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { d.dismiss(); } });
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        d.setContentView(root);
        d.show();
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        w.setGravity(Gravity.BOTTOM);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        Ui.pageKeys(d, sv);
    }

    /** Second level of "Layout & font": the font list (current one selected); picking one applies it and returns to the text. */
    private void fontList() {
        final List<Books.Font> fonts = Books.fonts();
        String[] names = new String[fonts.size()];
        int cur = 0;
        for (int i = 0; i < names.length; i++) {
            Books.Font f = fonts.get(i);
            names[i] = f.name;
            if ((f.path == null && fontPath == null) || (f.path != null && f.path.equals(fontPath))) cur = i;
        }
        new VeraDialog.Builder(this).title(L.s("Font", "字体")).items(names, new VeraDialog.OnPick() {
            @Override public void onPick(int which) {
                fontPath = fonts.get(which).path; fontName = fonts.get(which).name; saveStyle(); rebuildKeepPosition();
            }
        }).selected(cur).negative(L.s("Back", "返回"), new Runnable() { @Override public void run() { displayDialog(); } }).show();
    }


    // ------------------------------------------------------------------ Paragraph spacing / first-line indent (text unchanged, only layout spans; bookmark and resume offsets stay the same)

    /** Add px pixels below the last line of a paragraph. */
    private static final class ParaGap implements android.text.style.LineHeightSpan {
        final int px;
        ParaGap(int px) { this.px = px; }
        @Override public void chooseHeight(CharSequence text, int start, int end, int spanstartv, int v, android.graphics.Paint.FontMetricsInt fm) {
            if (end > 0 && end <= text.length() && text.charAt(end - 1) == '\n' && text instanceof android.text.Spanned && end == ((android.text.Spanned) text).getSpanEnd(this)) {
                fm.descent += px; fm.bottom += px;
            }
        }
    }

    /** Copy s[i, stop) and add indent / paragraph spacing to each paragraph. firstIsPara: whether the first paragraph starts at its beginning (a page starting mid-paragraph is not indented). */
    private static CharSequence spans(String s, int i, int stop, int indentPx, int paraPx) {
        return spans(s.substring(i, stop), i == 0 || s.charAt(i - 1) == '\n', indentPx, paraPx);
    }

    private static CharSequence spans(String t, boolean firstIsPara, int indentPx, int paraPx) {
        android.text.SpannableString sp = new android.text.SpannableString(t);
        int ps = 0, n = t.length();
        while (ps < n) {
            int nl = t.indexOf('\n', ps);
            int pe = nl < 0 ? n : nl + 1;
            if (pe > ps) {
                char c0 = t.charAt(ps);
                boolean blank = c0 == '\n' || c0 == '　' || c0 == ' ' || c0 == '\t';
                if (indentPx > 0 && !blank && (ps > 0 || firstIsPara))
                    sp.setSpan(new android.text.style.LeadingMarginSpan.Standard(indentPx, 0), ps, pe, android.text.Spanned.SPAN_PARAGRAPH);
                if (paraPx > 0 && nl >= 0) sp.setSpan(new ParaGap(paraPx), ps, pe, android.text.Spanned.SPAN_PARAGRAPH);
            }
            ps = pe;
        }
        return sp;
    }

    /** The page text shown: chapter[start, end) without trailing blank lines, with indent / paragraph spacing as needed. */
    private CharSequence styled(String chapter, int start, int end) {
        String t = trimEnd(chapter.substring(start, end));
        if (indent <= 0 && paraSpacing <= 0) return t;
        float sd = getResources().getDisplayMetrics().scaledDensity;
        return spans(t, start == 0 || chapter.charAt(start - 1) == '\n', Math.round(indent * textSize * sd), Math.round(paraSpacing * textSize * sd));
    }

    // ------------------------------------------------------------------ Blocks style: top bar, six bottom buttons, settings sheets

    private static final String[] TOOLS = L.a(new String[] { "Contents", "Font", "Layout", "Display", "Mode", "System" }, new String[] { "目录", "字体", "排版", "显示", "模式", "系统" });
    private static final Icons.Kind[] TOOL_ICONS = { Icons.Kind.TOC, Icons.Kind.FONT, Icons.Kind.LAYOUT, Icons.Kind.EYE, Icons.Kind.INVERT, Icons.Kind.GEAR };

    private void buildBlocksChrome(FrameLayout pageView, String name) {
        // Top bar: back, chapter name, time, battery
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(Color.WHITE);
        top.setClickable(true);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(22), dp(14), dp(8));
        row.addView(Blocks.squareButton(this, Icons.Kind.BACK, new View.OnClickListener() { @Override public void onClick(View v) { finish(); overridePendingTransition(0, 0); } }));
        blkTitle = Ui.text(this, name, 16, true);
        blkTitle.setSingleLine(true);
        blkTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        blkTitle.setGravity(Gravity.CENTER);
        blkTitle.setPadding(dp(10), 0, dp(10), 0);
        row.addView(blkTitle, Blocks.weight(1));
        blkClock = Ui.text(this, "", 14, false);
        row.addView(blkClock);
        top.addView(row);
        top.addView(Ui.rule(this, 2, Color.BLACK));
        top.setVisibility(View.GONE);
        blkTop = top;
        pageView.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom: settings sheet (over the text) + six buttons
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setClickable(true);
        bottom.setBackgroundColor(Color.WHITE);   // Text must not show through the gaps between the sheet and the button bar or at the sides
        sheetBox = new LinearLayout(this);
        sheetBox.setOrientation(LinearLayout.VERTICAL);
        sheetBox.setBackground(Blocks.frame(this));
        sheetBox.setPadding(dp(12), dp(8), dp(12) + Blocks.shade(this), dp(10) + Blocks.shade(this));
        sheetBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sp = Blocks.match();
        sp.leftMargin = dp(12); sp.rightMargin = dp(12); sp.bottomMargin = dp(8);
        bottom.addView(sheetBox, sp);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        bar.addView(Ui.rule(this, 2, Color.BLACK));
        LinearLayout tools = new LinearLayout(this);
        toolMarks = new View[TOOLS.length];
        for (int i = 0; i < TOOLS.length; i++) {
            final int idx = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            View m = new View(this);
            toolMarks[i] = m;
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(48), dp(6));
            mp.bottomMargin = dp(4);
            cell.addView(m, mp);
            cell.addView(new Icons.IconView(this, TOOL_ICONS[i]), Blocks.lp(dp(24), dp(24)));
            TextView t = Ui.text(this, TOOLS[i], 13, false);
            t.setPadding(0, dp(2), 0, dp(10));
            t.setGravity(Gravity.CENTER);
            cell.addView(t, Blocks.match());
            cell.setPadding(dp(4), 0, dp(4), 0);
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openSheet(sheetOpen == idx ? -1 : idx); } });
            Blocks.fast(cell);
            tools.addView(cell, Blocks.weight(1));
        }
        bar.addView(tools);
        bottom.addView(bar, Blocks.match());
        bottom.setVisibility(View.GONE);
        blkBottom = bottom;
        pageView.addView(bottom, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // "Opening" card: stays until the first page is ready; if that takes under 1.5 s it is never drawn
        LinearLayout card = Blocks.card(this);
        card.setBackground(Blocks.frameDouble(this));
        card.setPadding(dp(18), dp(14), dp(18) + Blocks.shade(this), dp(16) + Blocks.shade(this));
        LinearLayout head = new LinearLayout(this);
        head.addView(Blocks.cap(this, "Opening / " + ext.toUpperCase(Locale.US)), Blocks.weight(1));
        head.addView(Blocks.cap(this, "Please wait"));
        card.addView(head);
        TextView tt = Ui.text(this, name, 20, true);
        tt.setSingleLine(true);
        tt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(tt);
        TextView st = Ui.text(this, L.s("Opening book…", "正在打开这本书…"), 14, false);
        st.setPadding(0, dp(4), 0, dp(8));
        card.addView(st);
        Blocks.BlockBar bb = new Blocks.BlockBar(this, 10);
        bb.noPercent();
        bb.setValue(3);
        card.addView(bb, Blocks.match());
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams((int) (getResources().getDisplayMetrics().widthPixels * 0.72), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        openCard = card;
        pageView.addView(card, cp);
    }

    /** The first page (or an error) is up: remove the "Opening" card. */
    private void opened() {
        if (openCard != null && openCard.getVisibility() != View.GONE) openCard.setVisibility(View.GONE);
    }

    private void paintBlocksTop() {
        if (blkTitle == null) return;
        String t = bookTitle.length() > 0 ? bookTitle : String.valueOf(blkTitle.getText());
        if (!isPdf && !pages.isEmpty() && chapters.size() > 1) {
            int ch = pages.get(Math.max(0, Math.min(pages.size() - 1, page))).chapter;
            if (ch < chapters.size() && chapters.get(ch).title != null) t = chapters.get(ch).title;
        }
        if (!t.contentEquals(blkTitle.getText())) blkTitle.setText(t);
        java.util.Map<String, String> st = HostLink.status(this);
        String c = Ui.clock(this) + (st.get("battery") != null ? "   " + st.get("battery") + "%" : "");
        if (!c.contentEquals(blkClock.getText())) blkClock.setText(c);
    }

    /** Open settings sheet i (-1 = close). Only one at a time; switching redraws only the bottom area. */
    private void openSheet(int i) {
        if (i != sheetOpen && (i < 0) != (sheetOpen < 0)) Blocks.swipe(this, i < 0 ? Blocks.DIR_DOWN : Blocks.DIR_UP, Blocks.KIND_SHEET);
        sheetOpen = i;
        for (int k = 0; k < toolMarks.length; k++) toolMarks[k].setBackgroundColor(k == i ? Color.BLACK : Color.WHITE);
        sheetBox.removeAllViews();
        if (i < 0) { sheetBox.setVisibility(View.GONE); return; }
        switch (i) {
        case 0: sheetToc(-1); break;
        case 1: sheetFont(); break;
        case 2: sheetLayout(); break;
        case 3: sheetDisplay(); break;
        case 4: sheetMode(); break;
        default: sheetSystem(); break;
        }
        sheetBox.setVisibility(View.VISIBLE);
    }

    private void sheetHead(String en, String zh) {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.addView(Blocks.titled(this, en, zh, 16, true), Blocks.weight(1));
        h.setPadding(0, 0, 0, dp(6));
        sheetBox.addView(h);
    }

    private void sheetRow(String zh, String en, View control) {
        LinearLayout r = Blocks.row(this, zh, en, control);
        r.setPadding(0, dp(4), 0, dp(4));
        r.setMinimumHeight(dp(52));
        sheetBox.addView(r, Blocks.match());
    }

    /** Contents / bookmarks: 6 per page, paged with the pager; tap the page number in its middle to enter an entry number. pg = -1: go to the chapter being read. */
    private int tocPage, tocSeg;
    private void sheetToc(int pg) {
        sheetBox.removeAllViews();
        tocPage = pg;
        final List<String> bms = bookmarks();
        boolean hasToc = !isPdf && toc.size() > 1;
        if (!hasToc) tocSeg = 1;
        sheetHead("Contents", hasToc ? L.s("Contents", "目录") : L.s("Bookmarks", "书签"));
        if (hasToc && !bms.isEmpty()) sheetBox.addView(new Blocks.SegBar(this, new String[] { L.s("Contents (" + toc.size() + ")", "目录（" + toc.size() + "）"), L.s("Bookmarks (" + bms.size() + ")", "书签（" + bms.size() + "）") }, tocSeg,
            new Blocks.SegBar.Listener() { @Override public void onPick(int k) { tocSeg = k; sheetToc(-1); } }), Blocks.match());
        final List<String> names = new ArrayList<String>();
        final List<Integer> targets = new ArrayList<Integer>();
        int highlight = -1;
        if (tocSeg == 0 && hasToc) {
            highlight = curToc();
            for (int c = 0; c < toc.size(); c++) { names.add(tocLabel(c)); targets.add(-1 - c); }   // Negative = contents entry index (works before pagination finishes)
        } else {
            int total = isPdf ? pdfPages : pages.size();
            for (String k : bms) { int p = bookmarkPage(k); if (p < 0) continue; names.add(L.s("Page " + (p + 1), "第 " + (p + 1) + " 页") + " · " + ((p + 1) * 100 / Math.max(1, total)) + "%"); targets.add(p); }
        }
        final int per = 6, pages0 = Math.max(1, (names.size() + per - 1) / per);
        if (pg < 0) tocPage = highlight >= 0 ? highlight / per : 0;   // On open, go to the chapter being read (paging back to page 1 used to be pulled back here too)
        tocPage = Math.max(0, Math.min(pages0 - 1, tocPage));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackground(Blocks.plain(this));
        for (int n = tocPage * per; n < Math.min(names.size(), tocPage * per + per); n++) {
            final int to = targets.get(n);
            TextView t = Ui.text(this, names.get(n), 15, n == highlight);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(dp(10), 0, dp(10), 0);
            t.setGravity(Gravity.CENTER_VERTICAL);
            if (n == highlight) { t.setBackgroundColor(Color.BLACK); t.setTextColor(Color.WHITE); }
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (to < 0) gotoToc(-1 - to); else jump(to); } });
            Blocks.fast(t);
            if (list.getChildCount() > 0) list.addView(Blocks.hair(this));
            list.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));
        }
        if (names.isEmpty()) { TextView t = Ui.text(this, L.s("This book has no contents and no bookmarks yet.", "这本书没有目录，也还没有书签。"), 15, false); t.setPadding(dp(10), dp(14), dp(10), dp(14)); list.addView(t); }
        sheetBox.addView(list, Blocks.gap(this, 6));
        if (pages0 > 1) {
            Blocks.Pager pager = new Blocks.Pager(this, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { sheetToc(Math.max(0, tocPage + dir)); } });
            pager.set(tocPage + 1, pages0);
            if (tocSeg == 0 && hasToc) pager.onMidTap(new View.OnClickListener() { @Override public void onClick(View v) {
                tocNumberInput(new OnTocNumber() { @Override public void go(int n) { sheetToc(n / per); } });
            } });
            sheetBox.addView(pager, Blocks.gap(this, 6));
        }
        // Go to: percent stepper (5% per step); tap the value to enter a page number
        final int total = isPdf ? pdfPages : pages.size();
        if (total > 1) {
            final String[] pct = new String[21];
            for (int i = 0; i <= 20; i++) pct[i] = (i * 5) + "%";
            final int curPct = Math.min(100, page * 100 / Math.max(1, total - 1));
            Blocks.Stepper js = new Blocks.Stepper(this, pct, Math.round(curPct / 5f), new Blocks.Stepper.Listener() {
                @Override public void onStep(int i) { jump(Math.min(total - 1, (total - 1) * i * 5 / 100)); } });
            js.onValueTap(new View.OnClickListener() { @Override public void onClick(View v) { pageInput(total); } });
            sheetRow(L.s("Go to · page " + (page + 1) + " / " + total, "跳到 · 第 " + (page + 1) + " / " + total + " 页"), "Go to (tap value: page)", js);
        }
    }

    /** Enter a page number and jump to it. */
    private void pageInput(final int total) {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        in.setSingleLine(true);
        in.setTextSize(22);
        in.setBackground(Blocks.plain(this));
        in.setPadding(dp(12), dp(10), dp(12), dp(10));
        in.setText(String.valueOf(page + 1));
        new VeraDialog.Builder(this).title(L.s("Go to page", "跳到第几页")).message("1 – " + total).view(in).negative(L.s("Cancel", "取消"), null)
            .positive(L.s("Go", "跳过去"), new Runnable() { @Override public void run() {
                try { jump(Integer.parseInt(in.getText().toString().trim()) - 1); } catch (Throwable ignored) { }
            } }).show();
    }

    /** Font: font family (tap the name for a picker with 6 per page), font size. */
    private void sheetFont() {
        sheetHead("Font", L.s("Font", "字体"));
        final List<Books.Font> fonts = Books.fonts();
        String[] names = new String[fonts.size()];
        int cur = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = fonts.get(i).name;
            Books.Font f = fonts.get(i);
            if ((f.path == null && fontPath == null) || (f.path != null && f.path.equals(fontPath))) cur = i;
        }
        Blocks.Stepper fs = new Blocks.Stepper(this, names, cur, new Blocks.Stepper.Listener() { @Override public void onStep(int i) {
            fontPath = fonts.get(i).path; fontName = fonts.get(i).name; saveStyle(); rebuildKeepPosition(); } }).wrap();
        fs.onValueTap(new View.OnClickListener() { @Override public void onClick(View v) { fontPicker(0); } });
        sheetRow(L.s("Font family", "字体"), "Font family", fs);
        final String[] sizes = new String[14];
        for (int i = 0; i < sizes.length; i++) sizes[i] = String.valueOf(14 + i * 2);
        sheetRow(L.s("Font size", "字号"), "Font size", new Blocks.Stepper(this, sizes, Math.max(0, Math.min(13, (textSize - 14) / 2)), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setTextSize(14 + i * 2); } }));
        TextView imp = Ui.text(this, L.s("Import fonts: put .ttf / .otf files in the Fonts folder on internal storage (or upload them via the Transfer web page) and they appear here.",
            "导入字体：把 .ttf / .otf 放进内部存储的 Fonts 文件夹（或用传书网页上传），这里就会多出来。"), 12, false);
        imp.setPadding(0, dp(6), 0, 0);
        sheetBox.addView(imp, Blocks.match());
    }

    private void fontPicker(final int pg) {
        sheetBox.removeAllViews();
        sheetHead("Quick select", L.s("Choose font", "选择字体"));
        final List<Books.Font> fonts = Books.fonts();
        final int per = 6, pages0 = Math.max(1, (fonts.size() + per - 1) / per);
        final int p = Math.max(0, Math.min(pages0 - 1, pg));
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = p * per; i < Math.min(fonts.size(), p * per + per); i++) {
            final Books.Font f = fonts.get(i);
            boolean on = (f.path == null && fontPath == null) || (f.path != null && f.path.equals(fontPath));
            TextView t = Blocks.button(this, f.name, on, new View.OnClickListener() { @Override public void onClick(View v) {
                fontPath = f.path; fontName = f.name; saveStyle(); rebuildKeepPosition(); openSheet(1); } });
            LinearLayout.LayoutParams lp = Blocks.match(); lp.topMargin = dp(4);
            list.addView(t, lp);
        }
        sheetBox.addView(list);
        Blocks.Pager pager = new Blocks.Pager(this, new Blocks.Pager.Listener() { @Override public void onPage(int dir) { fontPicker(p + dir); } });
        pager.set(p + 1, pages0);
        sheetBox.addView(pager, Blocks.gap(this, 8));
    }

    private static final float[] LINE_V = { 1.0f, 1.1f, 1.2f, 1.3f, 1.35f, 1.4f, 1.5f, 1.6f, 1.7f, 1.8f, 2.0f };
    private static final float[] PARA_V = { 0f, 0.25f, 0.5f, 0.75f, 1.0f, 1.5f };
    private static final int[] MARGIN_V = { 8, 12, 16, 20, 24, 30, 36, 44, 56 };

    private static String[] labels(float[] v, String unit) { String[] o = new String[v.length]; for (int i = 0; i < v.length; i++) o[i] = (v[i] == 0 ? L.s("None", "无") : String.format(Locale.US, "%.2f", v[i]).replaceAll("0+$", "").replaceAll("\\.$", "") + unit); return o; }
    private static int nearest(float[] v, float x) { int b = 0; for (int i = 0; i < v.length; i++) if (Math.abs(v[i] - x) < Math.abs(v[b] - x)) b = i; return b; }

    /** Layout: line spacing, paragraph spacing, side margins, first-line indent, alignment. Each change repaginates the whole book by char offset, staying on the same text. */
    private void sheetLayout() {
        sheetHead("Layout", L.s("Layout", "排版"));
        // Three common presets, one tap (line spacing + paragraph spacing + margins together)
        final float[][] preset = { { 1.2f, 0f, 16 }, { 1.4f, 0.25f, 24 }, { 1.7f, 0.5f, 30 } };
        int ps = -1;
        for (int i = 0; i < 3; i++) if (Math.abs(lineSpacing - preset[i][0]) < 0.01f && Math.abs(paraSpacing - preset[i][1]) < 0.01f && marginDp == (int) preset[i][2]) ps = i;
        sheetBox.addView(new Blocks.SegBar(this, L.a(new String[] { "Tight", "Normal", "Loose" }, new String[] { "紧凑", "标准", "宽松" }), ps, new Blocks.SegBar.Listener() { @Override public void onPick(int i) {
            lineSpacing = preset[i][0]; paraSpacing = preset[i][1]; marginDp = (int) preset[i][2];
            saveStyle(); if (footView != null) footView.setPadding(dp(marginDp), 0, dp(marginDp), dp(6)); rebuildKeepPosition(); openSheet(2);
        } }), Blocks.gap(this, 2));
        String[] lineL = new String[LINE_V.length];
        for (int i = 0; i < lineL.length; i++) lineL[i] = String.format(Locale.US, "%.2f", LINE_V[i]).replaceAll("0$", "") + L.s("×", " 倍");
        sheetRow(L.s("Line spacing", "行距"), "Line height", new Blocks.Stepper(this, lineL, nearest(LINE_V, lineSpacing), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { lineSpacing = LINE_V[i]; saveStyle(); rebuildKeepPosition(); } }));
        sheetRow(L.s("Paragraph spacing", "段距"), "Paragraph spacing", new Blocks.Stepper(this, labels(PARA_V, L.s(" lines", " 行")), nearest(PARA_V, paraSpacing), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { paraSpacing = PARA_V[i]; saveStyle(); rebuildKeepPosition(); } }));
        String[] mL = new String[MARGIN_V.length];
        int mi = 0;
        for (int i = 0; i < mL.length; i++) { mL[i] = MARGIN_V[i] + " dp"; if (Math.abs(MARGIN_V[i] - marginDp) < Math.abs(MARGIN_V[mi] - marginDp)) mi = i; }
        sheetRow(L.s("Margins", "左右边距"), "Margin", new Blocks.Stepper(this, mL, mi, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { marginDp = MARGIN_V[i]; saveStyle(); if (footView != null) footView.setPadding(dp(marginDp), 0, dp(marginDp), dp(6)); rebuildKeepPosition(); } }));
        sheetRow(L.s("First-line indent", "首行缩进"), "First-line indent", new Blocks.Stepper(this, L.a(new String[] { "None", "1 char", "2 chars" }, new String[] { "无", "1 字", "2 字" }), Math.max(0, Math.min(2, indent)), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { indent = i; saveStyle(); rebuildKeepPosition(); } }));
        sheetRow(L.s("Alignment", "对齐"), "Alignment", new Blocks.Stepper(this, L.a(new String[] { "Left", "Center", "Justify" }, new String[] { "左对齐", "居中", "两端对齐" }), Math.max(0, Math.min(2, align)), new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { align = i; saveStyle(); rebuildKeepPosition(); } }).wrap());
    }

    /** Display: refresh mode (host KFB_SMOOTH, system-wide), full refresh interval (KFB_FLASH), minimal mode (no footer). */
    private void sheetDisplay() {
        sheetHead("Display", L.s("Display", "显示"));
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        LinearLayout sm = new LinearLayout(this);
        sm.setOrientation(LinearLayout.VERTICAL);
        sm.setPadding(0, dp(4), 0, dp(6));
        sm.addView(Blocks.titled(this, "Refresh mode", L.s("Refresh mode (global)", "刷新档位（全局）"), 16, true));
        sm.addView(new Blocks.SegBar(this, BlocksSettings.SMOOTH_L, Math.max(0, Math.min(3, HostLink.num(cfg, "KFB_SMOOTH", 0))), new Blocks.SegBar.Listener() {
            @Override public void onPick(int i) { HostLink.settings("KFB_SMOOTH=" + i + "\n"); } }), Blocks.gap(this, 4));
        sheetBox.addView(sm, Blocks.match());
        int fi = 4;
        for (int i = 0; i < BlocksSettings.FLASH_V.length; i++) if (BlocksSettings.FLASH_V[i].equals(cfg.get("KFB_FLASH"))) fi = i;
        sheetRow(L.s("Full refresh", "全刷周期"), "Full refresh", new Blocks.Stepper(this, BlocksSettings.FLASH_L, fi, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { HostLink.settings("KFB_FLASH=" + BlocksSettings.FLASH_V[i] + "\n"); } }));
        sheetRow(L.s("Minimal mode", "极简全屏"), "Minimal mode", new Blocks.Switch(this, minimal, new Icons.Toggle.Listener() { @Override public void onToggle(boolean on) {
            minimal = on; saveStyle(); if (footView != null) footView.setVisibility(on ? View.INVISIBLE : View.VISIBLE); } }));
        sheetRow(L.s("Background", "阅读背景"), "Background", new Blocks.Stepper(this, BG_L, bgMode, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { setBg(i); } }));
        if (bgMode == 3) sheetRow(L.s("Background image", "背景图片"), "Image", Blocks.button(this, L.s("Change", "换一张"), false, new View.OnClickListener() {
            @Override public void onClick(View v) { pickBgImage(); } }));
    }

    /** Mode: invert, page animation, tap zones. */
    private void sheetMode() {
        sheetHead("Mode", L.s("Mode", "模式"));
        java.util.Map<String, String> cfg = HostLink.kv(HostLink.KFB + "settings");
        sheetRow(L.s("Invert (night)", "反色（夜间）"), "Invert", new Blocks.Switch(this, "1".equals(cfg.get("KFB_INVERT")), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { HostLink.settings("KFB_INVERT=" + (on ? 1 : 0) + "\n"); } }));
        final String anim = cfg.get("KFB_ANIM_MODE");
        sheetRow(L.s("Page animation", "翻页动画"), "Page animation", new Blocks.Switch(this, anim == null || !"0".equals(anim), new Icons.Toggle.Listener() {
            @Override public void onToggle(boolean on) { HostLink.settings("KFB_ANIM_MODE=" + (on ? 1 : 0) + "\n"); } }));
        sheetRow(L.s("Tap zones", "点按翻页"), "Tap zones", new Blocks.Stepper(this, TAP_SHOW, tapMode, new Blocks.Stepper.Listener() {
            @Override public void onStep(int i) { tapMode = i; saveStyle(); } }).wrap());
    }

    /** System: bookmark, go to, clear ghosting, panel, back to Home, back to Kobo. */
    private void sheetSystem() {
        sheetHead("System", L.s("System", "系统"));
        String[][] b = { { bookmarkedHere() ? L.s("Remove bookmark", "去掉书签") : L.s("Add bookmark", "加书签"), L.s("Go to…", "跳转…"), L.s("Full refresh", "整屏刷新") },
            { L.s("Panel", "下拉面板"), L.s("Home", "回到桌面"), L.s("Back to Kobo", "回 Kobo") } };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            for (int k = 0; k < 3; k++) {
                final int id = r * 3 + k;
                TextView t = Blocks.button(this, b[r][k], false, new View.OnClickListener() { @Override public void onClick(View v) {
                    switch (id) {
                    case 0: toggleBookmark(); openSheet(5); break;
                    case 1: gotoDialog(); break;
                    case 2: HostLink.cmd("clear"); break;
                    case 3: Panel.open(ReaderActivity.this); break;
                    case 4: finish(); startActivity(new Intent(ReaderActivity.this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)); overridePendingTransition(0, 0); break;
                    default: HostLink.cmd("exit"); break;
                    }
                } });
                LinearLayout.LayoutParams lp = Blocks.weight(1);
                if (k > 0) lp.leftMargin = dp(8);
                row.addView(t, lp);
            }
            sheetBox.addView(row, Blocks.gap(this, r == 0 ? 2 : 8));
        }
    }

    private int dp(int v) { return Ui.dp(this, v); }
}
