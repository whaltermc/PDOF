# Blockers and unverified work

Everything here is a limit of the environment this project was assembled in,
or work that needs hardware. Each entry says what evidence exists.

## B1 - No arm64 device, so the "done means" test is unproven

**State:** the kernel has never been booted on a phone by this workspace.
No `adb` device was attached, so no install, no boot, no screenshot, no
measured boot time on hardware.

**Evidence:** `adb devices` is not available/connected in this environment. The
APK was built and verified (`apksigner verify --print-certs` → Android Debug
certificate), and 12 unit tests pass, but that proves the app compiles, not
that the guest boots.

**How to close it:** run the `smoke` job in CI on `ubuntu-24.04-arm`, then
`adb install -r`, press Start, and read the console. The expected success
marker is `PDOF_DESKTOP_READY compositor=...` in the console and a first frame
in the viewer.

## B2 - Kernel and rootfs cannot be built in this workspace

**State:** `scripts/build-kernel.sh` and `scripts/build-rootfs.sh` were not
executed here.

**Evidence:** this container has no `bison`, `flex`, `bc`, `libssl-dev`, no
Docker, and no root (`sudo` fails: "The no new privileges flag is set"). The
kernel build needs all of those, and the rootfs build needs root on aarch64.

**How to close it:** `docker build -f kernel/Dockerfile .` on any x86_64 host,
and `sudo scripts/build-rootfs.sh` on an arm64 host (or the two CI jobs).

## B3 - VKMS/VGEM under UML is a design claim, not yet a boot log

**State:** the kernel config forces `CONFIG_UML_DMA_EMULATION`, `CONFIG_DRM`,
`CONFIG_DRM_VKMS` and `CONFIG_DRM_VGEM` to `=y`, and the build fails if any of
them is demoted. What has **not** been shown is that `/dev/dri/card0` appears
inside the guest and that wlroots accepts it.

**Evidence that the dependencies are satisfiable:** `arch/um/Kconfig` in the
pinned tree selects `NO_DMA if !UML_DMA_EMULATION`, and `drivers/gpu/drm/Kconfig`
requires `HAS_DMA`; with `UML_DMA_EMULATION=y` that dependency is met.
`DRM_VKMS` requires `DRM && MMU`, both satisfied by UML. No `!UML` exclusion
exists in either Kconfig file (checked at the pinned commit).

**How to close it:** in the guest, `dmesg | grep -i vkms`, `ls /dev/dri`, and
`WLR_RENDERER=pixman Hyprland -c ...`. If no card appears, the built-in
fallback runs Hyprland headless and then sway; the log says which one won.

## B4 - The image is too big for the APK and for a GitHub release asset

**State:** the rootfs is 1.5-4 GiB. GitHub release assets cap at 2 GiB, so the
default download URL in `Prefs.kt` only works for a small test image.

**Workaround documented in README:** `adb push` + `run-as cp`, or host the
image yourself and paste the URL in Setup (resume + SHA-256 supported).

## B5 - Two guest details depend on wayvnc's version

**State:** `pdof-start-desktop` asks wayvnc for a unix socket with
`--unix-socket --address=/run/pdof/vnc.sock`, and falls back to loopback TCP
`127.0.0.1:5900` when `wayvnc --help` does not list `--unix-socket`.
`native/pdof-vnc-bridge.c` only connects to the unix socket, so an older
wayvnc would leave the viewer waiting.

**Evidence:** `wayvnc`'s current `main` has `-u/--unix-socket` and
`-S/--socket` options, and the config key `enable_auth=false` is used.

**How to close it:** on the phone, `wayvnc --help` inside the guest decides;
the log line from `pdof-start-desktop` records which path ran.

## B6 - Tight gradient filter is not implemented

**State:** an RFB server may send a Tight rect with the gradient filter (2) or
JPEG filters. PDOF rejects those rects and reconnects asking for Raw only, at a
much higher bandwidth cost.

**Evidence:** `RfbTest.tightCopyFilterInflatesAndDecodes` and the `RfbUnsupported`
path cover the implemented filters; the unit test
`desktopSizePseudoEncodingResizes` asserts that non-pixel encodings raise
instead of being drawn.

## B7 - AUR packages in `rootfs/packages-aur.txt` were not built

**State:** the list (matugen-bin, the Material Symbols and Readex/Rubik fonts,
adw-gtk-theme-git, darkly-bin) is what the dotfiles need, but no build log
exists yet. If one of them fails to build for aarch64, the rootfs job fails on
purpose (better than a silently incomplete desktop).

**How to close it:** read `dist/rootfs/logs/makepkg-*.log` from the first CI
run and adjust the list.
