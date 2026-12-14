# Credits and licences

PDOF is licensed under the GNU General Public License version 2. Every
component below keeps its own licence and attribution.

## Code reused or derived

| Project | Licence | What PDOF uses |
|---|---|---|
| [Podroid](https://github.com/ExTV/Podroid) (ExTV and contributors) | GPLv2 | UML supervisor design and channel model (`native/pdof-uml.c` is a derivative of `podroid-uml.c`), kernel build harness shape (NDK + bionic + `stub_exe`), the two kernel patches in `kernel/patches/` (hostfs confinement, memfd/physmem), the 16 KiB stub alignment step, and the boot-marker idea. |
| [zalexdev/linux-um-arm64](https://github.com/zalexdev/linux-um-arm64) | GPLv2 | The arm64 User-Mode Linux kernel tree that PDOF builds (pinned commit in `scripts/build-kernel.sh`). |
| [ii-p3drovfx](https://github.com/P3DROVFX/ii-p3drovfx) (P3DROVFX) | GPLv3 | The Hyprland + Quickshell desktop, its dotfiles, and the package lists PDOF installs. |
| [Linux kernel](https://kernel.org) | GPLv2 | The guest kernel. |
| [Arch Linux ARM](https://archlinuxarm.org) | mixed (per package) | The guest userland. |
| [Hyprland](https://hyprland.org) | BSD-3-Clause | Guest compositor. |
| [Quickshell](https://quickshell.org) | GPLv3 | Guest shell runtime. |
| [wlroots](https://gitlab.freedesktop.org/wlroots/wlroots) | MIT | Compositor library (Hyprland, sway, wayvnc). |
| [wayvnc](https://github.com/any1/wayvnc) and neatvnc | ISC | Guest VNC server. |
| [Mesa](https://mesa3d.org) | MIT | llvmpipe software rendering in the guest. |
| [PipeWire](https://pipewire.org) | MIT | Guest audio server. |

## Data and assets

| Item | Licence |
|---|---|
| Material Symbols font | Apache-2.0 |
| JetBrains Mono | OFL-1.1 |
| Noto fonts | OFL-1.1 |
| Papirus icon theme | GPLv3 |
| Bibata cursor theme | GPLv3 |

## Tools

Android SDK/NDK (Apache-2.0 / proprietary terms), Gradle (Apache-2.0),
Kotlin (Apache-2.0), Jetpack Compose (Apache-2.0), zstd (BSD/GPLv2 dual),
e2fsprogs (GPLv2).

## What PDOF adds

The Compose app, the Kotlin RFB client, the host-check probe, the guest
`pdof-init` / `pdof-start-desktop` / `pdof-power` scripts, the RFB-over-serial
transport, and the build/test scripts in this repository. All GPLv2.
