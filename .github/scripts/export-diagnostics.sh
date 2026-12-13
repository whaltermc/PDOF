#!/bin/bash
# export-diagnostics.sh -- HOST-SIDE diagnostics bundle helper.
#
# Collects host facts + a guest console log into a single tarball for bug
# reports, with secrets redacted. This is NOT the in-app diagnostics export:
# the in-app button (Phase 5 Android work, DECISIONS.md D7 HostCheck results)
# runs on the phone and must exclude the per-boot VNC password by
# construction. This script is the CI/host counterpart used on logs pulled
# off a runner or a workstation (e.g. the smoke-kernel console.log artifact).
#
# Redaction: every `podroid.vnc.password=...` token and any
# password/passwd/secret assignment in collected text files is replaced
# with REDACTED before tarring. The originals are never copied as-is.
#
# Usage:
#   export-diagnostics.sh [--console-log PATH] [--out PATH] [--extra FILE...]
# Defaults: console log = ./console.log if present (else $PDOF_CONSOLE_LOG),
#           out = ./pdof-diagnostics-<UTC timestamp>.tar.gz
# Exit: 0 bundle written; 1 usage error / nothing collected.
set -uo pipefail

CONSOLE_LOG="${PDOF_CONSOLE_LOG:-./console.log}"
OUT=""
EXTRA=()

while [ $# -gt 0 ]; do
    case "$1" in
        --console-log) [ $# -ge 2 ] || { echo "error: --console-log needs a path" >&2; exit 1; }
                       CONSOLE_LOG="$2"; shift 2 ;;
        --out)         [ $# -ge 2 ] || { echo "error: --out needs a path" >&2; exit 1; }
                       OUT="$2"; shift 2 ;;
        --extra)       [ $# -ge 2 ] || { echo "error: --extra needs a path" >&2; exit 1; }
                       EXTRA+=("$2"); shift 2 ;;
        -h|--help)     sed -n '2,20p' "$0"; exit 0 ;;
        *)             echo "error: unknown argument: $1 (see --help)" >&2; exit 1 ;;
    esac
done

STAMP="$(date -u +%Y%m%dT%H%M%SZ 2>/dev/null || echo unknown-time)"
[ -n "$OUT" ] || OUT="./pdof-diagnostics-${STAMP}.tar.gz"

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
mkdir -p "$STAGE/pdof-diagnostics"

redact() {  # redact stdin -> stdout
    sed -E \
        -e 's/(podroid\.vnc\.password=)[^[:space:]]+/\1REDACTED/g' \
        -e 's/((password|passwd|secret|token)[[:space:]]*[=:][[:space:]]*)[^[:space:]]+/\1REDACTED/gi'
}

{
    echo "pdof-diagnostics bundle (host-side helper, .github/scripts/export-diagnostics.sh)"
    echo "created_utc: $STAMP"
    echo "NOTE: this is the host/CI counterpart of diagnostics, not the in-app"
    echo "Phase 5 export (DECISIONS.md D7). Passwords are redacted below."
    echo
    echo "== uname -a ==";        uname -a 2>/dev/null || echo "unavailable"
    echo "== uname -m / -r ==";   uname -m 2>/dev/null; uname -r 2>/dev/null
    echo "== page size ==";       getconf PAGESIZE 2>/dev/null || echo "unavailable"
    echo "== nproc ==";           nproc 2>/dev/null || echo "unavailable"
    echo "== date (host) ==";     date -u 2>/dev/null || true
    echo "== /proc/meminfo (head) =="
    head -n 20 /proc/meminfo 2>/dev/null || echo "unavailable"
    echo "== cpu (summary) =="
    grep -m1 'model name' /proc/cpuinfo 2>/dev/null || uname -p 2>/dev/null || echo "unavailable"
    echo "== disk (workspace) =="
    df -h . 2>/dev/null || echo "unavailable"
    echo "== kernel cmdline of THIS host (redacted) =="
    cat /proc/cmdline 2>/dev/null || echo "unavailable"
    echo "== working directory listing =="
    ls -la . 2>/dev/null | head -n 50 || true
    if [ -d app/src/main/jniLibs/arm64-v8a ]; then
        echo "== jniLibs/arm64-v8a =="
        ls -lh app/src/main/jniLibs/arm64-v8a/ 2>/dev/null || true
    fi
    if [ -d app/src/main/assets ]; then
        echo "== assets =="
        ls -lh app/src/main/assets/ 2>/dev/null | head -n 50 || true
    fi
} | redact > "$STAGE/pdof-diagnostics/host.txt"

collected=0
if [ -f "$CONSOLE_LOG" ]; then
    echo "console.log: $CONSOLE_LOG (tail -n 500, redacted)" >> "$STAGE/pdof-diagnostics/host.txt"
    { echo "== console.log tail (last 500 lines, redacted) =="
      tail -n 500 "$CONSOLE_LOG"
    } | redact > "$STAGE/pdof-diagnostics/console.log.tail"
    collected=1
else
    echo "console.log: NOT FOUND (looked at: $CONSOLE_LOG)" >> "$STAGE/pdof-diagnostics/host.txt"
fi

for f in ${EXTRA[@]+"${EXTRA[@]}"}; do
    if [ -f "$f" ]; then
        redact < "$f" > "$STAGE/pdof-diagnostics/$(basename "$f")"
        collected=1
    else
        echo "warning: --extra file not found, skipped: $f" >&2
    fi
done

# A host.txt alone is still a useful bundle, but refuse to tar an empty stage.
if [ "$collected" = 0 ] && [ ! -f "$CONSOLE_LOG" ]; then
    echo "warning: no console log and no --extra files; bundle contains host.txt only" >&2
fi

tar -czf "$OUT" -C "$STAGE" pdof-diagnostics || { echo "error: failed to create $OUT" >&2; exit 1; }
echo "wrote: $OUT"
if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$OUT"
elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$OUT"
fi
