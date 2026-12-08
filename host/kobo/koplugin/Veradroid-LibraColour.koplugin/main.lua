-- SPDX-License-Identifier: GPL-3.0-or-later
-- KOReader plugin launcher for Veradroid-LibraColour on Kobo Libra Colour (N428).
local Device = require("device")
if not Device:isKobo() then return { disabled = true } end

local InfoMessage = require("ui/widget/infomessage")
local UIManager = require("ui/uimanager")
local WidgetContainer = require("ui/widget/container/widgetcontainer")
local _ = require("gettext")

-- Menu texts follow KOReader's UI language: Chinese when it starts with "zh", English otherwise.
local function T(en, zh)
    local lang = G_reader_settings and G_reader_settings:readSetting("language") or ""
    if type(lang) == "string" and lang:sub(1, 2) == "zh" then return zh end
    return en
end

local VeradroidLibraColour = WidgetContainer:extend {
    name = "Veradroid-LibraColour",
    is_doc_only = false,
}

local VD = "/mnt/onboard/.adds/Veradroid-LibraColour"
local BOOT = VD .. "/boot/veradroid.sh"
local STOP = VD .. "/boot/stop.sh"
local UPDATER = VD .. "/boot/lib/localupdate.sh"

local function isRunning()
    local rc = os.execute("/bin/sh " .. BOOT .. " status >/dev/null 2>&1")
    return rc == 0 or rc == true
end

local function readLine(path)
    local f = io.open(path, "r")
    if not f then return nil end
    local s = f:read("*l")
    f:close()
    return s
end

local function fileExists(path)
    local f = io.open(path, "r")
    if not f then return false end
    f:close()
    return true
end

function VeradroidLibraColour:init()
    self.ui.menu:registerToMainMenu(self)
end

function VeradroidLibraColour:addToMainMenu(menu_items)
    menu_items.veradroid_libracolour_pkg = {
        text = _("Veradroid-LibraColour"),
        sorting_hint = "tools",
        sub_item_table = {
            {
                text = T("Start Veradroid-LibraColour (Android)", "启动 Veradroid-LibraColour (Android)"),
                callback = function()
                    self:startVeraDroid()
                end,
            },
            {
                text = T("Stop Veradroid-LibraColour", "停止 Veradroid-LibraColour"),
                callback = function()
                    os.execute("/bin/sh " .. STOP .. " </dev/null >/dev/null 2>&1 &")
                    UIManager:show(InfoMessage:new {
                        text = T("Stop command sent.", "已发送停止指令。"),
                        timeout = 2,
                    })
                end,
            },
            {
                text = T("Apply offline update package", "应用离线升级包"),
                callback = function()
                    self:applyUpdate()
                end,
            },
            {
                text = T("Status and version", "查看运行状态与版本"),
                callback = function()
                    local st = isRunning() and T("running", "运行中") or T("not running", "未运行")
                    local ver = readLine(VD .. "/VERSION") or T("unknown", "未知")
                    local img = fileExists(VD .. "/veradroid-sys.img") and T("initialized", "已初始化")
                        or T("not initialized (created automatically on first start)", "未初始化（首次启动将自动创建）")
                    UIManager:show(InfoMessage:new {
                        text = T("Veradroid-LibraColour status: ", "Veradroid-LibraColour 状态：") .. st
                            .. T("\nVersion: ", "\n当前版本：") .. ver
                            .. T("\nSystem image: ", "\n系统镜像：") .. img
                            .. T("\nInstall folder: ", "\n安装目录：") .. VD,
                    })
                end,
            },
        },
    }
end

function VeradroidLibraColour:startVeraDroid()
    if not fileExists(BOOT) then
        UIManager:show(InfoMessage:new {
            text = T("Veradroid-LibraColour launch script not found:\n", "未找到 Veradroid-LibraColour 启动脚本：\n") .. BOOT,
        })
        return
    end
    local msg = fileExists(VD .. "/veradroid-sys.img")
        and T("Starting Veradroid-LibraColour, please wait…", "正在启动 Veradroid-LibraColour，请稍候…")
        or T("First start: the Android system image will be set up automatically (about 1–2 min), please wait…", "首次启动：将自动初始化 Android 系统镜像（约 1–2 分钟），请稍候…")
    UIManager:show(InfoMessage:new {
        text = msg,
        timeout = 3,
    })
    pcall(function() UIManager:forceRePaint() end)
    os.execute("setsid /bin/sh " .. BOOT .. " home </dev/null >/dev/null 2>&1 &")
end

function VeradroidLibraColour:applyUpdate()
    if not fileExists(UPDATER) then
        UIManager:show(InfoMessage:new {
            text = T("Offline update script not found:\n", "未找到离线升级脚本：\n") .. UPDATER,
        })
        return
    end
    local p = io.popen("/bin/sh " .. UPDATER .. " install 2>&1")
    local out = p and p:read("*a") or ""
    if p then p:close() end
    out = out:gsub("^%s+", ""):gsub("%s+$", "")
    if out == "" then
        out = T("No usable update package found in update/.\nPut Veradroid-LibraColour-*.zip into:\n", "未在 update/ 目录发现可用的升级包。\n请将 Veradroid-LibraColour-*.zip 放入：\n") .. VD .. "/update/"
    end
    UIManager:show(InfoMessage:new {
        text = out,
    })
end

return VeradroidLibraColour
