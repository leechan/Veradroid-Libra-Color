# VeraDroid for Kobo Libra Colour (N428)

A port of [VeraDroid](https://github.com/xyc0677/veradroid) (`legacy` branch, Android 7.1.1 ARMv7 32-bit) to the **Kobo Libra Colour (N428)**, following [Koboweread](https://github.com/scokyfei/Koboweread) for the kernel modules, hardware parameters and KOReader plugin integration.

At runtime the model profile is chosen from `/mnt/onboard/.kobo/version`. This package ships only the Libra Colour profile `models/libracolour.conf`; installing it on another model exits with an error.

## Hardware and system adaptation (Libra Colour)

| Item | Details |
|---|---|
| SoC / RAM | MediaTek MT8113T dual-core Cortex-A53, 1 GB, Linux 4.9.77 |
| Container isolation | `busybox unshare -m` + static `pivot_init` + `HOSTNS=1` sharing `wlan0` (`VdHostNet`) |
| Kernel modules | Built-in ashmem/zram; **protocol 7 `binder32`** + `kobo_madvise` (`host/kobo/kmod/4.9.77/`) |
| E-ink display | `veradroid-epd` + FBInk ≥ 1.25.0-544, MTK hwtcon 32 bpp; per-region chroma detection: color content uses GCC16/GLRC16 + CFA, black-and-white text uses the fast grayscale waveforms |
| Touch / keys | Elan `--swap-xy --flip-y`; `gpio-keys` 193/194 + separate `bd71828-pwrkey` power key |
| Front light / color temperature / battery | `mxc_msp430.0` / `lm3630a_led` / `bd71827_bat`; front light brightness is persisted and restored after boot / wake |
| Host UI coordination | `framework.sh` pauses KOReader/Nickel, backs up/restores `/dev/fb0` and unmounts the image on exit; no switch to 8 bpp on MTK (`FB_DEPTH_LOCK=1`) |
| Entry points | KOReader plugin + NickelMenu (`Veradroid-LibraColour`) |

## Build and deploy

1. Cross-compile static ARMv7 binaries with Zig 0.13; FBInk must support the N428 (≥ 1.25.0-544):
   ```sh
   ZIG=/path/to/zig FBINK_DIR=/path/to/fbink E2FSPROGS_TAR=/path/to/e2fsprogs-1.47.1.tar.xz \
     sh tools/kobo/build-kobo-bin.sh build/kobo-bin
   ```
2. Deploy or package:
   ```sh
   # Development deploy (SSH)
   KOBO_MODEL=libracolour KOBO_HOST=<KOBO_IP> KOBO_PORT=2222 \
   BIN_DIR=build/kobo-bin LEGACY_DIR=/path/to/veradroid-legacy/veradroid-pw6 \
     sh tools/kobo/deploy-kobo.sh --init-img

   # Release package
   KOBO_MODEL=libracolour BIN_DIR=build/kobo-bin \
   EXTRA_BIN_DIR=/path/to/extra-kobo-bins \
   LEGACY_DIR=/path/to/veradroid-legacy/veradroid-pw6 \
     sh tools/kobo/build-release.sh dist
   ```
3. Start / stop:
   - KOReader: top menu → Tools → **Veradroid-LibraColour** → **Start (Android)**
   - NickelMenu: bottom-right menu → **LibraColor(Android)**
   - SSH:
     ```sh
     sh /mnt/onboard/.adds/Veradroid-LibraColour/boot/veradroid.sh home
     sh /mnt/onboard/.adds/Veradroid-LibraColour/boot/stop.sh
     ```
   - Back to Kobo: long-press the **bottom-left corner of the screen for 2 seconds**, or tap Back in the VeraHome pull-down panel.

## Documentation

- Libra Colour port differences, limitations and troubleshooting: [`docs/kobo-libra-colour-port.md`](../../docs/kobo-libra-colour-port.md)
- Read-only hardware probe: [`diagnostics/kobo/vd-kobo-probe.sh`](../../diagnostics/kobo/vd-kobo-probe.sh)
