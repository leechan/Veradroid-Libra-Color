package com.veradroid.home;

import android.app.Activity;
import android.os.Bundle;
import android.provider.Settings;

/**
 * There is no "Settings" app in the system. With "unknown sources" off, the package installer shows "For security, your phone is set to block installation of apps from unknown sources";
 * its "Settings" button sends android.settings.SECURITY_SETTINGS; apps may also send MANAGE_UNKNOWN_APP_SOURCES.
 * This page handles them: turns "unknown sources" on (a platform-signed system app has WRITE_SECURE_SETTINGS), shows a short message and closes, back to the installer.
 */
public class UnknownSourcesActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        boolean ok;
        try {
            ok = Settings.Secure.getInt(getContentResolver(), Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1
                    || Settings.Secure.putInt(getContentResolver(), Settings.Secure.INSTALL_NON_MARKET_APPS, 1);
        } catch (Throwable e) {
            ok = false;
        }
        setResult(ok ? RESULT_OK : RESULT_CANCELED);
        VeraToast.show(getApplicationContext(), ok ? L.s("Installing apps from external sources is now allowed. If the install does not continue by itself, tap \"Install\" again.", "已允许安装外部来源的应用。安装没有自动继续的话，再点一次“安装”。")
                : L.s("Could not turn on \"Allow installing apps from external sources\"; restart Android and try again.", "没能打开“允许安装外部来源的应用”，请重启 Android 后再试。"));
        finish();
        overridePendingTransition(0, 0);
    }
}
