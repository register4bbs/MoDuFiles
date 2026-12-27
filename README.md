# MoDuFiles

[中文说明](README_zh-CN.md)

[![Android CI](https://github.com/register4bbs/MoDuFiles/actions/workflows/android.yml/badge.svg)](https://github.com/register4bbs/MoDuFiles/actions) [![Release Build](https://github.com/register4bbs/MoDuFiles/actions/workflows/release.yml/badge.svg)](https://github.com/register4bbs/MoDuFiles/releases) [![License](https://img.shields.io/github/license/register4bbs/MoDuFiles?color=blue)](LICENSE)

> **Fork notice**: MoDuFiles is a fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by Hai Zhang, maintained by [register4bbs](https://github.com/register4bbs). It remains licensed under [GPL-3.0](LICENSE); the original author's copyright and license are preserved, and all MoDuFiles modifications are also distributed under GPL-3.0. Please support the original project.

An open source Material Design file manager for Android, keeping everything Material Files can do (root access, archives, FTP/SFTP/SMB/WebDAV, breadcrumbs, Linux-aware permissions, SELinux, etc.) while adding the features below.

## MoDuFiles highlights (not available in upstream Material Files)

### Transfers you can actually watch
- **In-app transfer progress bar** docked at the top of the file list (it pushes content down instead of covering it): transferred / total size, live speed and smoothed ETA.
- **Persistent result line**: after a transfer finishes, the bar keeps a summary — `N directories, M files · transferred size · elapsed time · average speed` — until you close it with ✕ (MoDuFTP-style; upstream only offers a notification).
- **Automatic reconnect + mid-transfer resume**: if an FTP/SFTP/SMB/WebDAV transfer is interrupted by a connection drop, the job reconnects (3 attempts, 2s/4s/6s backoff) and continues from the breakpoint kept in a hidden `.mudopart` file. Completed part files are renamed into place; stale parts are discarded safely.
- The file list is **not refreshed while transfers run** (no jumping rows); a single refresh happens after the last job ends.

### Network reliability (MoDuFTP lineage)
- **IPv4-first name resolution** with per-app mode: Prefer IPv4 / IPv4 only / IPv6 only / System default (settings), applied to FTP/SFTP connections and WebDAV DNS.
- **FTP PASV intranet-address fallback**: when a server reports an unreachable private address for data connections, MoDuFiles falls back to the control connection peer automatically.
- **Session keep-alive**: TCP keep-alive on every FTP socket and a 60-second SSHJ transport keep-alive for SFTP, so pooled connections survive idle periods.
- **Connection diagnostics** per server (overflow menu ⋮ → Diagnostics): DNS → TCP → service banner → authentication → directory access, each step timed with a readable conclusion.
- **SFTP host-key trust-on-first-use**: host fingerprints are remembered; a changed fingerprint blocks the connection until trust is re-established (upstream accepts any host key).

### Navigation drawer upgrades
- **Green dot** next to a server while its connection is live; ⋮ menu per server with **Disconnect** and **Connection diagnostics**.
- **Locally opened directories** appear in the drawer (newest first, up to 10) with a ⋮ → **Close** action. They are kept while the app is alive (background/foreground) and start empty after a cold start.
- **Storage list import/export** as a plain JSON file (passwords only with explicit opt-in, ever), so re-installing no longer means re-typing servers.
- Common folders trimmed to Photos / Pictures / Documents / Downloads, each **defaulting to time-descending sort** (newest first).
- The Linux root directory is hidden by default (it only produces permission errors without root) and can be re-added from “Add storage”.
- **Exit** action that stops transfers, disconnects servers, clears transient state and kills the process, so the next launch is a guaranteed cold start.

### App toolkit (MoDuBox lineage)
- **App manager**: list installed applications (icon, version, APK size), **backup APKs** to `backups/apps` named `AppName-vVersion.apk`, uninstall, or open.
- **Rename APK by app info**: builds `AppName-vVersion.apk` with illegal-character sanitizing, length caps and `(2)`-style conflict handling.
- **Install confirmation dialog** with the APK's app name, version, size, package name and a comparison against the installed version.

### Engineering
- Releases are built by CI as **100% F-Droid-pure** APKs (every nonfree dependency stripped exactly like the official F-Droid recipe), signed with a maintainer key, named `MoDuFiles-v1.0.x-release.apk` where `x` is the build count, and published automatically with per-version changelogs.
- Upstream changes are **merged automatically every Monday 02:00 (Beijing time)**, keeping all MoDuFiles features; conflicts fail the sync visibly instead of silently overwriting.
- Every push runs an **emulator startup smoke test** that installs and launches the app and fails the pipeline on any crash.

## Download

Get the latest APK from [Releases](https://github.com/register4bbs/MoDuFiles/releases).

## Building

Requires JDK 17+ and an Android SDK (compileSdk 37, NDK 30). `./gradlew assembleDebug` builds a debug APK. Release signing reads `STORE_FILE` / `STORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` (see `signing.properties.example`).

## License

    Copyright (C) 2018 Hai Zhang
    Copyright (C) 2026 register4bbs (MoDuFiles modifications)

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.

The full upstream license text in [LICENSE](LICENSE) is unmodified. MoDuFiles renames the application and its package (`io.github.register4bbs.modufiles`) as the upstream README recommends for forks signed with a different certificate.
