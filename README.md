# PDOF

Run a real arm64 Linux kernel on your Android phone as **User-Mode Linux**, and
use the Hyprland desktop from
[ii-p3drovfx](https://github.com/P3DROVFX/ii-p3drovfx) fullscreen with touch.

- No root, no Magisk, no bootloader unlock, no QEMU.
- The guest kernel is a real kernel: it boots, runs systemd, and runs the
  desktop. It is not a proot or chroot trick.
- The app is Kotlin + Jetpack Compose, built on Podroid's UML backend.

## Status

This repository is the full project: app, kernel build, rootfs build, CI.
What has and has not been proven is listed in [REPORT.md](REPORT.md),
[BLOCKERS.md](BLOCKERS.md) and [PLAN.md](PLAN.md). Read those before you believe
a claim about a working desktop.

Short version:

| Piece | State |
|---|---|
| App compiles, unit tests pass, debug APK builds and is signed | yes, verified here |
| Kernel configs, patches, build script, CI job | written; the kernel itself is built in CI/Docker, not in this workspace |
| Rootfs script and guest services | written; needs an aarch64 host and root |
| Boot on hardware (kernel boots, shell visible, touch works) | **not yet measured**: no arm64 device in this workspace |

## Requirements

Phone: arm64, Android 8.0 (API 26) or later, 6 GB RAM recommended,
4 GB free storage for the image.

Build host: JDK 17, Android SDK 35, Android NDK r29, and for the rootfs an
aarch64 Linux machine with root. See [DEPENDENCIES.md](DEPENDENCIES.md).

## Build

```sh
# 1. Kernel, stub, supervisor, probe, guest bridge -> app/src/main/jniLibs
NDK=/path/to/android-ndk-r29 scripts/build-kernel.sh

# 2. Root filesystem (aarch64 host, root, no QEMU)
sudo IMAGE_SIZE_MB=8192 scripts/build-rootfs.sh

# 3. APK (debug key, installable)
./gradlew :app:assembleDebug
```

Or let CI do all three: `.github/workflows/build.yml` builds the kernel on
x86_64 (NDK cross-build), the rootfs on `ubuntu-24.04-arm`, and the APK, then
boots the guest on an arm64 runner in the `smoke` job.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## First run

1. Open **Setup** and read the host check. It prints the exact failing feature
   (page size, memfd, ptrace, a missing binary) instead of a generic error.
2. Put the root filesystem on the phone (next section).
3. Press **Start** on Home. Home shows the boot console live.
4. When the guest prints `PDOF_DESKTOP_READY`, **Desktop** opens the viewer.

### Getting the root filesystem onto the phone

The image is about 6 GiB, which is larger than a GitHub release asset (2 GiB) and
too large for the APK. Two ways:

```sh
# A. Push it (debug build; device must run Android 11+ for run-as with streams)
adb push dist/rootfs/pdof-root.ext4 /data/local/tmp/pdof-root.ext4
adb shell run-as io.pdof.app.debug cp /data/local/tmp/pdof-root.ext4 files/root.img

# B. Host it yourself and paste the URL in Setup. Downloads resume with HTTP
#    Range, and a published <url>.sha256 is verified before the first boot.
```

Setup also has **Grow to 8 GiB**: the file grows and the guest runs
`resize2fs` on `/dev/ubda` at boot, online.

## How it works

```
Compose UI ── LocalSocket ── files/vm/serial.sock ─┐
     │                                            │  supervisor (libpdof-uml.so)
     ├── RFB client ── files/vm/vnc.sock ──────────┤    con0  kernel console
     │                                            │    ssl0  /dev/ttyS0 root shell
     └── service + wake lock                      │    ssl1  /dev/ttyS1 power channel
                                                  │    ssl2  /dev/ttyS2 VNC stream
                                                  ▼
                                   arm64 UML kernel (libpdof-uml-4k.so)
                                                  │
                            Arch Linux ARM ext4 image (/dev/ubda)
                                                  │
                    systemd → Hyprland (pixman) → Quickshell "ii"
                                                  │
                                  wayvnc → pdof-vnc-bridge → /dev/ttyS2
```

There is no guest network interface (DECISIONS.md D2). The desktop's loopback
is enough: wayvnc listens on a unix socket, and the app reads RFB over a UML
serial line. That is why PDOF can honour "no QEMU": Podroid's UML backend uses
a guest-less QEMU as a SLIRP router, and PDOF removes it.

## Touch and keys

| Gesture | Effect |
|---|---|
| Tap | left click |
| Long press | right click |
| Double tap | double click |
| Two-finger drag | wheel scroll |
| Pinch | zoom the view (not the guest) |
| Type | IME text becomes key events; Backspace works |
| Keys | Ctrl/Alt/Super sticky modifiers, Esc, Tab, Enter, arrows |
| Physical keyboard | forwarded, modifiers included |

## Android 12+ phantom process limits

Android 12 introduced a limit on how many child processes an app may create
(32 by default on many builds, and a "phantom process killer" that kills the
excess). UML runs **one host process per guest process**, so a busy desktop
(hundreds of threads and processes) can hit that limit. Symptoms: parts of the
guest vanish, or the whole VM is killed with SIGKILL.

What PDOF does: the VM runs in a foreground service with a partial wake lock,
so Android does not freeze it; the supervisor and its group die with the app
(`PDEATHSIG`); a SIGKILL of the kernel is reported as "Android may have hit its
phantom process limit" rather than as a kernel crash.

What you can check on your own device (read-only, no root):

```sh
adb shell settings get global settings_enable_monitor_phantom_procs
adb shell device_config get activity_manager max_phantom_processes
adb shell dumpsys activity processes | grep -i phantom
```

If the desktop dies under load, the limit is the likely reason. The
`Export diagnostics` file includes the console tail and the memory numbers so
the failure can be told apart from a kernel panic.

## Key features

- Real kernel, 4 KiB and 16 KiB page builds, selected from the host page size.
- DRM inside the guest through VKMS and VGEM, so wlroots has a device
  (DECISIONS.md D10); fallback chain Hyprland-DRM → Hyprland-headless → sway.
- Foreground service, wake lock toggle, clean shutdown (`poweroff` over the
  control channel, then SIGKILL after 45 s), crash restart with a 3-try cap.
- Host check with the exact failing feature.
- Rootfs download with resume and SHA-256 verification.
- In-app **Export diagnostics**: host check, console, dmesg-adjacent logs,
  Hyprland/Quickshell/wayvnc logs, secrets redacted, nothing uploaded.
- Shared folder over hostfs, confined to one directory by a kernel patch.

## Known gaps

- Guest networking is absent by design in v1 (see DECISIONS.md D2). The shell
  cannot fetch packages at runtime; everything is baked into the image.
- Audio: ALSA and PipeWire are in the image, but UML exposes no codec, so
  there is no guest → phone audio path yet (DECISIONS.md D11).
- Bluetooth: no HCI device under UML; the network panel's Bluetooth page will
  show nothing.
- Hyprland under VKMS is plausible but not yet proven on a phone; if it fails
  the guest logs which fallback ran, and `PLAN.md` Phase 4 lists what breaks
  under sway.
- The RFB client implements Raw, CopyRect, Hextile and Tight (copy/palette).
  The rare Tight gradient filter triggers a Raw-only reconnect.

## Credits and licences

PDOF is GPLv2 (see [LICENSE](LICENSE)). It reuses GPLv2 work from
[Podroid](https://github.com/ExTV/Podroid) (UML supervisor design, kernel build
harness, hostfs and memfd patches, 16 KiB alignment checks) and the kernel tree
[zalexdev/linux-um-arm64](https://github.com/zalexdev/linux-um-arm64). The
desktop is [ii-p3drovfx](https://github.com/P3DROVFX/ii-p3drovfx) by P3DROVFX.
Full list, with each licence: [CREDITS.md](CREDITS.md).

Kernel sources for the shipped binaries are packaged by
`scripts/build-kernel.sh` into `dist/kernel/uml-source-*.tar.zst`, as GPLv2
requires.
