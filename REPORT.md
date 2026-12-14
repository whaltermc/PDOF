# PDOF status report

Date: 2026-12-14. This file says what was tested, what was not, and the
numbers that were measured. Nothing here is a guess; where a number is
missing, the reason is given.

## What was tested, with results

| Test | How | Result |
|---|---|---|
| Kotlin + Compose app compiles | `./gradlew :app:compileDebugKotlin` | pass |
| Unit tests for the RFB client | `./gradlew :app:testDebugUnitTest` (`RfbTest`, 7 tests) | pass: handshake, Raw, Tight (zlib), Tight compact length, Hextile, CopyRect, unsupported-encoding rejection |
| Unit tests for the UML command line | same run (`UmlCommandTest`, 5 tests) | pass: kernel/stub selection by page size, memory/CPU/ubd0/init/DPI args, hostfs last, missing binary path for unsupported page sizes |
| Debug APK builds | `./gradlew :app:assembleDebug` | pass, 8.9 MiB |
| APK is signed | `apksigner verify --print-certs` | pass: "Android Debug" certificate |
| Host check probe behaves | compiled with gcc, ran on this x86_64 host | reports `ok pagesize 4096`, `ok kernel 4.19.0-gvisor`, `ok memfd`, `ok ptrace`, `ok seccomp mode 0`, `ok hostfs`, and `fail arch host is x86_64` — i.e. it names the exact failing feature |
| UML supervisor skeleton | ran `native/pdof-uml.c` against a fake kernel with the same `con0=`/`sslN=` contract | pass: 4 sockets created, 64 KiB console replayed to a late client, `poweroff` delivered over ssl1, guest shutdown lines captured in `console.log`, supervisor exit 0, no leftover processes |
| Shell scripts parse | `bash -n` on all scripts | pass |
| Python helpers compile | `python3 -m py_compile` | pass |
| Compose layout renders | **not tested** | no device and no emulator here; the UI was never drawn on a screen |

## What was not tested, and why

| Missing | Reason |
|---|---|
| Kernel build (4 KiB and 16 KiB) | needs `bison`, `flex`, `bc`, `libssl-dev`, NDK r29 and ~2 GiB of source; this workspace has no root, no Docker and no bison/flex. The build runs in `kernel/Dockerfile` and in CI. |
| Rootfs build | needs root on an aarch64 host. `scripts/build-rootfs.sh` refuses x86_64 on purpose. |
| Guest boot, login, Hyprland start | needs the kernel and rootfs from the two rows above, plus an arm64 device. |
| APK install and touch input | no `adb` device attached. |
| VKMS/VGEM on a real UML boot | dependency chain was checked against the pinned Kconfig (`HAS_DMA` is satisfied by `UML_DMA_EMULATION=y`); the device node itself was never seen. |
| Ubuntu arm64 host check for CI | the probe correctly refuses this x86_64 host; the arm64 CI job is the first real run. |

## Measured numbers

| Number | Value | How |
|---|---|---|
| Debug APK size | 8.9 MiB (9,139,966 bytes at the last build, without guest assets) | `ls -l` |
| APK SHA-256 | `31f5387fd293c9e55f7763d4ca150152208b4e46d8077ae6786c917fc7fbf95e` | `sha256sum` |
| Unit tests | 12, all passing | Gradle XML reports |
| Host RAM at build time | 4 GiB, 2 cores | `/proc/meminfo` |
| Guest boot time | **not measured** | no kernel/rootfs/device here. The app measures it in-process (`Vm.bootMs`, shown on Home) and the CI smoke job prints `BOOT_SECONDS=`. |
| Guest RAM use | **not measured** | same reason. `VmMemory.usedMb()` sums the app's children from `/proc`, the smoke job prints `RSS_MB=`. |
| Console replay, stop path | verified with the fake kernel (see table above) | supervisor run log |

## First three things to run on real hardware

1. `adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. Push or download the root image (README, "Getting the root filesystem onto
   the phone"), then open Setup and read the host check.
3. Press Start, watch the console for `PDOF_INIT_OK` then
   `PDOF_DESKTOP_READY`, and press Desktop.

If the boot stops before `PDOF_DESKTOP_READY`, export diagnostics: the file
holds the console tail, the guest's Hyprland/Quickshell/wayvnc logs (over the
shared folder), the host check and the memory numbers.

## Open questions the first hardware run will answer

- Does `/dev/dri/card0` from VKMS appear under UML, and does wlroots accept it?
- Does Hyprland start with the pixman renderer at 720x1600, or does the
  fallback chain go to headless Hyprland or sway?
- What is the real boot time and RAM use on a 6-8 GB phone?
- Does the phantom process limit bite under a full desktop?
- Which Tight filters does the shipped wayvnc actually send?
