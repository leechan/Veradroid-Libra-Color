-- SPDX-License-Identifier: GPL-3.0-or-later
local lang = G_reader_settings and G_reader_settings:readSetting("language") or ""
local zh = type(lang) == "string" and lang:sub(1, 2) == "zh"
return {
    name = "veradroid_libra2_dev",
    fullname = "VeraDroid (Dev)",
    description = zh and "开发版：在 Kobo Libra 2 上启动 veradroid-libra2-dev"
        or "Dev build: start veradroid-libra2-dev on the Kobo Libra 2",
}
