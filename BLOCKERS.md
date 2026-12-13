# BLOCKERS

No approach has been executed yet (no CI run, no device) - this file tracks gates that MUST be attempted in order; after 3 failed approaches on any item, record evidence here per PLAN fix loop.

No failure logs are fabricated in this file. "Evidence so far" is research
citations only (DECISIONS.md, PLAN.md, DEPENDENCIES.md,
build-uml/PDOF-KERNEL.md, .github/workflows/build-all.yml +
smoke-test.yml headers, and the Phase-0 UML/DRM feasibility research:
verdicts per item, sources, and its recommended CI smoke-test order
gates 1–8). Verdict discipline for every gate below, mirroring the
upstream harness: **the marker string in the captured log is the
verdict, never the exit status**, plus an independent
`BUG:`/`WARNING:`/panic scan of the same log.

| ID | Blocker | First gate that can falsify it | Status |
|---|---|---|---|
| B1 | `HAS_DMA` gate — DRM unselectable without DMA emulation | DRM gate 1 (kernel builds with fragment) | NOT-ATTEMPTED |
| B2 | Aquamarine needs a DRM fd — pure-headless Hyprland cannot start | DRM gate 2 (DRM enumeration), then 7 | NOT-ATTEMPTED |
| B3 | VKMS PRIME caps vs Aquamarine GBM / Mesa import | DRM gate 3 (`kmscube`/`modetest`) | NOT-ATTEMPTED |
| B4 | llvmpipe on aarch64 unproven | DRM gate 3, then 7 | NOT-ATTEMPTED |
| B5 | wayvnc auth subtypes unverified | DRM gate 5 (wayvnc end-to-end) | NOT-ATTEMPTED |
| B6 | systemd-under-UML sequence (PID 1 → dbus/logind → session) | DRM gate 6 (`is-system-running`) | NOT-ATTEMPTED |
| B7 | Rootfs release vars empty (`ALARM_BASE_SHA256`, `pdofRootfs*`) | `rootfs` job, build step | NOT-ATTEMPTED |
| B8 | ALARM pins empty (MUST list unqueried) | `rootfs` job, cross-build manifest step | NOT-ATTEMPTED |
| B9 | First Gradle build unverified | `apk` job, unit tests + assembleDebug | NOT-ATTEMPTED |
| B10 | Supervisor-chain smoke boot TODO in CI | `smoke-test.yml` TODO contract steps, then gates 4–5 | NOT-ATTEMPTED |
| B11 | 16K host unproven | DRM gate 8 (true 16KB-page host) | NOT-ATTEMPTED |
| B12 | Phantom-process kills on Android 12+ | DRM gate 8 (phantom stress off vs on) + device matrix | NOT-ATTEMPTED |

Attempt order: B9 → B1 → B8/B7 → B10 → gates 1–8 in order (B2–B6, B11,
B12). After 3 failed approaches to the same blocker, stop and append
here: date, blocker, evidence (CI log link / probe detail line / guest
journal snippet / screenshot), approaches tried, current hypothesis,
decision needed from coordinator/user. No silent fourth retry, and no
untracked workaround without a DECISIONS.md amendment (PLAN fix loop).

---

## B1 — `HAS_DMA` gate: DRM is silently unselectable under arm64 UML

- **Statement:** `CONFIG_DRM` depends on `HAS_DMA`, and arm64 UML selects
  `NO_DMA` unless DMA emulation is on — so `CONFIG_DRM_VKMS`/`DRM_VGEM`
  are silently unselectable until `CONFIG_UML_DMA_EMULATION=y` is set
  (DECISIONS.md D5 amendment).
- **Evidence so far:** Research-confirmed Kconfig chain (UML Kconfig +
  DRM Kconfig); `build-uml/kernel/pdof.config` sets
  `UML_DMA_EMULATION=y` alongside DRM/VKMS/VGEM and marks the
  `HAS_DMA`/`HAS_IOMEM` deps **VERIFY** at the pin
  (`32e5e10b8`, full SHA expanded in CI log). `critical-options.txt`
  already pins all four options (PDOF-KERNEL.md), so a demotion fails
  the kernel Docker build loudly — but no build has run.
- **Next experiment:** DRM gate 1 — `kernel` job Docker build
  (`build-uml/Dockerfile.uml` → `build-uml.sh`): both page variants
  build, per-variant critical-options grep passes, kernel boots to the
  gate marker on the probe initrd (`smoke-kernel`).
- **Status:** NOT-ATTEMPTED

## B2 — Aquamarine DRM-fd requirement: no pure-headless Hyprland

- **Statement:** Hyprland with zero DRM nodes cannot start: Aquamarine's
  `Backend::start()` fails with "no allocator available" unless a
  backend yields a DRM fd for its primary GBM allocator (NULL backend
  excepted), and Hyprland's GL init then requires EGL success +
  GLES3 + `GL_EXT_texture_format_BGRA8888` on that device. There is no
  pure-headless Hyprland fallback — hence the amended D5 order (prove
  sway+pixman first; VKMS/VGEM Hyprland is a gated experiment).
- **Evidence so far:** Source-level verdict **NO** for pure-headless
  (Aquamarine `Backend.cpp`/`Headless.cpp`/`GBM.cpp`, Hyprland
  `Compositor.cpp`/`OpenGL.cpp`, Phase-0 research §2b). VKMS is
  primary-node-only and VGEM render-only, both faux devices; whether
  guest udev/devtmpfs even exposes them is unproven.
- **Next experiment:** DRM gate 2 — guest probe enumerates `/dev/dri`
  and prints one `PDOF-DRI:` line per node with its sysfs `DRIVER=`
  (vkms/vgem; numbering is probe-order dependent, never hardcode
  `card0`/`renderD128` — PDOF-KERNEL.md). CI `smoke-kernel` accepts
  `PDOF-DRI: card0=Y render=Y` (or vkms/vgem dmesg binding lines) as
  non-blocking evidence until Phase 4. Gate 7 (Hyprland attempt,
  `hyprctl monitors`) only runs after gates 2–3 pass.
- **Status:** NOT-ATTEMPTED

## B3 — VKMS PRIME caps vs Aquamarine GBM allocator / Mesa import

- **Statement:** VKMS GEM is shmem-backed; whether its PRIME
  export/import caps at this pin satisfy Aquamarine's GBM allocator
  (requires `DRM_CAP_PRIME` export) and the device caps Aquamarine
  checks (`PRIME_IMPORT`, `CRTC_IN_VBLANK_EVENT`, monotonic timestamps)
  is unverified. Failure mode: DRM nodes exist but Hyprland cannot
  allocate/import buffers → D5 fallback (sway+pixman).
- **Evidence so far:** PDOF-KERNEL.md Risks (VKMS PRIME caps) + research
  §1; VKMS advertises atomic mode so the atomic path is expected, with
  `AQ_NO_ATOMIC` as legacy fallback — expected, not demonstrated. No
  published VKMS-under-UML run was found in research.
- **Next experiment:** DRM gate 3 — `kmscube` or `modetest` on VKMS in
  the guest with `LIBGL_ALWAYS_SOFTWARE=llvmpipe`: proves GBM
  allocation and PRIME export/import in one shot. Gate 7 then records
  *where* Hyprland fails (allocator assert vs EGL assert) to separate
  B3 from B4.
- **Status:** NOT-ATTEMPTED

## B4 — llvmpipe on aarch64 unverified

- **Statement:** The Hyprland+VKMS path needs Mesa llvmpipe (software
  GL) rendering into GEM-shmem buffers in-guest. Mesa's llvmpipe
  requirements list x86/SSE and ppc64le placements; the AArch64 LLVM
  build, and its maturity/perf under UML, are unmeasured — pixman may
  be the realistic v1 renderer (PDOF-KERNEL.md Risks).
- **Evidence so far:** Research §2c ("llvmpipe-on-aarch64 must be
  verified in the guest") + Mesa docs; guest session script already
  sets `LIBGL_ALWAYS_SOFTWARE=llvmpipe` for the VKMS path
  (guest/README.md item 8) — a written env var, not evidence.
- **Next experiment:** DRM gate 3 (same `kmscube` run as B3 — GBM +
  PRIME + llvmpipe-aarch64 in one shot), then DRM gate 7 Hyprland
  attempt, recording allocator-vs-EGL failure location per research.
- **Status:** NOT-ATTEMPTED

## B5 — wayvnc auth subtypes unverified (VeNCrypt / VNC-auth / key-file)

- **Statement:** Exact wayvnc auth capabilities in the build PDOF ships
  are unknown: VeNCrypt (TLS) submethods vs classic VNC-auth vs
  key-file must not be assumed (DECISIONS.md D4). `SecurityType None`
  is refused by the PDOF client; display/audio hostfwd are loopback-only
  regardless. wayvnc also has no native per-boot random-password
  feature — credentials must be generated into a tmpfs config (0600)
  at boot.
- **Evidence so far:** Research §3: auth is config-file based
  (`enable_auth`, username/password; VeNCrypt TLS via
  `private_key_file`/`certificate_file`; RSA-AES via
  `rsa_private_key_file`; legacy DES only via `relax_encryption`);
  screencopy + virtual-pointer/keyboard protocol support confirmed in
  source for both Hyprland and wlroots/sway, but frame capture over
  pixman/SHM or llvmpipe/VKMS buffers under UML is unproven. Guest
  script `pdof-wayvnc-init.sh` writes `enable_auth=true`,
  `username=desktop`, `address=127.0.0.1`, port 5900, password-file
  0600 from the `podroid.vnc.password=` cmdline token (guest/README.md
  items 7, 19/22) — written, not run. Android client implements
  VeNCrypt subtype negotiation with classic type-2 as floor
  (Phase 5 sources) — also not run.
- **Next experiment:** DRM gate 5 — wayvnc end-to-end once gates 2–4
  pass: connect a VNC client, receive one decoded frame, inject a
  keystroke via virtual keyboard, marker on receipt. Record which
  auth subtype the shipped wayvnc actually offers; if VeNCrypt is
  absent, the classic VNC-auth floor is the shipped mechanism.
- **Status:** NOT-ATTEMPTED

## B6 — systemd-under-UML sequence (overlay → PID 1 → dbus/logind → session)

- **Statement:** systemd must reach `multi-user.target` as PID 1 under
  UML: initramfs overlay (`ubd0` ext4 rw upper, `ubd1r` squashfs ro
  lower) → `switch_root` → systemd → dbus + logind seat → session
  units. Needs tmpfs/proc/sysfs/devtmpfs, cgroups-v2 unified,
  `/dev/ptmx`, `/run` tmpfs + `var/run→/run`, and device/uevent
  tolerance on near-hardwareless UML; logind seat is the named risk.
- **Evidence so far:** Kernel side is config-covered (`pdof.config`:
  `DEVTMPFS(_MOUNT)`, `CGROUPS`+namespaces, `FHANDLE`, `INOTIFY_USER`,
  `SIGNALFD`, `TIMERFD`, `EPOLL`, `PROC_FS`, `SYSFS`, `UNIX`, `INET` —
  PDOF-KERNEL.md table). Research §4: port base (Linux 7.2-rc4 line)
  already carries cgroups/devtmpfs and demonstrably runs Docker on
  cgroup v2; known friction = missing cpuset controller (UML
  uniprocessor, `CONFIG_CPUSETS` needs SMP — Docker warns and runs),
  journald with no persistent journal (use `Storage=volatile`). Nobody
  has published systemd reaching `multi-user.target` under this port.
  Guest initramfs-init + units are written (guest/README.md items 3, 5,
  19) — not booted. D3 fallback order if it fails: Arch+dinit, then
  config-only Alpine port.
- **Next experiment:** DRM gate 6 — systemd-as-PID1 boot on the Phase 3
  rootfs+probe kernel: `systemctl is-system-running` returns `running`
  or `degraded` (marker), journal writable. Capture guest console log;
  lowest failing step (mount/cgroup/dbus/logind) is the evidence.
- **Status:** NOT-ATTEMPTED

## B7 — Rootfs release vars empty

- **Statement:** Two independent pins are unset, so no downloadable
  rootfs can exist yet: (a) CI-side `ALARM_BASE_SHA256` repo variable
  pinning the ALARM base tarball (D3: pin exact tarball + sha256 or
  builds drift silently); (b) app-side `pdofRootfsUrl` /
  `pdofRootfsSha256` Gradle properties (currently empty,
  `gradle.properties:20-21`) feeding `BuildConfig.ROOTFS_URL/ROOTFS_SHA256`.
- **Evidence so far:** `build-all.yml` header + rootfs job: variable is
  deliberately never a literal in the workflow and never invented
  there; unset → warning + `guest/build-rootfs.sh` must fail clearly
  (board CI contract: empty must FAIL loudly). App side: downloader
  refuses the placeholder and surfaces "Rootfs download not configured
  in this build yet" (`RootfsDownloader.kt`, strings.xml) — written,
  not run.
- **Next experiment:** `rootfs` job, "Build ALARM rootfs" step — first
  with the variable unset (expect the honest clear failure, recorded),
  then set `ALARM_BASE_SHA256` in repo Settings → Variables together
  with a real `pdofRootfsUrl`/`pdofRootfsSha256` release pair, and
  verify the emitted `.sha256` against both pins. Rootfs size is a
  measurement to record here, not an estimate.
- **Status:** NOT-ATTEMPTED

## B8 — ALARM pins empty: MUST list never queried against ALARM arm64 repos

- **Statement:** Every "expected ALARM" row in DEPENDENCIES.md Tables 1–2
  is **VERIFY**: ALARM aarch64 presence/repo per package is unknown, and
  kept MUST rows without ALARM binaries (quickshell ii-git pinned
  `7511545…`, matugen, wayvnc, `-bin`/`-git` fonts/themes) need pinned
  CI cross-builds (upstream `sha256sums=('SKIP')` habits not inherited).
- **Evidence so far:** DEPENDENCIES.md §6 unknowns list; no Phase 2 repo
  query has run. `.github/scripts/cross-build.sh` exists; its parser was
  tested offline against a fake ALARM db and the live mirror fetch
  failed honestly as UNKNOWN/exit-1 (CI agent report) — the live query
  itself has never executed.
- **Next experiment:** `rootfs` job, "Query ALARM armv8 repos for MUST
  list" step (`cross-build.sh --out cross-build-manifest.txt`,
  `continue-on-error` by design): archive the manifest artifact, then
  convert every MISSING MUST row into an explicit pinned cross-build
  entry or a recorded DEFER decision — zero unexplained misses (PLAN
  Phase 2 acceptance).
- **Status:** NOT-ATTEMPTED

## B9 — First Gradle build unverified

- **Statement:** `./gradlew :app:testDebugUnitTest :app:assembleDebug`
  (wrapper 9.3.1, AGP 9.1.0, Kotlin 2.2.21) has never executed; neither
  has the 16 KB alignment verification over `jniLibs` + packaged APK.
- **Evidence so far:** Sandbox has no JDK/Android toolchain (Phase 0
  observation in D8; Phase 5 agents likewise report grep/brace sanity
  only, tests written NOT run). `apk` job contract is written in
  `build-all.yml` (JDK 17 temurin, best-effort SDK platform 36 install,
  alignment script over `app/src/main/jniLibs/arm64-v8a` and the APK's
  `lib/arm64-v8a/`) — not run.
- **Next experiment:** `apk` job end-to-end on a clean checkout:
  artifact-contract check (all nine `lib*.so` present after
  `uml-native-libs` download), unit tests, `assembleDebug`, dual
  16 KB-align verification. Any failure is recorded here verbatim.
- **Status:** NOT-ATTEMPTED

## B10 — Supervisor-chain smoke boot TODO in CI

- **Statement:** The real boot chain — launcher → supervisor
  (`libpodroid-uml.so` + QEMU `-M none` router, vec0 fd transport/DNS)
  → UML kernel → networked guest session — has never booted anywhere.
  `build-all.yml` `smoke-kernel` boots `libuml-4k.so` *directly* on a
  glibc arm64 host (no supervisor, no vec0/DNS, so the probe net leg
  may legitimately FAIL net on a healthy kernel) and only searches
  candidate paths for a Phase 3 probe `initrd.img`, failing clearly
  until one exists.
- **Evidence so far:** `smoke-test.yml` header: dispatch-only skeleton;
  guest-contract TODOs (probe/session initrd artifact name, headless
  invocation, exact `PDOF_COMPOSITOR=` spelling, sway-vs-Hyprland
  evidence choice, clean poweroff vs timeout verdict) and boot-path
  TODO (supervisor chain vs direct-host placeholder; Android bionic
  binaries exec'ing on glibc host is **VERIFY**, same caveat as
  `smoke-kernel`). Guest side now supplies candidate contracts
  (`PODROID-PROBE: PASS` kept, `PDOF_COMPOSITOR=sway-pixman|hyprland-vkms`,
  `pdof-rootfs.squashfs` + optional `initrd.img` — guest/README.md) —
  none has been booted.
- **Next experiment:** Land the `smoke-test.yml` contract steps against
  a successful `build-all` donor run (gates 4–5: sway-pixman boot +
  client connects; wayvnc frame + keystroke), then replace the
  direct-host placeholder with the supervisor-chain boot and record
  whether the bionic supervisor/router exec on the glibc host.
- **Status:** NOT-ATTEMPTED

## B11 — 16K host unproven

- **Statement:** Both guest variants build every run (`libuml-4k.so` /
  `libuml-16k.so`), but a 16 KB-page *host* has never run PDOF: host
  page size selects the kernel via `Os.sysconf(_SC_PAGESIZE)`
  (D7 HostCheck), and `smoke-kernel` only ever boots the 4K variant.
- **Evidence so far:** Research §6: port boots at both 4K and 16K
  *guest* page sizes, but both phones in the port README are 4K-page
  hosts; the bionic harness (NDK r27c line) needs
  `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384` for a 16K
  host (NDK r28+ aligns by default). Podroid docs likewise note UML
  "not yet tested on devices with 16 KB memory pages".
- **Next experiment:** DRM gate 8 — true 16KB-page host:
  `adb shell getconf PAGE_SIZE` → `16384`, then HostCheck page-size
  PASS + 60 s probe PASS with `libuml-16k.so`, and 16 KB ELF alignment
  verified on every shipped `.so` (already the `kernel`/`apk` job
  contract). Until then 16K stays explicitly unproven.
- **Status:** NOT-ATTEMPTED

## B12 — Phantom-process kills (Android 12+)

- **Statement:** Android's phantom proctor SIGKILLs child processes of
  cached apps beyond count/CPU budgets; since every UML guest process
  is a host process, the guest tree is directly exposed and can die
  silently (exit 137, no fatal signature) minutes after backgrounding
  (DECISIONS.md D9, PLAN standing risks).
- **Evidence so far:** Research §6 (default combined limit 32 across
  apps, Termux `signal 9` reports) + in-repo corroboration that UML
  accounts for this via `UmlProcessTree` and treats signature-less
  SIGKILL as Android killing the process (CLAUDE.md, `UmlFailurePolicy.kt`).
  App mitigations are written (FGS `specialUse`, wake-lock toggle
  default ON + honoured by the service, battery-exemption row in
  Settings) — survival on any real device/OEM build is unmeasured.
  Relief valves (12L+ `settings_enable_monitor_phantom_procs false`;
  14+ Developer-options switch; 12 `device_config max_phantom_processes
  2147483647`, resettable by Play services sync) are **device-VERIFY**
  each, no root required.
- **Next experiment:** DRM gate 8 phantom stress (spawn >32 host
  children, mitigation off vs on) plus the P6 device matrix: per
  device record which combination (FGS only / +wake lock / +battery
  exemption / +adb relief) kept the guest alive, in the diagnostics
  export. Silent-death reports without that record stay open.
- **Status:** NOT-ATTEMPTED
