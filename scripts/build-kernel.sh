#!/bin/bash
# Builds the PDOF arm64 UML kernels (4 KiB and 16 KiB pages), the matching
# stubs, the supervisor, the host-check probe and the guest VNC bridge, then
# copies them into app/src/main/jniLibs/arm64-v8a as lib*.so.
#
# Needs: Android NDK r29 (set NDK, or ANDROID_NDK_HOME), git, python3, zstd,
# rsync, and the kernel build tools (bc, bison, flex, libssl-dev, libelf-dev).
# On a machine without those, run kernel/Dockerfile instead:
#   docker build -f kernel/Dockerfile -t pdof-kernel .
#
# Kernel sources: zalexdev/linux-um-arm64 (GPLv2), pinned by UML_COMMIT.
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NDK="${NDK:-${ANDROID_NDK_HOME:-}}"
UML_REPO="${UML_REPO:-https://github.com/zalexdev/linux-um-arm64}"
UML_COMMIT="${UML_COMMIT:-32e5e10b8}"
CACHE="${CACHE:-$REPO/.cache}"
TREE="$CACHE/linux-um-arm64"
OUT="$REPO/app/src/main/jniLibs/arm64-v8a"
DIST="$REPO/dist/kernel"
CLANG="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"

die() { echo "error: $*" >&2; exit 1; }
log() { printf '==> %s\n' "$*"; }

[ -n "$NDK" ] || die "set NDK (or ANDROID_NDK_HOME) to the Android NDK r29 path"
[ -x "$CLANG" ] || die "no clang at $CLANG"
mkdir -p "$CACHE" "$OUT" "$DIST"

# Expand a short pin to a full commit id, which is all GitHub will serve.
full="$UML_COMMIT"
if [ "${#full}" -lt 40 ]; then
  full=$(git ls-remote "$UML_REPO" | awk -v p="$UML_COMMIT" 'index($1,p)==1{print $1; exit}')
  [ -n "$full" ] || die "cannot expand $UML_COMMIT to a full commit id"
fi

log "UML source ${full:0:12}"
if [ ! -d "$TREE/.git" ]; then
  git init -q "$TREE"
  git -C "$TREE" remote add origin "$UML_REPO" 2>/dev/null || true
fi
if [ "$(git -C "$TREE" rev-parse HEAD 2>/dev/null || true)" != "$full" ]; then
  git -C "$TREE" fetch -q --depth 1 "$UML_REPO" "$full"
  git -C "$TREE" checkout -q FETCH_HEAD
fi

log "Applying PDOF patches"
for p in hostfs-confine memfd-physmem; do
  if git -C "$TREE" apply --check "$REPO/kernel/patches/$p.patch" 2>/dev/null; then
    git -C "$TREE" apply "$REPO/kernel/patches/$p.patch"
    echo "    applied $p.patch"
  elif git -C "$TREE" apply --check --reverse "$REPO/kernel/patches/$p.patch" 2>/dev/null; then
    echo "    $p.patch already applied"
  else
    die "$p.patch does not apply to $full"
  fi
done

# The upstream harness owns the base config (tools/um-arm64/config/docker.config
# + smp.config) and the bionic link. PDOF adds its fragments through EXTRA_CONFIG.
UML_CFG="$TREE/tools/um-arm64/config"
BASE="$UML_CFG/docker.config $UML_CFG/smp.config"
[ -f "$UML_CFG/docker.config" ] || die "no base config at $UML_CFG (did the tree layout change?)"
EXTRA="$REPO/kernel/pdof-base.config $REPO/kernel/pdof-drm.config"

build_variant() {
  local name="$1" pagecfg="$2" pageopt="$3"
  local obj="$CACHE/obj-$name" art="$CACHE/art-$name"
  log "Building $name kernel"
  ( cd "$TREE/tools/um-arm64" && \
    ART="$art" O="$obj" EXTRA_CONFIG="$BASE $EXTRA $REPO/kernel/$pagecfg" \
    bash harness/build-bionic.sh )

  log "Checking $name config"
  local missing=0 opt
  for opt in $(grep -vE '^[[:space:]]*(#|$)' "$REPO/kernel/critical-options.txt") "$pageopt"; do
    if ! grep -qx "$opt=y" "$obj/.config"; then
      echo "CRITICAL: $opt is not =y in $name/.config" >&2
      grep -E "^#? ?${opt%_*}" "$obj/.config" >&2 || true
      missing=1
    fi
  done
  [ "$missing" = 0 ] || die "$name kernel is missing required options"

  cp "$art/linux-bionic" "$OUT/libpdof-uml-$name.so"
  cp "$art/stub_exe_bionic" "$OUT/libpdof-stub-$name.so"
  "$STRIP" "$OUT/libpdof-uml-$name.so" "$OUT/libpdof-stub-$name.so"
  python3 "$REPO/scripts/raise-stub-align.py" "$OUT/libpdof-stub-$name.so"
  cp "$obj/.config" "$DIST/config-$name.config"
}

build_variant 4k page4k.config CONFIG_PAGE_SIZE_4KB
build_variant 16k page16k.config CONFIG_PAGE_SIZE_16KB

log "Building native helpers"
CFLAGS_COMMON=(--target=aarch64-linux-android26 -O2 -Wall -Wextra -static
               -Wl,-z,max-page-size=16384)
"$CLANG" "${CFLAGS_COMMON[@]}" "$REPO/native/pdof-uml.c" -o "$OUT/libpdof-uml.so"
"$CLANG" "${CFLAGS_COMMON[@]}" "$REPO/native/pdof-probe.c" -o "$OUT/libpdof-probe.so"
"$CLANG" "${CFLAGS_COMMON[@]}" "$REPO/native/pdof-vnc-bridge.c" -o "$OUT/libpdof-vnc-bridge.so"
"$STRIP" "$OUT/libpdof-uml.so" "$OUT/libpdof-probe.so" "$OUT/libpdof-vnc-bridge.so"

log "Checking 16 KiB alignment"
python3 "$REPO/scripts/check-elf-align.py" "$OUT"/libpdof-*.so

log "Packaging GPL kernel sources"
mkdir -p "$DIST/src/pdof-kernel"
cp -r "$REPO/kernel/." "$DIST/src/pdof-kernel/"
# The tarball is a compliance artifact, not an input to the build. A slow or
# failed compression must not throw away two finished kernels, so keep it
# cheap (-3) and tolerate failure with a warning.
SRC_TAR="$DIST/uml-source-${full:0:12}.tar.zst"
if ( cd "$CACHE" && tar --exclude=.git -cf - linux-um-arm64 | \
       zstd -3 -T0 -q -o "$SRC_TAR" ); then
  log "source tarball: $(du -h "$SRC_TAR" | cut -f1)"
else
  log "warning: could not package the kernel source tarball"
  rm -f "$SRC_TAR"
fi
cp "$TREE/COPYING" "$DIST/COPYING" 2>/dev/null || true

log "Done"
ls -l "$OUT"/libpdof-*.so
