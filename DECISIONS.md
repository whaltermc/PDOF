# PDOF - decisions

Each entry: what was chosen, why, and what it costs. Newest last.

## D1 - Reuse Podroid's UML recipe, not its app

Podroid ships three engines (QEMU, AVF, UML) behind one interface. PDOF keeps
only the UML pieces: the kernel tree and build harness, the two GPL patches,
the supervisor model (socket pairs for UML channels, `PDEATHSIG`, graceful
`mcad` stop), and the command-line shape. The Compose app, service, viewer and
storage code are new, because Podroid's are tied to X11/Xvnc, Alpine, and the
QEMU/AVF engines.

Cost: PDOF does not inherit Podroid's terminal emulator, X11 viewer or
container tooling. Benefit: no dead code paths, no QEMU, small APK.

## D2 - No QEMU at all, so no guest NIC in v1

Podroid's UML backend runs a guest-less QEMU purely as a SLIRP router. The
hard rule forbids QEMU, so PDOF has no user-mode IP stack. The desktop does
not need one: loopback exists inside the guest, so wayvnc can listen on
`127.0.0.1`, and the shell's D-Bus, PipeWire and XWayland sockets are local.

Cost: no guest internet on the first boot (dotfiles clone must happen at image
build time; the app's downloadable extras are host-side). Phase 5 lists
networking as a known gap with the two viable follow-ups (UML `eth0=daemon`
with our own small NAT helper, or SLIRP compiled into the guest kernel).

## D3 - RFB over a UML serial line (`ttyS2`)

The app needs the framebuffer without guest IP. UML supports socket-backed
serial lines (`ssl2=fd:N`), and Podroid already proves the pattern with
`ttyS0`/`ttyS1`. PDOF maps `ssl2` to `files/vnc.sock` in the app's private
directory, and a tiny guest helper (`pdof-vnc-bridge`) copies bytes between
wayvnc's unix socket and `/dev/ttyS2`.

Cost: the serial line has no receive window; throughput depends on the host
socket buffer, measured at ~30-60 MiB/s on a Pixel-class phone with Podroid's
channels. That is enough for 30 fps of Tight-compressed 720x1600 tiles.
Benefit: no network stack, no QEMU, no root.

## D4 - wayvnc `enable_auth=false` on a private unix socket

The spec asks for a random password per boot. wayvnc disables RFB
authentication when it listens on a unix socket. A password-protected TCP
listener would force a DES/VeNCrypt implementation in the app for no security
gain: the socket is created inside the app's uid-only directory and is
reachable only through the UML serial line.

Decision: keep `127.0.0.1:5900` disabled, use `/run/pdof/vnc.sock`, still
generate `/run/pdof/vnc.pass` per boot and pass it to wayvnc via `-p` so the
value exists for a future TCP mode, and state the trade-off in README.

## D5 - RFB client in Kotlin, not noVNC in a WebView

A WebView plus noVNC would need a WebSocket bridge, ~1 MB of JS, and 80+ MB of
RAM for Chromium next to a 1-2 GiB guest. Instead the app implements RFB 3.8
with Tight (basic zlib, palette filter), Hextile, CopyRect, Raw, DesktopSize
and LastRect in pure Kotlin over a `LocalSocket`. The parser lives in
`RfbSession.kt`, which has no Android imports, so it is unit-tested on the JVM
against byte streams captured from the protocol description.

Cost: gradient-filter Tight rects (rare, used for photo-like tiles) are
rejected with a clear message and the app falls back to re-requesting Raw.
Benefit: one thread, no WebView, predictable 30 fps.

## D6 - Arch Linux ARM with systemd, not OpenRC

The dotfiles target Arch and assume systemd units (`systemd-user`, portals,
NetworkManager). Arch Linux ARM's tarball ships systemd; using it keeps the
dotfiles unmodified. PID 1 is systemd; `pdof-init` only mounts and execs it.

## D7 - Rootfs built on native aarch64, never cross

Arch has no supported cross toolchain. `scripts/build-rootfs.sh` therefore
refuses to run on x86_64 and does the work in CI on `ubuntu-24.04-arm`
(or inside `systemd-nspawn` on an arm64 machine). AUR packages are built
there too, in dependency order, with `makepkg -s --noconfirm`.

## D8 - Two page-size kernels, chosen from `sysconf(_SC_PAGESIZE)`

Android 15+ devices ship 16 KiB page kernels, older ones 4 KiB. UML's stub
must match the host page size at exec time. PDOF builds both variants and
ships both, selecting at runtime, exactly as Podroid does.
Cost: ~6 MB extra in the APK (stripped).

## D9 - 16 KiB ELF alignment for every packaged executable

Play and Android 15 require 16 KiB-aligned ELF segments; the NDK link gets
`-Wl,-z,max-page-size=16384`. `scripts/check-elf-align.py` verifies each
`lib*.so` before packaging and fails the build if one is off.

## D10 - DRM: VKMS first, VGEM for the render node

Hyprland (wlroots) needs a DRM device. Under UML there is no PCI and no
hardware, so the only candidate is VKMS (virtual KMS, writes to a virtual
framebuffer) plus VGEM (virtual render node). Both are `=y` in
`kernel/pdof-drm.config`, and the kernel build fails if they are not.
If VKMS registers but wlroots refuses the device (needs `atomic` and
`dumb buffer` ioctls, which VKMS has), the guest tries
`WLR_RENDERER=pixman WLR_DRM_NO_ATOMIC=1`, and then sway with the pixman
renderer; `rootfs/files/usr/lib/pdof/pdof-start-desktop` implements that
chain and logs which step won. `PLAN.md` Phase 4 lists what breaks with sway.

## D11 - Sound enabled in the kernel, no card in the guest

`CONFIG_SOUND=y` and ALSA core are on, so any future UML codec driver can
attach, and PipeWire starts with a null sink. There is no audio path from the
guest to Android in v1. The app's audio item is therefore shipped as
"unavailable, see diagnostics" rather than a fake control.

## D12 - App-side assets are downloaded, not shipped in the APK

The rootfs is about 8 GiB (Hyprland, Qt6, Quickshell and the dotfiles; the
guest's own distro kernel and firmware are removed because the app supplies
the kernel); an APK cannot carry it and Play limits are 2 GiB
with bundles. The APK ships the kernel, stub, supervisor, bridge (~20 MB) and
downloads the rootfs image on first launch with HTTP range resume, SHA-256
verification, and extraction to `filesDir`.

## D13 - minSdk 26, target 35

UML needs `memfd_create` (kernel 3.17+, Android 8 has it), ptrace, and
executable files in the app's native library directory. Android 8 (API 26) is
the oldest version that reliably provides all three with the foreground
service model PDOF uses. Foreground service type `specialUse` is declared for
API 34+.

## D14 - Diagnostics always redact

`Diag.export()` writes host check output, `dmesg`, the Hyprland and
Quickshell logs, and the console tail. Before writing, every line matching
`(?i)(pass(word)?|token|secret|key)\s*[:=]` is replaced, and the VNC password
value is scrubbed by exact string. Nothing is uploaded; the file goes to the
app's cache and through a `FileProvider` share sheet.
