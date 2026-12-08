# Contributing

Issues and pull requests are welcome.

## Filing an issue

- State the device model, firmware version (Kindle Settings → Device Info), jailbreak method, and the VeraDroid package and version (e.g. PW6 0.92, k49 1.00, legacy 0.8.5).
- Attach the log: `/mnt/base-us/system/veradroid/veradroid.log` on the Kindle (this path is outside the user partition visible over USB; get it via SSH or the diagnostics feature).
  **Before posting, check the log for your Wi-Fi name, IP address, account names or other personal information.**
- Do not report security issues in public issues; see `SECURITY.md`.

## Submitting code

- One PR does one thing. Describe what changed, why, and how it was verified (real device model / emulator / static tests).
- Host scripts run on the Kindle's built-in busybox `sh`: use POSIX sh syntax only, run `sh -n` before submitting, and run the relevant tests under `tests/` (all of them: `sh tests/run-static.sh`; GitHub Actions runs them too).
- Files with the same name under `host/pw6/`, `host/k49/` and `host/legacy/` should mostly stay identical; if you change only one set, explain why.
- Do not overwrite the Kindle system partition, change the boot partition or flash the kernel; any change that deletes user data must have a backup and a rollback.
- Add a licence identifier at the top of new files: for shell scripts, `# SPDX-License-Identifier: GPL-3.0-or-later` after the shebang;
  for C / Java, `// SPDX-License-Identifier: GPL-3.0-or-later` on the first line. AOSP overlay files keep the licence of the original file.
- When adding new third-party code or binaries, update `THIRD_PARTY.md` as well (source, version, licence, source URL).

## Licence

Code submitted to this repository is licensed under GPL-3.0-or-later (except AOSP overlay files). By submitting, you confirm that you have the right to provide the code under this licence.

Do not submit code, images, licence files or extracted content from any closed-source product.
