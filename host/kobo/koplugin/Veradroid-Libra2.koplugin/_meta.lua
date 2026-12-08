-- SPDX-License-Identifier: GPL-3.0-or-later
local lang = G_reader_settings and G_reader_settings:readSetting("language") or ""
local zh = type(lang) == "string" and lang:sub(1, 2) == "zh"
return {
    name = "Veradroid-Libra2",
    fullname = "Veradroid-Libra2",
    description = zh and "在 Kobo Libra 2 上启动 Veradroid-Libra2 Android 7.1.1 环境"
        or "Start the Veradroid-Libra2 Android 7.1.1 environment on the Kobo Libra 2",
}
