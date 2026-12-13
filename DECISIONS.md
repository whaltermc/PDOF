# PDOF — Decisions

Phase 0 decision record. Each decision lists context, choice, alternatives
considered, consequence, and revert path. Decisions describe *intent*;
nothing here has been built or tested yet (Phase 0 = documents only, D8).
Items that Phase 0 research could not verify from the sources are marked
**VERIFY** and become Phase 1–4 checks, not assumptions.

Sources verified in Phase 0 (paths relative to the research checkouts):
Podroid at `/tmp/kilo2/podroid` (HEAD `7f2fa7b`), dotfiles at
`/tmp/kilo2/ii-p3drovfx`, and `/artifacts/report.txt` (treated as a
hypothesis — several of its ALARM-availability guesses are unverified and
are not repeated as fact anywhere in PDOF docs).

Licenses & credits for this document's subject matter are in D2 and the
footer.

---

## D1 — QEMU: remove the QEMU *guest* engine, keep the QEMU *binary* as UML's network router in v1

**Context.** Podroid has three execution backends (AVF, QEMU guest, UML).
The UML backend is not network-independent: `UmlCommandBuilder.kt` launches

```
libpodroid-launcher.so libpodroid-uml.so libqemu-system-aarch64.so <workDir> -- \
  libuml-4k.so|libuml-16k.so mem=… ncpus=… seccomp=on initrd=initrd.img \
  ubd0=storage.img ubd1r=alpine-rootfs.squashfs podroid.backend=uml \
  podroid.tty=ttyS0 podroid.x11.dpi=… hostfs=…
```

with env `LD_LIBRARY_PATH=<nativeLibDir>:<filesDir>`,
`TMPDIR=<filesDir>/uml-tmp`, `PODROID_UML_STUB`, `PODROID_UML_QEMU_ARGS`.
The supervisor (`podroid-uml.c`, 731 lines at the pin) spawns QEMU as a **guest-less
SLIRP router** (`-M none` class configuration: a `user` netdev joined by
hubports to a `dgram` netdev on an fd, plus a QMP socket at
`<workDir>/qmp.sock`), appends `stub_exe=`, `vec0:transport=fd,fd=…`,
`con0=fd:…,fd:…`, `ssl0/1/2=fd:…`, `umid=podroid` to the kernel argv, and creates
`serial.sock`/`terminal.sock`/`ctrl.sock`/`host.sock`/`qmp.sock` in the
workdir. Deleting "QEMU" naively therefore deletes UML networking, the
probe's DNS check, and hostfwd port rules with it. Verified keep-list
dependencies on QEMU-engine code: `QemuEngine.inlineLaunchRules` (the
command builder's doc states rules "must already be narrowed to
`QemuEngine.inlineLaunchRules`" because the router is QEMU's SLIRP),
`QmpClient`, `QemuBootMonitor` (generic serial monitor, used by
`UmlProbe.kt`), `TerminalBridge` + `libpodroid-bridge.so`,
`libpodroid-launcher.so`, and `StorageImage`.

**Choice.**
1. Delete the QEMU **guest** engine (`QemuEngine` guest launch path) and
   the entire AVF backend (`engine/avf/**`, incl. `MANAGE_VIRTUAL_MACHINE` /
   `USE_CUSTOM_VIRTUAL_MACHINE` manifest permissions and the
   `virtualization_framework` feature) in Phase 1.
2. **Keep the QEMU binary in v1 solely as the `-M none` SLIRP router** for
   UML, exactly as Podroid's supervisor drives it today (QEMU 11.1.2 pin
   from `gradle.properties: podroidQemuVersion=11.1.2`, verified).
3. Before deleting `QemuEngine.kt`, move the pieces UML needs into a
   router/shared home: `inlineLaunchRules` → shared port-forward module,
   `QmpClient`/`QemuBootMonitor`/`TerminalBridge`/`StorageImage` stay
   (renamed only if Phase 1 grep shows name-only usage). Phase 1 acceptance
   includes a grep proving no remaining caller needs the guest path.

**Alternatives considered.**
- *Loopback-only UML (no router at all):* simplest deletion, but the guest
  loses DNS/HTTP/pacman — fatal for an Arch rootfs that expects to install
  and update packages, and breaks the existing probe (`UmlProbe` checks DNS
  through the router). Rejected for v1; remains the fallback if the router
  proves unusable.
- *Replace router immediately with a standalone libslirp process:* correct
  long-term (libslirp is BSD-3, QEMU is GPL-2.0-or-later and ~large), but it
  is new C code (fd-vector transport, hubport semantics, hostfwd, QMP
  replacement) on the critical path before anything boots. Deferred, not
  dropped — see Consequence.

**Consequence.** v1 APK still carries `libqemu-system-aarch64.so` (and
`libslirp.so` if the build splits it) in `jniLibs/arm64-v8a`, used only via
the supervisor's router argv. This is a documented deviation from "no
QEMU": PDOF's claim is "no QEMU *guest*", not "no QEMU binary". Follow-up
issue (post-v1, file it in Phase 1): replace the router with a standalone
libslirp helper process so QEMU leaves the APK entirely; until then the
QEMU build in CI must keep producing the router + bridge + launcher
artifacts and pass `build-all.sh`'s 16 KB alignment check.

**Revert path.** If the router cannot be kept (e.g. supervisor/QMP drift),
restore `QemuEngine.kt` guest path from the pinned Podroid commit (D2) and
fall back to loopback-only UML while libslirp-router work is pulled forward.
The deletion is a single Phase 1 commit series on a branch; reverting it
does not affect rootfs/kernel work.

---

## D2 — Fork Podroid at `7f2fa7b`; keep namespace, change `applicationId`; GPL-2.0-or-later derived code

**Context.** Podroid HEAD in the research checkout is
`7f2fa7bbb66ffc23c1b77add95b19f4ab892d295` ("fix(x11): keep the drawn
cursor in sync…", verified via `git log`). Its identity is split:
`namespace = "com.excp.podroid"` and `applicationId = "com.excp.podroid"`
(`app/build.gradle.kts`), `rootProject.name = "Podroid"`
(`settings.gradle.kts`), manifest authorities derived from
`${applicationId}`. A package rename touches every Kotlin file, manifest
component, FileProvider/control authorities, and the vendored
`:terminal-emulator`/`:terminal-view` modules' assumptions.

**Choice.**
1. Fork from pinned commit **`7f2fa7b`** (full SHA above). Record the pin in
   the repo (this file) and never float on Podroid `main`.
2. **Keep `namespace = "com.excp.podroid"` initially** — it is an internal
   build identifier, attribution is required anyway, and renaming is a
   mechanical refactor with zero user benefit in v1. Revisit only after v1
   boots (separate refactor decision).
3. **New `applicationId = "com.pdof.uml"`** — justification: (a) it must
   differ from Podroid's so PDOF and Podroid APKs install side-by-side for
   comparison/regression testing; (b) reverse-DNS `com.pdof` is PDOF's own
   identity, not Podroid's; (c) the `.uml` suffix is honest — UML is the
   only backend in v1 (D1) — and leaves room for a future `.app` reset if
   the identity ever needs to outlive the backend. Debug builds keep the
   existing `.debug` suffix behaviour.
4. Signing: PDOF must not be signed with Podroid's release key (which we do
   not and must not hold). Phase 1 creates PDOF's own keystore handling in
   CI secrets; local debug signing only until then.
5. **Licensing:** Podroid-derived code stays **GPL-2.0-or-later** (Podroid's
   `LICENSE` is GPLv2 text; manifest headers say "version 2 … or (at your
   option) any later version" — verified). Keep Podroid's `LICENSE` and
   `CREDITS.md` in the tree, extended with a PDOF section crediting the
   dotfiles fork. The dotfiles are GPL-3.0 (their `LICENSE`, plus
   `licenses/MIT.txt` / `licenses/LGPL-3.0.txt` for third-party bits).
   Because GPL-2.0-or-later code may be combined into a GPL-3.0 work (but
   GPL-3.0 code may not be relicensed down), the *combined distributed
   work* will effectively carry GPL-3.0-or-later obligations while
   Podroid-derived files keep their GPL-2.0-or-later headers — do not
   rewrite those headers to "GPL-3 only". This is an engineering note, not
   legal advice; **VERIFY** with counsel before any non-sideload
   distribution.

**Alternatives considered.** Renaming the namespace immediately (rejected:
large diff, breaks cherry-picking upstream fixes during the fork-stabilisation
period; can be done later mechanically); `applicationId = com.pdof.app`
(rejected: claims a permanence/identity PDOF has not earned yet and hides
the UML-only scope of v1); staying on Podroid's applicationId (rejected:
cannot coexist/compare, and would silently upgrade Podroid installs).

**Consequence.** Phase 1 diff is small (applicationId, label, authorities
follow automatically via `${applicationId}` — grep-confirm every hard-coded
`com.excp.podroid` authority/action string, e.g. `START_VM` intent actions).
Upstream Podroid fixes can still be cherry-picked while the namespace matches.

**Revert path.** applicationId is a one-line Gradle change; changing it
later strands existing installs (new identity = new app), so decide before
first public APK. Namespace rename, if ever done, is a dedicated refactor
phase with a full-tree grep acceptance check.

---

## D3 — Guest rootfs: Arch Linux ARM + systemd (replacing Podroid's Alpine + OpenRC)

**Context.** Podroid's guest contract (verified in
`build-rootfs/Dockerfile.rootfs`, `init-podroid`, CREDITS.md): Alpine
**3.24.2** aarch64 minirootfs, OpenRC/BusyBox init (no systemd),
`mksquashfs` zstd-19, initramfs `init-podroid` mounting ext4 `ubd0` rw +
squashfs `ubd1r` ro as a plain overlay (upper/work on the persistent disk)
then `switch_root /sbin/init`; guest packages include `tigervnc` and
`pulseaudio`. The dotfiles, by contrast, assume Arch with `pacman`/`yay`,
systemd user services (`hyprland-session.target`, `systemctl --user
import-environment …` in `dots/.config/hypr/hyprland/execs.lua`), PipeWire,
and ALARM/AUR packaging. Porting the dotfiles onto Alpine/OpenRC would mean
rewriting their installers, service assumptions, and package names — i.e.
not using the dotfiles.

**Choice.** PDOF guest rootfs is **Arch Linux ARM (ALARM) aarch64 +
systemd**, built in CI (Phase 3) from an ALARM base tarball + the MUST set
in [DEPENDENCIES.md](DEPENDENCIES.md), sqashed with zstd (kernel frags
already require `CONFIG_SQUASHFS_ZSTD=y` — verified in
`build-uml/kernel/podroid-parity.config`), and booted by a PDOF
initramfs that keeps Podroid's overlay contract (`ubd0` ext4 upper,
`ubd1r` squashfs lower, `switch_root`) but execs systemd as PID 1.
The initramfs probe mode (`podroid.probe=1`, `PODROID-PROBE PASS/FAIL`,
60 s host timeout in `UmlProbe.kt`) is preserved/renamed deliberately, not
accidentally (Phase 3).

**Risks (owned, tested in Phase 3 — not assumed away).**
- systemd under UML: needs tmpfs/proc/sysfs/devtmpfs mounts, cgroups-v2
  unified hierarchy, `/dev/ptmx`, a working dbus + logind seat path, and
  device/uevent tolerance on a machine with almost no hardware. Any of
  these can fail where OpenRC/BusyBox succeeded. **VERIFY** each in the
  Phase 3 boot log; boot-time budget is an acceptance criterion (PLAN.md).
- ALARM base tarball churn (rolling release): the rootfs build must pin
  the exact tarball + sha256 it consumed and publish them, or "same"
  rootfs builds will drift silently.
- In-guest `pacman` will happily pull x86_64 packages if the guest
  mirrorlist ever points at Arch (x86) repos; the rootfs script must assert
  aarch64-only repos (DEPENDENCIES.md Table 2).
- Size: ALARM + Hyprland + Qt6 + Quickshell will be far larger than
  Alpine+Podman was. Actual squashfs size is a Phase 3 measurement (**VERIFY**,
  not estimated here); D6's downloadable-asset choice exists because of it.

**Alternatives considered.** Keep Alpine/OpenRC and port dotfiles'
*configs* only (rejected: installers, `execs.lua`'s systemd calls, portal
and PipeWire service assumptions all have to be rewritten and maintained
forever — the fork stops being the dotfiles). Arch without systemd
(dinit/OpenRC on Arch — rejected: doubles the init-system porting surface
for no v1 benefit; the dotfiles already carry a dinit service-package path
in `install-deps.sh`, noted as a fallback if systemd-under-UML fails).

**Consequence.** Phase 3 owns a new initramfs init (adapted from
`init-podroid`: same device probe/`podroid.probe=1` disk-safety guard —
never probe against the persistent disk — different PID 1) and a new
rootfs builder; Podroid's `build-rootfs/` and the Alpine guest `/etc/init.d/podroid-*`
services are *not* deleted in Phase 1, only orphaned, so the Alpine path
remains the D3 revert.

**Revert path.** If systemd will not reach multi-user under UML after the
PLAN.md fix-loop budget (3 approaches → BLOCKERS.md), fall back to (a) Arch
+ dinit, then (b) Alpine rootfs with a reduced config-only dotfiles port.
Kernel (D5) work is init-agnostic and survives any of these.

---

## D4 — Display: wayvnc in guest + Podroid's RFB client extended with authentication (per-boot password)

**Context.** Podroid's display path is hand-written: guest `Xvnc :0`
(1280×720, depth 24, `rfbport 5900`, started by the guest `podroid-x11`
init script), Android `x11/VncClient.kt` speaking RFB 3.8 with
**SecurityType None only** (verified: it throws `"server has no None auth"`
when None is not offered; encodings Raw/CopyRect, ZRLE debug-only,
ExtendedDesktopSize `-308`, cursor), `X11SurfaceRenderer` (SurfaceView,
dirty-rect canvas), `X11Screen`/`X11ViewModel`/`X11PointerInput`, and
`AudioStreamer` (PulseAudio simple-protocol-TCP on **4713**; display port
**5900**). PDOF's guest is Wayland (Hyprland), so Xvnc cannot be reused:
Wayland needs a `wlr-screencopy`-based VNC server — **wayvnc** — exporting
the Hyprland output, with pointer/keyboard injection back into the
compositor (the hardest sub-problem; see PLAN.md Phase 4 risks).

Keeping `SecurityType None` is not acceptable once PDOF hostfwd rules can
bind non-loopback (Podroid's `inlineLaunchRules` binds `0.0.0.0` unless a
rule is loopback-only): anyone on the LAN could view/inject the desktop.

**Choice.**
1. Guest: **wayvnc** serving the Hyprland output (screencopy), password
   protected. Exact wayvnc auth capabilities in the build we ship
   (**VERIFY** in Phase 4: VeNCrypt/TLS submethods vs classic VNC-auth vs
   key-file; do not assume a flag exists).
2. Android: extend `VncClient.kt` from None-only to support, in order:
   **VeNCrypt (TLS) if wayvnc offers it**, else classic VNC authentication
   (challenge-response) as the floor. `None` is removed as an accepted
   security type for the PDOF display connection (keep the code path only
   behind a debug build flag, if at all). Encodings/resize handling already
   in the client (Raw/CopyRect/ExtendedDesktopSize/cursor; ZRLE stays
   debug-only until measured) are reused unchanged.
3. Password lifecycle: generated **per boot** by the Android service
   (`SecureRandom`, ≥16 chars from an unambiguous alphabet) in
   `PodroidService`/UML launch preparation; passed to the guest **only**
   via kernel cmdline `podroid.vnc.password=…` (guest init reads
   `/proc/cmdline`, hands it to wayvnc via env/config on tmpfs with mode
   0600 — exact mechanism **VERIFY** against the shipped wayvnc version)
   and held in Android memory for the RFB handshake. It is **never
   logged**: Phase 4 must audit/redact every argv/echo log site (note
   `UmlProbe.kt` currently `Log.d`s the full launch argv — that pattern
   must not survive for the real boot path), never written to DataStore/
   diagnostics exports, and rotates every boot so a cmdline leak
   (`/proc/cmdline` is guest-root-visible and the supervisor argv is
   same-uid-visible on the host) has a one-boot lifetime.
4. Defence in depth: PDOF's display (5900) and audio (4713) hostfwd rules
   are forced `loopbackOnly` in v1 regardless of password support.

**Alternatives considered.** Reuse Xvnc + XWayland-rootful (rejected:
double server, X11-rootless input/screencopy semantics wrong for Hyprland,
and wayvnc is the native Wayland path). Replace RFB with a custom
framebuffer pipe over the supervisor sockets (rejected for v1: discards a
working client/renderer/input stack; reconsider only if wayvnc+screencopy
fails under VKMS — PLAN.md fix-loop).

**Consequence.** Phase 4 owns: wayvnc packaging (Table 2, upstream source
build), guest systemd unit/template, RFB auth in `VncClient.kt`, password
plumbing through `UmlCommandBuilder` (new cmdline token, redacted logging),
and the pointer/keyboard injection answer (uinput/ydotool vs
virtual-pointer protocol — **VERIFY** which Hyprland+wayvnc combination
actually accepts injected events; this is the phase's main risk).

**Revert path.** If wayvnc cannot screencopy the chosen Hyprland backend,
fallback order is: (a) headless output + wayvnc (D5 fallback), (b) guest
`grim`/`wf-recorder` pull-model over ssh — no, (b) is not a display;
real revert = Xvnc-on-XWayland-rootful session *instead of* Hyprland for
the desktop surface, keeping Hyprland/Quickshell work for a later milestone.

---

## D5 — DRM under UML: try VKMS+VGEM built-in; fallback to headless+software rendering

**Context.** The current UML kernel frags
(`build-uml/kernel/podroid-parity.config`, `podroid-uml-extra.config`,
`netfilter.config`, `page4k/16k.config` — all verified Phase 0) contain
**no** `CONFIG_DRM`, VKMS, VGEM, INPUT/UINPUT, SOUND, or DEVTMPFS lines:
DRM/input/sound were QEMU-guest concerns (and even there
`podroid_kernel.config` has `# CONFIG_DRM is not set`, `CONFIG_INPUT=y`,
`CONFIG_SOUND=y` — verified). `build-uml/critical-options.txt` (verified)
requires 12 options `=y` in every variant (UML_NET_VECTOR, BLK_DEV_UBD,
SQUASHFS_ZSTD/XATTR, OVERLAY_FS, EXT4_FS_SECURITY, HOSTFS, CGROUPS,
NETFILTER_XT_MATCH_COMMENT, NFT_COMPAT, CONFIGFS_FS, SECCOMP) plus the
per-variant page-size option, and `build-uml.sh` fails the build on any
silent Kconfig demotion. Hyprland (aquamarine/wlroots lineage) wants a DRM
device, a GBM/EGL allocator path (VGEM provides `/dev/dri/renderD*`-style
GEM shmem), and libinput devices — none of which exist under UML today.

**Choice.**
1. Add a PDOF fragment (e.g. `build-uml/kernel/pdof-drm.config`, name is
   Phase 2's to finalise) with built-ins (**`=y`, not `=m`** — the initramfs
   ships no module tree):
   `CONFIG_DRM=y`, `CONFIG_DRM_VKMS=y`, `CONFIG_DRM_VGEM=y`, and — only if
   Phase 4 proves it necessary for input injection — `CONFIG_INPUT_UINPUT=y`.
   Add each enabled option to `critical-options.txt` in the same commit so
   a demotion fails CI loudly.
   **Amendment (post-Phase-0 DRM research):** `CONFIG_DRM` depends on
   `HAS_DMA`, and arm64 UML selects `NO_DMA` unless DMA emulation is on —
   the fragment must therefore also set `CONFIG_UML_DMA_EMULATION=y` or
   VKMS/VGEM are silently unselectable. The same research (Aquamarine/
   Hyprland source) shows Hyprland with *zero* DRM nodes cannot start
   (its GBM allocator requires a DRM fd; only the NULL backend excepts),
   so a pure-headless Hyprland fallback does not exist. Ordering amended:
   prove the display pipeline first on **sway + `WLR_BACKENDS=headless` +
   `WLR_RENDERER=pixman`** (upstream wlroots SHM path, no DRM needed;
   Quickshell layer-shell surfaces are compositor-agnostic, its
   `Quickshell.Hyprland` widgets are not — see PLAN Phase 4), and run the
   VKMS/VGEM Hyprland attempt as a gated experiment behind the
   `/dev/dri/card0`+`renderD128` enumeration and llvmpipe/GBM smoke gates.
2. CI smoke criterion (Phase 2/4): boot the probe initrd on the new kernel
   and assert from the guest log that `/dev/dri/card*`/`renderD*` exist and
   Hyprland can open the VKMS output headlessly enough to answer
   `hyprctl` — exact commands **VERIFY** in Phase 4. Audio needs no sound
   card: PipeWire's dummy/null path (**VERIFY** wireplumber profile under
   UML; `AudioStreamer`'s Pulse-TCP contract on 4713 is preserved host-side).
3. Documented fallback if VKMS/VGEM does not work under UML (e.g. page-flip/
   atomic ioctl gaps in the arm64 UML port): Hyprland on its **headless
   backend + software (pixman/llvmpipe) rendering** + wayvnc screencopy
   (D4). Exact env/flags (aquamarine backend selection, `LIBGL_ALWAYS_SOFTWARE`,
   renderer choice) are **VERIFY** in Phase 4 — they are version-specific
   and are not guessed here.

**Anticipated broken features in the fallback (document, don't discover).**
Based on the verified dotfiles config (`hyprland/general.lua`: blur
`size=10, passes=3, special=true`, shadow `range=20`, rounding, tearing,
`dim_inactive`; `env.lua`: `QT_QPA_PLATFORM=wayland;xcb`): GPU blur/shadow
passes, tearing/`immediate` window rules, `hyprsunset` (DRM CTM — needs
real CRTC), hardware-video overlays, and any Quickshell module assuming a
DRM-backed output (screen-share portal capture, `hyprpicker` sampling a
hardware buffer) are expected-degraded or broken on pixman. Animations and
Quickshell's QtQuick scene graph become CPU-bound (the shell's
`QSG_NO_DEPTH_BUFFER`/`QSG_RENDER_LOOP` behaviour must be re-measured, not
assumed). Input gestures (4-finger/3-finger in `hyprland/gestures.lua`)
need libinput touchpad devices that UML does not virtualise — touchpad
gestures are **not** expected to work via the guest compositor in v1; the
Android touch/keyboard path (D4) is the v1 input story. (`kb_layout=us`,
`natural_scroll`, `clickfinger_behavior` in `general.lua` are retained in
config; they govern guest-local keyboards if any ever appear.)

**Alternatives considered.** Framebuffer-only (`CONFIG_FB` + fbdev backend):
Hyprland/aquamarine has no maintained fbdev path comparable to DRM-kms —
rejected. Skip Hyprland, run Quickshell on a bare wlroots/Xvnc surface
(rejected for v1: the dotfiles *are* Hyprland+Quickshell; a bare-shell
milestone is the D4 revert, not the mainline).

**Consequence.** Kernel frag + critical-options changes land in Phase 2,
before the rootfs exists, so Phase 4's display work tests a kernel already
known to expose (or honestly lack) DRM. Every kernel change must keep both
page variants green (4K/16K frags) and the probe PASS.

**Revert path.** Drop `pdof-drm.config` + its critical-options lines
(single commit revert) and run the D5 fallback config; the probe and
non-display guest milestones are unaffected.

---

## D6 — Packaging: executables as `lib*.so` in `jniLibs`, kernel+initrd in APK, rootfs as downloadable checksummed asset

**Context (verified Podroid pattern).** QEMU/UML binaries are ELF
executables packaged as `lib*.so` under `jniLibs/arm64-v8a` with
`jniLibs.useLegacyPackaging = true` (`app/build.gradle.kts`) and
`extractNativeLibs="true"` (manifest), launched from `nativeLibraryDir` via
`ProcessBuilder` (`UmlCommandBuilder` argv above) so Android's linker-name
rules are satisfied (`supervisor`/`launcher` are static, 16 KB-aligned —
`build-all.sh: verify_16kb_align`). Podroid assets (`vmlinuz-virt`,
`initrd.img`, `alpine-rootfs.squashfs`, QEMU roms/keymaps) are extracted to
`filesDir` on first run gated by a `.assets_stamp = lastUpdateTime` file.
Podroid has **no** OkHttp dependency (verified: absent from
`libs.versions.toml`/`app/build.gradle.kts`; `UpdateRepository.kt` uses
`HttpURLConnection`).

**Choice.**
1. Keep the Podroid packaging pattern unchanged in v1: all executables
   (launcher, supervisor, UML kernels+stubs, QEMU router, bridge,
   `libtermux.so`) as `lib*.so` in `jniLibs/arm64-v8a`,
   `useLegacyPackaging=true`, `extractNativeLibs=true`, executed from
   `nativeLibraryDir`. No APK-side `exec` from app data dir, no `dlopen`
   tricks.
2. **In-APK assets:** UML kernels are jniLibs (above); `initrd.img` ships
   as an APK asset → `filesDir` via the existing stamp mechanism.
3. **Downloadable asset:** the Arch rootfs squashfs ships as a versioned
   release asset (size measured Phase 3 — **VERIFY**, expected far larger
   than Alpine's), downloaded resumably (`Range` requests + `.part` file
   + rename) to `filesDir`, verified against a **pinned SHA-256** (bundled
   in the APK for the rootfs version it expects, or fetched with the asset
   manifest and compared to a value signed/pinned by the release — final
   mechanism **VERIFY** in Phase 5; an unverified squashfs is never mounted
   as `ubd1r`). Implementation: `HttpURLConnection` Range first (no new
   dependency — DEPENDENCIES.md Table 3); add OkHttp only if Phase 5 proves
   resume/checksum handling materially simpler with it.
4. Kernel+initrd stay in-APK because they are small, version-locked to the
   supervisor/router ABI, and needed for the first-launch probe (D7)
   before any download is trustworthy.

**Alternatives considered.** Everything-in-APK (rejected: APK store/direct
download size + update granularity for a rolling ALARM rootfs; also makes
every rootfs fix an APK release). Everything-downloadable including kernel
(rejected: probe-before-download chicken-and-egg, and kernel/supervisor
ABI skew risk). Split APKs/AAB dynamic delivery (rejected for sideloaded
v1: no Play dependency, added build complexity).

**Consequence / size tradeoff.** v1 APK carries QEMU-router + 2×UML
kernels+stubs (size measured Phase 1/2 CI — **VERIFY**) but not the rootfs;
first-run UX needs a download+verify step in the setup flow (`NavGraph`
setup route, inherited) with honest progress/error states. Corrupt or
partial downloads must be resumable/retryable without wiping `storage.img`.

**Revert path.** If downloadable-rootfs UX fails acceptance, Phase 5 can
flip the same squashfs into assets (Podroid's original path) behind the
same checksum gate — a build/asset-placement change, not an architecture
change.

---

## D7 — First-launch host check: name the exact failing feature, then let the UML probe be the verdict

**Context.** Podroid already has the right shape: `UmlProbe` (60 s timeout,
isolated workdir `filesDir/uml-probe`, scratch disk, no persistent disk
attached — `init-podroid` *refuses* probe mode if a second ubd exists),
verdicts (`PODROID-PROBE: PASS/FAIL <step>`) persisted via
`UmlProbeStore`/`UmlFailurePolicy` in DataStore keyed by
fingerprint+versionCode+kernelId, page size via
`Os.sysconf(_SC_PAGESIZE)` (4096→`libuml-4k.so`, 16384→`libuml-16k.so`,
else unsupported). What Podroid does not surface is a *pre-flight* explaining
*which host feature* will fail before a 60 s probe boot is spent.

**Choice.** A `HostCheck` step runs on first launch (setup route) and on
demand from diagnostics, reporting each feature as pass/fail/unknown with
the exact feature named in UI + diagnostics export:
1. **Page size** — `Os.sysconf(_SC_PAGESIZE)`; 4096/16384 pass, anything
   else fails with "unsupported page size N (no UML kernel build)".
2. **Host kernel** — `Os.uname().release` recorded verbatim in diagnostics;
   a minimum-version gate is added only if Phase 2/4 finds a real floor
   (**VERIFY** — do not invent one in Phase 0).
3. **ptrace** — a real `PTRACE_TRACEME` child test. Kotlin cannot ptrace
   unaided; implement via the existing native build (small JNI/helper in the
   launcher/bridge family — Phase 5, **VERIFY** least-invasive home) or, if
   that proves impractical, report `unknown` and let the probe verdict
   stand. Never fake a pass.
4. **seccomp** — read `Seccomp:` from `/proc/self/status` (and
   `prctl(PR_GET_SECCOMP)` if the native helper exists): 0=none, 1=strict,
   2=filter. Android apps normally run under filter mode — this is
   *reported*, not a failure. Strict mode (1) would be a failure.
5. **memfd_create** — host-side syscall test if callable from the native
   helper (**VERIFY** API surface); regardless, the guest probe remains the
   definitive memfd test because the UML kernel's physmem goes through
   `memfd_create("uml-physmem")` (`build-uml/kernel/memfd-physmem.patch`,
   verified present) — a host that blocks memfd fails probe at boot with a
   named step, and `UmlFailurePolicy` messaging must say "memfd" in words.
6. **Library presence + assets** — the five jniLibs files for the detected
   page size + `initrd.img`, mirroring `UmlProbe`'s existing missing-file
   reasons.
The existing probe (60 s, `PODROID-PROBE PASS/FAIL`, DataStore-keyed) then
runs as the authoritative guest-level check; `HostCheck` explains, the
probe decides. All results are exportable in the diagnostics bundle with
no secrets (D4 passwords excluded by construction).

**Alternatives considered.** Probe-only (status quo: rejected — a bare
"FAIL net/fork" from a 60 s boot teaches the user nothing, and first-launch
host incompatibility is the #1 support swamp for UML-on-Android).
Block-on-check (rejected: checks 3/5 may be unverifiable from Kotlin;
unknown must degrade to probe, not to a dead-end).

**Consequence.** Phase 5 adds `HostCheck` + setup-route UI + diagnostics
fields; native-helper scope is the phase's main unknown. Failure-policy
copy (D9 battery/phantom guidance included) is generated from these named
features, not generic "incompatible device".

**Revert path.** `HostCheck` is additive: hiding it restores probe-only
behaviour with no boot-path changes.

---

## D8 — CI-first builds: this sandbox writes sources; GitHub Actions builds everything

**Context.** The Phase 0 sandbox has no Java/Android toolchain (and, as a
concrete Phase 0 observation, not even `python3` — the first attempt to
count PKGBUILD deps with Python failed with `python3: command not found`;
Node was used instead). Podroid's own builds are Docker/CI-shaped already
(`build-all.sh` orchestrates Docker kernel/rootfs/QEMU/UML builds + Gradle;
`Dockerfile.uml` is `debian:trixie` + NDK r29). Kernel, rootfs, and APK
builds are all far beyond sandbox resources regardless of toolchain presence.

**Choice.** All builds run in **GitHub Actions**:
- UML kernel jobs from `build-uml/Dockerfile.uml` (+ PDOF frags, D5),
  aarch64-capable runners where the harness requires arm64 (exact runner
  labels **VERIFY** when the workflow is written; Linux arm64 hosted runners
  or qemu-user/binfmt cross — pick by CI evidence, not preference).
- ALARM rootfs job (Phase 3) producing squashfs + sha256 + package manifest.
- APK job: `./gradlew` (wrapper 9.3.1, AGP 9.1.0) + `verify_16kb_align`
  over every `lib*.so` + unit tests (`app/src/test`).
- Cross-build list for AUR/source packages from DEPENDENCIES.md MUST rows
  that ALARM does not provide as arm64 binaries (quickshell ii-git,
  matugen, wayvnc, git/−bin fonts/themes) — each pinned (commit/tarball+sha256),
  upstream's `sha256sums=('SKIP')` habits (bibata, microtex PKGBUILDs) are
  *not* inherited.
The sandbox role is: write/edit sources, scripts, workflows, and docs;
run only source-level checks that need no toolchain (grep-based acceptance,
markdown lint if available). **No Phase 0–6 document or commit message may
claim a build, boot, or test happened unless a CI run or a named device
test is linked.**

**Alternatives considered.** Developer-laptop builds as primary (rejected
as *requirement*: unreproducible, and this environment cannot judge them);
container builds run inside this sandbox (rejected: no compilers/images
available and oversized for the sandbox).

**Consequence.** Honest testing limits, stated wherever relevant: CI can
prove "compiles, aligned, config-frags applied, rootfs assembled,
unit-tested" — it cannot prove "boots on your phone". Phase acceptance
criteria (PLAN.md) therefore separate CI-verifiable gates from
device-verifiable gates explicitly, and device gates name who/what ran them
(or stay marked unverified).

**Revert path.** None needed — CI-first is a process choice; a working
local Docker build later is a bonus, not a migration (same scripts).

---

## D9 — Android 12+ phantom-process / freezer survival: FGS + battery exemption + wake lock, documented

**Context.** Android 12 (API 31) added phantom-process oversight: child
processes of cached apps can be killed (`ActivityManager` phantom proctor —
process-count/CPU-time budgets, `*APP_PROCESS_LIMIT*`-style kills visible as
silent child deaths). PDOF's entire guest is a child-process tree
(launcher → supervisor → QEMU router + UML kernel, `UmlProcessTree.kt`
exists in Podroid precisely because these processes must be found/killed
reliably). Podroid's inherited mitigations (verified): foreground service
`PodroidService` with `foregroundServiceType="specialUse"` (subtype
"Podman emulation via QEMU"), `PARTIAL_WAKE_LOCK "Podroid::VmWakeLock"`,
`START_NOT_STICKY`, manifest `RECEIVE_BOOT_COMPLETED` + `VmControlReceiver`
(`BOOT_COMPLETED` autostart, `START_VM`/`STOP_VM`), `POST_NOTIFICATIONS`,
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `largeHeap`, singleTop
`MainActivity`, NavGraph setup→home/terminal/terminal/x11/settings/status. QEMU is not special here — a router/kernel child of a *backgrounded* app
dies the same death.

**Choice.**
1. Keep the FGS (update subtype text to PDOF/UML wording — Play policy is
   irrelevant for sideloaded v1 but the string must not claim "Podman"),
   keep the wake lock (rename to PDOF), keep `START_NOT_STICKY` (never
   resurrect a half-dead process tree on restart).
2. Setup flow (with D7) explicitly requests battery-optimisation exemption
   and explains the per-app "unrestricted"/freezer-off guidance; settings
   expose the wake-lock toggle Podroid already implies.
3. README/docs give the adb relief valve for phantom limits on developer
   devices **with a VERIFY mark until the exact command is confirmed on a
   device in Phase 6** (candidate: `device_config`/settings keys for
   `max_phantom_processes` — do not print an unconfirmed incantation as
   instructions), plus diagnostics guidance: if the kernel child dies
   silently, check battery/device-scorekeeper traces
   (`dumpsys`-family commands **VERIFY** exact names in Phase 6) before
   filing "UML doesn't work".
4. `UmlProcessTree` sweep discipline is kept: probe/teardown kills only
   processes it spawned (pre-existing PIDs are never touched — verified
   pattern in `UmlProbe.kt`).

**Alternatives considered.** Rely on FGS alone (rejected: FGS protects the
app process; phantom oversight targets its *children* — the exact
processes that are the VM). Ship a device-owner/root helper (rejected:
root contradicts Podroid/PDOF's rootless premise).

**Consequence.** Some devices/OEM builds will still kill the guest despite
all of the above; D7's named-feature diagnostics + this documentation are
the support answer, and PLAN.md carries it as a standing risk with a
device-test gate, not a solved problem.

**Revert path.** Mitigations are additive manifest/service settings; none
can be "reverted into breakage" by removal experiments in Phase 6 device
testing (document which combination each tested device required).

---
*Licenses & credits: PDOF forks Podroid (GPL-2.0-or-later; retain its
`LICENSE` and `CREDITS.md` — kernel GPL-2.0, zalexdev UML arm64 GPL-2.0,
QEMU GPL-2.0-or-later, libslirp BSD-3-Clause, vendored Termux terminal
GPL-3.0, Alpine per-package) and uses the ii-p3drovfx dotfiles (GPL-3.0;
`licenses/MIT.txt`, `licenses/LGPL-3.0.txt` for third-party parts). This
decision record is an engineering note, not legal advice.*
