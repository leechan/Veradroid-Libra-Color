package com.veradroid.home;

import android.content.Context;
import android.content.Intent;

/**
 * "Settings" overlaid on the current app (Settings / All settings in the pull-down panel, the host's settings action): a separate task (taskAffinity
 * com.veradroid.home.settings, not in recents), opened with NEW_TASK. Back on the root page or the ✕ at the top right finishes it,
 * returning to the app that was in front; that app was never switched to Home and does not reopen.
 *
 * The UI is the same code as the settings under "Me" on Home: it is HomeActivity in another mode (standalone), building only "Me" and the opened settings page
 * (block style) or the classic settings categories (classic style); no home / files / apps pages, no pre-building, no widget host, none of the launcher work.
 */
public class SettingsActivity extends HomeActivity {
    static void open(Context c) {
        Intent i = new Intent(c, SettingsActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        i.putExtra("settings", true);
        try { c.startActivity(i); } catch (Throwable t) { android.util.Log.w("VeraHome", "settings: " + t); }
    }
}
