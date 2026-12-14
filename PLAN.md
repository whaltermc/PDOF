# PDOF - plan

PDOF boots a real arm64 Linux kernel under Android as User-Mode Linux (UML),
runs Arch Linux ARM with Hyprland and the ii-p3drovfx desktop, and shows it in
the app fullscreen with touch.

No root, no Magisk, no bootloader unlock, no QEMU.

## Phase 0 - research (done)

- Cloned `ExTV/Podroid` and `P3DROVFX/ii-p3drovfx`.
- Read Podroid's UML backend: `engine/uml/*` (7 files, 1291 lines),
  `podroid-uml.c` (supervisor), `build-uml/*` (kernel, configs, patches),
  the X11/RFB viewer (`x11/`), and the foreground service.
- Read the dotfiles installer and `sdata/dist-arch` package lists.
- Wrote `DEPENDENCIES.md` before writing code.

Findings that shape the design:

1. Podroid's UML backend borrows a guest-less QEMU only as a SLIRP router.
   PDOF must not use QEMU, so PDOF has no guest NIC. The display path must
   not need guest networking.
2. Podroid's kernel is an arm64 UML tree (`zalexdev/linux-um-arm64`) built
   with the Android NDK against bionic. It needs a matching `stub_exe`
   because UML execs a helper at a fixed address. That recipe is proven, so
   PDOF reuses it and keeps the GPL sources.
3. Host kernels matter: UML needs `memfd_create` and ptrace. Android 9+
   has both; page size must match (4 KiB or 16 KiB build).
4. Podroid's viewer is X11/RFB over TCP with Xvnc. Hyprland is Wayland, so
   PDOF uses wayvnc instead, and carries RFB over a UML serial line
   (`ssl2` -> `/dev/ttyS2` -> app `vnc.sock`). No guest NIC needed.

## Phase 1 - app (Kotlin + Compose)

- Single module `app`, Compose + Material 3, minSdk 26, target 35, arm64 only.
- UML only. No QEMU/AVF code, no engine selector.
- Executables ship as `lib*.so` in `jniLibs/arm64-v8a` with
  `useLegacyPackaging = true`, so they are extracted and executable.
- `VmService`: foreground service (`specialUse`), partial wake lock, clean
  shutdown (SIGTERM -> guest `poweroff` -> SIGKILL), restart on crash.
- `HostCheck`: kernel version, page size, ptrace, seccomp, memfd. Shows the
  exact failing feature before the first boot.
- `VmController`: builds the UML command line, starts the supervisor,
  reads the console, parses boot markers, exposes state.
- `RfbClient`: RFB 3.8 client in pure Kotlin (Tight, Hextile, CopyRect, Raw,
  DesktopSize) over `LocalSocket`, unit-tested off-device.
- `Viewer`: fullscreen surface, touch to pointer, long-press right click,
  two-finger scroll, pinch zoom, key bar with Ctrl/Alt/Super/Esc/Tab.

## Phase 2 - kernel

- Pin `zalexdev/linux-um-arm64` at a commit, apply two GPLv2 patches reused
  from Podroid (memfd/physmem, hostfs confinement), add PDOF config
  fragments.
- Build 4 KiB and 16 KiB page variants with NDK r29 (clang, lld, bionic),
  plus `stub_exe`. Verify each critical option resolved to `=y` from the
  final `.config`; fail the build otherwise.
- DRM: enable `CONFIG_DRM`, `DRM_VKMS`, `DRM_VGEM`. VKMS is a virtual KMS
  driver that needs no hardware; VGEM is a virtual render node. Both build
  for UML. If VKMS fails to register (the kernel has no PCI and UML has no
  `platform` bus probe path here), the fallback is documented and used:
  Hyprland runs with `WLR_DRM_NO_ATOMIC=1` on `/dev/dri/card0` from VKMS;
  if that device never appears, sway + pixman is tried, and Phase 4 lists
  what breaks.
- Sound: `CONFIG_SOUND` and ALSA core only. UML exposes no codec, so the
  guest has no card. PipeWire starts in dummy mode. This is a documented
  limitation, not a build failure.

## Phase 3 - rootfs

- `scripts/build-rootfs.sh` builds on an aarch64 host (CI runner or phone
  chroot): Arch Linux ARM tarball -> systemd-nspawn/chroot -> pacman from
  `rootfs/packages.txt` -> AUR packages built in the guest -> dotfiles
  copied from the pinned ii-p3drovfx commit.
- Output: `pdof-root.ext4` (resizable, default 8 GiB sparse) plus
  `pdof-root.ext4.sha256` and a `manifest.json` with sizes and checksums.
- The image is downloaded by the app (resumable HTTP range downloads),
  verified against the checksum, then resized on first boot.

## Phase 4 - desktop

- Autologin as `pdof`, start Hyprland with software rendering
  (`WLR_RENDERER=pixman`, `LIBGL_ALWAYS_SOFTWARE=1`), then Quickshell `ii`.
- wayvnc on `127.0.0.1:5900` and on a unix socket `/run/pdof/vnc.sock`.
  Password generated per boot, stored in `/run/pdof/vnc.pass`.
- `pdof-vnc-bridge` copies the unix socket to `/dev/ttyS2`; the app opens
  `files/vnc.sock`.
- Monitor config: 720x1600@30 scaled to the phone panel, `blur=false`,
  `shadow=false`, `animations` reduced to 1 frame, `misc:vrr = 0`.
- FPS cap 30 in wayvnc and in the app's frame pump.

## Phase 5 - input and extras

- Viewer: tap = left click, long-press = right click, two-finger drag =
  scroll (wheel), pinch = zoom (view-only scale, not guest zoom).
- Key bar: Ctrl, Alt, Super, Esc, Tab, arrows, sticky modifiers.
- Rotation, DPI, clipboard sync (host -> guest via `wl-copy`, guest -> host
  polling `wl-paste`), audio (documented gap: no card), network (documented
  gap: no NIC), shared folder over hostfs.
- Start after boot: `RECEIVE_BOOT_COMPLETED` receiver, notification
  permission, battery-optimisation exemption request.

## Phase 6 - build and test

- `.github/workflows/build.yml`:
  - kernel job (ubuntu x86_64 + NDK, cross-build is fine),
  - rootfs job (ubuntu-24.04-arm, native aarch64),
  - apk job (ubuntu, Gradle, signed debug APK),
  - artifact upload: APK, kernel libs, rootfs image, checksums, GPL source.
- `.github/workflows/smoke.yml`: on `ubuntu-24.04-arm`, unpack the kernel +
  rootfs, run the UML kernel directly with a serial console, wait for the
  PDOF boot marker, then start the desktop and look for the wayvnc listen
  line. Saves the full log as an artifact.
- In-app `Export diagnostics`: host check results, `dmesg`, Hyprland log,
  Quickshell log, console tail, with passwords/keys redacted.
- README documents the Android 12+ phantom process limit
  (`settings put global settings_enable_monitor_phantom_procs false` is
  documented as *what Android does*, not as something PDOF requires).

## Order of work

1. Docs and repo skeleton.
2. Kernel config fragments and build scripts.
3. Native supervisor and VNC bridge.
4. Rootfs scripts and guest services.
5. App: host check, controller, service, viewer.
6. CI, diagnostics, README.
7. Local checks: Gradle unit tests for RFB, APK build, shell syntax,
   native compile.
