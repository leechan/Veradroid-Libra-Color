// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * The library is now a tab on the home screen (see {@link LibraryPage}), no longer a separate screen.
 * This class is kept only for old entry points: whoever starts it is sent to the home screen's Library tab.
 */
public class BookshelfActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent i = new Intent(this, HomeActivity.class);
        i.putExtra("library", true);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        startActivity(i);
        overridePendingTransition(0, 0);
        finish();
    }
}
