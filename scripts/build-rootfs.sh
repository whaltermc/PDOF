#!/bin/bash
# Builds the PDOF guest root filesystem: Arch Linux ARM + Hyprland +
# Quickshell + the ii-p3drovfx dotfiles, packed into a resizable ext4 image.
#
# MUST run on an aarch64 host with root (a GitHub arm64 runner, an arm64
# machine, or an arm64 container). Arch has no cross toolchain, so an x86_64
# host is refused on purpose (DECISIONS.md D7). No QEMU user emulation.
#
# The tree is built in a directory and packed with mkfs.ext4 -d at the end,
# so no loop device is needed.
#
# Outputs (dist/rootfs/):
#   pdof-root.ext4           sparse ext4 image
#   pdof-root.ext4.sha256    checksum the app verifies before booting
#   manifest.json            size, checksum, commit ids
#   logs/                    pacman, makepkg and systemctl logs
#
# Env:
#   IMAGE_SIZE_MB   image size (default 8192)
#   DOTFILES_REPO   default https://github.com/P3DROVFX/ii-p3drovfx.git
#   DOTFILES_COMMIT default main
#   ALARM_SHA256    optional pinned checksum of the ALARM tarball
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${OUT:-$REPO/dist/rootfs}"
WORK="${WORK:-$REPO/.cache/rootfs}"
IMAGE_SIZE_MB="${IMAGE_SIZE_MB:-8192}"
ALARM_URL="${ALARM_URL:-http://os.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz}"
DOTFILES_REPO="${DOTFILES_REPO:-https://github.com/P3DROVFX/ii-p3drovfx.git}"
DOTFILES_COMMIT="${DOTFILES_COMMIT:-main}"
GUEST_USER=pdof

log() { printf '==> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

[ "$(uname -m)" = "aarch64" ] || die "run this on an aarch64 host (DECISIONS.md D7)"
[ "$(id -u)" = "0" ] || die "needs root for the chroot"

mkdir -p "$OUT" "$OUT/logs" "$WORK"
ROOT="$WORK/root"
IMG="$WORK/root.ext4"

cleanup() {
  for d in dev/pts dev proc sys run; do
    mountpoint -q "$ROOT/$d" 2>/dev/null && umount -R "$ROOT/$d" 2>/dev/null || true
  done
}
trap cleanup EXIT

# ── 1. Base system ──────────────────────────────────────────────────────────
if [ ! -f "$WORK/alarm.tar.gz" ]; then
  log "Downloading Arch Linux ARM"
  curl -fL --retry 3 -o "$WORK/alarm.tar.gz.part" "$ALARM_URL"
  mv "$WORK/alarm.tar.gz.part" "$WORK/alarm.tar.gz"
fi
if [ -n "${ALARM_SHA256:-}" ]; then
  echo "$ALARM_SHA256  $WORK/alarm.tar.gz" | sha256sum -c - \
    || die "ALARM tarball checksum mismatch"
fi

if [ ! -f "$ROOT/.pdof-base" ]; then
  log "Extracting base system"
  rm -rf "$ROOT"
  mkdir -p "$ROOT"
  bsdtar -xpf "$WORK/alarm.tar.gz" -C "$ROOT"
  # ALARM ships a swapfile placeholder that cannot live in an image we ship.
  rm -f "$ROOT/swapfile"
fi

log "Preparing chroot"
mkdir -p "$ROOT/dev/pts" "$ROOT/proc" "$ROOT/sys" "$ROOT/run"
mount --bind /dev "$ROOT/dev"
mount --bind /proc "$ROOT/proc"
mount --bind /sys "$ROOT/sys"
# The chroot needs a real resolver file. ALARM ships /etc/resolv.conf as a
# symlink to /run/systemd/resolve/..., which has no target here, and copying
# the host file is not enough on runners where it points at a local stub.
# Write public resolvers so pacman can reach the mirrors.
rm -f "$ROOT/etc/resolv.conf"
printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\noptions timeout:2 attempts:2\n' \
  > "$ROOT/etc/resolv.conf"

# pacman's free-space check cannot resolve the mount point of a chroot on the
# runner's overlay, and reports "not enough free disk space" with a correct
# disk. The image is built from a directory, so the check has nothing to add.
if [ -f "$ROOT/etc/pacman.conf" ]; then
  sed -i 's/^CheckSpace/#CheckSpace/' "$ROOT/etc/pacman.conf"
fi
df -h / "$ROOT" || true

chroot_run() {
  chroot "$ROOT" /usr/bin/env -i \
    PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    HOME=/root LANG=C bash -lc "$*"
}

if [ ! -f "$ROOT/.pdof-installed" ]; then
  log "Installing repository packages"
  chroot_run "pacman-key --init" > "$OUT/logs/pacman-key.log" 2>&1 || die "pacman-key init failed"
  chroot_run "pacman-key --populate archlinuxarm" >> "$OUT/logs/pacman-key.log" 2>&1 \
    || die "pacman keyring failed"
  chroot_run "pacman -Syu --noconfirm" 2>&1 | tee "$OUT/logs/pacman-sync.log"
  PKGS=$(grep -vE '^[[:space:]]*(#|$)' "$REPO/rootfs/packages-core.txt" | tr '\n' ' ')
  chroot_run "pacman -S --needed --noconfirm $PKGS" 2>&1 | tee "$OUT/logs/pacman-install.log"
  touch "$ROOT/.pdof-installed"
fi

# ── 2. AUR packages (built natively; this host is aarch64) ─────────────────
if [ ! -f "$ROOT/.pdof-aur-installed" ]; then
  log "Building AUR packages natively"
  chroot_run "pacman -S --needed --noconfirm --asdeps base-devel git sudo" >/dev/null
  if ! chroot_run "id -u builder" >/dev/null 2>&1; then
    chroot_run "useradd -m builder"
  fi
  mkdir -p "$ROOT/home/builder/.gnupg"
  chmod 700 "$ROOT/home/builder/.gnupg"
  echo "builder ALL=(ALL) NOPASSWD: ALL" > "$ROOT/etc/sudoers.d/00-pdof-builder"
  chmod 440 "$ROOT/etc/sudoers.d/00-pdof-builder"
  for pkg in $(grep -vE '^[[:space:]]*(#|$)' "$REPO/rootfs/packages-aur.txt"); do
    log "AUR: $pkg"
    # --ignorearch: several AUR PKGBUILDs list only x86_64 but build from
    # portable sources (C, meson, cargo). --nocheck: their test suites are
    # written for the maintainer's machine, not an image build. --skippgpcheck:
    # the builder has no keyring for the maintainers' source signatures.
    if ! chroot_run "su builder -c 'cd /tmp && rm -rf aur && git clone --depth 1 https://aur.archlinux.org/$pkg.git aur && cd aur && makepkg -s --noconfirm --nocheck --ignorearch --skippgpcheck'" \
        >> "$OUT/logs/makepkg-$pkg.log" 2>&1; then
      die "AUR build failed for $pkg (see $OUT/logs/makepkg-$pkg.log)"
    fi
    chroot_run "pacman -U --noconfirm /tmp/aur/*.pkg.tar.*" \
      >> "$OUT/logs/pacman-aur.log" 2>&1 || die "AUR install failed for $pkg"
    chroot_run "rm -rf /tmp/aur"
  done
  touch "$ROOT/.pdof-aur-installed"
fi

# ── 3. PDOF guest files ─────────────────────────────────────────────────────
log "Installing PDOF guest files"
install -d "$ROOT/usr/lib/pdof" "$ROOT/etc/pdof" "$ROOT/run/pdof"
install -m 0755 "$REPO/rootfs/files/usr/lib/pdof/pdof-init"          "$ROOT/usr/lib/pdof/pdof-init"
install -m 0755 "$REPO/rootfs/files/usr/lib/pdof/pdof-start-desktop" "$ROOT/usr/lib/pdof/pdof-start-desktop"
install -m 0755 "$REPO/rootfs/files/usr/lib/pdof/pdof-power"         "$ROOT/usr/lib/pdof/pdof-power"
install -m 0644 "$REPO/rootfs/files/etc/pdof/wayvnc.conf"            "$ROOT/etc/pdof/wayvnc.conf"
for unit in pdof-power pdof-vnc-bridge pdof-desktop; do
  install -m 0644 "$REPO/rootfs/files/etc/systemd/system/$unit.service" \
    "$ROOT/etc/systemd/system/$unit.service"
done

log "Building the guest VNC bridge (aarch64 Linux, static)"
cc -O2 -Wall -Wextra -static -o "$ROOT/usr/lib/pdof/pdof-vnc-bridge" \
  "$REPO/native/pdof-vnc-bridge.c"
chmod 0755 "$ROOT/usr/lib/pdof/pdof-vnc-bridge"

log "Creating the guest user"
chroot_run "id -u $GUEST_USER >/dev/null 2>&1 || useradd -m -G wheel,video,input,audio -s /bin/bash $GUEST_USER"
chroot_run "echo '$GUEST_USER:$GUEST_USER' | chpasswd"
chroot_run "passwd -d root"   # the UML serial console is the trust boundary
chroot_run "install -d -o $GUEST_USER -g $GUEST_USER /home/$GUEST_USER/.config"
echo "exec Hyprland" > "$ROOT/home/$GUEST_USER/.bash_profile"
chown 1000:1000 "$ROOT/home/$GUEST_USER/.bash_profile" 2>/dev/null || true

# ── 4. Dotfiles ─────────────────────────────────────────────────────────────
log "Installing the ii-p3drovfx dotfiles"
rm -rf "$WORK/dotfiles"
git clone --depth 1 --branch "$DOTFILES_COMMIT" "$DOTFILES_REPO" "$WORK/dotfiles"
DOT_SHA=$(git -C "$WORK/dotfiles" rev-parse HEAD)
for src in "$WORK/dotfiles/dots/.config" "$WORK/dotfiles/dots-extra/.config"; do
  [ -d "$src" ] || continue
  cp -a "$src/." "$ROOT/home/$GUEST_USER/.config/"
done
chroot_run "chown -R $GUEST_USER:$GUEST_USER /home/$GUEST_USER"
# hyprland.conf comes from the dotfiles; pdof-start-desktop sources its
# monitor/performance overrides into it, so no edits live here.

# ── 5. Services and boot behaviour ─────────────────────────────────────────
log "Enabling services"
for unit in pdof-power pdof-vnc-bridge pdof-desktop; do
  chroot_run "systemctl enable $unit.service" >> "$OUT/logs/systemctl.log" 2>&1 \
    || log "warning: could not enable $unit.service (see logs)"
done
chroot_run "systemctl set-default graphical.target" || true
chroot_run "systemctl enable systemd-networkd.service systemd-resolved.service" \
  >> "$OUT/logs/systemctl.log" 2>&1 || true
chroot_run "systemctl disable NetworkManager-wait-online.service" >> "$OUT/logs/systemctl.log" 2>&1 || true
echo pdof > "$ROOT/etc/hostname"
install -d "$ROOT/etc/systemd/system/getty@tty1.service.d"
printf '[Service]\nExecStart=\nExecStart=-/sbin/agetty --autologin %s --noclear %%I $TERM\n' "$GUEST_USER" \
  > "$ROOT/etc/systemd/system/getty@tty1.service.d/autologin.conf"
install -d "$ROOT/etc/systemd/system/serial-getty@ttyS0.service.d"
printf '[Service]\nExecStart=\nExecStart=-/sbin/agetty --autologin root --noclear %%I $TERM\n' \
  > "$ROOT/etc/systemd/system/serial-getty@ttyS0.service.d/autologin.conf"

# ── 6. Pack the image ──────────────────────────────────────────────────────
# The guest runs the kernel the app supplies, so the distribution kernel,
# its modules, its initramfs and the firmware blobs are dead weight (over a
# gigabyte) that would otherwise push the image past its size.
log "Removing the guest distro kernel and firmware"
for pkg in linux-aarch64 linux-firmware linux-firmware-whence; do
  chroot_run "pacman -Q $pkg >/dev/null 2>&1 && pacman -Rdd --noconfirm $pkg" \
    >> "$OUT/logs/pacman-remove.log" 2>&1 || true
done
rm -rf "$ROOT/usr/lib/modules" "$ROOT/boot"

log "Cleaning"
chroot_run "pacman -Scc --noconfirm" >> "$OUT/logs/pacman-clean.log" 2>&1 || true
chroot_run "rm -rf /tmp/* /var/cache/pacman/pkg/* /home/builder /root/.bash_history" || true
: > "$ROOT/etc/machine-id"
rm -rf "$ROOT/var/lib/systemd/random-seed"
cleanup

log "Tree size: $(du -sh "$ROOT" | cut -f1), $(find "$ROOT" | wc -l) files"
log "Packing ${IMAGE_SIZE_MB} MiB ext4 image"
rm -f "$IMG"
truncate -s "${IMAGE_SIZE_MB}M" "$IMG"
mkfs.ext4 -q -F -L pdof-root -d "$ROOT" "$IMG"
e2fsck -p -f "$IMG" > "$OUT/logs/e2fsck.log" 2>&1 || e2fsck -y -f "$IMG" >> "$OUT/logs/e2fsck.log" 2>&1 || true

cp --sparse=always "$IMG" "$OUT/pdof-root.ext4"
( cd "$OUT" && sha256sum pdof-root.ext4 > pdof-root.ext4.sha256 )

cat > "$OUT/manifest.json" <<EOF
{
  "format": 1,
  "image": "pdof-root.ext4",
  "size_bytes": $(stat -c %s "$OUT/pdof-root.ext4"),
  "sha256": "$(cut -d' ' -f1 "$OUT/pdof-root.ext4.sha256")",
  "guest": "Arch Linux ARM",
  "desktop": "Hyprland + Quickshell (ii-p3drovfx)",
  "dotfiles_commit": "$DOT_SHA",
  "built_at": "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
}
EOF

log "Done"
ls -lh "$OUT"

# The script runs under sudo, so dist/rootfs belongs to root. Hand it back to
# the caller: the next step compresses and uploads the image as that user.
if [ -n "${SUDO_UID:-}" ] && [ -n "${SUDO_GID:-}" ]; then
  chown -R "$SUDO_UID:$SUDO_GID" "$OUT" 2>/dev/null || true
fi
