package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Shared widgets of the "blocks" UI style: square black-framed cards, white-on-black group header bars, an optional
 * small English caption above each title, the "‹ value ›" stepper (instead of sliders), a block level bar, the
 * "‹ 1/4 ›" pager and the four-tab bottom navigation.
 *
 * E-ink rules are the same as the classic style: no animation, no pressed highlight (taps fire on finger-up, see
 * {@link Ui#fast}), pure black and white, and changing a value redraws only that widget. All sizes are in dp, so the
 * four screens (1072/1236/1264/1272 wide) and landscape share the same proportions.
 */
final class Blocks {
    private Blocks() { }

    static final String STYLE_KEY = "ui_style", CAPS_KEY = "ui_caps";

    /**
     * The colour launcher is the only style now: the local-library cards and the old
     * black-and-white tabs were removed with the built-in reader.
     */
    static String style(Context c) { return "color"; }
    static boolean on(Context c) { return true; }
    static boolean color(Context c) { return true; }


    /** Small English captions (the line above each title). On by default, can be turned off in Settings; the colour style hides them by default (cleaner). */
    static boolean caps(Context c) {
        try { return Store.prefs(c, "home").getBoolean(CAPS_KEY, !color(c)); } catch (Throwable t) { return !color(c); }
    }

    static int dp(Context c, int v) { return Ui.dp(c, v); }

    // ------------------------------------------------------------------ e-ink animation (Settings → Display & refresh → Animation: off / simple / full)

    static final String ANIM_KEY = "ui_anim";
    static final String[] ANIM_L = L.a(new String[] { "Off", "Simple", "Full" }, new String[] { "关", "简洁", "完整" });
    /** 0 off, 1 simple (default: two or three hardware wipe steps for page / settings changes), 2 full (adds press inversion and a frame flash when a card is added). */
    static int anim(Context c) {
        try { return Math.max(0, Math.min(2, Store.prefs(c, "home").getInt(ANIM_KEY, 1))); } catch (Throwable t) { return 1; }
    }

    static final int DIR_DOWN = 0, DIR_UP = 1, DIR_LEFT = 2, DIR_RIGHT = 3;
    static final int KIND_PAGE = 0, KIND_SHEET = 1, KIND_LIST = 2;

    /**
     * The next screen change uses the EPD controller's hardware wipe (MTK swipe, the display bridge's one-shot SWIPE
     * command): only a few steps, not a continuous animation; the middle frames are the controller's own fast updates
     * and the last frame is REAGL (GLR16), no flash and no ghosting. i.MX models lack this; the bridge just refreshes normally.
     */
    /** A full panel refresh after switching launcher pages: colour partial updates leave ghosting. */
    static void tabRefresh(Context c) {
        if (color(c)) HostLink.epd("COLORFULL");
    }

    static void swipe(Context c, int dir, int kind) {
        if (color(c)) return;   // colour refreshes ignore the swipe and the gray pre-pass only costs time
        int lv = anim(c);
        if (lv == 0) return;
        int steps = kind == KIND_LIST ? lv : lv + 1;   // simple: 1 step for list pages, 2 for page / sheet changes; full: 2 / 3 steps
        HostLink.epd("SWIPE " + dir + " " + steps);
    }

    /**
     * Like {@link Ui#fast}, fires on finger-up. With animation set to "full", the block is inverted while pressed (a quick
     * small DU update on e-ink) and restored on release, like Kobo's native press feedback. Other levels draw no pressed
     * state (one refresh fewer).
     */
    static void fast(final View v) {
        final int slop = android.view.ViewConfiguration.get(v.getContext()).getScaledTouchSlop();
        v.setOnTouchListener(new View.OnTouchListener() {
            private boolean armed, inverted;
            private void invert(View view, boolean on) {
                if (on == inverted) return;
                inverted = on;
                if (on) {
                    Paint p = new Paint();
                    p.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[] { -1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0 }));
                    view.setLayerType(View.LAYER_TYPE_SOFTWARE, p);
                } else view.setLayerType(View.LAYER_TYPE_NONE, null);
            }
            @Override public boolean onTouch(View view, MotionEvent e) {
                if (view.isLongClickable() || !view.isEnabled()) return false;
                switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    armed = true;
                    Perf.touch(e);
                    if (anim(view.getContext()) == 2) invert(view, true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (e.getX() < -slop || e.getY() < -slop || e.getX() > view.getWidth() + slop || e.getY() > view.getHeight() + slop) { armed = false; invert(view, false); }
                    return true;
                case MotionEvent.ACTION_UP:
                    invert(view, false);
                    if (armed) { armed = false; Ui.clickAfterDispatch(view); }
                    return true;
                default:
                    armed = false;
                    invert(view, false);
                    return true;
                }
            }
        });
    }

    /** Square black frame (rounded edges dither into gray dots on e-ink, so the blocks style uses square corners only). */
    static GradientDrawable box(Context c, int strokePx, boolean filled) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(filled ? Color.BLACK : Color.WHITE);
        if (strokePx > 0) g.setStroke(strokePx, Color.BLACK);
        return g;
    }

    /** Frame stroke width: a little thicker on denser screens (3 px on the PW6). */
    static int stroke(Context c) { return Math.max(2, Math.round(c.getResources().getDisplayMetrics().density * 1.5f)); }
    /** Hard shadow width: an extra solid black edge on the right and bottom, so the block looks "pressed" onto the paper. */
    static int shade(Context c) { return color(c) ? 0 : Math.max(3, dp(c, 3)); }

    /**
     * Main frame of the blocks style: square black frame + solid shadow at the bottom right (not a gray gradient; pure
     * black on e-ink), with an optional inner frame (double line). The frame is drawn in [0, w-shadow) × [0, h-shadow) and
     * the shadow on the right and bottom; content views must leave the shadow width free on those sides (see {@link #framePad}).
     */
    static final class Frame extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        private final int st, sh, inner, radius;
        private final boolean filled, colored;
        private final Context ctx;
        Frame(Context c, boolean shadow, boolean dbl, boolean filled) {
            ctx = c;
            st = stroke(c);
            sh = shadow ? shade(c) : 0;
            colored = color(c);
            radius = colored ? dp(c, 18) : 0;
            inner = (!colored && dbl) ? dp(c, 4) : 0;
            this.filled = filled;
            p.setAntiAlias(colored);
        }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            if (colored) {
                float rr = radius;
                if (filled) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Palette.TEAL);
                    c.drawRoundRect(new android.graphics.RectF(b.left, b.top, b.right, b.bottom), rr, rr, p);
                } else {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Palette.PAPER);
                    c.drawRoundRect(new android.graphics.RectF(b.left, b.top, b.right, b.bottom), rr, rr, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Math.max(2, dp(ctx, 1)));
                    p.setColor(Palette.INK);
                    c.drawRoundRect(new android.graphics.RectF(b.left + 1, b.top + 1, b.right - 1, b.bottom - 1), rr, rr, p);
                }
                return;
            }
            int l = b.left, t = b.top, r = b.right - sh, bt = b.bottom - sh;
            p.setColor(Color.BLACK);
            p.setStyle(Paint.Style.FILL);
            if (sh > 0) { c.drawRect(l + sh, bt, b.right, b.bottom, p); c.drawRect(r, t + sh, b.right, bt, p); }
            if (filled) c.drawRect(l, t, r, bt, p);
            else {
                fillWhite(c, l, t, r, bt, p); p.setColor(Color.BLACK);
                c.drawRect(l, t, r, t + st, p); c.drawRect(l, bt - st, r, bt, p);
                c.drawRect(l, t, l + st, bt, p); c.drawRect(r - st, t, r, bt, p);
                if (inner > 0) {
                    int i = inner, w1 = Math.max(1, st / 2);
                    c.drawRect(l + i, t + i, r - i, t + i + w1, p); c.drawRect(l + i, bt - i - w1, r - i, bt - i, p);
                    c.drawRect(l + i, t + i, l + i + w1, bt - i, p); c.drawRect(r - i - w1, t + i, r - i, bt - i, p);
                }
            }
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /**
     * How solid the white inside cards is when the home page has a wallpaper (255 = solid white; the wallpaper only shows
     * between cards). Only the home page draws over the wallpaper; other pages sit on white paper where translucent and
     * solid white look the same, so one global value is enough (set by HomeActivity.blocksWall).
     */
    static volatile int veil = 255;
    static final String WALLCARD_KEY = "blk_wallcard";
    static final String[] WALLCARD_L = L.a(new String[] { "Solid white cards", "Translucent", "See-through" }, new String[] { "实心白卡片", "半透明", "通透" });
    /**
     * Translucency does not use translucent white (the e-ink "contrast" setting pushes light gray to white, so it would
     * look solid) but a "screen": 12 (translucent) / 8 (see-through) of every 4×4 pixels are painted white and the rest show
     * the wallpaper. Value = number of white pixels, 16 = solid.
     */
    private static final int[] WALLCARD_A = { 16, 12, 8 };
    static int wallCardAlpha(Context c) {
        int m = 0;
        try { m = Store.prefs(c, "home").getInt(WALLCARD_KEY, 0); } catch (Throwable ignored) { }
        return WALLCARD_A[m < 0 || m >= WALLCARD_A.length ? 0 : m] >= 16 ? 255 : WALLCARD_A[m];
    }
    private static final android.util.SparseArray<android.graphics.BitmapShader> SCREENS = new android.util.SparseArray<android.graphics.BitmapShader>();
    /** Fill white according to veil: 255 = solid; otherwise the "screen" dot pattern. */
    static void fillWhite(Canvas c, int l, int t, int r, int b, Paint p) {
        int v = veil;
        p.setColor(Color.WHITE);
        if (v >= 16) { c.drawRect(l, t, r, b, p); return; }
        android.graphics.BitmapShader sh = SCREENS.get(v);
        if (sh == null) {
            byte[] px = new byte[16];
            for (int i = 0; i < 16; i++) px[i] = (byte) (Theme.BAYER[i] < v ? 255 : 0);
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ALPHA_8);
            bm.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(px));
            sh = new android.graphics.BitmapShader(bm, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT);
            SCREENS.put(v, sh);
        }
        p.setShader(sh);
        c.drawRect(l, t, r, b, p);
        p.setShader(null);
    }

    /** A frameless white background following {@link #veil} (for the home title row over the wallpaper). */
    static final class Veil extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint();
        @Override public void draw(Canvas c) { android.graphics.Rect r = getBounds(); fillWhite(c, r.left, r.top, r.right, r.bottom, p); }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static Frame frame(Context c) { return new Frame(c, true, false, false); }
    static Frame frameDouble(Context c) { return new Frame(c, true, true, false); }
    static Frame plain(Context c) { return new Frame(c, false, false, false); }
    static Frame plainFilled(Context c) { return new Frame(c, false, false, true); }

    /** Padding for a shadowed frame: pad on all sides, plus the shadow width on the right and bottom. */
    static void framePad(View v, int padDp) {
        Context c = v.getContext();
        int p = dp(c, padDp), s = shade(c);
        v.setPadding(p, p, p + s, p + s);
    }

    /** Small uppercase English caption (returns a GONE view when captions are off, so callers need not check). */
    static TextView cap(Context c, String en) {
        TextView t = Ui.text(c, en == null ? "" : en.toUpperCase(Locale.US), 10, true);
        t.setLetterSpacing(0.08f);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (color(c)) t.setTextColor(Palette.TEAL);
        if (en == null || !caps(c)) t.setVisibility(View.GONE);
        return t;
    }

    /** In the English UI the title is often the same words as the English caption: don't show them twice. */
    static boolean sameText(String en, String title) {
        return en != null && title != null && en.trim().equalsIgnoreCase(title.trim());
    }

    /** English caption + title, stacked in two lines. */
    static LinearLayout titled(Context c, String en, String zh, float sp, boolean bold) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(cap(c, sameText(en, zh) ? null : en));
        TextView t = Ui.text(c, zh, sp, bold);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        l.addView(t);
        return l;
    }

    /** Group header bar, white on black. */
    static TextView header(Context c, String zh) {
        TextView t = Ui.text(c, zh, 15, true);
        if (color(c)) {
            t.setTextColor(Palette.INK);
            GradientDrawable bar = new GradientDrawable();
            bar.setColor(Palette.TEAL);
            bar.setCornerRadius(dp(c, 2));
            bar.setSize(dp(c, 4), dp(c, 14));
            t.setCompoundDrawables(bar, null, null, null);
            t.setCompoundDrawablePadding(dp(c, 8));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(0, dp(c, 8), 0, dp(c, 6));
        } else {
            t.setTextColor(Color.WHITE);
            t.setBackgroundColor(Color.BLACK);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(c, 5), 0, dp(c, 5));
        }
        return t;
    }

    /** Vertical card: 2 px square black frame. */
    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(frame(c));
        framePad(l, 12);
        return l;
    }

    /**
     * Empty / loading state: a centred framed icon, a bold title line and a hint line; loading adds a block progress bar
     * (static, not animated). Used instead of a lone line of hint text.
     */
    static LinearLayout empty(Context c, Icons.Kind icon, String title, String hint, boolean loading) {
        return empty(c, icon, 30, title, hint, loading);
    }

    /** Variant with adjustable icon size (frame and icon scale together). */
    static LinearLayout empty(Context c, Icons.Kind icon, int iconDp, String title, String hint, boolean loading) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(c, 20), dp(c, 28), dp(c, 20), dp(c, 28));
        FrameLayout ib = new FrameLayout(c);
        ib.setBackground(frame(c));
        ib.setPadding(0, 0, shade(c), shade(c));
        Icons.IconView eiv = new Icons.IconView(c, icon);
        if (color(c)) eiv.setColor(Palette.TEAL);
        ib.addView(eiv, new FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp), Gravity.CENTER));
        int box = iconDp * 2;
        l.addView(ib, lp(dp(c, box) + shade(c), dp(c, box) + shade(c)));
        TextView t = Ui.text(c, title, 17, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(c, 12), 0, dp(c, 4));
        l.addView(t, match());
        if (hint != null && hint.length() > 0) {
            TextView h = Ui.text(c, hint, 13, false);
            h.setGravity(Gravity.CENTER);
            l.addView(h, match());
        }
        if (loading) {
            BlockBar b = new BlockBar(c, 8);
            b.noPercent();
            b.setValue(3);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(c, 200), ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(c, 12);
            l.addView(b, bp);
        }
        return l;
    }

    /** Small white-on-black label ("Continue reading"). */
    static TextView chip(Context c, String s) {
        TextView t = Ui.text(c, s, 13, true);
        t.setTextColor(Color.WHITE);
        if (color(c)) {
            t.setBackground(Palette.pill(c, Palette.blend(Palette.TEAL, Palette.INK, 0.18f)));
            t.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 4));
        } else {
            t.setBackgroundColor(Color.BLACK);
            t.setPadding(dp(c, 10), dp(c, 2), dp(c, 10), dp(c, 2));
        }
        t.setGravity(Gravity.CENTER);
        return t;
    }

    /** File type badge: TXT / EPUB / JPG in a thin frame. */
    static TextView badge(Context c, String s) {
        TextView t = Ui.text(c, s, 9, true);
        t.setBackground(plain(c));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
        return t;
    }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    static LinearLayout.LayoutParams weight(float wt) { return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, wt); }
    static LinearLayout.LayoutParams match() { return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); }
    static LinearLayout.LayoutParams gap(Context c, int topDp) { LinearLayout.LayoutParams p = match(); p.topMargin = dp(c, topDp); return p; }

    /** Settings row: title + English caption on the left, a control on the right; a thin rule below. */
    static LinearLayout row(Context c, String zh, String en, View control) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 12), dp(c, 8), dp(c, 8), dp(c, 8));
        r.setMinimumHeight(dp(c, 60));
        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(c, zh, 17, true);
        left.addView(t);
        left.addView(cap(c, sameText(en, zh) ? null : en));
        r.addView(left, weight(1));
        if (control != null) r.addView(control);
        return r;
    }

    /** Thin rule between two rows of a vertical list. */
    static View hair(Context c) { return Ui.rule(c, 1, color(c) ? Palette.LINE : Color.BLACK); }
    static View vrule(Context c) { View v = new View(c); v.setBackgroundColor(color(c) ? Palette.LINE : Color.BLACK); return v; }

    /** Small stat tile: English caption, name, big number at the bottom right. */
    static LinearLayout tile(Context c, String en, String zh, String value) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackground(frame(c));
        t.setPadding(dp(c, 10), dp(c, 8), dp(c, 10) + shade(c), dp(c, 8) + shade(c));
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(cap(c, en));
        TextView z = Ui.text(c, zh, 13, false);
        z.setSingleLine(true);
        l.addView(z);
        t.addView(l, weight(1));
        TextView v = Ui.text(c, value, 22, true);
        v.setSingleLine(true);
        v.setTag("value");
        if (color(c)) v.setTextColor(Palette.TEAL);
        t.addView(v);
        return t;
    }

    /** Vertical stat cell: big number on top, name below (three per row on the Me page). */
    static LinearLayout stat(Context c, String value, String zh, String en) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(frame(c));
        t.setPadding(dp(c, 10), dp(c, 8), dp(c, 8) + shade(c), dp(c, 8) + shade(c));
        TextView v = Ui.text(c, value, 20, true);
        v.setSingleLine(true);
        if (color(c)) v.setTextColor(Palette.TEAL);
        t.addView(v);
        TextView z = Ui.text(c, zh, 13, false);
        z.setSingleLine(true);
        t.addView(z);
        t.addView(cap(c, en));
        return t;
    }

    /** A tappable list row: title + small hint, with a › on the right (settings categories on the Me page). */
    static LinearLayout navRow(Context c, String zh, String hint, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 12), dp(c, 10), dp(c, 8), dp(c, 10));
        r.setMinimumHeight(dp(c, 64));
        LinearLayout mid = new LinearLayout(c);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setGravity(Gravity.LEFT);
        TextView t = Ui.text(c, zh, 18, true);
        t.setGravity(Gravity.LEFT);
        mid.addView(t);
        if (hint != null) {
            TextView h = Ui.text(c, hint, 12, false);
            h.setGravity(Gravity.LEFT);
            h.setSingleLine(true);
            h.setEllipsize(TextUtils.TruncateAt.END);
            mid.addView(h);
        }
        r.addView(mid, weight(1));
        Icons.IconView chev = new Icons.IconView(c, Icons.Kind.CHEV_R);
        if (color(c)) chev.setColor(Palette.INK);   // row-end arrows are always black
        r.addView(chev, lp(dp(c, 18), dp(c, 18)));
        r.setClickable(true);
        r.setOnClickListener(l);
        Blocks.fast(r);
        return r;
    }

    /** Icon button in a square frame (the "⋯" at a page's top right, Back on settings pages). */
    static View squareButton(Context c, Icons.Kind k, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(frame(c));
        int s = dp(c, 44) + shade(c);
        f.setPadding(0, 0, shade(c), shade(c));
        Icons.IconView iv = new Icons.IconView(c, k);
        if (color(c)) iv.setColor(Palette.INK);   /* arrows match the square border */
        f.addView(iv, new FrameLayout.LayoutParams(dp(c, 24), dp(c, 24), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        f.setClickable(true);
        f.setOnClickListener(l);
        Blocks.fast(f);
        return f;
    }

    /** Text button: square black frame; filled = white on black. */
    static TextView button(Context c, String s, boolean filled, View.OnClickListener l) {
        TextView t = Ui.text(c, s, 16, true);
        t.setGravity(Gravity.CENTER);
        if (color(c)) {
            t.setTextColor(filled ? Color.WHITE : Palette.INK);
            t.setBackground(filled ? Palette.round(c, Palette.TEAL, 24) : Palette.roundStroke(c, Palette.PAPER, Palette.INK, 2, 24));
        } else {
            t.setTextColor(filled ? Color.WHITE : Color.BLACK);
            t.setBackground(filled ? plainFilled(c) : plain(c));
        }
        t.setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8));
        t.setMinHeight(dp(c, 48));
        t.setClickable(true);
        t.setOnClickListener(l);
        Blocks.fast(t);
        return t;
    }

    /** Page title area: an English caption line (may include numbers, e.g. "LIBRARY / 12 BOOKS"), a big title, and a square button on the right. */
    static LinearLayout pageHead(Context c, String en, String zh, View right) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 6));
        LinearLayout l = titled(c, en, zh, 26, true);
        h.addView(l, weight(1));
        if (right != null) h.addView(right);
        return h;
    }


    /**
     * Page header for a standalone Activity (Wi-Fi, Bluetooth, Storage, Stats…) in the blocks style: English caption + big
     * title, with extra (optional) and a Back block on the right. Same look as the settings pages under Me.
     */
    static LinearLayout activityHead(final android.app.Activity a, String en, String zh, View extra) {
        LinearLayout right = new LinearLayout(a);
        right.setGravity(Gravity.CENTER_VERTICAL);
        if (extra != null) {
            right.addView(extra);
            View sp = new View(a);
            right.addView(sp, lp(dp(a, 10), 1));
        }
        right.addView(squareButton(a, Icons.Kind.BACK, new View.OnClickListener() { @Override public void onClick(View v) { a.onBackPressed(); } }));
        LinearLayout h = pageHead(a, en, zh, right);
        h.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 8));
        return h;
    }

    /**
     * Whether the status bar shown over other apps (StatusBarService, 18dp tall, drawn over the window) appears on this page;
     * if so, content starts below it. These pages hide the status bar themselves in onResume (setSuppressed), so no inset.
     */
    static int statusInset(android.app.Activity a) {
        if (a instanceof StatsActivity || a instanceof StorageActivity || a instanceof BackupActivity || a instanceof TransferActivity || a instanceof HomeActivity) return 0;
        try { if (!Store.prefs(a, "home").getBoolean("statusbar", true)) return 0; } catch (Throwable ignored) { }
        return dp(a, 18);
    }

    /**
     * Adds a blocks page header into a root layout that already has side padding (the root padding becomes 16dp and the
     * header itself has no side padding). For Activities whose page is one vertical LinearLayout: only the header changes.
     */
    static LinearLayout headInto(android.app.Activity a, LinearLayout root, String en, String zh, View extra) {
        Ui.noOverlay(a);
        root.setPadding(dp(a, 16), statusInset(a), dp(a, 16), dp(a, 12));
        LinearLayout h = activityHead(a, en, zh, extra);
        h.setPadding(0, dp(a, 10), 0, dp(a, 8));
        root.addView(h, 0, match());
        return h;
    }

    /**
     * Content area that only turns whole pages (PageScrollView) + the "‹ 1/3 ›" pager below (takes no space with one page).
     * Pages stop at item edges (see PageScrollView.page), one screen update per turn.
     */
    static LinearLayout paged(Context c, View content) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        final PageScrollView sv = new PageScrollView(c);
        sv.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        final Context cc = c;
        final Pager pager = new Pager(c, new Pager.Listener() {
            @Override public void onPage(int dir) { swipe(cc, dir > 0 ? DIR_UP : DIR_DOWN, KIND_LIST); if (sv.page(dir)) sv.firePage(); }
        });
        LinearLayout.LayoutParams pp = match();
        pp.topMargin = dp(c, 6);
        box.addView(pager, pp);
        final Runnable label = new Runnable() { @Override public void run() {
            pager.set(sv.currentPage(), sv.pages());
            int vis = sv.pages() > 1 ? View.VISIBLE : View.GONE;
            if (pager.getVisibility() != vis) pager.setVisibility(vis);
        } };
        pager.setVisibility(View.GONE);
        sv.setOnPage(label);
        sv.getViewTreeObserver().addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() { if (sv.getHeight() > 0) label.run(); }
        });
        return box;
    }

    /**
     * Restyles an old simple page (big title, a list, a bottom row of "Back / Refresh…") for the blocks style: the title
     * becomes a blocks page header (Back block on the right), the bottom row loses "Back" and the remaining buttons get equal
     * width; a drag-scrolling ScrollView becomes whole-page turning + pager. Does nothing in the classic style. The first
     * button in actions must be "Back".
     */
    static void restyle(android.app.Activity a, LinearLayout page, TextView title, LinearLayout actions, String en) {
        if (!on(a)) return;
        String zh = String.valueOf(title.getText());
        page.removeView(title);
        headInto(a, page, en, zh, null);
        if (actions != null && actions.getChildCount() > 0) {
            actions.removeViewAt(0);
            for (int i = 0; i < actions.getChildCount(); i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                lp.leftMargin = i == 0 ? 0 : dp(a, 8);
                actions.getChildAt(i).setLayoutParams(lp);
            }
            if (actions.getChildCount() == 0) page.removeView(actions);
            else { actions.setPadding(0, dp(a, 10), 0, 0); }
        }
        for (int i = 0; i < page.getChildCount(); i++) {
            View ch = page.getChildAt(i);
            if (ch instanceof android.widget.ScrollView && !(ch instanceof PageScrollView) && ((ViewGroup) ch).getChildCount() == 1) {
                ViewGroup.LayoutParams lp = ch.getLayoutParams();
                View content = ((ViewGroup) ch).getChildAt(0);
                ((ViewGroup) ch).removeView(content);
                page.removeViewAt(i);
                page.addView(paged(a, content), i, lp);
            }
        }
    }

    /**
     * Replaces the old "‹ Title" top bar (+ the rule below it) with a blocks page header; extra is the button that was on the
     * right of the old bar (may be null; it is taken out of the bar). Does nothing in the classic style.
     */
    static void restyleTop(android.app.Activity a, LinearLayout page, View top, View rule, String en, String zh, View extra) {
        if (!on(a)) return;
        if (extra != null && extra.getParent() != null) ((ViewGroup) extra.getParent()).removeView(extra);
        page.removeView(top);
        if (rule != null) page.removeView(rule);
        headInto(a, page, en, zh, extra);
    }

    /** Moves views out of their parents into a shadowed double-line frame (the main card of the blocks style). */
    static LinearLayout boxed(Context c, View... views) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(frameDouble(c));
        int ip = dp(c, 12) + stroke(c);
        l.setPadding(ip, ip, ip + shade(c), ip + shade(c));
        for (View v : views) { if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v); l.addView(v, match()); }
        return l;
    }

    /** List subheading: a white-on-black header bar in the blocks style, bold text in the classic style. */
    static TextView sectionTitle(Context c, String s, float classicSp) {
        if (on(c)) {
            TextView h = header(c, s);
            LinearLayout.LayoutParams lp = gap(c, 12);
            lp.bottomMargin = dp(c, 4);
            h.setLayoutParams(lp);
            return h;
        }
        TextView h = Ui.text(c, s, classicSp, true);
        h.setPadding(0, dp(c, 10), 0, dp(c, 4));
        return h;
    }

    /** Rule between list rows: thin black in the blocks style, light gray in the classic style. */
    static View sep(Context c) { return on(c) ? hair(c) : Ui.rule(c, 1, Color.LTGRAY); }

    /**
     * A sheet over another page (app switcher, per-app display settings): double frame + shadow with a 16dp transparent
     * margin all round so the whole frame is visible. Returns the outer view for setContentView.
     */
    static View sheet(android.app.Activity a, LinearLayout root) { return sheet(a, root, true); }

    /** see-through = transparent outside the sheet (the app below shows, for floating-window themes); otherwise white outside (nothing is drawn below an opaque Activity, so transparent would be black). */
    static View sheet(android.app.Activity a, LinearLayout root, boolean seeThrough) {
        int ip = dp(a, 14) + stroke(a);
        root.setBackground(frameDouble(a));
        root.setPadding(ip, ip, ip + shade(a), ip + shade(a));
        a.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(seeThrough ? Color.TRANSPARENT : Color.WHITE));
        FrameLayout wrap = new FrameLayout(a);
        int m = dp(a, 16);
        wrap.setPadding(m, m, m, m);
        wrap.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /** Group box: header bar (none if title is null) + shadowed frame; add rows with {@link #addRow} (thin rules between rows). */
    static LinearLayout group(Context c, String title) {
        LinearLayout g = new LinearLayout(c);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(frame(c));
        int st = stroke(c), sh = shade(c);
        g.setPadding(st, st, st + sh, st + sh);
        if (title != null) { TextView t = header(c, title); t.setTag(GROUP_HEAD); g.addView(t); }
        return g;
    }
    private static final Object GROUP_HEAD = new Object();

    static void addRow(LinearLayout g, View row) {
        int n = g.getChildCount();
        if (n > 0 && !(n == 1 && g.getChildAt(0).getTag() == GROUP_HEAD)) g.addView(hair(g.getContext()));
        g.addView(row, match());
    }

    /** Bottom row of page buttons (Back / Refresh…): a thick black rule above, equal-width buttons. */
    static LinearLayout bottomBar(Context c) {
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 12));
        return b;
    }

    /**
     * Paged list (like the Files page): a whole number of rows per page in a double frame, pager below; swipe or tap the
     * arrows to turn, one page of rows at a time (one e-ink refresh). Row height is fixed (rowDp), so pages hold whole rows,
     * never half a row. The caller supplies the row count and each row view and calls {@link #refresh()} when data changes.
     * Shows empty (may be null) when there is no data.
     */
    static final class PagedList extends LinearLayout {
        interface Rows { int count(); View row(int i); }
        private final Rows rows;
        private final int rowH;
        private final LinearLayout list;
        private final Pager pager;
        private View empty;
        private int page, perPage;

        PagedList(Context c, int rowDp, Rows r) {
            super(c);
            rows = r;
            rowH = dp(c, rowDp);
            setOrientation(VERTICAL);
            list = new LinearLayout(c);
            list.setOrientation(VERTICAL);
            list.setBackground(frameDouble(c));
            int ip = dp(c, 4) + stroke(c);
            list.setPadding(ip, ip, ip + shade(c), ip + shade(c));
            PagedBox pbox = new PagedBox(c);
            pbox.setOrientation(VERTICAL);
            pbox.setListener(new PagedBox.Listener() { @Override public void onPage(int dir) { turn(dir); } });
            pbox.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            addView(pbox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            pager = new Pager(c, new Pager.Listener() { @Override public void onPage(int dir) { turn(dir); } });
            addView(pager, gap(c, 8));
            pbox.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int rr, int b, int ol, int ot, int or, int ob) {
                    int np = Math.max(2, (b - t - dp(getContext(), 12) - shade(getContext())) / (rowH + 1));
                    if (np != perPage && b - t > 0) { perPage = np; v.post(new Runnable() { @Override public void run() { render(); } }); }
                }
            });
        }

        void setEmpty(View v) { empty = v; }
        void refresh() { render(); }
        void toFirst() { page = 0; render(); }

        private void turn(int dir) {
            int pages = pages();
            int np = Math.max(0, Math.min(pages - 1, page + dir));
            if (np == page) return;
            swipe(getContext(), dir > 0 ? DIR_UP : DIR_DOWN, KIND_LIST);
            page = np;
            render();
        }

        private int pages() { return perPage <= 0 ? 1 : Math.max(1, (rows.count() + perPage - 1) / perPage); }

        private void render() {
            if (perPage <= 0) return;
            int n = rows.count(), pages = pages();
            if (page >= pages) page = pages - 1;
            list.removeAllViews();
            int from = page * perPage, to = Math.min(n, from + perPage);
            for (int i = from; i < to; i++) {
                if (i > from) list.addView(hair(getContext()));
                list.addView(rows.row(i), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH));
            }
            if (n == 0 && empty != null) { if (empty.getParent() != null) ((ViewGroup) empty.getParent()).removeView(empty); list.addView(empty, match()); }
            pager.set(page + 1, pages);
            int vis = pages > 1 ? View.VISIBLE : View.INVISIBLE;
            if (pager.getVisibility() != vis) pager.setVisibility(vis);
        }
    }

    /** Common list row: icon on the left (optional), bold name and a hint line in the middle, a control on the right (optional). */
    static LinearLayout listRow(Context c, Icons.Kind icon, String name, String hint, View right) {
        return listRow(c, icon, 26, name, hint, right);
    }

    /** Variant with adjustable icon size: the Wi-Fi list uses 22dp, a little smaller than the default 26dp. */
    static LinearLayout listRow(Context c, Icons.Kind icon, int iconDp, String name, String hint, View right) {
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(c, 12), dp(c, 4), dp(c, 10), dp(c, 4));
        if (icon != null) {
            Icons.IconView iv = new Icons.IconView(c, icon);
            if (color(c)) iv.setColor(Palette.TEAL);
            LinearLayout.LayoutParams ip = lp(dp(c, iconDp), dp(c, iconDp));
            ip.rightMargin = dp(c, 12);
            r.addView(iv, ip);
        }
        LinearLayout mid = new LinearLayout(c);
        mid.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(c, name, 17, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        mid.addView(t);
        if (hint != null && hint.length() > 0) {
            TextView h = Ui.text(c, hint, 12, false);
            h.setSingleLine(true);
            h.setEllipsize(TextUtils.TruncateAt.END);
            mid.addView(h);
        }
        r.addView(mid, weight(1));
        if (right != null) {
            LinearLayout.LayoutParams rp = right instanceof Icons.IconView ? lp(dp(c, 18), dp(c, 18))   // icons have no intrinsic size; without a fixed width they fill the row
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.leftMargin = dp(c, 8);
            r.addView(right, rp);
        }
        return r;
    }

    // ------------------------------------------------------------------ switch (block toggle)

    /** Framed switch: on = a solid black block on the right half, off = a small hollow block on the left. Tap to toggle; only it redraws. */
    static final class Switch extends View {
        private boolean on;
        private final Icons.Toggle.Listener l;
        private final Paint p = new Paint();
        Switch(Context c, boolean on, Icons.Toggle.Listener l) {
            super(c);
            this.on = on; this.l = l;
            setClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { Switch.this.on = !Switch.this.on; invalidate(); if (Switch.this.l != null) Switch.this.l.onToggle(Switch.this.on); } });
            Blocks.fast(this);
        }
        boolean isOn() { return on; }
        void set(boolean v) { if (v != on) { on = v; invalidate(); } }
        @Override protected void onMeasure(int w, int h) { setMeasuredDimension(dp(getContext(), 64), dp(getContext(), 36)); }
        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(), st = stroke(getContext()), g = dp(getContext(), 5);
            if (Blocks.color(getContext())) {
                p.setAntiAlias(true);
                p.setStyle(Paint.Style.FILL);
                p.setColor(on ? Palette.TEAL : Palette.PAPER);
                c.drawRoundRect(new android.graphics.RectF(1, 1, w - 1, h - 1), h / 2f, h / 2f, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(2, dp(getContext(), 1)));
                p.setColor(on ? Palette.blend(Palette.TEAL, Palette.INK, 0.25f) : Palette.INK);
                c.drawRoundRect(new android.graphics.RectF(1, 1, w - 1, h - 1), h / 2f, h / 2f, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(on ? Palette.PAPER : Palette.INK);
                int side = h - 2 * g;
                float cx = on ? w - g - side : g;
                c.drawRoundRect(new android.graphics.RectF(cx, g, cx + side, h - g), side / 2f, side / 2f, p);
                return;
            }
            p.setColor(Color.BLACK); p.setStyle(Paint.Style.FILL);
            c.drawRect(0, 0, w, st, p); c.drawRect(0, h - st, w, h, p); c.drawRect(0, 0, st, h, p); c.drawRect(w - st, 0, w, h, p);
            int side = h - 2 * g;
            if (on) c.drawRect(w - g - side, g, w - g, h - g, p);
            else { p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(st); c.drawRect(g + st / 2f, g + st / 2f, g + side - st / 2f, h - g - st / 2f, p); }
        }
    }

    // ------------------------------------------------------------------ stepper "‹ value ›"

    /** Stepper: framed arrows on both sides, the current value framed in the middle. One step at a time; a change redraws only the middle text. */
    static final class Stepper extends LinearLayout {
        interface Listener { void onStep(int index); }
        private final String[] labels;
        private int index;
        private final TextView value;
        private final View leftArrow, rightArrow;
        private Listener listener;
        private boolean wrap;

        Stepper(Context c, String[] labels, int index, Listener l) {
            super(c);
            this.labels = labels;
            this.index = Math.max(0, Math.min(labels.length - 1, index));
            listener = l;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int h = dp(c, 44);
            leftArrow = arrow(c, Icons.Kind.BACK, -1);
            addView(leftArrow, new LinearLayout.LayoutParams(dp(c, 44), h));
            value = Ui.text(c, labels[this.index], 16, true);
            value.setGravity(Gravity.CENTER);
            value.setSingleLine(true);
            value.setEllipsize(TextUtils.TruncateAt.END);
            value.setBackground(plainFilled(c));
            value.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(dp(c, 132), h);
            vp.leftMargin = dp(c, 4); vp.rightMargin = dp(c, 4);
            addView(value, vp);
            rightArrow = arrow(c, Icons.Kind.CHEV_R, 1);
            addView(rightArrow, new LinearLayout.LayoutParams(dp(c, 44), h));
            syncArrows();
        }

        /** Wrap around at the ends (for unordered options such as fonts or on/off choices). */
        Stepper wrap() { wrap = true; syncArrows(); return this; }

        /** At the first item the left arrow is grayed out and disabled, at the last item the right arrow; both stay enabled in wrap mode. */
        private void syncArrows() {
            setArrowEnabled(leftArrow, wrap || index > 0);
            setArrowEnabled(rightArrow, wrap || index < labels.length - 1);
        }

        private void setArrowEnabled(View v, boolean on) {
            if (v == null) return;
            v.setEnabled(on);
            v.setClickable(on);
            v.setAlpha(on ? 1f : 0.3f);   // grayed: about 30% black on e-ink, clearly distinct from enabled
        }

        /** Tapping the middle value: opens a picker for options with many choices, such as fonts. */
        Stepper onValueTap(View.OnClickListener l) { value.setClickable(true); value.setOnClickListener(l); Blocks.fast(value); return this; }

        void setValueWidth(int dpw) { value.getLayoutParams().width = dp(getContext(), dpw); }

        private View arrow(Context c, Icons.Kind k, final int dir) {
            FrameLayout f = new FrameLayout(c);
            f.setBackground(plain(c));
            f.addView(new Icons.IconView(c, k), new FrameLayout.LayoutParams(dp(c, 18), dp(c, 18), Gravity.CENTER));
            f.setClickable(true);
            f.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { step(dir); } });
            Blocks.fast(f);
            return f;
        }

        void step(int dir) {
            int n = index + dir;
            if (wrap) n = (n + labels.length) % labels.length;
            if (n < 0 || n >= labels.length || n == index) return;
            index = n;
            value.setText(labels[index]);
            syncArrows();
            if (listener != null) listener.onStep(index);
        }

        void set(int i) {
            i = Math.max(0, Math.min(labels.length - 1, i));
            if (i == index) return;
            index = i;
            value.setText(labels[index]);
            syncArrows();
        }

        int index() { return index; }
    }

    // ------------------------------------------------------------------ block bar (level in blocks)

    /**
     * A row of blocks showing a level (brightness / warmth): tap, or hold and drag sideways for a live preview; it applies on
     * finger-up (or on a cancel caused by slight movement). Tapping the last lit block steps back one (down to 0); tapping
     * the percentage area on the right means full.
     */
    static final class BlockBar extends View {
        interface Listener { void onCommit(int level); }
        private final Paint p = new Paint();
        private int blocks = 10, level, max = 10, shown = -1;
        private float downX;
        private boolean dragging;
        private Listener listener;
        private boolean showPct = true;

        BlockBar(Context c, int blocks) {
            super(c);
            this.blocks = Math.max(2, blocks);
            max = this.blocks;
            p.setAntiAlias(false);
            p.setTextSize(dp(c, 12));
            p.setTypeface(Fonts.typeface(c));
        }

        void setListener(Listener l) { listener = l; setClickable(l != null); }
        /** Range of the real value (brightness 0..100 / warmth 0..24); the block count stays, values are scaled. */
        void setMax(int m) { max = Math.max(1, m); invalidate(); }
        void setValue(int v) { int nv = Math.max(0, Math.min(max, v)); if (nv != level || shown >= 0) { level = nv; shown = -1; invalidate(); } }
        int value() { return level; }
        void noPercent() { showPct = false; }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(getContext(), 34));
        }

        private int labelW() { return showPct ? dp(getContext(), 40) : 0; }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth() - labelW(), h = getHeight();
            int cur = shown >= 0 ? shown : level;
            int g = blocks >= 20 ? Math.max(1, dp(getContext(), 2)) : dp(getContext(), 3);
            float bw = (w - g * (blocks - 1)) / (float) blocks;
            int filled = Math.round(cur * blocks / (float) max);
            float sw = blocks >= 20 ? Math.max(1.5f, dp(getContext(), 1)) : 2f;
            boolean col = Blocks.color(getContext());
            for (int i = 0; i < blocks; i++) {
                float x = i * (bw + g);
                p.setColor(col ? Palette.TEAL : Color.BLACK);
                if (i < filled) {
                    p.setStyle(Paint.Style.FILL);
                    if (col) c.drawRoundRect(new android.graphics.RectF(x, 2, x + bw, h - 2), 4, 4, p);
                    else c.drawRect(x, 2, x + bw, h - 2, p);
                } else {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(sw);
                    if (col) { p.setColor(Palette.blend(Palette.LINE, Palette.INK, 0.35f)); c.drawRoundRect(new android.graphics.RectF(x + 1, 3, x + bw - 1, h - 3), 4, 4, p); }
                    else c.drawRect(x + 1, 3, x + bw - 1, h - 3, p);
                }
            }
            if (showPct) {
                p.setStyle(Paint.Style.FILL);
                String s = Math.round(cur * 100f / max) + "%";
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(s, getWidth(), h / 2f + p.getTextSize() / 2.8f, p);
            }
        }

        private int xToDragValue(float x, int w) {
            if (x <= 0) return 0;
            if (x >= w) return max;
            int nb = Math.round(x * blocks / Math.max(1f, w));
            return Math.max(0, Math.min(max, Math.round(nb * max / (float) blocks)));
        }

        private int xToTapValue(float x, int w) {
            if (x <= 0) return 0;
            if (x >= w) return max;   // the percentage area on the right maps to full, so touches there are not lost
            int cell = Math.min(blocks - 1, (int) (x * blocks / Math.max(1, w)));
            int filled = Math.round(level * blocks / (float) max);
            int nb = cell + 1 == filled ? cell : cell + 1;
            return Math.max(0, Math.min(max, Math.round(nb * max / (float) blocks)));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (listener == null) return false;
            int w = Math.max(1, getWidth() - labelW());
            switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                Perf.touch(e);
                downX = e.getX();
                dragging = false;
                shown = -1;
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!dragging && Math.abs(e.getX() - downX) > dp(getContext(), 6)) dragging = true;
                if (dragging) {
                    int nv = xToDragValue(e.getX(), w);
                    if (nv != shown) { shown = nv; invalidate(); }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                int nv = dragging && shown >= 0 ? shown : xToTapValue(e.getX(), w);
                boolean hadPreview = shown >= 0;
                shown = -1;
                dragging = false;
                if (nv != level) { level = nv; invalidate(); listener.onCommit(level); }
                else if (hadPreview) invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                // when the parent cancels after a slight finger movement, commit a valid preview value instead of snapping back
                int nv = dragging && shown >= 0 ? shown : -1;
                shown = -1;
                dragging = false;
                if (nv >= 0 && nv != level) { level = nv; invalidate(); listener.onCommit(level); }
                else invalidate();
                return true;
            }
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ segmented tabs

    /** Joined segments, the selected one white on black (Files page "Recent / Books / Images / Notes", refresh profile). */
    static final class SegBar extends LinearLayout {
        interface Listener { void onPick(int i); }
        private final TextView[] cells;
        private final boolean colored;
        private int selected = -1;

        SegBar(Context c, String[] labels, int sel, final Listener l) {
            super(c);
            setOrientation(HORIZONTAL);
            colored = color(c);
            setBackground(colored ? Palette.roundStroke(c, Palette.PAPER, Palette.LINE, 2, 24) : frame(c));
            int st = stroke(c);
            setPadding(colored ? dp(c, 4) : st, colored ? dp(c, 4) : st,
                       colored ? dp(c, 4) : st + shade(c), colored ? dp(c, 4) : st + shade(c));
            cells = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView t = Ui.text(c, labels[i], 15, true);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setMinHeight(dp(c, 40));
                t.setClickable(true);
                t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (idx != selected) { select(idx); if (l != null) l.onPick(idx); } } });
                Blocks.fast(t);
                cells[i] = t;
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                if (colored) p.leftMargin = i > 0 ? dp(c, 4) : 0;
                else if (i > 0) { View sep = new View(c); sep.setBackgroundColor(Color.BLACK); addView(sep, new LinearLayout.LayoutParams(2, ViewGroup.LayoutParams.MATCH_PARENT)); }
                addView(t, p);
            }
            select(sel);
        }

        void select(int i) {
            if (i == selected) return;
            selected = i;
            for (int k = 0; k < cells.length; k++) {
                boolean on = k == i;
                if (colored) {
                    cells[k].setBackground(on ? Palette.round(getContext(), Palette.TEAL, 22) : null);
                    cells[k].setTextColor(on ? Color.WHITE : Palette.INK);
                } else {
                    cells[k].setBackgroundColor(on ? Color.BLACK : Color.WHITE);
                    cells[k].setTextColor(on ? Color.WHITE : Color.BLACK);
                }
            }
        }

        int selected() { return selected; }
    }

    // ------------------------------------------------------------------ pager "‹ 1/4 ›"

    /** Pager: framed arrows left and right, "page / pages" in the middle (current page number on black). */
    static final class Pager extends LinearLayout {
        interface Listener { void onPage(int dir); }
        private final TextView cur, total;

        Pager(Context c, final Listener l) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(color(c) ? Palette.roundStroke(c, Palette.PAPER, Palette.LINE, 2, 24) : frame(c));
            setPadding(0, 0, shade(c), shade(c));
            int h = dp(c, 42);
            addView(arrow(c, Icons.Kind.BACK, -1, l), new LinearLayout.LayoutParams(dp(c, 64), h));
            addView(vrule(c), new LinearLayout.LayoutParams(stroke(c), h));
            LinearLayout mid = new LinearLayout(c);
            mid.setGravity(Gravity.CENTER);
            cur = Ui.text(c, "1", 14, true);
            cur.setTextColor(Color.WHITE);
            if (color(c)) cur.setBackground(Palette.pill(c, Palette.TEAL));
            else cur.setBackgroundColor(Color.BLACK);
            cur.setPadding(dp(c, 6), 0, dp(c, 6), 0);
            mid.addView(cur);
            total = Ui.text(c, " / 1", 14, false);
            mid.addView(total);
            addView(mid, new LinearLayout.LayoutParams(0, h, 1));
            addView(vrule(c), new LinearLayout.LayoutParams(stroke(c), h));
            addView(arrow(c, Icons.Kind.CHEV_R, 1, l), new LinearLayout.LayoutParams(dp(c, 64), h));
        }

        private View arrow(Context c, Icons.Kind k, final int dir, final Listener l) {
            FrameLayout f = new FrameLayout(c);
            f.addView(new Icons.IconView(c, k), new FrameLayout.LayoutParams(dp(c, 18), dp(c, 18), Gravity.CENTER));
            f.setClickable(true);
            f.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (l != null) l.onPage(dir); } });
            Blocks.fast(f);
            return f;
        }

        /** Tap on the middle page number (table of contents: enter an entry number). */
        void onMidTap(OnClickListener l) { View mid = getChildAt(2); mid.setClickable(true); mid.setOnClickListener(l); }

        void set(int page1, int pages) {
            String a = String.valueOf(page1), b = " / " + pages;
            if (!a.contentEquals(cur.getText())) cur.setText(a);
            if (!b.contentEquals(total.getText())) total.setText(b);
        }
    }

    // ------------------------------------------------------------------ bottom navigation

    /** Four bottom tabs: icon + name; the current one gets a thick black bar above and a bold name. */
    static final class Nav extends LinearLayout {
        interface Listener { void onTab(int i); }
        private final View[] marks;
        private final TextView[] names;
        private final Icons.IconView[] icons;
        private final LinearLayout[] cells;
        private final boolean colored, floating;
        private int active = -1;

        Nav(Context c, String[] labels, Icons.Kind[] kinds, final Listener l) {
            super(c);
            colored = color(c);
            floating = colored && labels.length == 2;
            setOrientation(VERTICAL);
            setBackgroundColor(floating ? Color.TRANSPARENT : Color.WHITE);
            if (!floating) addView(Ui.rule(c, colored ? 1 : stroke(c), colored ? Palette.LINE : Color.BLACK));

            LinearLayout row = new LinearLayout(c);
            row.setOrientation(HORIZONTAL);
            row.setGravity(floating ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            row.setPadding(floating ? 0 : dp(c, 8), floating ? dp(c, 4) : dp(c, 6),
                    floating ? 0 : dp(c, 8), floating ? dp(c, 14) : dp(c, 8));

            LinearLayout strip = row;
            if (floating) {
                LinearLayout pill = new LinearLayout(c);
                pill.setOrientation(HORIZONTAL);
                pill.setGravity(Gravity.CENTER);
                // pill: white fill + rainbow border; the rainbow stripes are only on the selected tab
                pill.setBackground(Palette.gradientBorder(c, Palette.PAPER,
                        new int[] { Palette.SKY, Palette.TEAL, Palette.BLUE, Palette.AMBER, Palette.PLUM }, 4, 31));
                pill.setPadding(dp(c, 7), dp(c, 6), dp(c, 7), dp(c, 6));
                row.addView(pill);
                strip = pill;
            }

            marks = new View[labels.length];
            names = new TextView[labels.length];
            icons = new Icons.IconView[labels.length];
            cells = new LinearLayout[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                LinearLayout cell = new LinearLayout(c);
                cells[i] = cell;
                if (floating) {
                    cell.setOrientation(HORIZONTAL);
                    cell.setGravity(Gravity.CENTER);
                    cell.setPadding(dp(c, 24), dp(c, 12), dp(c, 24), dp(c, 12));
                } else {
                    cell.setOrientation(VERTICAL);
                    cell.setGravity(Gravity.CENTER_HORIZONTAL);
                    if (!colored) {
                        View m = new View(c);
                        marks[i] = m;
                        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(c, 64), dp(c, 7));
                        mp.bottomMargin = dp(c, 4);
                        cell.addView(m, mp);
                    }
                }
                Icons.IconView iv = new Icons.IconView(c, kinds[i]);
                icons[i] = iv;
                cell.addView(iv, lp(floating ? dp(c, 26) : colored ? dp(c, 23) : dp(c, 26),
                        floating ? dp(c, 26) : colored ? dp(c, 23) : dp(c, 26)));
                TextView t = Ui.text(c, labels[i], floating ? 16 : colored ? 12.5f : 14, floating);
                if (floating) {
                    t.setSingleLine(true);
                    t.setPadding(dp(c, 8), 0, 0, 0);
                    t.setGravity(Gravity.CENTER);
                } else {
                    t.setPadding(0, colored ? dp(c, 1) : dp(c, 2), 0, colored ? dp(c, 3) : dp(c, 8));
                    t.setGravity(Gravity.CENTER);
                }
                names[i] = t;
                cell.addView(t, new LinearLayout.LayoutParams(floating ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                cell.setClickable(true);
                cell.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (l != null) l.onTab(idx); } });
                Blocks.fast(cell);
                if (floating) {
                    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) cp.leftMargin = dp(c, 4);
                    strip.addView(cell, cp);
                } else {
                    LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                    if (colored && i > 0) cp.leftMargin = dp(c, 4);
                    strip.addView(cell, cp);
                }
            }
            addView(row);
        }

        void setActive(int i) {
            if (i == active) return;
            active = i;
            for (int k = 0; k < names.length; k++) {
                boolean on = k == i;
                Fonts.apply(names[k], floating || on);   // bottom tab labels are always bold
                if (colored && floating) {
                    // selected tab: white + thin rainbow stripes + ink border, a sticker of its own
                    cells[k].setBackground(on ? Palette.candy(getContext(), new int[] {
                            Palette.blend(Palette.CORAL, Palette.PAPER, 0.42f),
                            Palette.blend(Palette.AMBER, Palette.PAPER, 0.34f),
                            Palette.blend(Palette.GREEN, Palette.PAPER, 0.40f),
                            Palette.blend(Palette.SKY, Palette.PAPER, 0.40f),
                            Palette.blend(Palette.PLUM, Palette.PAPER, 0.40f) },
                            new int[] { Palette.INK }, 4, 23, 12, 5) : null);
                    icons[k].setColor(Palette.INK);
                    names[k].setTextColor(Palette.INK);
                } else if (colored) {
                    cells[k].setBackground(on ? Palette.round(getContext(), Palette.CORAL, 26) : null);
                    icons[k].setColor(on ? Color.WHITE : Palette.tabAccent(k));
                    names[k].setTextColor(on ? Color.WHITE : Palette.MUTED);
                } else {
                    marks[k].setBackgroundColor(on ? Color.BLACK : Color.WHITE);
                }
            }
        }
    }
}