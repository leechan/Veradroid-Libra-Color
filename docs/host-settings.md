# Host settings keys and commands (for building the Launcher / Transfer web page UI)

Updated: 2026-11-12 (branch `feat/host-gaps`). This page only covers interfaces that are **already implemented** on the host side
(the shell scripts on the Kindle). The UI (VeraHome settings pages, panel, Transfer web page) has not been added yet; whoever builds the launcher / web page wires it up from here.

## 0. Channels (existing, recap)

| Direction | Path (as seen from Android) | Notes |
|---|---|---|
| Launcher → host: change settings | Write `KEY=value` lines to `/dev/kfb/ctl/settings.new`, then send `apply` to `/dev/kfb/ctl/cmd` | Only keys on the `settings.sh` whitelist are accepted; values may only contain `[0-9A-Za-z._,]`. Merged into `settings.conf`; settings that can take effect immediately do so on the spot |
| Host → launcher: current settings | `/dev/kfb/settings` (`KEY=value`, rewritten after every apply) | Every whitelisted key appears; keys never set show their default |
| Launcher → host: commands | `/dev/kfb/ctl/cmd` (FIFO, one command per line) | See `lib/cmd.sh` |
| Host → launcher: status | `/dev/kfb/ctl/status` (rewritten after the `status` command) | Battery, front light, Wi-Fi, etc. |

## 1. New settings keys

| Key | Values (default) | Effect | UI suggestion |
|---|---|---|---|
| `WIFI_PS` | `auto` \| `on` \| `off` (`auto`) | Wi-Fi power saving. `on` always keeps the Kindle's power-save mode; `off` turns power saving off while Android is running (faster downloads, more drain); `auto` saves power normally but temporarily turns it off while **Transfer is open** or while **Wi-Fi is receiving ≥ 32 KB/s continuously** (the watchdog checks the interface byte counters every 20 s), and restores it after 1 minute idle. On return to Kindle, screensaver or stop, control always goes back to the Kindle | Settings → Wi-Fi & Bluetooth: "Wi-Fi power saving: Auto / Always save power / Off while running" (Wi-Fi 省电：自动 / 始终省电 / 运行时关闭) |
| `USB_ASK` | `1` \| `0` (`1`) | USB cable plugged in while Android is in the foreground (`com.lab126.hal usbPlugIn`): `1` asks in Android "Connected to a computer: switch to USB transfer?" (已连接电脑：要切换到 USB 传输吗？); tapping "Switch" (切换) = return to Kindle (firmware with MTP freezes / follows `RETURN_MODE`; old firmware with USB mass storage exits completely), and the Kindle then enters USB transfer; `0` doesn't ask. See `boot/lib/usb.sh` | Settings → Device: "Ask when USB is connected" (插上 USB 线时询问); "Don't ask again" (不再询问) in the dialog |
| `APP_COMPILE` | `auto` \| `speed` \| `off` (`auto`) | App precompilation (section 3). `off` = no background compilation; installs go back to the old behaviour (957 MB models compile speed directly at install time) | Settings → Apps: "Automatically optimize newly installed apps" (自动优化新装的应用) toggle (off / auto) |
| `TIME_12_24` | `auto` \| `12` \| `24` (`auto`) | Android's 12 / 24-hour clock (`settings put system time_12_24`). `auto` = follow the Kindle (section 5) | Turn VeraHome's existing 12-hour toggle into a three-way choice: "Follow Kindle / 12-hour / 24-hour" (跟随 Kindle / 12 小时 / 24 小时); the launcher clock just reads the Android system setting |
| `G_TWO_TAP_ACT` | Action name (`clear`) | What a two-finger tap does (previously always full refresh) | Settings → Gestures: the same action list as the corner long presses |
| `G_TWO_LONG_ACT` | Action name (`invert`) | What a 2-second two-finger long press does (previously always invert) | Same as above |
| `GESTURE_HINT` | `all` \| `stuck` \| `off` (`all`) | Gesture hints (`docs/gesture-hint.md`): a small box drawn by the host. `all` shows a 0.8 s hint for every gesture; `stuck` only shows "Not responding" (没有响应) when a gesture handed to the launcher isn't picked up within 2 s (Android stuck); `off` never shows hints. `action.sh` re-reads `settings.conf` on every gesture, so after apply the next gesture already uses the new value | Settings → Gestures: "Gesture hints: All / Only when not responding / Off" (手势提示：全部 / 只在没响应时 / 关) (writes `GESTURE_HINT=all|stuck|off`; `default` = back to default) |

| `G_TAP` | `0` \| `1` (`1`) | Double-tap the device body to turn pages: when the Kindle's gesturetapd has a `gesture_tap` device, a double-tap on the body while Android is in the foreground = one page-turn key press. No effect on devices without that device (devcap "Base config") | Settings → Gestures: "Double-tap body to turn page" (双击机身翻页) toggle; whether the host has the device can be seen in `input.log`, it's not in status yet |
| `G_TAP_KEY` | `voldown` \| `volup` \| `pagedown` \| `pageup` (`voldown`) | Which key a body double-tap sends (Volume- is "next page" in most reading apps) | Same as above, as a sub-option |
| `KFB_MODE` | New value `3` | Refresh mode "driver auto": hwtcon picks DU / GC16 / GL16 from the histogram, large areas automatically get GLR16 (same as the Kindle's own UI), no dithering | Add an "Auto (same as Kindle)" (自动（同 Kindle）) option to the refresh modes; compare on a real device first |
| `KFB_LIGHTF` | `0`..`3` (`0`) | Light filter (off / weak / medium / strong): pixels with original brightness ≥ 235 / 220 / 200 become 255 (folded into the display bridge's gray table, zero extra cost; applied after the contrast curve, before hardware dithering). Light gray / beige / light green backgrounds and translucent gray overlays become pure white, so there are fewer differences and fewer "large-area changes", fewer full-screen flashes and crisper text. Can also be set per app (`appdisp`) | Display & refresh → Image; per-app display settings; panel quick toggle `lightf` (off ↔ last level) |
| `KFB_DARKEN` | `0` \| `1` (`0`) | Darken: the parts not filtered to white get an extra power of 1.8 on the contrast curve (#999 text → about #4D). Can be set per app | Same as above |
| `KFB_PWRDOWN` | Milliseconds 0..5000 \| `off` (unset = leave alone) | Panel power-down delay (`MXCFB_SET_PWRDOWN_DELAY`). Driver default 0: powers down after every refresh and powers up again for the next one. 100–300 saves the power-up time between consecutive refreshes (slightly more drain); VeraDroid restores the driver's original value on exit | No UI for now; decide the default after real-device testing (section 8) |
| `UI_LANG` | `en` \| `zh` (`en`) | Language of user-visible host messages (e-ink screen text, prompts, messages returned to the launcher) | Set from VeraHome Settings → Language (语言) |
| `SLEEP_KEEP_WIFI` | `0` \| `1` (`0`) | Set in `models/libracolour.conf`. Sleep type while Wi-Fi is on: `0` = `mem` deep sleep, Wi-Fi is powered off before sleep and re-powered on wake; `1` = `freeze`, Wi-Fi stays associated (higher standby drain) | No UI |
| `DIAG_WEREAD_HEALTH_S` / `DIAG_PERF_MINUTE_S` / `DIAG_PERF_SNAPSHOT_S` | Seconds (`300` / `600` / `3600`) | Set in `models/libracolour.conf`. Diagnostic log intervals (WeRead health log, perf log line, perf snapshot) | No UI |

`G_TL` / `G_TR` / `G_BL` / `G_BR` (corner long presses) are unchanged as keys; there are just more actions to choose from (section 2).
**Since 2026-11-14 `G_BL` defaults to `kindle`** (2-second long press in the bottom-left corner returns to Kindle: when Android is stuck there is always a way out that doesn't go through Android); the other three corners default to `none`. Values the user has set stay as they are (what's written in `settings.conf` wins); `G_BL=default` goes back to `kindle`. Only corners whose action isn't `none` count as gestures: the host writes them into `G_CORNERS` in the `gestures` file (e.g. `bl`), `veradroid-input` picks that up on the next touch, and long presses in the other corners still go to Android (previously, if any corner had an action, 2-second long presses in all four corners were swallowed).

### Bottom edge in three parts (branch `feat/edge-thirds`)

| Key | Values (default) | Effect |
|---|---|---|
| `G_EDGE_THIRDS` | `0` \| `1` (`0`; `1` by default on Kobo) | `1`: when swiping up from the bottom edge strip (120 px, scales with `G_EDGE_SENS`), the start position in the left / middle / right third of the logical width triggers `G_EB_L` / `G_EB_M` / `G_EB_R`; if the finger stops after the swipe (within 30 px, scaled to a 1272 px width) for `G_EB_HOLD_MS` ms, `G_EB_HOLD` runs. `0`: the whole bottom edge is one action (back on older models; on Kobo, home because of `G_EDGE_HOME=1`) |
| `G_EB_L` / `G_EB_M` / `G_EB_R` | Action names from section 2 (`appopt` / `home` / `back`) | `back` is sent directly by veradroid-input as the Back key (as fast as the old bottom-edge back); the others go to `action.sh eb <action>`. With `none` and `G_EB_HOLD=none` that part is not a gesture and touches go to Android as usual |
| `G_EB_HOLD` | Action name (`switch`) | Stop after swiping up: switch apps by default (VeraHome's switcher = recent tasks). `none` = don't wait for a stop, act as soon as the swipe is long enough (same timing as the old bottom-edge back); when there is a hold action, the three-part actions run on finger release |
| `G_EB_HOLD_MS` | 200..3000 (`500`) | How long a stop must last |

Only active when the gesture master switch is on (no `nogestures`), `G_EDGE_BACK=1`, and the foreground app isn't in `G_BACK_EXCLUDE`; with the master switch off the bottom edge is still a plain back (not split). The Kobo host writes `G_EDGE_HOME=1`: swiping up from the bottom edge always goes home (`action.sh eb home`), ignoring `G_EDGE_BACK` / `G_BACK_EXCLUDE`, and `G_EDGE_THIRDS` also defaults to `1`; older models don't write this key and behave as before.
No conflict with other gestures: corner long presses need the finger to stay still for 2 s, the split gestures first need an upward swipe of `EDGE_SWIPE`; taps / long presses in the bottom edge strip go to Android after 60 ms as usual;
touches already handed to Android are taken back (cancelled) once the swipe up is recognized. The scroll hint (`SCROLL 1`) is withdrawn (`SCROLL 0`) as soon as a gesture is recognized.
Why the left part is "App optimization" (应用优化) and not the pull-down panel: inside an app the left part targets the current app (refresh mode, etc.);
our "App optimization" page is exactly the "this app only" refresh / full refresh / contrast / font size; on the launcher there is no "current app", so it opens the pull-down panel (global contrast, refresh, etc.).

PW5 / KT5 / KT6 (k49, `goodix-ts`) used to pass touch straight through with no global gestures at all; they now go through veradroid-input like the PW6, and all the gestures above work
. Emergency key written only to `settings.conf`, not in the UI: `KFB_TOUCH_RAW=1` = goodix goes back to plain pass-through
(no global gestures, works in portrait), effective from the next Android start. Corner long presses (hold still for 2 s within 160 px of a corner) now also work when started in the top / bottom edge strips (120 px)
(previously touches in an edge strip only counted as edge gestures, so corner long presses never fired); swipes up / down started in a corner are still back / panel, and taps in a corner go to Android as usual.

## 2. Gesture actions (`run_action` in `boot/action.sh`, whitelist)

| Action | What it does | Notes |
|---|---|---|
| `none` | Nothing | Existing |
| `back` `home` `panel` `switch` | Back / Home / pull-down panel / switch apps | Existing (the launcher's HostService watches `ctl/act.*`) |
| `kindle` (alias `return`) | Return to Kindle (freeze or close according to `RETURN_MODE`) | Existing |
| `clear` (alias `refresh`) | Full refresh (clears ghosting) | Existing |
| `invert` | Invert colours | Existing |
| `stop` | Close Android | Existing |
| `frontlight` | Front light on/off (remembers the brightness before turning off and restores it when turning on; half brightness if none was remembered) | New |
| `lighton` / `lightoff` | Front light on / off | New |
| `sleep` | Sleep now (enters the screensaver, Android freezes along with it) | New. `lipc-set-prop -i com.lab126.powerd powerButton 1` (falls back to `powerd_test -p`). With `preventScreenSaver=1` (debugging) powerd doesn't respond |
| `restart` | Restart Android | New |
| `screenshot` | Take a screenshot, saved to Android's `Screenshots/` | New (host `screenshot` command) |
| `wifi` | Wi-Fi on/off | New |
| `app.<package>` | Open the given app, e.g. `app.com.tencent.weread.eink` | New. Goes through `ctl/app` (the same channel as "Open an app at startup"); package names may only contain `A-Za-z0-9._` |
| `appopt` | Display settings for the foreground app: the launcher's "App optimization" page (`AppDisplayActivity`, applies to this app only); when the launcher / one of our own pages is in the foreground, opens the pull-down panel (global display settings) | New (`feat/edge-thirds`). Needs a VeraHome that knows `ctl/act.appopt` (`feat/edge-thirds-home`); an old launcher does nothing with an unknown action and shows "Not responding" after 2 s. The sign font has no glyphs for "Display optimization" (显示优化), so this action only shows a hint when not responding |

A fixed list in the UI is enough; for the `app.` entry let the user pick from installed apps.

## 3. App precompilation (F6, `boot/lib/compile.sh`)

**Triggers**: after the host `install` command finishes; after `after_boot` installs `veradroid/apps/*.apk`, and for apps installed / updated inside Android
(the watchdog compares the time and size of `packages.list` every 20 s and rescans when they change); a scan 1 minute after boot completes (anything not compiled earlier is queued too); the `compile` command.
**How**: one at a time, `cmd package compile -m speed -f <pkg>`; dex2oat is started by Android's installd, and every 2 s the host sets all its threads to
`nice 19` + `ionice -c3`. Installation itself now only does `interpret-only` (fast install); compilation is left to the background.
**Skip / pause**: already `speed` / `everything` (the host reads the OAT header of the odex directly); battery < 20 % and not charging (pause, check again after 5 minutes);
not enough free memory (957 MB models < 180 MB, 512 MB models < 120 MB: wait; if still not enough after 10 minutes, give up on this batch for now); Android frozen (wait for thaw);
the same install failed twice. If free memory drops below 40 MB during compilation, dex2oat is killed (the app keeps running interpreted). On 512 MB models dex2oat is limited to one thread.
dex2oat has its own 9.5-minute watchdog (big apps get killed by it under nice 19; Duokan measured on the emulator failed at 645 s): during compilation
`--no-watch-dog` is added via `dalvik.vm.dex2oat-flags`, and the host applies its own 40-minute timeout instead. When compilation fails installd deletes the original odex;
the host immediately recompiles an `interpret-only` one, back to the post-install state.

**Scheduling (2026-11-14, after the 0.89 user diagnostics)**: on a real PW6 5.20.2, after a system update WeRead's odex became invalid, and the host recompiled WeRead itself for
357 s while the user was reading (dex2oat 173 MB + WeRead 221 MB → system_server lowmem, ANR in WeRead's :seg service, WindowManager lock waits of 8.9 s). Now:
- The foreground app (`$X/fg`, written by VeraHome's HostService) is not compiled: the queue skips it and compiles others first; it is compiled once it leaves the foreground. If it comes to the foreground while being compiled:
  that package's dex2oat is stopped immediately and requeued (not counted as a failure, no interpret-only fallback). Status `reason=<sentence, e.g. "Will optimize when you stop using this app"> code=foreground msg=…` (reason is a sentence in the UI language, English or Chinese, so launchers can display it directly).
- "In use" = the screen was touched within `COMPILE_IDLE_S` (default 300) seconds (`action.sh poke` touches `$W/lastinput` at most once every 20 s; with all gestures off there is no poke and it counts as idle).
  While in use, starting a compile needs free memory ≥ `COMPILE_ACTIVE_MB` (400; on 512 MB models `COMPILE_ACTIVE_MB_LOW` 200), otherwise it waits indefinitely (`reason=busy`, doesn't count towards the give-up timer);
  if it drops below `COMPILE_ACTIVE_ABORT_MB` (200 / 100) during compilation, it stops and requeues, and only starts again once idle.
- dex2oat threads: system default only when charging + idle (two threads on PW6, peak 378 MB); otherwise always 1 thread (peak about 67 MB). `COMPILE_THREADS` can force it.
- Not enough memory for 10 minutes while idle: the worker stops but the queue is kept, and the watchdog restarts it after 30 minutes (previously the whole queue was dropped until the next boot / app install).
- During the screensaver Android is frozen and can't compile: it isn't thawed for compilation and the screensaver isn't delayed; compilation continues after wake.
- **Optimize now (manual start, 2026-11-19)**: "Optimize now" (立即优化) under Settings → System & performance → App precompilation, and "Optimize" (优化) on an app long press / the Transfer web page, all go through `compile all|<pkg>`,
  which records `$W/compile.manual` (expires when this batch finishes or after `COMPILE_MANUAL_S`=7200 s). Manual mode doesn't wait for "a few minutes without touching the screen" (needidle), doesn't use the "in use"
  400 MB threshold (uses the idle 180 / 120 MB), and queued apps running in the background are `am kill`ed right away (no 10-minute wait); on 1 GB models, ones that can't be ended are compiled anyway after
  `COMPILE_MANUAL_RUNWAIT_S` (30) s, while 512 MB models wait for them to exit and tell the user to swipe them away in "Switch apps" (切换应用). Still kept: no compiling at battery < 20 %, no compiling the foreground app,
  no compiling while frozen, yielding to installs, timeouts; if in use during compilation and free memory < `COMPILE_MANUAL_ABORT_MB` (100 / `_LOW` 60), it stops, manual mode ends there, and it waits for idle.
  Status is written as soon as the command arrives (when there's nothing to compile, `state=idle code=nothing msg=<"All apps are already optimized" in the UI language>`; previously the launcher stayed on "Queued, starting…" (已排队，正在开始…) forever);
  `all` also queues packages whose compiled code dumpsys reports as unusable (stale); a waiting worker is woken by `$W/compile.wake` and immediately rewrites the status under the new conditions.
  Every status line has `code=` (starting / nothing / install / frozen / battery / busy / memory / running / foreground / aot / done) and `time=`; manual runs also have `manual=1`.
- **Very large apps (2026-11-19)**: if the total of classes*.dex in the apk is ≥ `COMPILE_BIG_DEX_MB` (120; Fanqie Free Novels 7.4.5 = 243 MB,
  WeRead 67 MB, Duokan / Douban 44 MB), or this package (in any install) has timed out on speed before: speed is not compiled. With a JIT profile (app has been used) it compiles speed-profile; without one
  it keeps the install-time odex (interpret-only, not recompiled again); if speed-profile has also timed out, only interpret-only. A timeout record only blocks the filter that timed out.
  It doesn't start while another app (not the launcher) is in the foreground (`code=large`), and stops if an app comes to the foreground while compiling / recompiling (busy, waits for idle). Measured with Fanqie on a test device: at install, Android's
  own interpret-only dex2oat peaked at 678 MB (that step is not managed by the host); after that the host didn't queue it; after one use, speed-profile took 272 s with a dex2oat peak of
  765 MB (RSS + swap), done with the launcher in the foreground, and the resident WeRead was not killed.
- Queued apps running in the background that `am kill` can't end: manual and automatic behave the same; after requesting the end, they're compiled anyway after `COMPILE_RUNWAIT_S` (30) s (1 GB models);
  512 MB models wait for them to exit and tell the user to swipe them away in "Switch apps". When the automatic mode asks them to end is unchanged (idle + `COMPILE_RUNNING_WAIT_S`).
- Prefault (`APP_PREFAULT`): done in the watchdog's first round after boot completes (doesn't wait for compilation's one minute); with free memory < 400 MB it isn't marked done and is retried every round; each odex read is recorded in
  `$W/prefault.d/` (cleared by stop.sh). Measured on a test device (1.01, stop Android + drop page cache to simulate an update, then first WeRead launch after boot, am_activity_launch_time):
  opened 150 s after boot: prefaulted 4.9 / 4.9 s, not prefaulted 7.3 / 7.5 s; opened 30 s after boot: new (prefault in the watchdog's first round) 5.8 / 6.1 s, 1.01 (prefault only after 60 s) 6.4 / 7.0 s.
  With a hot page cache 4.5–4.8 s, with the page cache dropped 9–10 s. Another test device, first launch after upgrading to 1.01 (47 s after boot, prefault skipped due to memory): 7.5 s.
- The filter is still speed. On 7.1, speed-profile only compiles the hot methods recorded by the JIT; an app just started after an update has no profile yet, so the result is close to interpret-only;
  for reading apps, speed measured better for page turns / opening books. The cost of long / memory-heavy compiles is contained by the scheduling above.

**Emulator measurements (2026-11-12; QEMU is about an order of magnitude slower than a real device and the build machine had other load, so only relative times are meaningful)**

| Machine | Case | Result |
|---|---|---|
| pw6-5195 (957 MB) | WeRead speed, dex2oat 2 threads, nice 19 | Compiled in 1215 s (beyond dex2oat's own 570 s watchdog, thanks to `--no-watch-dog`); dex2oat peak 378 MB, lowest free memory 381 MB, 33 MB swapped out, no process killed |
| pw6-5195 | Duokan / Moon+ Reader, speed (before the watchdog fix) | Killed by dex2oat's own watchdog at 645 s / 580 s → fixed; after the fix Moon+ Reader compiled in 506 s |
| pw6-5195 | KOReader | vmSafeMode=true, the system only allows interpret-only → recorded as capped, not queued again |
| kt6-5192 (1 GB, 450 MB mlocked to simulate a 512 MB model, WeRead open in the foreground) | WeRead speed, dex2oat single thread | dex2oat peak only 67 MB; free memory stayed above 160 MB, no lowmemorykiller kills, WeRead in the foreground stayed alive; but single-threaded it didn't finish in 40 minutes on QEMU → the host timed out, killed it and restored interpret-only (timeout path verified) |
| pw6-5195 | WeRead cold start (force stop + drop page cache, until WeReadFragmentActivity is resumed) | interpret-only: 113 s / 98 s; speed: 61 s (another run timed out at 150 s, emulator noise is high). The real-device figure of 10.6 s → 4.5 s remains the reference |

Conclusion: 957 MB models compile speed with the system default thread count; 512 MB models compile speed but single-threaded (peak memory down from 378 MB to 67 MB), start only with free memory ≥ 120 MB,
and abort immediately at < 40 MB. How long single-threaded WeRead compilation takes on a real device hasn't been measured (estimated a few minutes to over ten minutes; host timeout 40 minutes).

**Commands**

| Command | Description |
|---|---|
| `compile all` | Queue all data-partition apps not yet compiled to speed |
| `compile <package>` | Force recompilation of this one (even if already speed) |

**Progress**: `/dev/kfb/ctl/compile.status` (rewritten on every state change):

```
state=running          # idle | running | waiting | paused
pkg=com.tencent.weread.eink
index=2                # position in this batch
total=5
reason=                # when waiting / paused: battery | memory | frozen | off | install; for foreground / in use it is a sentence in the UI language (UI_LANG), plus code=foreground|busy
msg=                   # if present, a sentence for the user (foreground / busy); the launcher and Transfer web page show it directly
last=com.foo ok 37     # previous one: package result(ok|fail) seconds
```

The launcher shows "Optimizing WeRead (2/5)" (正在优化 微信读书（2/5）): it looks up the name from `pkg` in PackageManager itself. The result log (last 200 entries) is at
`/data/.vd-compile.log` in Android (host `$SYS/data/.vd-compile.log`).

## 4. Battery / drain (side product of E5, E6, `boot/lib/energy.sh`)

`/dev/kfb/ctl/status`, written by the `status` command, has these extra lines:

| Key | Description |
|---|---|
| `batstart` | Battery level at the reference point (Android start; reset after charging or when the level goes back up) |
| `batmins` | Minutes since the reference point |
| `batdrain` | Average drain in % per hour (one decimal; absent when less than 10 minutes or less than 1 % drained) |
| `wifips` | Whether Wi-Fi power saving is currently `on` or `off` (absent if it can't be read) |
| `wifipsmode` | The `WIFI_PS` setting |

In addition the host logs at most one line every 10 minutes to `$SYS/battery.log` (not visible from Android at `/data/../battery.log`; if the launcher needs it, add an export command later):
`<unix time> <level> <charging 0/1> <run|frozen|saver>`, at most 64 KB. Daily drain curves and drain split by foreground / frozen / screensaver can be computed from it.

## 5. Time zone and 12 / 24-hour clock (B8, `boot/lib/tz.sh`)

**Findings** (5.19.x firmware, pw6-5195 / kt6-5192 emulators):

- `/etc/localtime` → `/var/local/system/tz`. Once the user picks a time zone in the Kindle's "Device time" this is a TZif file; if never picked it doesn't exist (UTC).
  The Kindle has no `/usr/share/zoneinfo` time zone files and no place storing the IANA name (the KPP UI library separately reads `/var/local/system/tzVar`,
  format `KINDLE_TZ=GMT+offset`, offset only).
- The last line of a TZif v2+ file is a POSIX rule (`CST-8`, `IST-5:30`, `EST5EDT,M3.2.0,M11.1.0`…), including DST rules.
- 12 / 24-hour: lipc `com.lab126.kppsettings timeFormat` (string `12` / `24`, read-write; changing it in the Kindle settings UI sends a `timeFormatChanged` event).
  On the emulator, writing 24 with `lipc-set-prop` still reads back 12 (the property is probably owned by the settings UI process and only accepts its own UI): on a real device change it in the Kindle settings UI; the host only reads it.
  **5.17 firmware has no `com.lab126.kppsettings`** (measured on kt6-517104: lipcErrNoSuchSource): with `TIME_12_24=auto` nothing happens, 12 / 24 can only be chosen manually.

**How**:

- Before boot: look up the rule at the end of the TZif in a table (about 60 common time zones, including +05:30 / +05:45 / +06:30 / +09:30 / +08:45 / DST regions); the name must exist in Android's
  tzdata (2016g). For rules not in the table, use the current offset first (non-whole-hour offsets also map to a real region name; whole hours use `Etc/GMT∓N`), while scanning Android's tzdata in the background
  for a zone with exactly the same rule; the result is cached in `$SYS/tzcache` and swapped in for the exact name at boot completion / the next thaw.
- Time zone changed on the Kindle while frozen: after thaw, Android is notified via `service call alarm 3 s16 <zone>` (AlarmManager.setTimeZone), and apps receive `TIMEZONE_CHANGED`.
- 12 / 24: read `timeFormat` at boot completion and on every thaw (when `TIME_12_24=auto`); `settings put system time_12_24` only when it differs from what was last written.

**Clock (AlarmManager; 1.00 user report "the time is still wrong", fix/100-hotfix)**: Android and the Kindle share the kernel clock, so the time itself is never wrong;
what's wrong is "when the display updates". 7.1's AlarmManager uses 5 timerfds, of which `CLOCK_REALTIME_ALARM` / `CLOCK_BOOTTIME_ALARM` need
`CAP_WAKE_ALARM`; 7.1's zygote doesn't give it to system_server (added in 8.0), so `timerfd_create` returns EPERM, and logcat shows
`AlarmManager: Failed to open alarm driver. Falling back to a handler.`. The fallback Handler counts uptime (sleep not included), wakeup / non-wakeup alarms
share one message and later ones displace earlier ones, so `TIME_TICK` arrives minutes to hours late (measured on a test device: in `dumpsys alarm` TIME_TICK was 22 minutes overdue and not sent,
the next wakeup alarm 10 hours away; on another test device just over 1 minute overdue). The clocks in the status bar / readers (Duokan, WeRead page footers) and apps' scheduled tasks all stall with it.
- Host (`alarmfix_*` in `container.sh`, the workaround until the image is fixed): before boot, copy `system/lib/libandroid_servers.so`, patch two places and bind-mount it over the original:
  in the clock table the two `*_ALARM` entries become `CLOCK_REALTIME` / `CLOCK_BOOTTIME` (doesn't wake the Kindle, sleep stays with powerd; timers still expire right after wake),
  and epoll doesn't add `EPOLLWAKEUP` (`movt r5,#0x2000` → `nop.w`: timers expiring while frozen don't hold a wakeup source in the kernel). It only patches when both original byte sequences match
  (1.00's pw6 64-bit and 32-bit images have the same offsets: table 154856, instruction 52736); the file in the image is untouched (it's a hard link to the old image used for rollback). `ALARM_FIX=0` turns it off.
  Measured on a test device: after the patch there's no `Falling back`, all 6 of `system_server`'s timerfds are in epoll (events 0x19, no EPOLLWAKEUP), TIME_TICK fires once a minute.
- Image (`android/small-patches.py`): when `timerfd_create` gets EPERM, switch to a clock that needs no permission, and don't add EPOLLWAKEUP to epoll; included in the next image build.
- Launcher (VeraHome): the home clock and status bar, besides the uptime-based minute tick, also receive `TIME_TICK` / `TIME_SET` / `TIMEZONE_CHANGED` (refresh immediately after the Kindle wakes or the time zone changes);
  home refreshes the clock card when coming back from an app (fix/home-clock-resume; after 1.00's perf/home-1core it otherwise waited until the next full minute).

## 6. Offline update folder (H2, `boot/lib/localupdate.sh`)

**Where**: the Kindle's `veradroid/update/` (path as seen over USB; on the device `/mnt/us/veradroid/update/` = `/mnt/base-us/veradroid/update/`);
create it if it doesn't exist. Put any of the following in it:

- `veradroid-pw6-<version>.tar.gz` (PW6 / Colorsoft, 5.x kernel) or `veradroid-k49-<version>.tar.gz` (PW5 / KT5 / KT6, 4.9 kernel)
- The whole offline package `VeraDroid-Offline.zip` / `VeraDroid-Offline-Experimental.zip` (no need to unzip)
- Optional: `<package name>.sha256` (SHA-256 of the whole file); for old packages without a manifest you can also add the `bootstrap.sh` from an offline package

**When it installs**: the next time "VeraDroid Launch" (VeraDroid 启动) is tapped (a cold start with Android not running), or when the launcher sends the command `localupdate install`
(stops Android first, starts the new version automatically after installing).

**Checks** (in order; the first ones only look at file names and are fast):

1. Whether it matches this device's kernel (5.x only accepts pw6, 4.x only k49; older 3.0-kernel models not supported yet), and whether the version is **newer than the installed one** —
   the same or older is never installed (no downgrades). Failing files are renamed `*.rejected` and not looked at again.
2. `manifest.json` in the package: `product` must be `veradroid-<variant>`, and `version` must match the file name.
3. `SHA256SUMS` in the package (written by pack.sh since 0.89 / 0.97, covering every file in the package; the system image `rootfs.tar.gz` is streamed from the package through sha256sum without extracting) is checked file by file.
   Packages built earlier have no manifest: as a fallback, the whole package and the system image's gzip CRCs are read through completely. If a `.sha256` is present, the whole file is checked too.
4. Installer: uses the `bootstrap.sh` shipped in the package (same version); old packages use the one in `update/` or in the zip. Same path as the library offline install (`VD_BUNDLE`):
   back up user files before installing, the `veradroid-install.incomplete` marker, old program directory / system kept as `host.bak.*` / `rootfs.bak.*`, automatic rollback on the next start if interrupted.

**Result**: `veradroid/update/result.txt` (`KEY=value`):

```
time=2026-11-12 08:40:01
result=ok              # running (verifying / installing) | ok | failed | rejected
file=veradroid-pw6-0.89.tar.gz
from=0.88
to=0.89
reason=...             # reason when failed / rejected (in the UI language, can be shown directly)
```

Success: the package is deleted. Failure: renamed to `*.failed` and kept. Detailed log in `/mnt/base-us/veradroid-localupdate.log` (includes the installer's own output).

**Commands**

| Command | Description |
|---|---|
| `localupdate check` | Lists candidates by file name only, writes `/dev/kfb/ctl/update.local`: `installed=`, `variant=`, one line per package `candidate=<file> <variant> <version> <ok\|not-newer\|wrong-variant\|bad-name\|unsupported-kernel>`, last result `last.result=`… |
| `localupdate install` | Verifies and installs the newest valid package; Android is stopped first, and the new version is started after installing |

UI suggestion: in Settings → Device & updates, when `check` has an `ok` candidate show "Offline update 0.89 found, tap to install" (发现离线更新 0.89，点此安装); show the last result from `last.*`.
When `veradroid-*.tar.gz` / `VeraDroid-Offline*.zip` is uploaded on the Transfer web page, it can be saved straight to the Kindle's `veradroid/update/` (host path `/mnt/base-us/veradroid/update/`).

## 7. Storage: adjustable system disk size (`boot/lib/storage.sh`, `boot/resize.sh`, branch `feat/storage-resize`)

Only meaningful on models where "the system disk is an image file `/mnt/base-us/veradroid-sys.img` on the Kindle storage": PW5 / KT5 / KT6 / Scribe (`host/k49`) whose user partition is FAT or fscrypt-encrypted.
The PW6 (`host/pw6`) has no image; Android uses the Kindle's free space directly: `st.mode=shared`,
resize commands always answer `error=shared`, and the UI shows "Shares space with the Kindle, no adjustment needed" (与 Kindle 共用空间，无需调整) plus the free space.

**Rules**

- Grow: ext4 with the image mounted → **online** (lengthen the file → `losetup -c` → `resize2fs /dev/loopN`; the kernel grows it online, Android keeps running).
  When online isn't possible (ext3, losetup without `-c`, online failed) → offline.
- Shrink: **offline** only: stop Android (boot screen shows 1/4…4/4) → `e2fsck -f` → `resize2fs` → confirm from the superblock that the file system no longer exceeds the target → truncate the file → `e2fsck -f` again → restart Android.
  If any step fails the file is not truncated, boot proceeds normally, and the reason is written to "last result".
- Lower bound `st.min` = used × 1.03 + 128 (journal) + 200 (margin), rounded to a multiple of 64, at least 768; offline it is double-checked with `resize2fs -P`.
- Upper bound `st.max` = what the image actually occupies (a sparse file on ext4) + Kindle free space − 256 (kept for the Kindle); capped at 4095 MB when the user partition is FAT (single file 4 GB − 1).
- Power loss / killed: there is an "in progress" marker outside the image, `/mnt/base-us/veradroid-resize.state`. Before the next mount a full `e2fsck` runs first, then the superblock is checked:
  if the shrink had finished, the file is truncated (complete); if not, the file system is still the original size and the file untouched (rolled back); for a grow, the file system is extended to the file size.
- Battery below 15% and not charging before an offline resize → `error=battery`.
- Auto grow `STORAGE_AUTO` (default `1`, a settings key, also changeable by command): when free space in the image is < 200 MB and it can still grow, the watchdog (every 20 s) grows it by 512 MB;
  done on the spot if online is possible, otherwise recorded in `/mnt/base-us/veradroid-resize.pending` and done at the next Android start. If it can't grow (no space on the Kindle / FAT 4 GB) it warns only once.
- Tools: the firmware's own `resize2fs` / `e2fsck` are preferred; otherwise the static builds in the package (`bin/resize2fs`, `bin/e2fsck`, e2fsprogs 1.47.1, `tools/cross/build-e2fs.sh`).
- The installer (`bootstrap.sh`) no longer creates a fixed 3072 MB image: it starts at 2048 and, if Kindle free space isn't enough (image + 300 install margin + 256), falls back to 1536 / 1280 / 1024 in turn.

**Commands (`/dev/kfb/ctl/cmd`)**

| Command | Effect |
|---|---|
| `storage info` | Rewrites `/dev/kfb/ctl/storage` (the `st.*` below, all in MB) |
| `storage resize <MB>` | Resize to this size. The reply is written to `/dev/kfb/ctl/storage.result`: `ok=1 mode=online image=<MB>` (done), `ok=1 mode=offline from= to=` (Android is closed right away and restarted automatically when done), `ok=0 error=<reason> min= max= image=` |
| `storage auto on\|off` | Changes `STORAGE_AUTO` (`off` also cancels a pending "grow at next start") |

`error=`: `shared` (PW6), `nan`, `same` (less than 16 MB from the current size), `small` (below the lower bound), `nospace` (not enough Kindle space), `fatlimit` (FAT 4 GB),
`toobig` (> 32 GB), `busy`, `battery`, `notool`, `extend` (lengthening the file failed).

`st.*` keys: `st.mode` (`image` / `shared`), `st.image` (image file size), `st.alloc` (actually occupied), `st.total` / `st.used` / `st.free` (the file system in the image),
`st.kindle_total` / `st.kindle_free` (Kindle side), `st.min` / `st.max` (adjustable range), `st.cap` (upper bound comes from `space` / `fat` / `hard`), `st.keep` (256),
`st.kfs` (user partition file system), `st.fs` (the image's: ext4 / ext3), `st.online` (whether growing can be done online), `st.auto`, `st.busy`, `st.pending` (size to grow to at next start),
`st.last.time` / `.result` (`ok` / `refused` / `failed` / `rolledback`) / `.op` (`grow` / `shrink`) / `.from` / `.to` / `.reason`.
`shared` mode only has `st.mode`, `st.kindle_total`, `st.kindle_used`, `st.kindle_free`, `st.kfs`.

Messages the host pushes to the launcher go to `/dev/kfb/ctl/storage.notice` (one line; HostService deletes it after showing a toast): `grown <old> <new>`, `pending <MB>`, `full <fat|space>`,
`result <ok|failed|rolledback|refused> <grow|shrink> <old> <new>`.

**Admin web page (`WebAdmin.java`, host verbs `storage` / `storageresize <MB>` / `storageauto 0|1`)**

| Endpoint | Request | Response |
|---|---|---|
| `GET /api/sys/storage` | – | `{"ok":"1","st.mode":"image","st.image":"3072","st.used":"812",…}` (the `st.*` above, all values are strings) |
| `POST /api/sys/storage/resize` | `{"mb":2048}` | Contents of `storage.result`: `{"ok":"1","mode":"online","image":"2560"}` / `{"ok":"1","mode":"offline","from":"3072","to":"2048"}` / `{"ok":"0","error":"small","min":"1536","max":"4095","image":"3072"}`. An online grow returns only when done (may take a minute or two on FAT); a few seconds after an `offline` reply Android is closed and the web page disconnects; reconnect a few minutes later and read `st.last.*` from `/api/sys/storage` |
| `POST /api/sys/storage/auto` | `{"on":true}` | `{"ok":"1", …st.*}` |
| `GET /api/overview` | – | `hostinfo` also carries the same `st.*` keys, so the overview page can draw two usage bars directly (Android: `st.used`/`st.total`; Kindle: `st.kindle_free`/`st.kindle_total`) |

**Emulator measurements (2026-11-12; ks1-5202 = Scribe 5.20.2, ext4 + fscrypt user partition; pw5b-5192 = PW5 5.19.2, FAT, 512 MB)**:
online grow (Android running; FIFO / web page / launcher UI) ks1 5 times, pw5b 5 times; offline shrink / grow (resize.sh, FIFO-triggered Android restart) ks1 2 times, pw5b 6 times;
rejections (small / nospace / fatlimit / same / nan) ≥ 2 times on each; ks1 grown to 4200 MB (ext4 user partition isn't limited to 4 GB);
auto grow (filling the image) 2 times on each, completed online with a notice; "grow at next start" ks1 2 times; after kill -9 during resize (shrink 3 times, grow 3 times, with Android 2 times) and restarting:
everything either completed or rolled back, checksums and canaries (300+ files, Chinese names, symlinks) all matched, and `e2fsck -f -n` was clean every time.
Not verified on a real device; legacy (3.0 kernel, ext3, offline only) not tested; PW6 shared-space mode only simulated `st_info` / `st_request` on ks1.

Log: `/mnt/base-us/veradroid-resize.log`. Over SSH you can also run `sh /mnt/base-us/veradroid/boot/resize.sh <MB>` directly (with Android not running it only resizes, doesn't start).

## Real-device notes (2026-11-12, PW6 5.19.5)

- Time zone: on the real device `/var/local/system/tzVar` stores a region name (`KINDLE_TZ=Asia/Tokyo`), and `/var/local/system/tz` is a TZif v1 without a POSIX rule.
  `tz_kindle_name` uses this name first (only if Android's tzdata has it), and only then falls back to rule / offset. Before the fix Android was `Etc/GMT-9`, after it `Asia/Tokyo` (JST).
- Precompilation: after boot the only interpret-only app (Moon+ Reader) was queued automatically, and `ctl/compile.status` showed progress correctly.
- Wi-Fi power saving: `wifips=on wifipsmode=auto`.

## 7. Library entry and self-check after returning to Kindle (2026-11-12, user report on KT6 firmware 5.17)

### What we write to user storage

Install / update / uninstall only write and delete files with fixed names; nothing else is touched (KUAL, KOReader, other `.sh` entries, other folders under `extensions/`):

| Location | File | Written by | Deleted by |
|---|---|---|---|
| `documents/` | `VeraDroid 启动.sh` (library title **VeraDroid**) and its `.sdr` | Installer; restored by `launcher_ensure` if deleted | Uninstall |
| `documents/` | `VeraDroid.sh` / `VeraDroid-Experimental.sh` / `VeraDroid-Offline.sh` (title "VeraDroid install…" (VeraDroid 安装…)) and `.sdr` | Placed by the user | Deleted by the installer 30 s after a successful install |
| `documents/` | `veradroid-*-*.tar.gz`, `bootstrap.sh` and our `README.txt` from the offline package | Placed by the user | After a successful offline install |
| `veradroid/` | Program directory; `VeraDroid-Launch.sh` in it is a backup of the entry, title **VeraDroid (backup entry)** (VeraDroid（备用入口）) | Installer | Uninstall |
| `extensions/VeraDroid/` | KUAL menu (`start.sh` `install.sh` `config.xml` `menu.json`) | Installer | Uninstall (only these four files; the folder only if it ends up empty) |
| Root | `veradroid-sys.img`, `veradroid-*.log`, `veradroid-user-backup-*.tgz`, `veradroid-cc.db.*` | Installer | Uninstall / rotation |

- The backup entry's title differs from the main entry's: a user once copied the whole `veradroid` folder into `documents`, and two identical "VeraDroid" entries appeared in the library.
  When `launcher_ensure` puts the backup back into the library it changes the title back to `VeraDroid`.
- How the library runs scripts (SH_Integration of the Véra jailbreak): `appmgrd` finds `tech.hackerdude.shell_integration.launcher` by `text/x-shellscript`,
  which runs `fbink -k; sh -l "<script>" 2>&1 | fbink -y 5 -r`. Tapping the same entry twice runs it twice
  (measured on the kt6-517104 emulator with `lipc-set-prop com.lab126.appmgrd start "file:///mnt/us/documents/<script>"`).
- Cover: the indexer's `sh_integration_extractor.so` decodes `# Icon: data:image/png;base64,…` in the script header into `<script>.sdr/icon.png`,
  and `p_thumbnail` in `cc.db` points to it; scripts without `# Icon:` (the user's own entries) look like plain documents; that's the jailbreak environment's behaviour, not something we can change.
  Our entry has an icon; on return to Kindle, if the entry is already in the library but has no `icon.png`, `launcher_ensure` asks the indexer to rescan that one file
  (once per firmware version, recorded in `$SYS/launcher-icon.tried`).

### States you may hit after tapping "Launch" (启动) (`boot/veradroid.sh`)

| State | Before | Now |
|---|---|---|
| Another launch still in progress | Exit immediately, nothing on screen | Screen shows "Starting, please wait" (正在启动，请稍等) |
| The previous `stop.sh` hasn't finished | (0.96 and earlier) collided with it: Android started behind the Kindle UI, the system disk half unmounted | Wait for it to finish (up to 120 s), with an on-screen message |
| Android alive and not frozen, but the Kindle UI in front | Exit after `open_app`: nothing responds no matter what you tap | Fully stop, then cold start |
| Kindle shutting down / rebooting | Started as usual; the shutdown hook stopped it immediately without restoring the Kindle UI | Don't start; if `/tmp/shutdown_in_progress` is only a leftover, start as usual but without the shutdown hook |

### Self-check after returning to Kindle (`userstore_check` in `common.sh`)

Runs once at the end of `stop.sh` and once after returning from freeze; results are appended to `veradroid/last-stop.log` (visible over USB, only the last 60 lines kept) and the kernel log:

- `volumd` / `awesome` still in SIGSTOP: send SIGCONT (with `volumd` stopped, connecting USB to a computer does nothing);
- An `mtp` job we stopped didn't come back: start it again; `framework_start` now starts `mtp` first and waits for `com.lab126.mtp` to register before waking `volumd`;
- System disk mounts or loop devices still present after a full exit: list the mount points and processes that still have files on the system disk / program directory open.

Kernels without PID namespaces (KT6 on firmware 5.17, chroot mode):

- Container processes are identified by "root directory on the system disk's loop device" (`chroot_pids`) rather than only by the `/proc/PID/root` path: once the root has been lazily unmounted that link reads `/`,
  so the old method found none of them, the processes stayed, the loop device couldn't be detached, and only a Kindle reboot helped;
- Returning to Kindle always fully exits (`RETURN_MODE` forced to `off`): in this mode the container's forty-odd mounts land directly in the Kindle's mount table, and the freezer group is empty,
  so "freeze" actually freezes nothing. A more thorough fix is a private mount namespace + `pivot_root` as in `host/legacy` (whether CLONE_NEWNS works on the 4.9 kernel hasn't been verified).

Not verifiable on the emulator: USB to a computer on a real device (the emulator has no USB host, and the `mtp` job in the image is replaced by an empty job).

## 8. New settings entries on the device (branch `feat/parity-gaps`, VeraHome `HostSettingsActivity`)

Keys that previously only the host / Transfer web page could change now have entries in the settings pages, all going through `HostLink.settings` (`ctl/settings.new` + `apply` → `settings.conf`). Each item is one "‹ value ›" stepper row; a tap only changes the text of that row.

| Entry | Key | Options |
|---|---|---|
| Settings → Display → Display & refresh | `KFB_ROTATE` | 0 / 90 / 180 / 270 (for 90 and 270 the host restarts Android automatically) |
| Same | `KFB_SMOOTH` | 0 Custom / 1 Smooth / 2 Balanced / 3 Quality (non-zero values decide the two items below) |
| Same: partial refresh | `KFB_MODE` | 0 Balanced / 1 Most accurate gray / 2 Fastest / 3 Auto (same as Kindle) |
| Same: full-page refresh "how big counts as a full page" | `KFB_REAGL_MIN` | 30 / 35 / 50 / 70 / 85 (%, default 35; 85 in 0.94 and earlier) |
| Adaptive merge (epd2) | `KFB_SETTLE2` | Milliseconds, default 40: a frame right after a refresh that changes only a small strip (< 1/5 of the screen) waits only this long; scrolling / animation still wait the full `KFB_SETTLE`; 0 = the old behaviour |
| Fast scroll refresh (epd2) | `KFB_SCROLLDU` | Milliseconds, default 0 (off): use DU for large consecutive changes, then one 16-level gray pass after they stop for this many ms; try 300 |
| Grayscale for images (epd2, balanced) | `KFB_IMG` | Percent, default 0 (off): when mid grays reach this share of a small region (an image), use GL16 instead of DU; try 25 |
| Same: full-screen flash | `KFB_FLASH` | 0 / 1 / 3 / 6 / 8 / 10 / 20 pages |
| Settings → Device & updates → System & performance | `WIFI_PS` | auto / on / off |
| Same | `LOWMEM`, `KINDLE_UI` | auto / on / off; auto / keep / freeze / stop (take effect at the next start) |
| Same | `APP_COMPILE` | auto / off; `ctl/compile.status` is shown below it (follows changes via inotify), "Optimize all" (全部优化) = command `compile all` |

`LAN_PORTS` has been removed (it was never implemented).

## 9. Lock screen PIN (removed)

This feature has been removed: there is no entry in settings, and nothing locks at boot / on wake from the screensaver; a PIN set in an older version is cleared automatically at startup after upgrading.
`LockScreen.java`, `LockSettingsActivity.java` and the host's `boot/lib/lock.sh` were deleted as well.

## 10. Screensaver picker (`ScreensaverActivity.java`, host `boot/lib/saver.sh`)

- Settings → Device & updates → Screensaver: the first cell is "Kindle built-in" (Kindle 自带), followed by the images in Android's `/sdcard/Screensaver/` and in `veradroid/screensaver/` on the Kindle storage (3×3 thumbnails per page);
  buttons "Use Kindle's built-in" (用 Kindle 自带的) and "Rotate all images" (轮换全部图片); tapping an image = use only that one; "Import from internal storage…" (从内部存储导入…) copies an image into `/sdcard/Screensaver/` and selects it.
- Selection file `/sdcard/Screensaver/.vd-saver` (host `$SYS/data/media/0/Screensaver/.vd-saver`): `mode=kindle|rotate|one`, with `one` also `file=sd/<file name>` or `file=vd/<file name>`.
  The host only accepts a file name (no `/`, not starting with `.`); if the file is gone it falls back to rotation. **No such file = the old behaviour** (rotate if there are user images, otherwise Kindle built-in), so existing users see no change.
- Android can't see `veradroid/screensaver/`: when the page opens it sends `saver list`, and the host copies the images there (each ≤ 32 MB, total ≤ 96 MB, at most 60, `cp -p` keeps the modification time) plus one Kindle built-in screensaver image (`.kindle-preview.png`) to `/dev/kfb/saver/` (tmpfs),
  also writes `.skipped` (too large, not copied: file name, bytes), `.panel` (fbink's `viewWidth viewHeight`), `.elsewhere` (how many images are in folders on the Kindle disk that VeraDroid doesn't read, such as `screensaver`, `linkss/screensavers`),
  and writes `ctl/saver.listed`; when the page closes it sends `saver done` to delete them.

### Formats (branch `fix/saver-formats`, 2026-11-19, user asked "does the screensaver have to be png?")

- Previously the host and the launcher only accepted the extensions `png / jpg / jpeg` (any case); other formats were silently ignored and not shown; the page only said "jpg / png".
- The host's fbink (newer models `host/*/bin/fbink` v1.25.0-543, older models v1.25.0 in the package, all `IMAGE=1`, stb_image) supports **JPEG (including progressive) / PNG / BMP / GIF (first frame) / TGA / PNM**;
  not WEBP, HEIC, AVIF, TIFF. The `eips -g` fallback used when there is no fbink with image support only supports PNG.
- Now:
  - Files in both folders with the extensions `png jpg jpeg jpe jfif bmp gif webp heic heif avif tif tiff` (case-insensitive, `saver_is_img` / `SaverFormat.EXTS`) are all listed; the format is detected from the file header (`saver_kind` / `SaverFormat.sniff`), not the extension.
  - When the launcher opens the screensaver page (and on "Import from internal storage…"), every image is converted to an 8-bit grayscale PNG for this panel (`SaverImage.convert`: BitmapFactory decode, large images first coarsely downscaled with inSampleSize,
    scaled proportionally to the panel size from `.panel`, JPEG EXIF orientation corrected, transparent PNGs keep their transparency = still overlaid on the current page as before, everything else on a white background), stored as `Screensaver/.vd-cache/sd-<name>.png` / `vd-<name>.png`,
    with `.src` next to it = the original's `stat -c '%s %Y'`. If the original is deleted, the converted copy is deleted the next time the page opens.
  - On entering the screensaver (`saver_resolve`): if `.src` matches, the converted image is drawn; if never converted, the original is drawn (formats fbink supports); unconverted webp / heic and the like are skipped and logged as `screensaver: skipped … (webp: …)`.
    If the chosen image is unusable or fbink can't draw it (corrupt image), the next one is tried, up to 8; if none works the Kindle's built-in `bg_ss*.png` / `default.png` is used, so the previous screen is never left on display.
  - Unusable images show "Unusable + reason" (用不了 + 原因) in their cell; tapping shows the reason (HEIC: convert to JPG first; corrupt image; too large > 32 MB), and they can't be selected; for images in the wrong folder (`screensaver` / `linkss` on the Kindle disk,
    lowercase `screensaver` in Android) the page says where they are and how many.
- Tests: `tests/saver-formats-test.sh` (host functions + 10 rotations with a fake fbink + `saver list`; JVM tests for SaverFormat's header detection, scaling, PNG encoding).

## 11. One-handed mode, ask before crash upload

- One-handed mode (Settings → Launcher → One-handed mode (单手模式), pref `onehand`): the home top bar and app grid move to the bottom 60% of the screen, and the area above holds a large "▼ Pull-down panel" (▼ 下拉面板) button. Affects home only.
- Diagnostic upload when the launcher crashes (`DiagConsent.java`, pref `crash_upload`): previously it ran `diag-upload` directly; now only `always` uploads automatically, `never` doesn't, and **not chosen yet = no upload**:
  it only records `crash_pending` and asks once the next time the launcher starts: Always upload / This time only / Don't upload (总是上传 / 仅这次 / 不上传). Can be changed under Settings → Device & updates → Logs; the description lists what the diagnostic package contains
  (dmesg, last_kmsg, /proc/cmdline, /proc/cpuinfo including the serial number, /var/log/messages, logcat, dumpsys, etc.). The manual "Upload full system logs" (上传完整系统日志) and "Feedback" (问题反馈) are unchanged.

### Emulator measurements (2026-11-13, pw6-5186 = PW6 5.18.6, host replaced with this branch's host/pw6, VeraHome 93cac32; host machine load 9–12)

- Lock screen: after setting a PIN lock.xml only has salt / hash / len; power button sleep → the first frame on wake is the lock screen; 5 wrong entries in a row → "Try again in 30 seconds" (请 30 秒后再试), and a correct entry during the wait doesn't unlock; a correct entry after 30 s unlocks;
  `veradroid/reset-pin.txt` + sleep / wake → the file is deleted, lock.xml cleared, the lock screen gone (done twice).
- Display & refresh / System & performance: `KFB_MODE`, `KFB_REAGL_MIN`, `KFB_ROTATE` (180 live `rotate 0 -> 180 (live)`; 90 restarts Android automatically) and `WIFI_PS` were all written to `settings.conf` (host apply takes a few seconds on QEMU);
  after "Optimize all" `compile.status` became running, and the row on the page followed (inotify).
- Screensaver: picking one from veradroid/screensaver → `.vd-saver` = `mode=one file=vd/usb-test.png`, power button sleep log `screensaver: …/usb-test.png`; switching to Kindle built-in → `bg_ss01.png`.
- One-handed mode: turned on in settings, back on home the top bar and grid are in the bottom 60%, and "Open pull-down panel" (打开下拉面板) opens the panel. Crash prompt: after placing a `crash_pending` and restarting the launcher → dialog; choosing "Don't upload" (不上传) → `crash_upload=never`, no upload triggered.
  The step of actually crashing the launcher (`onCrash` writing the marker) wasn't done on the emulator.

## 12. Per-app display settings (branch `fix/ux`, `boot/lib/appprof.sh`, one copy shared by all three hosts)

- **Foreground signal**: VeraHome `HostService`'s TaskStackListener (the system notifies whenever the task stack changes; fallback re-checks at 1.5 / 5 / 15 s and a
  `getRunningTasks(1)` every 10 s, all of which already existed) → command `fg <package>` (launcher / our own pages = `fg home`; pages overlaid on an app such as the panel, settings and display settings don't count as an app switch).
  When the launcher itself opens an app it sends this before `startActivity` (switched before the app draws its first frame). No dumpsys, no polling; works on 512 MB models too.
- **Files**: `$VD/boot/appprofiles.conf` built-in recommendations (`<package>[*] KEY=v;KEY=v`, `*` = prefix); `$SYS/settings.apps` the user's own
  (`<package> KEY=v;...`, `<package> -` = follow global for everything; a line replaces the built-in one entirely; lives next to settings.conf, untouched by the installer);
  `/dev/kfb/appprof` the merged table for the launcher (`<package> b|u|ub <spec>`); `$SYS/settings.app` the parameters actually in effect for the current foreground app (cleared at boot).
- **Commands**: `fg <pkg>|home`, `appset <pkg>|<spec>` (empty spec = delete the user's entry; `-` = follow global for everything; `appset *|` = clear all).
  `appdisp home` is equivalent to `fg home`; the old launcher's `appdisp <pkg>|<spec>` still works.
- Key whitelist same as `appdisp`; nothing is sent when the package / resulting parameters are unchanged. An app's own `KFB_MODE` is not overridden by the smoothness level (`KFB_SMOOTH`).
- On older (legacy) models the display bridge has no fast scrolling / image grayscale: the table can still contain them, they just have no effect; the launcher doesn't show these two items when `/dev/kfb/settings` has no `KFB_SCROLLDU`.
- Display bridge: `SET` only redraws the full screen when contrast / dithering / invert / light filter / darken changed (previously it always redrew, causing an extra full refresh over the app's first frame on every app switch);
  `LAUNCH <ms>`: sent when the launcher opens an app / the task stack switches to another app; solid-colour frames (the white / black screen of a starting window) within <ms> are not put on screen and the previous screen is kept; after 600 ms "Loading" (加载中) is drawn over it,
  ending at the first frame with content (or when the time is up).

### Measurements (2026-11-16/17, branch fix/ux)

- One test device (PW6 5.19.5, release 0.95, baseline before the change; not tested on a real device after the change): on cold start the solid-colour starting window stayed on screen
  about 2.0 s for EinkBro and about 1.6 s for KOReader (fb0 sampled every 250 ms, about 2 KB gzipped = only the status bar); WeRead's 0.7–6.9 s is its own logo page (has content, shouldn't be blocked);
  every app launch from the launcher caused an extra full-screen REAGL (`appdisp home` → SET → redraw); once `animator_duration_scale` was set to 1 it stayed 1.
- PW6 emulator (PW6 5.20.2 + 0.95, 5–10× slower than a real device): after the change SET no longer redraws (log `(no redraw)`);
  opening EinkBro / Moon+ Reader from the launcher: solid-colour frames were held back, the previous screen kept, "Loading" after about 0.6 s (apps are so slow on the emulator that they were only released when the 5 s timeout hit);
  KOReader's starting window has content in 6–8 % of rows (above the 6 % threshold) and is shown as usual. Animation scale set to 1 went back to 0 immediately.
  From the host handling `fg` to the display bridge receiving SET: 450–790 ms on the emulator (settings_load about 150 ms of that; expected 100–200 ms on a real device, not measured).
  IME hidden: the two frames after HINT use REAGL; a toolbar that the app redraws only 3 s later on the emulator is still DU.
- PW4 emulator (PW4 5.18.1, 4.1 kernel, 490 MB, legacy 0.21 host + this branch's appprof.sh / cmd.sh hooks + VeraHome 73):
  publishing `/dev/kfb/appprof`, EinkBro to foreground → `KFB_SCROLLDU=300`, back to launcher → global, `appset` save / load / restore default all worked.
  The legacy display bridge (epd.c in release/legacy-0.8.7) doesn't have "SET without redraw" and LAUNCH yet: there every config change costs an extra full refresh; both need to be ported.
- WebView (EinkBro on the emulator, injected via veradroid-input): short press 5/5 triggered click, 1.5 s long press showed the link menu, bottom-edge swipe-up back worked;
  "back / long press not working" was not reproduced; real finger jitter can't be tested on the emulator.

## 13. Page-turn slide coalescing (`ANIMHOLD`, branch `fix/apps3`, display/epd.c)

- Problem: Jinjiang 7.1.9 (32-bit) page turns have a slide / cover animation, about 6 frames at ~80 ms intervals with software rendering. The first frame is just a strip along the right (or left) edge
  (new page / shadow coming in, 136x1696+1120+0), and the display bridge "draws the first frame after quiet immediately", so every page turn = one DU vertical strip + one full-page REAGL +
  sometimes one or two more blocks (left shadow leaving, header / page number). One test device (0.95 release display bridge / fix/ux display bridge, KFB_MODE 3), 8 page turns: 2–8 refresh blocks each,
  about 1.03 s from tap to panel refresh done.
- Approach: for the first frame after quiet, if the changed area is an edge strip (almost full height, width at most 2/5, touching the left or right edge; or the rotated top/bottom equivalent), don't draw it yet;
  later frames replace it, and if no new frame arrives within `anim_quiet_ms` (default 180, `ANIMHOLD <ms>` / `--anim-hold`, 0 = off) the latest picture is drawn once
  (at most 1 s from the first frame). The first frame of buttons, keys and the like is unaffected; drawers / menus sliding in from an edge are also coalesced into one.
- Measured (test device, same binary, ANIMHOLD 0 vs 180):
  - Jinjiang: 1 REAGL block per page turn (previously 2–8), tap to done 0.98–1.23 s (previously 1.02–1.07 s), 9 of 10 coalesced.
  - WeRead / Duokan (e-ink edition) / iReader Selection (e-ink edition): never coalesced, refresh block counts and times unchanged (6 times each).

## 14. Optional backup before updates, existing backups (branches `feat/backup-opt` / `feat/backup-opt-legacy`, `boot/lib/backup.sh`)

- Settings key `UPDATE_BACKUP` (default `full`): `full` settings, reading progress and books up to 300 MB (the old behaviour) | `light` only small files such as settings, reading progress and notes | `off` no backup.
  Not among the `settings_apply` keys: it can only be changed through the admin request `updatebackup` (a request in VeraHome's private directory, which other apps can't fake), so other apps can't quietly turn backups off.
  Every time the host publishes settings it writes a copy to `veradroid/state/update-backup` (on models whose system disk is an image, the image may not be mounted during install).
- Installer (the `vd_backup_mode` block in both bootstraps, identical to backup.sh): environment variable `VD_UPDATE_BACKUP` > settings.conf > the copy > `full`.
  `off`: no backup, the screen says "Can't restore if the update goes wrong" (更新出问题时无法恢复); the library manifest is still recorded and still checked on first boot (missing items can only be logged).
  If a full backup doesn't fit (free space must cover the backup + 100 MB; on newer models also the install itself), it first falls back to `light` and says so on screen, and only skips if that still doesn't fit. On legacy emulator-only models `off` is treated as `light`.
  The result is written to `veradroid/state/backup.last` (stamp / mode / kind / result=ok|off|nospace|failed|empty / file); the kind of each backup is recorded in `state/backup-kinds`.
  Offline update (localupdate.sh) passes the setting to the installer in the package; old installers don't know `off`, so for `light` / `off` at least `VD_BACKUP_MB=0` (don't back up books) is passed.
- Admin requests: `backups` (list), `backupdel new|root <name>` / `backupdel all`. Only names the installer creates in its fixed formats are accepted (`user-backup-<time>.tgz`, `cc.db.<time>`,
  `documents-backup.tgz`, `documents-backup.restored-<time>.tgz`, `media-keep/`), and the host builds the path: either in `veradroid/backup/`, or a same-named
  `veradroid-<name>` in the root (left by older versions and not yet moved by vd_root_tidy). Links are not followed and nothing is deleted if the directory itself is a link; renamed ones like KEEP, `vd18-keep/` etc. are never touched.
  Not deletable: everything while an install / offline update is in progress; before the library check finishes (`state/docs-manifest` still present), this install's backup and the library database.
