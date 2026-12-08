// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;

/**
 * Page-switch timing (logcat tag VeraPerf): from finger down (or host gesture arrival) to the new page's first complete draw.
 * Records time only, one log line; e-ink waveform time is not included (that happens after the display bridge).
 *   adb: logcat -s VeraPerf
 */
final class Perf {
    private Perf() { }

    /** Time of the last press (uptimeMillis), or when a host gesture / command arrived. */
    static volatile long start;

    static void touch(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) start = e.getEventTime();
    }

    static void begin() { start = SystemClock.uptimeMillis(); }

    /** At most one pending OnDrawListener per View, so fast page switches do not pile up leaked listeners (registered again before drawing, or detached). */
    private static final java.util.WeakHashMap<View, Runnable> pending = new java.util.WeakHashMap<View, Runnable>();

    private static void cancelPending(View root) {
        Runnable prev = pending.remove(root);
        if (prev != null) {
            try { prev.run(); } catch (Throwable ignored) { }
        }
    }

    /**
     * Cold start (first process start after boot): how long from process creation until Home is really drawn for the first time (with all icons).
     * Only meaningful in the onCreate right after the process starts; Activity recreation while the process lives does not count.
     */
    static void coldStart(final View root) {
        final long proc = android.os.Process.getStartUptimeMillis();
        final long created = SystemClock.uptimeMillis();
        if (created - proc > 60000) return;
        whenAttached(root, new Runnable() { @Override public void run() {
            attachOneShot(root, new Runnable() { @Override public void run() {
                long now = SystemClock.uptimeMillis();
                Log.i("VeraPerf", "home cold start: process->first draw " + (now - proc) + " ms, onCreate->first draw " + (now - created) + " ms");
            } });
        } });
    }

    /** A view not yet attached to a window has a temporary ViewTreeObserver (listeners may not carry over on attach): run r once it is attached. */
    static void whenAttached(final View v, final Runnable r) {
        if (v.isAttachedToWindow()) { r.run(); return; }
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View x) { x.removeOnAttachStateChangeListener(this); r.run(); }
            @Override public void onViewDetachedFromWindow(View x) { x.removeOnAttachStateChangeListener(this); }
        });
    }

    /** Call when the page what starts being built: log one line when root next finishes drawing. */
    static void measure(final View root, final String what) {
        if (root == null) return;
        final long built = SystemClock.uptimeMillis();
        final long from = start;
        cancelPending(root);
        if (!root.isAttachedToWindow()) {
            // not attached to a window yet (Activity just did setContentView): its ViewTreeObserver is temporary and the OnDrawListener would not carry over on attach
            final View.OnAttachStateChangeListener al = new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    pending.remove(root);
                    listen(root, what, built, from);
                }
                @Override public void onViewDetachedFromWindow(View v) {
                    v.removeOnAttachStateChangeListener(this);
                    pending.remove(root);
                }
            };
            pending.put(root, new Runnable() { @Override public void run() { root.removeOnAttachStateChangeListener(al); } });
            root.addOnAttachStateChangeListener(al);
            return;
        }
        listen(root, what, built, from);
    }

    private static void listen(final View root, final String what, final long built, final long from) {
        attachOneShot(root, new Runnable() { @Override public void run() {
            long now = SystemClock.uptimeMillis();
            Log.i("VeraPerf", what + ": build->draw " + (now - built) + " ms"
                + (from > 0 && now - from < 10000 ? ", input->draw " + (now - from) + " ms" : ""));
        } });
    }

    private static void attachOneShot(final View root, final Runnable onFirstDraw) {
        cancelPending(root);
        final boolean[] done = { false };
        final ViewTreeObserver vto = root.getViewTreeObserver();
        final View.OnAttachStateChangeListener[] detachRef = new View.OnAttachStateChangeListener[1];
        final ViewTreeObserver.OnDrawListener dl = new ViewTreeObserver.OnDrawListener() {
            @Override public void onDraw() {
                if (done[0]) return;
                done[0] = true;
                pending.remove(root);
                if (detachRef[0] != null) root.removeOnAttachStateChangeListener(detachRef[0]);
                onFirstDraw.run();
                final ViewTreeObserver.OnDrawListener self = this;
                root.post(new Runnable() { @Override public void run() {
                    try {
                        ViewTreeObserver cur = root.getViewTreeObserver();
                        if (cur.isAlive()) cur.removeOnDrawListener(self);
                        if (vto != cur && vto.isAlive()) vto.removeOnDrawListener(self);
                    } catch (Throwable ignored) { }
                } });
            }
        };
        final Runnable cleanup = new Runnable() { @Override public void run() {
            if (done[0]) return;
            done[0] = true;
            if (detachRef[0] != null) root.removeOnAttachStateChangeListener(detachRef[0]);
            try {
                ViewTreeObserver cur = root.getViewTreeObserver();
                if (cur.isAlive()) cur.removeOnDrawListener(dl);
                if (vto != cur && vto.isAlive()) vto.removeOnDrawListener(dl);
            } catch (Throwable ignored) { }
        } };
        detachRef[0] = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) {
                pending.remove(root);
                cleanup.run();
            }
        };
        pending.put(root, cleanup);
        root.addOnAttachStateChangeListener(detachRef[0]);
        vto.addOnDrawListener(dl);
    }
}
