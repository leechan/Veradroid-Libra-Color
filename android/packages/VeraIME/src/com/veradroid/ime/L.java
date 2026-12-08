// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.ime;

import java.util.Locale;

/**
 * UI language of the keyboard: Chinese when the system locale is Chinese, English otherwise (same rule as res/values-zh).
 * Both texts are written inline, next to each other:  L.s("Paste", "粘贴").
 * (VeraHome's own language file lives in its private directory, which this package cannot read.)
 */
final class L {
    private L() { }

    static boolean zh() { return "zh".equals(Locale.getDefault().getLanguage()); }

    /** Pick the text for the current language. */
    static String s(String en, String zh) { return zh() ? zh : en; }
}
