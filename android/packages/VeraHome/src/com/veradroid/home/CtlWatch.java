package com.veradroid.home;

import android.os.FileObserver;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The only watcher of the host control directory (/dev/kfb/ctl). Android 7.1's FileObserver has only one inotify handle per path per process:
 * a second FileObserver replaces the first, and when it calls stopWatching nobody watches the directory any more. The Wi-Fi / Bluetooth / system settings pages
 * used to each create one, so after leaving those pages HostService no longer got the host's gestures (pull-down panel, app switcher, back to Home all stopped working).
 * Now this is the only FileObserver, started once and never stopped; other places just register / unregister callbacks (called on the watcher thread; they post to the main thread themselves).
 */
final class CtlWatch {
    interface Listener { void onCtl(String name); }

    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<Listener>();
    private static FileObserver observer;

    static synchronized void add(Listener l) {
        if (!listeners.contains(l)) listeners.add(l);
        if (observer == null) {
            observer = new FileObserver(HostLink.CTL, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
                @Override public void onEvent(int event, String path) {
                    if (path == null) return;
                    for (Listener x : listeners) {
                        try { x.onCtl(path); } catch (Throwable t) { android.util.Log.w("VeraHome", "ctl " + path + ": " + t); }
                    }
                }
            };
            observer.startWatching();
        }
    }

    static void remove(Listener l) { listeners.remove(l); }
}
