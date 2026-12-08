// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

/**
 * A one-page content container: swipe horizontally or vertically across it and one page turns on release (swipe left / up = next page), like the Kobo library.
 * No finger tracking, no scrolling, no inertia: just one screen change on e-ink. Cells inside get no clicks during a swipe.
 */
class PagedBox extends LinearLayout {
    interface Listener { void onPage(int dir); }

    private Listener listener;
    private final int slop;
    private float downX, downY;
    private boolean swiping;

    PagedBox(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop() * 3;
    }

    void setListener(Listener l) { listener = l; }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downX = e.getX(); downY = e.getY(); swiping = false;
            return false;
        case MotionEvent.ACTION_MOVE:
            if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) { swiping = true; return true; }
            return false;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            downX = e.getX(); downY = e.getY(); swiping = false;
            return true;
        case MotionEvent.ACTION_MOVE:
            if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) swiping = true;
            return true;
        case MotionEvent.ACTION_UP:
            if (swiping && listener != null) {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                float main = Math.abs(dx) >= Math.abs(dy) ? dx : dy;
                final int dir = main < 0 ? 1 : -1;
                final Listener l = listener;
                // a page turn rebuilds the cells with removeAllViews: run it after this touch dispatch (see Ui.clickAfterDispatch)
                if (!post(new Runnable() { @Override public void run() { l.onPage(dir); } })) l.onPage(dir);
            }
            swiping = false;
            return true;
        case MotionEvent.ACTION_CANCEL:
            swiping = false;
            return true;
        }
        return true;
    }
}
