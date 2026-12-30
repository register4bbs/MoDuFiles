# MoDuFiles

[Chinese version](README_zh-CN.md)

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
If a remote copy is interrupted, MoDuFiles reconnects on its own and retries the file, up to three
times, instead of failing the whole job. Because files are transferred in one piece (there is no
breakpoint resume), such a retry sends the file again from the start, and the progress bar says so:
once a transfer needed a reconnection it shows how many full re-transfers it did, so the average
speed is never quietly deflated.

**The list stops jumping around.**
While files are being copied into a folder, the folder view no longer reloads itself repeatedly.

**Remote paths that behave.**
Server directories are shown as a breadcrumb starting with the server name, so you always know
which machine you are on, and you can jump back one level from anywhere. Typing a start directory
with too many or too few slashes (`/tmp/a/`, `tmp/a`, `//tmp//a`) all work the same.

**Connections that stay usable.**
IPv4 is preferred (configurable to IPv4 only, IPv6 only or system default), FTP falls back to the
control channel when a server reports an unreachable address, idle connections send keep-alives,
and each server has a **connection diagnosis** action that shows, step by side, where a problem is
and — over the same channel a real transfer uses — how many MB/s that connection actually carries.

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

Releases are cut by CI on every push to `master`: one universal APK, F-Droid-clean (no non-free
libraries), signed with a single maintainer key and named `MoDuFiles-v1.0.x-release.apk`, where `x`
is also the `versionCode`. A build is only published after the pipeline itself passes its lint run
and a real emulator start-up test, so no version that crashes on launch has ever been uploaded.

**v1.0.1 is the public baseline.** Everything numbered higher before it was a development series and
has been withdrawn; the counter restarts there and only ever moves forward from now on. Upstream is
merged automatically every week; if it ever conflicts, the job stops and reports instead of
overwriting these features.


## Transfer performance

File transfers follow upstream's design: one connection per file, sequential copy, in one piece.
Only two deviations remain, and both are backed by measurements instead of guesswork:

* the copy buffer is 128 KiB rather than 8 KiB, so a transfer does not pay one round trip every
  8 KiB;
* SFTP keeps about 32 packets in flight on that same connection instead of waiting for each one,
  and every `SSH_FXP_WRITE` is capped at 32 KiB, because OpenSSH's sftp-server refuses a bigger
  payload outright. This is what turned SFTP from 7.3 MB/s down / 3.6 MB/s up into the figures
  below; it uses no second connection and no chunking.
* Writes are additionally checked: after a file of more than 4 MiB the finished size is compared
  with the source, so a server that silently refused data can no longer report a successful
  transfer of an empty file.
* Earlier builds could resume an interrupted file through a temporary `.mudopart` file. That
  mechanism, together with pause/resume, has been removed; transfers that are interrupted are
  retried from the beginning, and a leftover `.mudopart` matching a file that now transfers
  successfully is cleaned up automatically.

Measured in-app, OnePlus Ace 5 on 5 GHz Wi-Fi against Arch Linux (vsftpd + openssh-server),
gigabit wired server, one 500 MB file:

| channel    | download | upload |
|------------|----------|--------|
| FTP        | 73.3 MB/s | 59.8 MB/s |
| SFTP       | 57.6 MB/s | 54.1 MB/s |

The path itself, measured with `iperf3`, carries 619 Mbit/s down and 628 Mbit/s up in a single
stream — 77 and 79 MB/s. So FTP download runs at 95 % of what the link can do, and the remaining
SFTP gap is the SSH protocol's per-packet confirmation, framing, and its extra userspace hop
between sshd and sftp-server, not something the app discards bandwidth on.

Things that were tried here **and reverted because they measured slower**, so nobody wastes a
release on them again: downloading or uploading one file over several parallel connections,
chunked parallel transfer of a single file, preferring AES-GCM over the default cipher order, and
raising the SFTP pipeline beyond 32 packets. Two practical rules follow from them: once a single
stream saturates the medium, parallelism buys nothing; and before treating a slow transfer as an app
bug, measure the same path with `iperf3`, or use each server's **connection diagnosis**, which now
also reports how many MB/s that connection actually carries through the same code path a transfer
uses. A 100 Mbit switch port, a bad cable negotiating down, an access point on 20/40 MHz, or a phone
that fell back to 2.4 GHz all produce suspiciously similar numbers, and no client code lifts that
ceiling.

## License

GPL-3.0, same as upstream (see [LICENSE](LICENSE)). The package name and application name differ
from upstream on purpose, as the upstream README recommends for forks signed with a different key.
