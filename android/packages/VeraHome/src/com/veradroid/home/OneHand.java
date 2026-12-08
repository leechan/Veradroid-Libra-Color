package com.veradroid.home;

import android.app.Activity;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * One-handed mode (Settings → Home → One-handed mode, pref onehand, off by default).
 *
 * Only affects Home: when on, the top bar (back to Kobo / search / quick settings / menu) and the app grid move to the lower half of the screen as a whole; the space freed
 * at the top holds a large "pull-down panel" button (brightness, Wi-Fi, refresh... no need to reach the top edge to swipe). The grid recomputes its rows from the remaining height,
 * a few fewer apps per page, paging as before. No animation, no finger tracking; toggling rebuilds Home just once.
 */
final class OneHand {
    private OneHand() { }

    static final String KEY = "onehand";

    static boolean on(Activity a) { return Store.prefs(a, "home").getBoolean(KEY, false); }

    /** The block inserted at the very top of Home (40% of the screen height). Returns null when off, adding nothing. */
    static View topSpacer(final Activity a) {
        if (!on(a)) return null;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.WHITE);
        int h = a.getResources().getDisplayMetrics().heightPixels * 2 / 5;
        box.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        TextView hint = Ui.text(a, L.s("One-handed mode: common buttons in the lower half", "单手模式：常用按钮在下半屏"), 17, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 16));
        box.addView(hint);
        android.widget.Button pull = Ui.button(a, L.s("Open pull-down panel", "打开下拉面板"), 22, false, new View.OnClickListener() {
            @Override public void onClick(View v) { Panel.open(a); }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(a.getResources().getDisplayMetrics().widthPixels * 2 / 3, Ui.dp(a, 72));
        box.addView(pull, lp);
        return box;
    }
}
