# Security

## Reporting a vulnerability

Please do not report security issues in public issues. Contact the maintainers through the GitHub repository's private vulnerability reporting (Security → Report a vulnerability) and include:

- the affected version (PW6 / k49 / legacy package version, or VeraHome / VeraIME version) and device model;
- steps to reproduce, and what the attacker needs (same LAN? known PIN? physical access?);
- the possible impact.

The maintainers will confirm as soon as possible and disclose details after a fix is released. This is a hobby project; there is no bounty.

## Things to know about the design

- **VeraDroid runs as root.** The host scripts are started by the jailbroken library scripts and are root themselves. The Android container shares the kernel with the Kindle,
  and container isolation is not a security boundary: an app that gets root inside Android can also affect the Kindle. Only install apps you trust.
- **The transfer web page is only available on the LAN, and only while it is open.** It is off by default; once turned on in Settings or the pull-down panel, Android serves HTTP on port 8080,
  and the host forwards that port on the Kindle's Wi-Fi into the container only for that time, removing it when turned off. Access requires the 4-digit PIN shown on screen (randomly generated each time it is opened);
  5 wrong attempts in a row lock it for 1 minute; it closes automatically after 15 / 30 / 60 minutes unused. The web page cannot upload, overwrite or delete the boot scripts in the library.
  The connection is plain HTTP: only use it on networks you trust, and do not expose this port to the internet.
- **The system image and VeraHome / VeraIME use AOSP's public test signing keys (platform / test-keys)**, and the system is a `userdebug` build.
  Anyone can sign a "system-level" APK with the same keys, so do not install APKs from untrusted sources. Switching to our own release keys is a to-do item.
- **Online updates**: the host and VeraHome contact the project's update server over HTTPS. Packages and APKs are verified against the SHA-256 given by the server,
  but the install scripts and the checksums come from the same server with no independent signature: a compromised update server means a compromised device.
  To turn it off: for host auto-update write `0` to `/mnt/base-us/veradroid/autoupdate`; VeraHome's auto-update is controlled by the `autoupdate` preference (on by default).
- **The SSH debugging package** is not part of the main package. It only allows key-based login; while it is on, it is a root shell on the LAN, so turn it off when done.

## Supported versions

Only the latest release receives fixes.
