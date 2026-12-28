# MoDuFiles

[中文说明](README_zh-CN.md)

MoDuFiles is a fork of [Material Files](https://github.com/zhanghai/MaterialFiles) by Hai Zhang,
maintained by [register4bbs](https://github.com/register4bbs) and distributed under
[GPL-3.0](LICENSE) — the original author, license and copyright are kept unchanged. Please support
the upstream project.

Everything Material Files can do still works here. On top of it, MoDuFiles adds:

## What's new

**Transfer progress you can actually see.**
A bar at the top of the folder list shows how much has been copied, the live speed and roughly how
long is left — no need to pull down the notification shade. When a copy finishes, the bar keeps the
result (files, folders, size, time, average speed) until you close it yourself. Folders are listed
as usual underneath, nothing is covered.

**Transfers survive a dropped connection.**
If a remote copy is interrupted, MoDuFiles reconnects on its own and continues from where it
stopped, up to three times, instead of failing the whole file. Partial data is stored in a hidden
part file that is renamed into place when the copy completes.

**The list stops jumping around.**
While files are being copied into a folder, the folder view no longer reloads itself repeatedly.

**Remote paths that behave.**
Server directories are shown as a breadcrumb starting with the server name, so you always know
which machine you are on, and you can jump back one level from anywhere. Typing a start directory
with too many or too few slashes (`/tmp/a/`, `tmp/a`, `//tmp//a`) all work the same.

**Connections that stay usable.**
IPv4 is preferred (configurable to IPv4 only, IPv6 only or system default), FTP falls back to the
control channel when a server reports an unreachable address, idle connections send keep-alives,
and each server has a **connection diagnosis** action that shows, step by step, where a problem is.

**Servers you can see and move.**
Connected servers show a green dot and can be disconnected from the menu. The whole server list can
be exported to a JSON file and imported back after a reinstall — passwords are included only if you
tick the box, and never the private keys.

**SFTP is safer.**
Host keys are remembered on first use; a changed fingerprint blocks the connection instead of being
silently accepted.

**A tidier navigation drawer.**
Recently opened folders appear in the drawer (they can be closed again) and the common folders are
reduced to Photos, Pictures, Documents and Downloads, which open sorted by date, newest first.
The Linux root folder is hidden by default, because without root it only shows errors.

**App toolkit.**
An app manager (user apps and system apps, search, sort, backup the APK, uninstall), a confirmation
screen before installing an APK that shows the version difference, and "rename APK by app info" which
names a file like `Maps-v3.17.891.apk`.

**Smaller rows.**
List font and line spacing can be set to comfortable, compact or very compact (compact by default).

**Exit button.**
Stops transfers, disconnects servers and really closes the app, so the next start is fresh.

## Releases

Automatic builds are published on [Releases](https://github.com/register4bbs/MoDuFiles/releases): one
universal APK, F-Droid-clean (no non-free libraries), signed with a single maintainer key and named
`MoDuFiles-v1.0.x-release.apk`, where `x` counts the builds. Upstream is merged automatically every
week; if it ever conflicts, the job stops and reports instead of overwriting these features.

## License

GPL-3.0, same as upstream (see [LICENSE](LICENSE)). The package name and application name differ
from upstream on purpose, as the upstream README recommends for forks signed with a different key.
