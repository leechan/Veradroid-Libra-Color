// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.ScrollView;

/**
 * E-ink friendly scrolling: a swipe turns one page when the finger lifts (no
 * following the finger, no fling, no animation), so the panel redraws once.
 * The up/down buttons do the same.
 */
class PageScrollView extends ScrollView {
    private final int slop;
    private float downY;
    private boolean dragging;

    PageScrollView(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop() * 2;
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setSmoothScrollingEnabled(false);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downY = e.getY();
            dragging = false;
            return false;
        case MotionEvent.ACTION_MOVE:
            if (Math.abs(e.getY() - downY) > slop) {
                dragging = true;
                return true;
            }
            return false;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
            dragging = false;
            return false;
        }
        return false;
    }

    private Runnable onPage;
    /** Called after a page turn (to update the page number and such). */
    void setOnPage(Runnable r) { onPage = r; }
    /** Called after a page turn by button: notifies the same way as a swipe turn (the page number follows at once, without waiting for the next layout). */
    void firePage() { if (onPage != null) onPage.run(); }

    /**
     * Content does not follow a swiping finger (follow-the-finger scrolling on e-ink = continuous refreshing): on release, turn one whole page in the swipe direction, one screen change.
     */
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downY = e.getY();
            dragging = false;
            return true;
        case MotionEvent.ACTION_MOVE:
            if (Math.abs(e.getY() - downY) > slop) dragging = true;
            return true;
        case MotionEvent.ACTION_UP:
            if (dragging && page(e.getY() < downY ? 1 : -1) && onPage != null) onPage.run();
            dragging = false;
            return true;
        case MotionEvent.ACTION_CANCEL:
            dragging = false;
            return true;
        }
        return true;
    }

    @Override public void fling(int velocityY) { /* no inertia */ }

    /** Walk page by page from the first page using page()'s rules to get each page's top edge (page count and current page are based on it, matching real page turns). */
    /**
     * The page bar asks for page count and current page after every layout (each computes stops, walking the whole content tree); a layout anywhere in the window calls every paged page's listener.
     * If the content has not been laid out again (no onLayout, same bottom padding), reuse the last result.
     */
    private int layoutGen, stopsGen = -1, stopsPad, stopsH;
    private java.util.List<Integer> stopsCache;
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        inLayout = true;
        try { super.onLayout(changed, l, t, r, b); } finally { inLayout = false; }
        layoutGen++;
        // when the content changes (the status text of the settings "App precompile" row gets longer / shorter) ScrollView moves the scroll position itself (clamped to the new bottom, or moving the just-tapped button
        // out of the top fade area), so the turned page shifts by half a line and the top shows the lower half of the previous item (test device VeraHome 88: after tapping "Optimize now"). Stay where the page turn left off.
        if (getChildCount() > 0 && pageY >= 0 && getScrollY() != pageY) {
            int max = Math.max(0, getChildAt(0).getHeight() - getHeight());
            int y = Math.min(pageY, max);
            if (y != getScrollY()) super.scrollTo(0, y);
        }
    }

    /** No auto-scroll when a view gets focus / asks to show a rectangle: only whole-page turns here (auto-scroll would stop between two pages). */
    @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) { return 0; }

    /** Where the last page turn (or return to top) stopped; layouts keep it there. */
    private int pageY = 0;
    private boolean inLayout;   // scrollTo calls ScrollView makes itself during layout (clamp to bottom, scroll to focus) are not page turns

    private java.util.List<Integer> stops() {
        if (stopsCache != null && stopsGen == layoutGen && stopsPad == tailPad && stopsH == getHeight()) return stopsCache;
        java.util.List<Integer> out = stops0();
        stopsCache = out; stopsGen = layoutGen; stopsPad = tailPad; stopsH = getHeight();
        return out;
    }

    private java.util.List<Integer> stops0() {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        out.add(0);
        int content = getChildCount() > 0 ? getChildAt(0).getHeight() - tailPad : 0, h = getHeight();
        if (h <= 0) return out;
        java.util.List<int[]> items = leaves();
        int y = 0;
        for (int guard = 0; guard < 200 && y + h < content; guard++) {
            int target = y + (h - h / 10);
            for (int[] it : items) if (it[1] > y + h) { if (it[0] > y) target = it[0]; break; }
            if (target <= y) break;
            y = target;
            out.add(y);
        }
        return out;
    }

    /**
     * Page count and current page: both styles use stops() (same rules as a real page turn). The classic style used to estimate pages as "content height / screen height", and content height included
     * the bottom padding of the last page: tapping ▼ on the last page turned to blank pages and the count kept growing (user video: settings "Display & refresh" past 2 / 4 was all blank pages).
     */
    int pages() { return stops().size(); }

    int currentPage() {
        java.util.List<Integer> st = stops();
        int y = getScrollY(), n = 1;
        for (int i = 0; i < st.size(); i++) if (st.get(i) <= y + 2) n = i + 1;
        return n;
    }

    /**
     * Turn one page, stopping at an item edge where possible: going down, the bottom item not fully shown becomes the first item of the next page;
     * going up, the reverse. No item gets cut in half, with half a line on one page and half on the next.
     */
    boolean page(int dir) {
        int content = getChildCount() > 0 ? getChildAt(0).getHeight() : 0;
        int h = getHeight();
        int max = Math.max(0, content - h);
        int y = getScrollY();
        if (dir > 0 && y + h >= content - tailPad) return false;   // already the last page (only bottom padding below): both styles stop, no blank page
        int target = y + dir * (h - h / 10);
        if (getChildCount() > 0) {
            // each row inside a group box counts as an item too (a settings group is often taller than a screen), so page turns stop at row edges (the classic-style list too)
            java.util.List<int[]> items = leaves();
            if (dir > 0) {
                for (int[] it : items) if (it[1] > y + h) { if (it[0] > y) target = it[0]; break; }
            } else {
                // going back: to the previous real page top (the same places the downward turns stopped at; the first page is 0, not the first item's top)
                target = 0;
                for (int st : stops()) if (st < y - 2) target = st;
            }
        }
        // last page: when the content does not fill a whole screen it used to be clamped "bottom-aligned", so the last page's top showed the lower half of the previous page's item.
        // Now blank space is padded under the content so the last page also starts at an item's top edge.
        if (dir > 0 && target > max && target > y && getChildCount() > 0) {
            final android.view.View ch = getChildAt(0);
            final int pad = tailPad + (target - max);
            final int to = target;
            ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), ch.getPaddingBottom() - tailPad + pad);
            tailPad = pad;
            ch.measure(MeasureSpec.makeMeasureSpec(ch.getWidth(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            ch.layout(ch.getLeft(), ch.getTop(), ch.getLeft() + ch.getMeasuredWidth(), ch.getTop() + ch.getMeasuredHeight());
            scrollTo(0, to);
            return true;
        }
        target = Math.max(0, Math.min(max, target));
        if (target == y) return false;
        scrollTo(0, target);
        return true;
    }

    private final boolean blocks = Blocks.on(getContext());

    /**
     * Items (content coordinates [top, bottom]), top to bottom: every child of the content; vertical groups taller than 70% of the screen (LinearLayout, long settings groups)
     * are split into their rows. Shorter cards (calendar, poem on Home) count as one item, so they are not split and do not lose the frame's bottom edge.
     */
    private java.util.List<int[]> leaves() {
        java.util.List<int[]> out = new java.util.ArrayList<int[]>();
        if (getChildCount() == 0 || !(getChildAt(0) instanceof android.view.ViewGroup)) return out;
        android.view.ViewGroup g = (android.view.ViewGroup) getChildAt(0);
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.View c = g.getChildAt(i);
            if (c.getVisibility() == GONE) continue;
            if (c instanceof android.widget.LinearLayout && ((android.widget.LinearLayout) c).getOrientation() == android.widget.LinearLayout.VERTICAL
                && ((android.view.ViewGroup) c).getChildCount() > 1 && c.getHeight() > getHeight() * 7 / 10) {
                android.view.ViewGroup cg = (android.view.ViewGroup) c;
                for (int k = 0; k < cg.getChildCount(); k++) {
                    android.view.View r = cg.getChildAt(k);
                    if (r.getVisibility() == GONE || r.getHeight() <= 4) continue;   // thin lines are not items
                    out.add(new int[] { c.getTop() + r.getTop(), c.getTop() + r.getBottom() });
                }
            } else out.add(new int[] { c.getTop(), c.getBottom() });
        }
        return out;
    }

    /**
     * Block style: the bottom item on this screen that is not fully shown is covered with white (it will be the first item of the next page), so no half line appears on screen.
     */
    @Override protected void dispatchDraw(android.graphics.Canvas c) {
        int cut = -1;
        if (blocks && getChildCount() > 0) {
            int y = getScrollY(), h = getHeight();
            if (getChildAt(0).getHeight() > h) {
                for (int[] it : leaves()) {
                    if (it[1] > y + h) { if (it[0] > y && it[0] < y + h) cut = it[0]; break; }
                }
            }
        }
        if (cut < 0) { super.dispatchDraw(c); return; }
        // do not draw that item (it used to be covered with white): whatever is underneath shows; covering with white left a white strip on the wallpaper of a block-style Home with wallpaper
        c.save();
        c.clipRect(0, getScrollY(), getWidth(), cut);
        super.dispatchDraw(c);
        c.restore();
    }

    /** Blank space page() pads under the content so the last page starts at an item's top edge; removed when going back to the first page. */
    private int tailPad;

    @Override public void scrollTo(int x, int y) {
        super.scrollTo(x, y);
        if (!inLayout) pageY = getScrollY();
        if (y == 0 && tailPad > 0 && getChildCount() > 0) {
            android.view.View ch = getChildAt(0);
            ch.setPadding(ch.getPaddingLeft(), ch.getPaddingTop(), ch.getPaddingRight(), ch.getPaddingBottom() - tailPad);
            tailPad = 0;
        }
    }
}
