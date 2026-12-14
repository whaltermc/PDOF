#!/bin/bash
# Boots the PDOF guest kernel on an aarch64 Linux host (a GitHub arm64
# runner) and reports what actually happened. This is the only test that
# proves the kernel boots and the desktop comes up; the APK build proves
# nothing about the guest.
#
#   scripts/smoke-test.sh dist/kernel/libpdof-uml-4k.so \
#                         dist/kernel/libpdof-stub-4k.so \
#                         dist/rootfs/pdof-root.ext4 \
#                         native/pdof-uml
#
# Env: BOOT_TIMEOUT (seconds, default 900), RAM_MB (default 2048), CPUS (2)
set -euo pipefail

KERNEL="${1:?kernel path}"
STUB="${2:?stub path}"
ROOTIMAGE="${3:?root image path}"
SUPERVISOR="${4:?pdof-uml binary}"
BOOT_TIMEOUT="${BOOT_TIMEOUT:-900}"
RAM_MB="${RAM_MB:-2048}"
CPUS="${CPUS:-2}"

WORK="$(mktemp -d /tmp/pdof-smoke.XXXXXX)"
LOG="$WORK/console.log"
mkdir -p "$WORK/uml-tmp"
# The guest mounts hostfs=$WORK/hostfs at /mnt/pdof-share and writes the
# desktop/Hyprland/wayvnc logs under logs/ there. The directory must exist
# on the host first, or the mount fails and those logs stay in the guest
# image where the uploaded smoke-logs artifact can never see them.
mkdir -p "$WORK/hostfs/logs"

echo "workdir: $WORK"
echo "kernel:  $KERNEL"
echo "root:    $ROOTIMAGE"
# Artifacts come out of the zip without the executable bit.
chmod +x "$KERNEL" "$STUB" "$SUPERVISOR" 2>/dev/null || true
ls -l "$KERNEL" "$STUB" "$ROOTIMAGE" || true

start=$(date +%s)
TMPDIR="$WORK/uml-tmp" HOME="$WORK/uml-tmp" PDOF_UML_STUB="$STUB" \
  "$SUPERVISOR" "$WORK" -- "$KERNEL" \
    "mem=${RAM_MB}M" "ncpus=${CPUS}" \
    "ubd0=$ROOTIMAGE" root=/dev/ubda rootfstype=ext4 rw \
    "init=/usr/lib/pdof/pdof-init" pdof=1 pdof.ram="$RAM_MB" \
    "hostfs=$WORK/hostfs" \
  > "$WORK/supervisor.out" 2>&1 &
SUP=$!
trap 'kill -TERM $SUP 2>/dev/null || true' EXIT

RESULT=fail
for i in $(seq 1 "$BOOT_TIMEOUT"); do
  if [ -f "$LOG" ] && grep -q "PDOF_DESKTOP_READY" "$LOG" 2>/dev/null; then
    RESULT=pass
    break
  fi
  if ! kill -0 "$SUP" 2>/dev/null; then
    echo "supervisor exited before the desktop marker"
    break
  fi
  sleep 1
done
elapsed=$(( $(date +%s) - start ))

# Kernel processes are children of the supervisor: summed RSS is the metric
# the report quotes, measured while the desktop is up.
rss_kb=0
for p in "$SUP" $(pgrep -P "$SUP" 2>/dev/null || true); do
  r=$(awk '/VmRSS/{print $2}' "/proc/$p/status" 2>/dev/null || echo 0)
  rss_kb=$((rss_kb + ${r:-0}))
done

echo "--- console tail ---"
tail -n 200 "$LOG" 2>/dev/null || true
echo "--- supervisor ---"
cat "$WORK/supervisor.out" 2>/dev/null || true

echo "RESULT=$RESULT"
echo "BOOT_SECONDS=$elapsed"
echo "RSS_MB=$(( rss_kb / 1024 ))"

cp -r "$WORK" ./smoke-logs 2>/dev/null || true
# Under sudo the logs belong to root; the CI step uploads them as the runner.
if [ -n "${SUDO_UID:-}" ] && [ -n "${SUDO_GID:-}" ]; then
  chown -R "$SUDO_UID:$SUDO_GID" ./smoke-logs 2>/dev/null || true
fi

# Stop the guest: the supervisor's SIGTERM path writes "poweroff" to ssl1.
kill -TERM "$SUP" 2>/dev/null || true
wait "$SUP" 2>/dev/null || true

[ "$RESULT" = "pass" ]
