-- SPDX-License-Identifier: GPL-3.0-or-later
local lang = G_reader_settings and G_reader_settings:readSetting("language") or ""
local zh = type(lang) == "string" and lang:sub(1, 2) == "zh"
return {
    name = "Veradroid-LibraColour",
    fullname = "Veradroid-LibraColour",
    description = zh and "在 Kobo Libra Colour 上启动 Veradroid-LibraColour Android 7.1.1 环境"
        or "Start the Veradroid-LibraColour Android 7.1.1 environment on the Kobo Libra Colour",
}
