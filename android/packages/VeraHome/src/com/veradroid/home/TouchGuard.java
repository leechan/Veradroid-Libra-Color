package com.veradroid.home;

import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

/**
 * Touch entry point of the home window (HomeActivity.dispatchTouchEvent): the system only ever gets one complete press-release of one finger.
 *
 * Symptom (KT5): the panel (or the input bridge) leaves two "ghost" touch points held down; the next dozen or so taps are, to Android,
 * the 3rd and 4th finger's POINTER_DOWN / POINTER_UP, and the whole gesture does not end for over a minute. One ViewGroup then has two
 * TouchTargets; when a tap rebuilds the page synchronously in ACTION_UP via performClick (removeAllViews / removeView), the next
 * TouchTarget the system is iterating has already been recycled (child = null), ViewGroup.resetCancelNextUpFlag throws an NPE and home
 * crashes. Also, while the gesture does not end, touching stays true and a page change (dataChanged) waits forever for the finger to lift.
 *
 * This does three things:
 * 1. Follow only one finger; a finger pressed later takes over (first ACTION_CANCEL for the previous one, then a separate ACTION_DOWN
 *    for the new finger); other touch points (including stuck ghost points) are not passed to the system. Home has no multi-finger
 *    actions (two-finger gestures are handled by the host's vinput). At most one TouchTarget per ViewGroup, so the crash above cannot recur.
 * 2. Mid-gesture, the view that was under the finger at press time is gone (page rebuilt, page changed, hidden): send ACTION_CANCEL and
 *    swallow the following events until the next finger press. The release never lands on something else on the new page.
 * 3. The system's ViewGroup touch dispatch throws on its own (an NPE like the one above): log one line, cancel this gesture, swallow
 *    until the next press; home does not crash.
 */
final class TouchGuard {
    interface Target {
        /** Hand to the system for dispatch (super of Activity.dispatchTouchEvent). */
        boolean superDispatch(MotionEvent e);
        /** A gesture (as the system sees it) has ended: ACTION_UP / ACTION_CANCEL has been sent. */
        void gestureEnded();
    }

    private static final String TAG = "VeraHome";
    private final Target target;
    /** The finger currently passed to the system (-1 = no gesture: all events are swallowed until a finger goes down). */
    private int tracked = -1;
    /** Whether this gesture is synthesized (started from POINTER_DOWN, or the original event has other touch points): a synthesized gesture sends single-finger synthetic events throughout. */
    private boolean synth;
    private long downTime;
    /** Deepest view under the finger at press time: if it is gone (or invisible), the page changed mid-gesture. */
    private View downView;
    private int recovered;

    TouchGuard(Target t) { target = t; }

    /** The system thinks a finger is down (from ACTION_DOWN to ACTION_UP / CANCEL). */
    boolean active() { return tracked >= 0; }

    boolean dispatch(MotionEvent e, View root) {
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            if (tracked >= 0) end();   // should not happen (the system lifts all fingers before DOWN); just in case
            tracked = e.getPointerId(0);
            synth = e.getPointerCount() != 1;
            downTime = e.getDownTime();
            downView = hit(root, e.getX(0), e.getY(0));
            return synth ? sendSingle(e, MotionEvent.ACTION_DOWN, 0) : send(e);
        }
        if (act == MotionEvent.ACTION_POINTER_DOWN) {
            int idx = e.getActionIndex();
            if (tracked >= 0) cancel(e);       // a finger pressed later takes over
            tracked = e.getPointerId(idx);
            synth = true;
            downTime = e.getEventTime();
            downView = hit(root, e.getX(idx), e.getY(idx));
            return sendSingle(e, MotionEvent.ACTION_DOWN, idx);
        }
        if (tracked < 0) return true;          // no gesture passed to the system: events of other (ghost) touch points
        int idx = e.findPointerIndex(tracked);
        if (idx < 0) { cancel(e); return true; }
        if (act != MotionEvent.ACTION_CANCEL && downView != null && !downView.isShown()) {
            Log.i(TAG, "touch: the view under the finger went away mid-gesture (page rebuilt), gesture cancelled");
            cancel(e);
            return true;
        }
        switch (act) {
        case MotionEvent.ACTION_MOVE:
            return synth || e.getPointerCount() != 1 ? sendSingle(e, MotionEvent.ACTION_MOVE, idx) : send(e);
        case MotionEvent.ACTION_POINTER_UP:
            if (e.getActionIndex() != idx) return true;   // another touch point lifted
            return finish(sendSingle(e, MotionEvent.ACTION_UP, idx));
        case MotionEvent.ACTION_UP:
            return finish(synth ? sendSingle(e, MotionEvent.ACTION_UP, idx) : send(e));
        case MotionEvent.ACTION_CANCEL:
            return finish(synth || e.getPointerCount() != 1 ? sendSingle(e, MotionEvent.ACTION_CANCEL, idx) : send(e));
        default:
            return send(e);
        }
    }

    private boolean finish(boolean r) { if (tracked >= 0) end(); return r; }

    private void end() {
        tracked = -1;
        synth = false;
        downView = null;
        target.gestureEnded();
    }

    /** Send ACTION_CANCEL for the tracked finger (clears the TouchTargets at every ViewGroup level), then swallow until the next press. */
    private void cancel(MotionEvent e) {
        int idx = tracked >= 0 ? e.findPointerIndex(tracked) : -1;
        MotionEvent c = single(e, MotionEvent.ACTION_CANCEL, idx >= 0 ? idx : 0);
        try { target.superDispatch(c); } catch (RuntimeException x) { if (!framework(x)) { c.recycle(); throw x; } }
        c.recycle();
        if (tracked >= 0) end();
    }

    private boolean sendSingle(MotionEvent e, int action, int idx) {
        MotionEvent s = single(e, action, idx);
        try { return send(s); } finally { s.recycle(); }
    }

    private boolean send(MotionEvent e) {
        try {
            return target.superDispatch(e);
        } catch (RuntimeException x) {
            if (!framework(x)) throw x;
            if (++recovered <= 20) Log.w(TAG, "touch: framework touch dispatch failed, gesture cancelled", x);
            if (e.getActionMasked() != MotionEvent.ACTION_CANCEL && tracked >= 0) {
                // one cancel clears every level's TouchTarget; if it fails again, ignore it and swallow until the next press
                MotionEvent c = single(e, MotionEvent.ACTION_CANCEL, Math.max(0, e.findPointerIndex(tracked)));
                try { target.superDispatch(c); } catch (RuntimeException ignored) { }
                c.recycle();
            }
            if (tracked >= 0) end();
            return true;
        }
    }

    /** Whether the exception came out of the system's touch dispatch (ViewGroup / View dispatchTouchEvent and the like); errors in our own code are still thrown. */
    static boolean framework(Throwable x) {
        StackTraceElement[] st = x.getStackTrace();
        if (st == null || st.length == 0) return false;
        String c = st[0].getClassName();
        return c.equals("android.view.ViewGroup") || c.equals("android.view.View");
    }

    /** Turn finger idx of the original event into an event of its own (ACTION_MOVE carries its historical samples), using this gesture's downTime. */
    private MotionEvent single(MotionEvent e, int action, int idx) {
        MotionEvent.PointerProperties[] pp = { new MotionEvent.PointerProperties() };
        MotionEvent.PointerCoords[] pc = { new MotionEvent.PointerCoords() };
        e.getPointerProperties(idx, pp[0]);
        int hs = action == MotionEvent.ACTION_MOVE ? e.getHistorySize() : 0;
        long dt = downTime;
        MotionEvent out;
        if (hs > 0) {
            e.getHistoricalPointerCoords(idx, 0, pc[0]);
            out = obtain(e, dt, e.getHistoricalEventTime(0), action, pp, pc);
            for (int h = 1; h < hs; h++) { e.getHistoricalPointerCoords(idx, h, pc[0]); out.addBatch(e.getHistoricalEventTime(h), pc, e.getMetaState()); }
            e.getPointerCoords(idx, pc[0]);
            out.addBatch(e.getEventTime(), pc, e.getMetaState());
        } else {
            e.getPointerCoords(idx, pc[0]);
            out = obtain(e, dt, e.getEventTime(), action, pp, pc);
        }
        return out;
    }

    private static MotionEvent obtain(MotionEvent e, long downTime, long time, int action, MotionEvent.PointerProperties[] pp, MotionEvent.PointerCoords[] pc) {
        return MotionEvent.obtain(downTime, time, action, 1, pp, pc, e.getMetaState(), e.getButtonState(), e.getXPrecision(), e.getYPrecision(),
                e.getDeviceId(), e.getEdgeFlags(), e.getSource(), e.getFlags());
    }

    /** Deepest visible view under the finger (only position and visibility are checked; close enough to how the system finds it). */
    static View hit(View v, float x, float y) {
        if (v == null) return null;
        for (int guard = 0; guard < 64 && v instanceof ViewGroup; guard++) {
            ViewGroup g = (ViewGroup) v;
            View found = null;
            float fx = 0, fy = 0;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View c = g.getChildAt(i);
                if (c == null || c.getVisibility() != View.VISIBLE) continue;
                float cx = x + g.getScrollX() - c.getLeft() - c.getTranslationX();
                float cy = y + g.getScrollY() - c.getTop() - c.getTranslationY();
                if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()) { found = c; fx = cx; fy = cy; break; }
            }
            if (found == null) return v;
            v = found; x = fx; y = fy;
        }
        return v;
    }
}
