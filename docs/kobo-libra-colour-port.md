# Kobo Libra Colour (N428) port notes

This document describes the changes made to extend **Veradroid-Libra2** from the Kobo Libra 2 (N418) to the **Kobo Libra Colour (N428 / N428B)**, the limits of what was verified, and how to use it.

> Scope: this is a **source-level device port**. The Libra 2 and Libra Colour differ in SoC, kernel, display controller, power button and binder protocol, so changing a model string is not enough. The repository now supports both devices and selects the model profile at runtime from `/mnt/onboard/.kobo/version`.

---

## 1. Hardware differences between the two generations

| Item | Kobo Libra 2 (N418) | Kobo Libra Colour (N428) |
|---|---|---|
| SoC | NXP i.MX6SLL, single-core Cortex-A9 | MediaTek MT8113T, 2× Cortex-A53, 32-bit user space |
| Kernel | 4.1.15 | **4.9.77** |
| RAM | 512 MB | 1 GB (about 965 MB usable) |
| Screen | Carta 1264×1680, 300 ppi | Kaleido 3 1264×1680, 300 ppi black and white / 150 ppi colour |
| Display controller | i.MX EPDC v2 | **MTK hwtcon**, 32 bpp, line length 5056 |
| Touch | Elan, raw 1680×1264, `swap-xy` | Elan, raw 1680×1264, `swap-xy` **+ raw X inverted** |
| Page keys | gpio-keys: 193/194 | gpio-keys: 193/194 (the rotation signal is also on gpio-keys) |
| Power button | gpio-keys: 116 | **separate device `bd71828-pwrkey`** |
| Battery | `mc13892_bat` | **`bd71827_bat`** |
| Front light / colour temperature | `mxc_msp430.0` / `lm3630a_led` | same |
| Wireless | SDIO RTL8723DS (module can be unloaded) | MTK combo, **driver built in**, no RFKILL/MAC80211 |
| ashmem / zram | need external modules | **built into the kernel** |
| binder | external `binder_linux.ko` (protocol 7) | kernel's own **protocol 8 (64-bit)**; Android 7 ARM needs a separate protocol-7 module, registered as `binder32` |

---

## 2. Why "just repackaging Libra 2 for the Libra Colour" fails

Common failure points (all handled now, one by one):

1. **Device treated as libra2**: touch uses `swap-xy` without inverting raw X, so input is mirrored left/right.
2. **Kernel modules don't match**: the package only had a 4.1.15 `binder_linux.ko`; `insmod` fails on 4.9.77 and startup stops at "kernel module load failed".
3. **Wrong binder protocol**: the built-in `/dev/binder` on 4.9.77 is 64-bit protocol 8; Android 7's 32-bit user space needs protocol 7. A separate `binder32` device must be loaded and mapped to `/dev/binder`.
4. **FBInk doesn't know N428**: older FBInk prints `Unidentified Kobo device code` and the screen doesn't refresh. The Libra Colour needs FBInk **≥ 1.25.0-544**.
5. **Power button not found**: the N428 power button is not on `gpio-keys`; `bd71828-pwrkey` must be opened as well.
6. **Battery/charging can't be read**: the path is `bd71827_bat`, not `mc13892_bat`.
7. **fb depth switched wrongly**: the old logic switched fb0 to 8 bpp to save bandwidth; MTK hwtcon + the CFA colour panel must stay at 32 bpp.
8. **i.MX-specific sleep wait/wake filtering**: the Libra Colour has no EPDC 9-second VEE regulator wait, and i.MX interrupt names can't be used to detect a "real wake".

---

## 3. What was changed

### 1. Runtime model selection

- `host/kobo/models/libracolour.conf`: new complete N428 hardware profile (memory, display, touch, keys, battery, Wi-Fi, sleep policy).
- `host/kobo/models/libra2.conf`: added model metadata and explicit hardware switches (behaviour unchanged).
- `host/kobo/boot/lib/kobo.sh`:
  - `kobo_model()` recognises `N428*` / `N418*` and can fall back to `/proc/device-tree/model`;
  - battery/charging is probed via `BATTERY_NODES` / `CHARGER_NODES`;
  - front-light paths/ranges come from `FL_COLD` / `FL_WARM` / `FL_MAX`;
  - the Wi-Fi interface and module list are per model; MTK no longer tries `rmmod 8723ds`.
- `host/kobo/boot/lib/settings.sh`: loads the conf for the detected model, falling back to `libra2.conf` only if that fails.

### 2. Kernel modules and binder

- `host/kobo/boot/lib/kmod.sh` rewritten:
  - finds `kmod/<kernel>/` from `uname -r`;
  - Libra Colour: load `binder_linux.ko` → read the real **major:minor (511:0)** from `/sys/class/binder32/binder32/dev` → create `/dev/binder`;
  - no longer skips the module just because the kernel already has a 64-bit `binder`;
  - external zram / ashmem modules are skipped automatically when built in;
  - `kobo_madvise` and `uinput` nodes are created as needed.
- `host/kobo/kmod/4.9.77/`: contains the 4.9.77 modules verified on a real device (`binder_linux.ko`, `kobo_madvise.ko`, `kobo_pagecache.ko`) with SHA-256 sums.
- `tools/kobo/fetch-libra-colour-kmod.sh`: re-downloads and verifies these modules from a pinned commit.
- `install.sh` / `localupdate.sh`: check that the current kernel has matching modules and reject cross-model/cross-kernel upgrade packages.

### 3. Input and keys

- `input/legacy/vinput.c`: new `--keydev2`, so `gpio-keys` and `bd71828-pwrkey` can be grabbed together; both feed power button, Hall-sensor cover, page key and rotation handling.
- `host/kobo/boot/lib/input.sh`: reads `POWER_KEY_DEV` from the model profile and appends `--keydev2` automatically.
- Touch: `TOUCH_FLIP_Y=1` (inverts raw X after `--swap-xy`), matching KOReader's `touch_mirrored_y` for `Kobo_monza`.

### 4. Display and power

- `host/kobo/boot/lib/framework.sh`: with `FB_DEPTH_LOCK=1`, `fbdepth -d 8` is no longer called (the MTK colour panel stays at 32 bpp); the screen backup line length is computed from the fb's real depth.
- `host/kobo/boot/lib/sleep.sh`:
  - `SUSPEND_VEE_WAIT=0` skips the i.MX 9-second VEE wait;
  - `SUSPEND_TRUST_WAKE=1`: when i.MX interrupt names are unavailable, the first `mem` wake is treated as a real user wake, so it isn't mistaken for a spurious RTC wake and suspended again repeatedly;
  - `SLEEP_WIFI_OFF=0`: the built-in MTK Wi-Fi is not unloaded/disconnected, so SSH and networking are still up after wake.
- `host/kobo/boot/lib/network.sh`: with `WIFI_PS_SUPPORTED=0`, the RTL8723DS-specific `/proc/net/rtl8723ds` and `iwpriv` are not touched.
- `host/kobo/boot/lib/memory.sh`: CPU frequency scaling, I/O scheduler, `ro.product.*`, `ro.config.low_ram` and the ZRAM limit are all per model; MTK no longer gets the i.MX 396/792 MHz `target_loads`.

### 5. Packaging and entry points

- Added the NickelMenu entry and KOReader plugin for `Veradroid-LibraColour`.
- `tools/kobo/build-release.sh` supports `KOBO_MODEL=libra2|libracolour` and outputs:
  - `Veradroid-Libra2-<ver>-full.zip` / `-upgrade.zip`
  - `Veradroid-LibraColour-<ver>-full.zip` / `-upgrade.zip`
- Each package ships only its own `models/<model>.conf`; installing on the wrong model fails immediately in `install.sh`.
- The package includes the read-only hardware probe `diagnostics/kobo/vd-kobo-probe.sh`.

### 6. Diagnostics

Run over SSH on the Kobo:

```sh
sh /mnt/onboard/.adds/Veradroid-LibraColour/diagnostics/kobo/vd-kobo-probe.sh --save
```

The report includes: model/kernel, framebuffer parameters, FBInk `-e` output, input devices and ABS ranges, front-light/battery nodes, the real device number of `/sys/class/binder32`, module vermagic, network, sleep capabilities and the tail of the VeraDroid log. Check this report first when troubleshooting "black screen / mirrored touch / power button not working / no refresh".

---

## 4. Building and installing

### 1. Build the ARMv7 binaries

The Libra Colour has a 32-bit user space (AArch32), so the existing Cortex-A9/NEON binaries run as is; use an **FBInk that supports N428**:

```sh
ZIG=/path/to/zig \
FBINK_DIR=/path/to/FBInk \
E2FSPROGS_TAR=/path/to/e2fsprogs-1.47.1.tar.xz \
  sh tools/kobo/build-kobo-bin.sh build/kobo-bin
```

FBInk must include Libra Colour (`Kobo_monza` / N428) support; the build script checks the source for the relevant identifiers and warns if they are missing.

> **`veradroid-epd` must be rebuilt**: the display bridge links FBInk statically, so replacing only the host shell scripts won't make an old `veradroid-epd` recognise N428. `fbink` / `fbdepth` / `fbink-img` should also be built from the same FBInk version (or use the newer `fbink` shipped with KOReader, but `veradroid-epd` must still be rebuilt).

### 2. Build the Libra Colour release package

```sh
KOBO_MODEL=libracolour \
BIN_DIR=build/kobo-bin \
EXTRA_BIN_DIR=/path/to/extra-kobo-bins \
LEGACY_DIR=/path/to/veradroid-legacy/veradroid-pw6 \
  sh tools/kobo/build-release.sh dist
```

`KMOD_DIR` defaults to the repository's `host/kobo/kmod`, so the 4.9.77 modules work out of the box. If a Kobo firmware update changes the kernel, the modules must be rebuilt from the new kernel source and placed in `host/kobo/kmod/<new kernel version>/`.

### 3. Install

Same as Libra 2: merge the `.adds` folder from `Veradroid-LibraColour-<ver>-full.zip` into the Kobo root folder, then start from NickelMenu or KOReader. The first start creates a 2 GB `veradroid-sys.img`.

> If you previously installed the Libra 2 package and it failed to start, the old folder can stay (the two packages use different folders and entries and don't overwrite each other), but make sure you start the `Veradroid-LibraColour` entry; the old package's 4.1.15 modules fail on N428 anyway.

> Before installing, it is recommended to confirm with the probe that the kernel is `4.9.77`. If the Kobo has been updated to another kernel, the installer refuses to install; this is expected.

---

## 5. Known limitations and verification checklist

### Limitations

- **Colour output is mixed per region**: `display/legacy/epd.c` checks each update region for real chroma; regions with colour content (covers, illustrations, colour highlights) are sent as RGBA + `GCC16/GLRC16` + CFA, while pure black-and-white text regions keep the fast greyscale waveforms. This keeps WeRead text page turns fast while colour covers/illustrations show in colour. Saturation is still limited by the Kaleido 3 panel itself.
- **Modules only verified for kernel 4.9.77 / firmware 4.42.23303**: other firmware versions have no matching modules and can't be mixed.
- **Deep sleep and wake filtering are conservative**: MTK has no i.MX interrupt names, so `SUSPEND_TRUST_WAKE=1` prioritises "the power button always wakes it", at the cost that a rare spurious RTC wake may light up the screen once. Can be tuned based on real device logs.
- **REAGL/page-turn animation not tuned specifically for MTK**: default `KFB_ANIM_MODE=0`, using FBInk's hwtcon refresh path; ghosting can be tuned in `libracolour.conf` with `KFB_FLASH` / `KFB_ECLIPSE` / `KFB_HEAVY_FLASH`.
- **This repository can't replace testing on a real device**: display, touch, sleep and Wi-Fi reconnection must all be run on real hardware. After the first start, save the probe report and `/mnt/onboard/.adds/Veradroid-LibraColour/logs/veradroid.log`.

### First-start checks

1. Does `fbink -e` show `Kobo Libra Colour` or N428 rather than `Unidentified Kobo device code`?
2. Does the screen refresh normally (not all black/all white)?
3. Is the touch orientation correct (tapping the top-left corner hits the top-left, not the top-right)?
4. Do the up/down page keys, power button short press to sleep/wake, and the Hall-sensor cover work?
5. Do front-light brightness and colour-temperature swipes work?
6. Is Wi-Fi still connected (no reconnect required after startup)?
7. Is `/sys/class/binder32/binder32/dev` `511:0`, is `/dev/binder` the matching character device, and does Android come up?

---

## 6. Index of main changed files

| File | Purpose |
|---|---|
| `host/kobo/models/libracolour.conf` | N428 hardware profile |
| `host/kobo/boot/lib/kobo.sh` | model detection, battery/charging, front light, Wi-Fi HAL |
| `host/kobo/boot/lib/settings.sh` | per-model config loading |
| `host/kobo/boot/lib/kmod.sh` | binder32 / 4.9.77 module loading |
| `host/kobo/boot/lib/input.sh` | `--keydev2`, touch transform |
| `input/legacy/vinput.c` | second key device support |
| `host/kobo/boot/lib/framework.sh` | no 8 bpp switch on MTK |
| `host/kobo/boot/lib/sleep.sh` | MTK sleep/wake policy |
| `host/kobo/boot/lib/network.sh` | MTK Wi-Fi power-save compatibility |
| `host/kobo/boot/lib/memory.sh` | per-model memory/CPU frequency/IO |
| `host/kobo/kmod/4.9.77/` | kernel modules verified on device + checksums |
| `tools/kobo/fetch-libra-colour-kmod.sh` | reproducible module download |
| `host/kobo/koplugin/Veradroid-LibraColour.koplugin/` | KOReader entry |
| `host/kobo/nm/Veradroid-LibraColour` | NickelMenu entry |
| `diagnostics/kobo/vd-kobo-probe.sh` | read-only hardware probe |

---

## 7. Module sources and licences

- Kernel source: Rakuten Kobo's public [Kobo-Reader / hw/mt8113-libraC_vision7](https://github.com/kobolabs/Kobo-Reader/tree/master/hw/mt8113-libraC_vision7).
- Module build recipe and protocol-7 binder source: [lyoe/Koboweread-Colour · src/kmod-mtk](https://github.com/lyoe/Koboweread-Colour/tree/main/src/kmod-mtk) (GPL-2.0).
- These `.ko` files are Linux kernel modules distributed under **GPL-2.0**; the rest of the repository remains GPL-3.0-or-later. See `host/kobo/kmod/4.9.77/README.md`.
