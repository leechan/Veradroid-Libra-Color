package com.veradroid.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Settings → Device & updates → Screensaver: Kobo built-in (default) / rotate all images / use one image; images can also be imported from internal storage.
 *
 * Images come from two places: Android's /sdcard/Screensaver/ (imports and the Transfer web page put them here) and veradroid/screensaver/
 * on Kobo storage (copied over USB; Android cannot see that folder, so the host's `saver list` copies it temporarily to /dev/kfb/saver/
 * for the thumbnails here). The choice is written to /sdcard/Screensaver/.vd-saver, which the host reads each time the screensaver starts
 * (host/&#42;/boot/lib/saver.sh). Thumbnails are 3×3 per page; a page is swapped in only after all its images are decoded (one refresh);
 * pages turn with buttons or a horizontal swipe, with no scrolling or animation.
 */
public class ScreensaverActivity extends Activity {
    static final String SD_DIR = "/data/media/0/Screensaver";
    static final String SEL = SD_DIR + "/.vd-saver";
    private static final String VD_DIR = HostLink.KFB + "saver";
    private static final int COLS = 3, ROWS = 3, PER = COLS * ROWS;

    private final Handler handler = new Handler();
    private final List<Item> items = new ArrayList<Item>();
    private LinearLayout page, grid;
    private TextView modeText, foundText, pageLabel;
    /** The three places for images, matching the "put screensaver images here" .txt the host writes into the two folders. */
    static final String WHERE = L.s(
            "Images (jpg / png / webp / bmp / gif, any letter case, portrait works best) can go in any of these three places:\n"
          + "· USB to a computer: Kobo drive → veradroid → screensaver folder\n"
          + "· In Android: internal storage → Screensaver folder (\"Import from internal storage…\" below also puts them here)\n"
          + "· Transfer web page: \"Files\" → Screensaver folder → Upload\n"
          + "Come back to this page afterwards to see them (opening this page converts them to greyscale images suited to this screen). Convert HEIC phone photos to JPG first.",
            "图片（jpg / png / webp / bmp / gif，大小写都行，竖图最好）放在这三个地方都行：\n"
          + "· USB 连电脑：Kobo 盘 → veradroid → screensaver 文件夹\n"
          + "· Android 里：内部存储 → Screensaver 文件夹（下面的“从内部存储导入…”也放到这里）\n"
          + "· 传书网页：“文件” → Screensaver 文件夹 → 上传\n"
          + "放好后回到这一页就能看到（打开这一页时会把图转成适合这块屏的灰度图）。手机的 HEIC 照片请先转成 JPG。");
    private Blocks.Pager pager;
    private int pageNo;
    private String mode, file;   // current choice
    private int gen;             // bumped on page turn / reload to cancel the batch still decoding

    static final class Item {
        final String key;   // "kindle" | "sd/<name>" | "vd/<name>"
        final File f;       // thumbnail source (the Kobo built-in preview may have none)
        final String label;
        volatile String why;   // why it cannot be used (null = usable / not checked yet)
        Item(String key, File f, String label) { this.key = key; this.f = f; this.label = label; }
    }
    private volatile String urgent;   // the image just chosen: the conversion thread converts it first
    private int nSd, nVd;
    private String elsewhere = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);
        TextView title = Ui.text(this, L.s("Screensaver", "屏保"), 30, true);
        title.setPadding(0, dp(8), 0, dp(4));
        page.addView(title);
        // Only kept: random + imported images + import button (no more description text, mode buttons or pager bar)
        modeText = Ui.text(this, "", 17, false);      // kept for the old logic, not shown
        foundText = Ui.text(this, "", 15, true);      // kept for the old logic, not shown
        grid = new PagedBox(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        ((PagedBox) grid).setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turn(dir); } });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
        gp.topMargin = dp(6);
        page.addView(grid, gp);
        LinearLayout actions = new LinearLayout(this);
        actions.setPadding(0, dp(10), 0, 0);
        actions.addView(Ui.button(this, L.s("Import image", "导入图片"), 17, true, new View.OnClickListener() { @Override public void onClick(View v) { importImage(); } }), weight());
        page.addView(actions);
        if (Blocks.on(this)) Blocks.restyle(this, page, title, null, "Sleep / screensaver");
        readChoice();
        // The host copies out the images from veradroid/screensaver (wait up to 4 s; if the host is too old, only Android's images are shown)
        new File(HostLink.CTL + "saver.listed").delete();
        HostLink.cmd("saver list");
        handler.postDelayed(new Runnable() {
            int n = 0;
            boolean shown;
            @Override public void run() {
                if (isFinishing()) return;
                if (new File(HostLink.CTL + "saver.listed").exists()) { load(); return; }
                // Not copied after 4 s (many or large images): show Android's images first, reload the whole page when copying finishes (waiting up to 40 s more)
                if (++n >= 20 && !shown) { shown = true; load(); }
                if (n < 220) handler.postDelayed(this, 200);
            }
        }, 200);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        HostLink.cmd("saver done");
        super.onDestroy();
    }

    private int dp(int v) { return Ui.dp(this, v); }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1); }

    /** Screensaver image extensions: png / jpg / jpeg / webp / bmp / gif / heic… (SaverFormat.EXTS, case-insensitive; heic and the like are marked unusable with the reason). */
    private static boolean isImage(String n) { return SaverFormat.isCandidate(n); }

    private static List<File> images(String dir) {
        List<File> out = new ArrayList<File>();
        File[] l = new File(dir).listFiles();
        if (l == null) return out;
        Arrays.sort(l, new Comparator<File>() { @Override public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); } });
        for (File f : l) if (f.isFile() && isImage(f.getName()) && !f.getName().equalsIgnoreCase("default.png")) out.add(f);
        return out;
    }

    private void load() {
        items.clear();
        items.add(new Item("random", null, L.s("Random", "随机")));
        nSd = 0; nVd = 0;
        for (File f : images(SD_DIR)) { items.add(new Item("sd/" + f.getName(), f, f.getName())); nSd++; }
        // The three bundled default images are listed too (like user images, any one can be chosen directly)
        for (File f : images(VD_DIR)) {
            String nm = f.getName();
            String label;
            if (nm.startsWith("default-")) {
                String n = nm.substring(8);
                int dot = n.lastIndexOf('.');
                if (dot > 0) n = n.substring(0, dot);
                label = L.s("Default wallpaper ", "默认壁纸 ") + n;
            } else {
                label = nm + L.s(" (USB)", "（USB）");
            }
            items.add(new Item("vd/" + nm, f, label));
            nVd++;
        }
        // Images the host did not copy (too large): list them too, with the reason
        for (String[] l : tsv(new File(VD_DIR, ".skipped"))) {
            if (l.length < 2 || !isImage(l[0])) continue;
            Item it = new Item("vd/" + l[0], null, l[0] + L.s(" (USB)", "（USB）"));
            long mb = 0; try { mb = Long.parseLong(l[1]) >> 20; } catch (NumberFormatException e) { }
            it.why = L.s("Too large (", "太大（") + mb + L.s(" MB): shrink it below 32 MB and put it in veradroid/screensaver again", " MB）：请缩小到 32 MB 以内再放进 veradroid/screensaver");
            items.add(it); nVd++;
        }
        elsewhere = elsewhere();
        // The chosen image is gone (deleted / renamed): fall back to random, otherwise nothing on the page is selected
        if ("one".equals(mode) && file != null
                && (!file.startsWith("vd/") || new File(HostLink.CTL + "saver.listed").exists())) {
            boolean here = false;
            for (Item it : items) if (it.key.equals(file)) { here = true; break; }
            if (!here) { mode = "rotate"; file = null; saveChoice("rotate", null); }
        }
        // Nothing chosen yet: default to random rotation (bundled default images included), no longer a single default image
        if (mode == null) { mode = "rotate"; saveChoice("rotate", null); }
        foundText.setText(found(nSd, nVd));
        pageNo = 0;
        showMode();
        prepare();
    }

    private static List<String[]> tsv(File f) {
        List<String[]> out = new ArrayList<String[]>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new FileInputStream(f), "UTF-8"));
            try { String l; while ((l = r.readLine()) != null && out.size() < 200) if (l.length() > 0) out.add(l.split("\t")); } finally { r.close(); }
        } catch (Exception e) { }
        return out;
    }

    /** Images in the wrong place: screensaver or linkss/screensavers on the Kobo drive (counted by the host into .elsewhere), lowercase screensaver in Android, etc. */
    private String elsewhere() {
        StringBuilder b = new StringBuilder();
        for (String[] l : tsv(new File(VD_DIR, ".elsewhere"))) if (l.length >= 2) b.append(b.length() > 0 ? L.s(", ", "、") : "").append(L.s("Kobo drive ", "Kobo 盘的 ")).append(l[0]).append(L.s(" (", "（")).append(l[1]).append(L.s(")", " 张）"));
        File[] top = new File("/data/media/0").listFiles();
        if (top != null) for (File d : top) {
            String n = d.getName();
            if (!d.isDirectory() || n.equals("Screensaver") || !n.toLowerCase(java.util.Locale.ROOT).startsWith("screensaver")) continue;
            int c = images(d.getPath()).size();
            if (c > 0) b.append(b.length() > 0 ? L.s(", ", "、") : "").append(L.s("internal storage ", "内部存储的 ")).append(n).append(L.s(" (", "（")).append(c).append(L.s(")", " 张）"));
        }
        return b.length() == 0 ? "" : L.s("\nThere are also images in ", "\n另外在 ") + b + L.s(", but the screensaver does not read them there: move them to the folders above (mind the letter case: Screensaver / screensaver).",
            " 里有图片，但屏保不读那里：请移到上面说的文件夹（注意大小写：Screensaver / screensaver）。");
    }

    /**
     * Background: first quickly check whether each image is usable (header, size), then show the first page; on greyscale screens convert
     * each image to a grey PNG (SaverImage.convert, unchanged ones skipped); colour screens skip conversion and draw the original when
     * sleeping. Failed conversions are marked with the reason; if on the current page, that page is redrawn.
     */
    private volatile int prepGen;   // bumped on reload to cancel the previous check / conversion thread

    private void prepare() {
        final int myPrep = ++prepGen;
        final List<Item> its = new ArrayList<Item>(items);
        final boolean vdListed = new File(HostLink.CTL + "saver.listed").exists();
        new Thread(new Runnable() {
            @Override public void run() {
                for (Item it : its) if (it.f != null && it.why == null && !it.key.equals("random") && !it.key.equals("default") && !it.key.equals("kindle")) it.why = SaverImage.check(it.f);
                handler.post(new Runnable() { @Override public void run() { if (!isFinishing() && myPrep == prepGen) { showFound(); renderPage(); } } });
                if (myPrep != prepGen) return;
                java.util.Set<String> keys = new java.util.HashSet<String>();
                for (Item it : its) keys.add(it.key);
                SaverImage.prune(keys, vdListed);
                int[] p = SaverImage.panel(ScreensaverActivity.this);
                for (int i = 0; i < its.size() && !isFinishing() && myPrep == prepGen; i++) {
                    String u = urgent;
                    if (u != null) { urgent = null; for (Item it : its) if (it.key.equals(u)) convertOne(it, p); }
                    convertOne(its.get(i), p);
                }
                String u = urgent;
                if (u != null) { urgent = null; for (Item it : its) if (it.key.equals(u)) convertOne(it, p); }
            }
        }, "saver-convert").start();
    }

    private void convertOne(final Item it, int[] p) {
        if (it.f == null || it.why != null || it.key.equals("random") || it.key.equals("default") || it.key.equals("kindle")) return;
        final String why = SaverImage.convert(it.key, it.f, p[0], p[1]);
        if (why == null) return;
        it.why = why;
        handler.post(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                showFound();
                int idx = items.indexOf(it);
                if (idx >= pageNo * PER && idx < (pageNo + 1) * PER) renderPage();
            }
        });
    }

    private void showFound() {
        int bad = 0;
        for (Item it : items) if (it.why != null) bad++;
        foundText.setText(found(nSd, nVd) + (bad > 0 ? L.s("", "其中 ") + bad + L.s(" of them cannot be used (the reason is shown on the tile).", " 张用不了（格子上写着原因）。") : "") + elsewhere);
    }

    /** "Found N of your images": counts for each of the two folders; with none, says what to do next. */
    static String found(int nSd, int nVd) {
        if (nSd + nVd == 0) return L.s("No images imported yet: tap \"Import image\" below first.", "还没有导入图片，先点下面的“导入图片”。");
        return L.s("Found ", "找到 ") + (nSd + nVd) + L.s(" images (Android Screensaver: ", " 张图片（Android 的 Screensaver ") + nSd
            + L.s(", USB veradroid/screensaver: ", " 张，USB 的 veradroid/screensaver ") + nVd + L.s(").", " 张）。");
    }

    private void readChoice() {
        mode = null; file = null;
        java.util.Map<String, String> m = HostLink.kv(SEL);
        String md = m.get("mode");
        if ("default".equals(md) || "kindle".equals(md) || "rotate".equals(md) || "one".equals(md) || "wall".equals(md)) { mode = md; file = m.get("file"); }
        // The page now has only "Random" and the individual images; the old default / kindle / wall have no entry any more.
        // Without converting them to random, nothing would be selected on entry (which is what the user saw this time). Write it back so the host uses random too.
        if (mode == null || "default".equals(mode) || "kindle".equals(mode) || "wall".equals(mode)) {
            mode = "rotate"; file = null;
            saveChoice("rotate", null);
        }
    }

    /** Write the choice file; returns false on failure (choose uses it to tell the user; readChoice's auto-correction can ignore it). */
    private boolean saveChoice(String m, String f) {
        try {
            new File(SD_DIR).mkdirs();
            File tmp = new File(SD_DIR, ".vd-saver.tmp");
            FileWriter w = new FileWriter(tmp);
            w.write("mode=" + m + "\n" + (f != null ? "file=" + f + "\n" : ""));
            w.close();
            if (!tmp.renameTo(new File(SEL))) throw new java.io.IOException("rename");
            new File(SEL).setReadable(true, false);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void showMode() {
        String s;
        if ("default".equals(mode)) s = L.s("Current: default screensaver", "当前：默认屏保");
        else if ("one".equals(mode) && file != null) s = L.s("Current: one image only (", "当前：只用一张（") + file.substring(file.indexOf('/') + 1) + L.s(")", "）");
        else if ("rotate".equals(mode)) s = L.s("Current: imported images at random", "当前：随机显示已导入的图片");
        else if ("wall".equals(mode)) s = L.s("Current: home wallpaper", "当前：使用首页壁纸");
        else s = L.s("Current: default screensaver", "当前：默认屏保");
        modeText.setText(s);
    }

    private void choose(String m, String f) {
        if (!saveChoice(m, f)) {
            VeraToast.show(this, L.s("Could not save the choice: please check internal storage space", "没能保存选择：请检查内部存储空间"));
            return;
        }
        mode = m; file = f;
        if (f != null) urgent = f;   // when the host cannot draw the original (webp and the like) it relies on the converted one: convert it first
        showMode();
        renderPage();
    }

    private void turn(int dir) {
        int pages = Math.max(1, (items.size() + PER - 1) / PER);
        int np = Math.max(0, Math.min(pages - 1, pageNo + dir));
        if (np == pageNo) return;
        pageNo = np;
        renderPage();
    }

    private boolean selected(Item it) {
        if (it.key.equals("random")) return "rotate".equals(mode);
        if (it.key.equals("default")) return "default".equals(mode);
        if (it.key.equals("kindle")) return "kindle".equals(mode);
        return "one".equals(mode) && it.key.equals(file);
    }

    /** This page's thumbnails decode in the background and are swapped in all at once when ready (e-ink refreshes once). */
    private void renderPage() {
        final int my = ++gen;
        final int from = pageNo * PER, to = Math.min(items.size(), from + PER);
        int pages = Math.max(1, (items.size() + PER - 1) / PER);
        if (pageLabel != null) pageLabel.setText((pageNo + 1) + " / " + pages);
        if (pager != null) { pager.set(pageNo + 1, pages); pager.setVisibility(pages > 1 ? View.VISIBLE : View.GONE); }
        final int cw = Math.max(dp(80), (getResources().getDisplayMetrics().widthPixels - dp(32)) / COLS - dp(12));
        final int ch = cw * 4 / 3;
        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap[] bm = new Bitmap[to - from];
                for (int i = from; i < to && my == gen; i++) bm[i - from] = thumb(items.get(i).f, cw, ch);
                handler.post(new Runnable() { @Override public void run() { if (my == gen && !isFinishing()) fill(from, to, bm, cw, ch); } });
            }
        }, "saver-thumbs").start();
    }

    private void fill(int from, int to, Bitmap[] bm, int cw, int ch) {
        grid.removeAllViews();
        LinearLayout row = null;
        for (int i = 0; i < PER; i++) {
            if (i % COLS == 0) {
                row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_HORIZONTAL);
                grid.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            }
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            row.addView(cell, lp);
            int idx = from + i;
            if (idx >= to) continue;
            final Item it = items.get(idx);
            boolean sel = selected(it);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.WHITE);
            bg.setStroke(sel ? dp(4) : 2, Color.BLACK);
            cell.setBackground(bg);
            cell.setPadding(dp(4), dp(4), dp(4), dp(4));
            if (it.key.equals("random")) {
                // icon + text below, centred as a group
                cell.setGravity(Gravity.CENTER);
                Icons.IconView ic = new Icons.IconView(this, Icons.Kind.SHUFFLE);
                ic.setColor(Palette.PLUM);
                cell.addView(ic, new LinearLayout.LayoutParams(dp(52), dp(52)));
                TextView r = Ui.text(this, L.s("Random", "随机"), 18, true);
                r.setTextColor(Palette.PLUM);
                r.setGravity(Gravity.CENTER);
                r.setPadding(0, dp(8), 0, 0);
                cell.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else if (it.why != null) {
                TextView bad = Ui.text(this, L.s("Unusable\n", "用不了\n") + shortWhy(it.why), 15, true);
                bad.setGravity(Gravity.CENTER);
                cell.addView(bad, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            } else if (bm[i] != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(bm[i]);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                cell.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            } else {
                TextView none = Ui.text(this, it.key.equals("kindle") ? L.s("Kobo\nbuilt-in", "Kobo\n自带") : it.key.equals("default") ? L.s("Default\nscreensaver", "默认\n屏保") : L.s("No preview", "无法预览"), 18, true);
                none.setGravity(Gravity.CENTER);
                cell.addView(none, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            }
            if (!it.key.equals("random")) {   // no small "Random" caption under the random tile (it is already written in the middle)
                TextView name = Ui.text(this, (sel ? L.s("[Current] ", "[当前] ") : it.why != null ? L.s("[Unusable] ", "[用不了] ") : "") + it.label, 13, sel);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                name.setGravity(Gravity.CENTER);
                cell.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            cell.setClickable(true);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (it.why != null) {
                        new VeraDialog.Builder(ScreensaverActivity.this).title(L.s("This image cannot be used", "这张图用不了"))
                            .message(it.label + "\n\n" + it.why + L.s("\n\nSupported formats: JPG, PNG, WEBP, BMP, GIF (any letter case in the extension).", "\n\n能用的格式：JPG、PNG、WEBP、BMP、GIF（扩展名大小写都行）。"))
                            .positive(L.s("OK", "知道了"), null).show();
                        return;
                    }
                    if (it.key.equals("random")) choose("rotate", null);
                    else if (it.key.equals("default")) choose("default", null);
                    else if (it.key.equals("kindle")) choose("kindle", null);
                    else choose("one", it.key);
                }
            });
            Ui.fast(cell);
        }
    }

    /** Short reason that fits in a tile (the part before the colon). */
    static String shortWhy(String why) {
        int c = why.indexOf('：'), c2 = why.indexOf(':');
        if (c2 >= 0 && (c < 0 || c2 < c)) c = c2;
        String s = c > 0 ? why.substring(0, c) : why;
        return s.length() > 18 ? s.substring(0, 18) + "…" : s;
    }

    /** Greyscale, scaled down to the tile size; returns null for broken / too-large images. */
    static Bitmap thumb(File f, int w, int h) {
        if (f == null || !f.isFile() || f.length() > SaverImage.MAX_BYTES) return null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int s = 1;
            while (o.outWidth / (s * 2) >= w && o.outHeight / (s * 2) >= h) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bm = BitmapFactory.decodeFile(f.getPath(), o);
            return bm == null ? null : SaverImage.upright(bm, f);   // photo EXIF orientation (same as the converted screensaver image)
        } catch (Throwable t) {
            return null;
        }
    }

    /** Pick an image from internal storage (Pictures, Download, Kobo's documents…), copy it into /sdcard/Screensaver/ and set it as "use this one only". */
    private void importImage() {
        new Thread(new Runnable() {
            @Override public void run() {
                final List<File> all = Theme.findImages();
                final List<File> imgs = new ArrayList<File>();
                for (File f : all) if (!f.getParent().equals(SD_DIR) && isImage(f.getName())) imgs.add(f);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (imgs.isEmpty()) {
                            new VeraDialog.Builder(ScreensaverActivity.this).title(L.s("Import screensaver image", "导入屏保图片"))
                                .message(L.s("No jpg / png / webp / bmp / gif images found. Upload them to internal storage with the Transfer web page, or put them in Kobo's veradroid/screensaver folder over USB.",
                                    "没有找到 jpg / png / webp / bmp / gif 图片。用传书网页上传到内部存储，或用 USB 把图片放进 Kobo 的 veradroid/screensaver 文件夹。"))
                                .positive(L.s("OK", "知道了"), null).show();
                            return;
                        }
                        String[] names = new String[imgs.size()];
                        for (int i = 0; i < names.length; i++) names[i] = imgs.get(i).getName() + "\n" + Theme.placeLabel(imgs.get(i)) + " · " + Math.max(1, imgs.get(i).length() / 1024) + " KB";
                        new VeraDialog.Builder(ScreensaverActivity.this).title(L.s("Import screensaver image", "导入屏保图片")).items(names, new VeraDialog.OnPick() {
                            @Override public void onPick(int which) { copyIn(imgs.get(which)); }
                        }).negative(L.s("Cancel", "取消"), null).show();
                    }
                });
            }
        }, "saver-find").start();
    }

    /**
     * Copy into Android's Screensaver folder, then set it as the screensaver. The copy runs on a background thread: the image may be a
     * PNG of several MB and the source may be on Kobo's library (FUSE); copying on the main thread used to freeze for seconds after the
     * tap (no touch response for 5 s means ANR). After copying, select it and refresh the list on the main thread.
     */
    private void copyIn(final File src) {
        VeraToast.show(this, L.s("Importing…", "正在导入…"));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null, nm = null;
                String bad = SaverImage.check(src);
                if (bad != null) err = bad;
                else try {
                    File dir = new File(SD_DIR);
                    dir.mkdirs();
                    nm = src.getName().replaceAll("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]", "_");
                    File dst = new File(dir, nm);
                    InputStream in = new FileInputStream(src);
                    OutputStream out = new FileOutputStream(dst);
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    } finally { in.close(); out.close(); }
                    dst.setReadable(true, false);
                    int[] pn = SaverImage.panel(ScreensaverActivity.this);
                    String why = SaverImage.convert("sd/" + nm, dst, pn[0], pn[1]);
                    if (why != null) { dst.delete(); err = why; }
                } catch (Exception e) { err = String.valueOf(e.getMessage()); }
                final String e = err, name = nm;
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (e != null) { VeraToast.show(ScreensaverActivity.this, L.s("Import failed: ", "导入失败：") + e); return; }
                        choose("one", "sd/" + name);
                        load();
                        for (int i = 0; i < items.size(); i++) if (items.get(i).key.equals("sd/" + name)) { pageNo = i / PER; renderPage(); break; }
                        VeraToast.show(ScreensaverActivity.this, L.s("Imported and set as screensaver", "已导入并设为屏保"));
                    }
                });
            }
        }, "saver-import").start();
    }
}
