#!/bin/bash
# cross-build.sh -- ALARM aarch64 repository query for the PDOF MUST list.
#
# Phase 2 gate (PLAN.md): query Arch Linux ARM (armv8) repos for every MUST
# package (DEPENDENCIES.md Table 2.1, 72 rows) and record FOUND / MISSING /
# UNKNOWN per package in a manifest. MISSING = queried successfully but the
# package is not in any queried repo DB -- those become explicit CI
# cross-build entries (pinned source + sha256) or new DEFER decisions.
# UNKNOWN = no repo DB could be fetched at all; the script then EXITS 1 so
# the manifest can never be mistaken for a successful query. This script
# never builds anything and never reports a package FOUND on guesswork.
#
# How: download <repo>.db.tar.gz (core, extra, alarm) from ALARM mirrors
# (armv8 tree), parse each package's `desc` (%NAME%, %VERSION%, %ARCH%).
# VERIFY: mirror hostnames/paths below are the documented ALARM mirror
# layout at time of writing; every URL actually fetched (or failed) is
# recorded in the manifest header, so a layout change shows up as UNKNOWN
# rather than silent FOUNDs. Override mirrors with ALARM_MIRRORS
# (space-separated base URLs, tried in order per repo).
#
# Usage:
#   cross-build.sh [--out FILE] [--must-file FILE] [--strict]
#     --out FILE       manifest path (default: ./cross-build-manifest.txt)
#     --must-file F    one package name per line ('#' comments allowed);
#                      default: the embedded Table 2.1 MUST list below.
#                      If guest/ later ships a canonical list file, prefer
#                      --must-file <that file> over the embedded copy.
#     --strict         exit 1 if any package is MISSING (Phase 2 gate mode;
#                      build-all.yml rootfs job does NOT use it yet -- the
#                      rootfs build itself fails loudly on a missing
#                      package, and this manifest is the record of why).
# Exit: 0 = query completed (FOUND/MISSING split recorded),
#       1 = no repo DB reachable (all UNKNOWN) or --strict with MISSING > 0,
#       2 = usage / tooling error.
set -uo pipefail

OUT="./cross-build-manifest.txt"
MUST_FILE=""
STRICT=0
while [ $# -gt 0 ]; do
    case "$1" in
        --out)       [ $# -ge 2 ] || { echo "error: --out needs a file" >&2; exit 2; }; OUT="$2"; shift 2 ;;
        --must-file) [ $# -ge 2 ] || { echo "error: --must-file needs a file" >&2; exit 2; }; MUST_FILE="$2"; shift 2 ;;
        --strict)    STRICT=1; shift ;;
        -h|--help)   sed -n '2,32p' "$0"; exit 0 ;;
        *)           echo "error: unknown argument: $1 (see --help)" >&2; exit 2 ;;
    esac
done

command -v curl >/dev/null 2>&1 || { echo "error: curl is required" >&2; exit 2; }
command -v python3 >/dev/null 2>&1 || { echo "error: python3 is required" >&2; exit 2; }
command -v tar >/dev/null 2>&1 || { echo "error: tar is required" >&2; exit 2; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# --- Package lists -----------------------------------------------------------
# Table 2.1 MUST (72) from DEPENDENCIES.md, transcribed verbatim. Keep in
# sync with that table (or pass --must-file pointing at a canonical list).
MUST72=(
    bc breeze cliphist cpptrace curl fd ffmpeg fish fontconfig fuzzel
    git gjs glib2 gnome-keyring hypridle hyprland hyprlock hyprpicker
    hyprsunset imagemagick jemalloc jq kdialog kirigami kitty libdrm
    libpipewire libqalculate libxcb matugen mesa mpv otf-space-grotesk
    pipewire-pulse playerctl polkit-kde-agent python-dbus python-gobject
    python-pillow qt6-5compat qt6-avif-image-plugin qt6-base qt6-declarative
    qt6-imageformats qt6-multimedia qt6-positioning qt6-quicktimeline
    qt6-sensors qt6-svg qt6-tools qt6-translations qt6-virtualkeyboard
    qt6-wayland ripgrep slurp syntax-highlighting ttf-jetbrains-mono-nerd
    ttf-material-symbols-variable-git ttf-readex-pro ttf-rubik-vf
    ttf-twemoji unzip upower wayland which wireplumber wl-clipboard
    xdg-desktop-portal xdg-desktop-portal-gtk xdg-desktop-portal-hyprland
    xdg-user-dirs zip
)
# DEPENDENCIES.md Table 2 (PDOF-added) rows dispositioned MUST / base:
# systemd, dbus (dbus-broker OR dbus), pipewire, polkit, libinput, grim,
# openssh (debug), pacman, archlinuxarm-keyring. Queried in a separate
# section so the Table 2.1 count stays auditable.
TABLE2_MUST=(systemd dbus-broker dbus pipewire polkit libinput grim openssh pacman archlinuxarm-keyring)

LIST_FILE="$WORK/wanted.txt"
: > "$LIST_FILE"
if [ -n "$MUST_FILE" ]; then
    [ -f "$MUST_FILE" ] || { echo "error: --must-file not found: $MUST_FILE" >&2; exit 2; }
    grep -vE '^[[:space:]]*(#|$)' "$MUST_FILE" | sed 's/[[:space:]].*//' >> "$LIST_FILE"
    echo "must-list source: $MUST_FILE (override)" >> "$WORK/list-note.txt"
else
    printf '%s\n' "${MUST72[@]}" >> "$LIST_FILE"
    echo "must-list source: embedded DEPENDENCIES.md Table 2.1 (72 MUST)" >> "$WORK/list-note.txt"
fi
printf 'table2:%s\n' "${TABLE2_MUST[@]}" >> "$WORK/table2.txt"

# --- Fetch repo DBs ----------------------------------------------------------
# Both schemes: ALARM's own mirrorlist has historically been http:// (the
# https endpoints sit behind Cloudflare and have been observed returning
# origin errors from some networks). Every attempted URL lands in the
# manifest fetch log, so a dead scheme shows up there, not as fake FOUNDs.
MIRRORS="${ALARM_MIRRORS:-https://mirror.archlinuxarm.org/armv8 http://mirror.archlinuxarm.org/armv8 https://eu.mirror.archlinuxarm.org/armv8 http://eu.mirror.archlinuxarm.org/armv8}"
REPOS=(core extra alarm)
FETCH_LOG="$WORK/fetch.log"
: > "$FETCH_LOG"
fetched=0
for repo in "${REPOS[@]}"; do
    ok=""
    for base in $MIRRORS; do
        url="${base%/}/${repo}.db.tar.gz"
        if curl -fsSL --max-time 120 -o "$WORK/${repo}.db.tar.gz" "$url" 2>/dev/null \
           && tar -tzf "$WORK/${repo}.db.tar.gz" >/dev/null 2>&1; then
            echo "FETCHED ${repo} from ${url} ($(wc -c < "$WORK/${repo}.db.tar.gz") bytes)" >> "$FETCH_LOG"
            ok=1; fetched=$((fetched + 1)); break
        else
            echo "FAILED  ${repo} from ${url}" >> "$FETCH_LOG"
        fi
    done
    [ -n "$ok" ] || echo "WARNING: repo ${repo}: no mirror returned a readable DB" >&2
done

# --- Parse + compare (python3: stdlib tarfile only) --------------------------
python3 - "$WORK" "$LIST_FILE" "$WORK/table2.txt" "$FETCH_LOG" "$OUT" "$fetched" <<'PYEOF'
import sys, tarfile
from pathlib import Path

work, list_file, table2_file, fetch_log, out_path = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]), Path(sys.argv[4]), sys.argv[5]
fetched = int(sys.argv[6])

# name -> (repo, version, arch)
found = {}
for repo in ("core", "extra", "alarm"):
    db = work / f"{repo}.db.tar.gz"
    if not db.exists():
        continue
    try:
        tf = tarfile.open(db, "r:gz")
    except tarfile.TarError as exc:
        print(f"warning: unreadable DB {db}: {exc}", file=sys.stderr)
        continue
    for member in tf.getmembers():
        if not member.name.endswith("/desc") or not member.isfile():
            continue
        fields, current = {}, None
        for line in tf.extractfile(member).read().decode("utf-8", "replace").splitlines():
            if line.startswith("%") and line.endswith("%"):
                current = line.strip("%")
            elif current:
                fields[current] = line.strip()
                current = None
        name = fields.get("NAME")
        if name and name not in found:
            found[name] = (repo, fields.get("VERSION", "?"), fields.get("ARCH", "?"))

def section(title, names, names_with_prefix_table2=False):
    lines, counts = [], {"FOUND": 0, "MISSING": 0, "UNKNOWN": 0}
    for raw in names:
        pkg = raw.split(":", 1)[1] if (names_with_prefix_table2 and raw.startswith("table2:")) else raw
        if fetched == 0:
            verdict, detail = "UNKNOWN", "no ALARM repo DB fetched (see header)"
        elif pkg in found:
            repo, ver, arch = found[pkg]
            verdict, detail = "FOUND", f"repo={repo} version={ver} arch={arch}"
        else:
            verdict, detail = "MISSING", "not in queried armv8 DBs (core,extra,alarm) -> cross-build candidate or DEFER"
        counts[verdict] += 1
        lines.append(f"{verdict}\t{pkg}\t{detail}")
    return [f"## {title}"] + lines + [f"## {title} summary: FOUND={counts['FOUND']} MISSING={counts['MISSING']} UNKNOWN={counts['UNKNOWN']}"], counts

must = [l.strip() for l in list_file.read_text().splitlines() if l.strip()]
table2 = [l.strip() for l in table2_file.read_text().splitlines() if l.strip()]
s1, c1 = section("Table 2.1 MUST (want list)", must)
s2, c2 = section("Table 2 PDOF-added MUST/base (dbus-broker/dbus both queried; either FOUND satisfies the row)", table2, True)

header = [
    "# PDOF cross-build manifest -- ALARM armv8 repo query",
    "# Generated by .github/scripts/cross-build.sh; MISSING rows are candidates for",
    "# pinned cross-builds (source + sha256) -- nothing here claims a package builds.",
    f"# repos fetched: {fetched}/3 (core, extra, alarm)",
    "# --- fetch log ---",
] + Path(fetch_log).read_text().splitlines() + [
    "# --- want-list provenance ---",
] + (work / "list-note.txt").read_text().splitlines() + [
    f"# packages parsed from DBs: {len(found)}",
    "",
]
Path(out_path).write_text("\n".join(header + s1 + [""] + s2 + [""]))
print(f"wrote {out_path}: MUST FOUND={c1['FOUND']} MISSING={c1['MISSING']} UNKNOWN={c1['UNKNOWN']}; "
      f"Table2 FOUND={c2['FOUND']} MISSING={c2['MISSING']} UNKNOWN={c2['UNKNOWN']}")
sys.exit(0 if fetched > 0 else 1)
PYEOF
rc=$?

if [ $rc -ne 0 ]; then
    echo "::error title=ALARM query failed::no ALARM repo DB could be fetched; every package is UNKNOWN in $OUT" >&2
    exit 1
fi

missing="$(grep -c '^MISSING' "$OUT" || true)"
if [ "$missing" != "0" ]; then
    echo "::warning title=ALARM query misses::${missing} package(s) not in queried ALARM armv8 DBs -- see $OUT (cross-build candidates)"
    grep '^MISSING' "$OUT" || true
fi
if [ "$STRICT" = 1 ] && [ "$missing" != "0" ]; then
    echo "error: --strict and ${missing} MISSING package(s)" >&2
    exit 1
fi
echo "manifest: $OUT"
exit 0
