-- SPDX-License-Identifier: GPL-3.0-or-later
-- KOReader plugin launcher for VeraDroid Dev (side-by-side with Veradroid-Libra2 release).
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

local VeraDroidLibra2Dev = WidgetContainer:extend {
    name = "veradroid_libra2_dev",
    is_doc_only = false,
}

local VD = "/mnt/onboard/.adds/veradroid-libra2-dev"
local BOOT = VD .. "/boot/veradroid.sh"
local STOP = VD .. "/boot/stop.sh"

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

function VeraDroidLibra2Dev:init()
    self.ui.menu:registerToMainMenu(self)
end

function VeraDroidLibra2Dev:addToMainMenu(menu_items)
    menu_items.veradroid_libra2_dev = {
        text = _("VeraDroid (Dev)"),
        sorting_hint = "tools",
        sub_item_table = {
            {
                text = T("Start VeraDroid Dev (Android)", "启动 VeraDroid Dev (Android)"),
                callback = function()
                    self:startVeraDroid()
                end,
            },
            {
                text = T("Stop VeraDroid Dev", "停止 VeraDroid Dev"),
                callback = function()
                    os.execute("/bin/sh " .. STOP .. " </dev/null >/dev/null 2>&1 &")
                    UIManager:show(InfoMessage:new {
                        text = T("Stop command sent.", "已发送停止指令。"),
                        timeout = 2,
                    })
                end,
            },
            {
                text = T("Status", "查看运行状态"),
                callback = function()
                    local st = isRunning() and T("running", "运行中") or T("not running", "未运行")
                    local ver = readLine(VD .. "/VERSION") or T("unknown", "未知")
                    UIManager:show(InfoMessage:new {
                        text = T("VeraDroid Dev status: ", "VeraDroid Dev 状态：") .. st
                            .. T("\nVersion: ", "\n当前版本：") .. ver
                            .. T("\nInstall folder: ", "\n安装目录：") .. VD,
                    })
                end,
            },
        },
    }
end

function VeraDroidLibra2Dev:startVeraDroid()
    if not fileExists(BOOT) then
        UIManager:show(InfoMessage:new {
            text = T("Dev build launch script not found:\n", "未找到开发版启动脚本：\n") .. BOOT,
        })
        return
    end
    UIManager:show(InfoMessage:new {
        text = T("Starting VeraDroid Dev, please wait…", "正在启动 VeraDroid Dev，请稍候…"),
        timeout = 2,
    })
    pcall(function() UIManager:forceRePaint() end)
    os.execute("setsid /bin/sh " .. BOOT .. " home </dev/null >/dev/null 2>&1 &")
end

return VeraDroidLibra2Dev
