// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.os.Bundle;

/**
 * The pull-down panel is now a floating window (see {@link Panel}), not an Activity. This class only stays for old entry points: whoever starts it opens the panel, then it exits.
 */
public class PanelActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Panel.open(this);
        finish();
        overridePendingTransition(0, 0);
    }
}
