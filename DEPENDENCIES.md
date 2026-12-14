# PDOF dependencies

Every package PDOF needs, where it comes from, and whether it exists for
aarch64. Sources: Podroid (UML backend and kernel build), and the
ii-p3drovfx dotfiles installer (`sdata/dist-arch/*/PKGBUILD`,
`sdata/deps-info.md`), read on 2026-12-13.

Legend for aarch64 availability:

- **ALARM** - official binary in Arch Linux ARM (`core`/`extra`/`alarm`).
- **AUR** - source package in the AUR; PDOF builds it in CI on a native
  arm64 runner (never cross-compiles, because Arch has no cross toolchain
  for its own packages).
- **LOCAL** - built from this repository or from the dotfiles repo.

## 1. Host tools (build machine, x86_64 or arm64)

| Tool | Version | Source | Why |
|---|---|---|---|
| JDK | 17 | Adoptium | Gradle/AGP |
| Android SDK | platform 35, build-tools 35.0.0 | Google | APK build |
| Android NDK | r29 | Google | aarch64 kernel, stub and supervisor |
| GNU make, bc, bison, flex, libssl-dev, libelf-dev, python3 | distro | distro | kernel build |
| clang/lld/llvm-strip | NDK r29 | Google | kernel + supervisor + stub |
| squashfs-tools, e2fsprogs, zstd, xz | distro | distro | rootfs image |
| Docker or Podman | 24+ | distro | reproducible kernel/rootfs builds |

## 2. Guest kernel features (compiled in, no package)

| Feature | Kernel option | Why |
|---|---|---|
| ext4 | `CONFIG_EXT4_FS` | resizable disk |
| devtmpfs | `CONFIG_DEVTMPFS`, `_MOUNT` | /dev |
| cgroups v2 | `CONFIG_CGROUPS`, `CONFIG_CGROUP_*` | systemd-free services, Hyprland limits |
| namespaces | `CONFIG_NAMESPACES`, `_USER`, `_PID`, `_NET`, `_MNT`, `_IPC`, `_UTS` | pacman, sandboxing |
| tmpfs | `CONFIG_TMPFS`, `CONFIG_TMPFS_POSIX_ACL` | /tmp, /run |
| unix sockets | `CONFIG_UNIX` | Wayland, D-Bus |
| input / uinput | `CONFIG_INPUT`, `CONFIG_INPUT_EVDEV`, `CONFIG_INPUT_UINPUT` | input devices, wlroots libinput |
| networking | `CONFIG_INET`, `CONFIG_PACKET`, `CONFIG_UNIX_DIAG` | loopback (wayvnc, D-Bus) |
| DRM | `CONFIG_DRM`, `CONFIG_DRM_VKMS`, `CONFIG_DRM_VGEM` | Hyprland needs a DRM device |
| framebuffer | `CONFIG_FB` | last-resort output |
| sound | `CONFIG_SOUND` (UML has no codec driver; see DECISIONS.md) | PipeWire can start |
| FUSE | `CONFIG_FUSE_FS` | app sandboxes |
| squashfs + zstd | `CONFIG_SQUASHFS`, `_ZSTD`, `_XATTR` | read-only system layer |
| hostfs | `CONFIG_HOSTFS` | shared folder |

## 3. Guest userspace (Arch Linux ARM)

### 3.1 Base

| Package | aarch64 | Source | Why |
|---|---|---|---|
| base, base-devel | ALARM | core | pacman, build tools |
| linux-firmware-* | not needed | - | UML has no hardware |
| sudo | ALARM | core | user setup in the image only |
| bash, coreutils, util-linux, systemd | ALARM | core | init and services |
| pacman | ALARM | core | package management |
| zram-generator | ALARM | extra | swap in RAM (helps 4 GB phones) |

### 3.2 Desktop (Hyprland stack)

| Package | aarch64 | Source | Why |
|---|---|---|---|
| hyprland | ALARM | extra | compositor (see DECISIONS.md on VKMS) |
| xdg-desktop-portal-hyprland | ALARM | extra | screen share, file dialogs |
| xdg-desktop-portal-gtk | ALARM | extra | fallback portals |
| hyprpolkitagent | ALARM | extra | polkit prompts |
| hyprpaper | ALARM | extra | wallpaper |
| hyprsunset | ALARM | extra | night light (dotfiles) |
| xorg-xwayland | ALARM | extra | X11 apps |
| wl-clipboard | ALARM | extra | clipboard sync |
| cliphist | ALARM | extra | clipboard history |
| grim, slurp | ALARM | extra | screenshots |
| wf-recorder | ALARM | extra | screen recording (optional) |

### 3.3 Shell (Quickshell)

| Package | aarch64 | Source | Why |
|---|---|---|---|
| quickshell | ALARM | extra | the ii-p3drovfx shell |
| qt6-base, qt6-declarative, qt6-svg, qt6-wayland, qt6-5compat | ALARM | extra | Quickshell/Qt apps |
| qt6ct, qt5ct | ALARM | extra | Qt theming (dotfiles) |
| libdbusmenu-gtk3 | ALARM | extra | tray menus |
| gnome-keyring | ALARM | extra | secrets |
| polkit-kde-agent | ALARM | extra | auth agent |
| networkmanager, plasma-nm | ALARM | extra | networking UI |
| bluedevil | ALARM | extra | bluetooth UI (no hardware under UML) |
| dolphin | ALARM | extra | file manager |
| kitty | ALARM | extra | terminal (dotfiles default) |
| foot | ALARM | extra | fallback terminal |
| fish, starship, eza | ALARM | extra | shell stack |
| fuzzel | ALARM | extra | launcher |
| wlogout | ALARM | extra | power menu |
| swaybg | ALARM | extra | fallback wallpaper |
| playerctl | ALARM | extra | media keys |
| cava | ALARM | extra | audio visualiser |
| pavucontrol-qt | ALARM | extra | volume UI |
| brightnessctl | ALARM | extra | brightness keybinds (stubbed under UML) |
| bc, jq, go-yq, ripgrep, rsync, curl, wget, xdg-user-dirs | ALARM | core/extra | dotfiles scripts |
| python, python-pipx, uv | ALARM | extra | dotfiles tooling |

### 3.4 Graphics

| Package | aarch64 | Source | Why |
|---|---|---|---|
| mesa | ALARM | extra | llvmpipe software GL/Vulkan |
| vulkan-swrast (mesa) | ALARM | extra | Vulkan software driver |
| libglvnd | ALARM | extra | GL dispatch |
| libdrm | ALARM | extra | DRM |
| wayland, wayland-protocols | ALARM | extra | protocols |
| libinput | ALARM | extra | input |
| seatd | ALARM | extra | seat management fallback for wlroots |

### 3.5 Audio

| Package | aarch64 | Source | Why |
|---|---|---|---|
| pipewire, pipewire-pulse, pipewire-alsa, wireplumber | ALARM | extra | audio server |
| libdbusmenu-gtk3 | ALARM | extra | (also listed above) |
| alsa-utils | ALARM | extra | tools |

### 3.6 Remote display

| Package | aarch64 | Source | Why |
|---|---|---|---|
| wayvnc | ALARM | extra | VNC server for wlroots |
| socat | ALARM | extra | not used in the final image; the C bridge is ours |

### 3.7 Fonts and icons

| Package | aarch64 | Source | Why |
|---|---|---|---|
| noto-fonts, noto-fonts-emoji | ALARM | extra | base text |
| ttf-jetbrains-mono-nerd | ALARM | extra | dotfiles primary font |
| ttf-material-symbols-variable-git | AUR | AUR | icon font used by Quickshell |
| ttf-readex-pro | AUR | AUR | dotfiles font |
| ttf-rubik-vf | AUR | AUR | dotfiles font |
| ttf-twemoji | AUR | AUR | emoji fallback |
| otf-space-grotesk | AUR | AUR | dotfiles font |
| papirus-icon-theme | ALARM | extra | icons |
| bibata-cursor-theme (illogical-impulse-bibata-modern-classic-bin) | LOCAL (PKGBUILD from dotfiles) | dotfiles `sdata/dist-arch` | cursor theme |

### 3.8 Theming helpers from the dotfiles

| Package | aarch64 | Source | Why |
|---|---|---|---|
| matugen-bin | AUR | AUR | Material You colour generation |
| adw-gtk-theme-git (adw-gtk3) | AUR | AUR | GTK theme |
| darkly-bin | AUR | AUR | Qt theme |
| breeze, breeze-plus | ALARM/AUR | extra/AUR | Qt/KDE assets |
| kde-material-you-colors | AUR | AUR | dotfiles colour pipeline |
| illogical-impulse-* (metapackages) | LOCAL | dotfiles `sdata/dist-arch` | dependency groups |

### 3.9 PDOF guest glue (built from this repo)

| Component | Source | Why |
|---|---|---|
| `pdof-init` | `rootfs/files/usr/lib/pdof/` | PID 1 shim: mounts, then systemd |
| `pdof-start-desktop` | same | autologin, env, Hyprland + Quickshell + wayvnc |
| `pdof-vnc-bridge` | `native/pdof-vnc-bridge.c` | wayvnc TCP/unix socket <-> `/dev/ttyS2` |
| `pdof-setup` | same | first-boot user, dotfiles clone, monitor config |

## 4. Not included

| Package | Why not |
|---|---|
| qemu-* | Hard rule: no QEMU. PDOF's supervisor starts the kernel directly. |
| proot, chroot tooling | A real kernel runs; not needed. |
| mesa-amber, real GPU drivers | No GPU inside UML; llvmpipe only. |
| pipewire JACK bridge | Not needed for the shell. |
| bluetooth/bluez | No HCI device under UML (UI degrades gracefully). |
