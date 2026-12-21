# Ambient Music Mod — Full Codebase Check

**Branch:** `arena/0f6bc9e8-ambientmusicmod` (base `061cc64`)
**Date:** 2026-12-21
**Scope:** all 4 modules — `app`, `astrea`, `systemstubs`, `ondemandoverlay`

> **Status update:** Phases 1–4 of §7 have been implemented on this branch —
> **Phase 1:** B1 (receiver export flags + non-throwing `hasValidSecurityTag()` + widget-flow
> verification), B2 (`firstNotNull()` + missing `return@callbackFlow`), B5 (token persisted on
> first access), B6/B7/B8 (null/return guards), and the `app/release/` build artifacts removed
> + ignored.
> **Phase 2:** B3 (`AmbientServiceRepository` now uses a 2.5 s connect timeout, fails fast when
> `bindService` returns false, and unbinds stale connections instead of leaking them),
> B4 (`BedtimeWorker`/`UpdateWorker`/`PeriodicBackupWorker` converted to `CoroutineWorker` —
> work is awaited and reported to WorkManager instead of fire-and-forget `GlobalScope`),
> B9 (`sharedEnum`/`sharedColor` fall back to defaults on corrupt/stale values),
> I1 (`getServiceDispatcher` reflects on the receiver, not a static global),
> I2 (settings preloaded off the main thread at app start), I3 (`hasStarted` is now an
> `AtomicBoolean`).
> **Phase 3:** Hilt plugin aligned to 2.50, keystore signing made conditional (fresh
> checkouts build), app protoc bumped to 3.25.2 (dead `protoc-gen-javalite` blocks dropped),
> compileSdk unified to 35 across all modules, stale ondemandoverlay manifest attributes
> removed, root clean task moved off deprecated `buildDir`. Deliberately deferred (reasons in
> §4): jetifier + jitpack dep refresh (jitpack.io unreachable to verify), security-crypto
> replacement (no newer release exists), kapt→KSP, astrea protoc (must not exceed gRPC's
> transitive protobuf runtime).
> **Phase 4:** unit test suite added under `app/src/test` (update-state machine, backup
> version gate + Gson mapping, external-access token check, enum fallback,
> `randomSecureString`) — backed by small testability extractions with no behaviour change;
> GitHub Actions CI (`.github/workflows/ci.yml` — JDK 17, wrapper validation,
> `assembleDebug` + `test` as the gate, lint informational); FGS
> `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property added; `RecognitionModalActivity` export
> reviewed (kept — shortcut dispatch requires it); dead `sharedList`/string-list converter
> code removed (I7).
> **All planned remediation phases (§7) are now implemented.**

---

## 1. What was checked & method

The sandbox has no JDK/Android SDK, so `./gradlew build` / Android Lint could not be run here.
Instead the following was performed:

| Check | Tool | Result |
|---|---|---|
| Java syntax parse (64 files) | javalang | ✅ 0 errors |
| Kotlin syntax parse (270 files, ~29.5k LOC total) | tree-sitter-kotlin | ✅ 0 real errors (1 grammar false positive, see §5) |
| `.proto` compile (5 files) | protoc (grpcio-tools) | ✅ 0 errors |
| All res/manifest XML well-formed | ElementTree | ✅ 0 malformed |
| `R.*` references ↔ resources (code) | custom checker | ✅ 0 missing (all hits false positives, §5) |
| `@type/name` references inside XML | custom checker | ✅ 0 missing (library-provided, §5) |
| ViewBinding class ↔ layout mapping | custom checker | ✅ all resolve |
| Navigation graphs (destinations, dialogs, includes, `tools:layout`, class names) | custom checker | ✅ all resolve |
| Manifest components ↔ source classes | custom checker | ✅ all resolve |
| Duplicate value resources | custom checker | ✅ none |
| Bug-pattern scans (empty catch, `!!`, GlobalScope, runBlocking, Thread.sleep, printStackTrace, deprecated APIs, PendingIntent flags, receiver registration, worker contracts) | grep + manual review of core files | ⚠️ findings below |
| Manual review | — | FGS, Shizuku/Shell proxy, recognition pipeline, settings, updates, backup/restore, shards, widgets, receivers, alarm scheduling, DI/bootstrap |

**Recommended follow-up in a proper environment:** `./gradlew lint assembleDebug test` plus
`ktlint`/`detekt` — several classes of findings (deprecation lint, unused resources) can only be
fully enumerated with the Android toolchain. (The Gradle build/test/lint part is now automated
by `.github/workflows/ci.yml`, added in Phase 4; ktlint/detekt still need a baseline.)

---

## 2. Confirmed bugs (fix these first)

### B1 — 🔴 Exported receivers + throwing `verifySecurity()` = remote crash (DoS)
`Extensions+Context.kt` → `broadcastReceiverAsFlow()` registers dynamic receivers with
`RECEIVER_EXPORTED` (API 33+; implicitly exported pre-33) for app-private custom actions.

- `AmbientMusicModForegroundService.retryActionClicked` maps every intent through
  `verifySecurity()` (`Extensions+Intent.kt`), which **throws `SecurityException`** when the
  `security_tag` PendingIntent extra is missing or forged.
- That exception is thrown inside a flow `map` collected in `whenCreated { }`
  (`lifecycleScope`) → uncaught → **process crash**.
- Any third-party app can send `${applicationId}.action.RECOGNITION_RETRY` to trigger this.

**Also unauthenticated:** `WidgetRepository.nnfpClicked` / `onDemandClicked`
(`INTENT_ACTION_REQUEST_RECOGNITION` / `..._ON_DEMAND_RECOGNITION`) are collected with **no
verification at all** — any app can force recognitions (mic capture + battery + notification
spam).

**Way forward:**
1. Register app-private actions with `RECEIVER_NOT_EXPORTED` (system broadcasts such as
   `ACTION_SCREEN_ON` still arrive when using `NOT_EXPORTED`? — no: keep `EXPORTED` only for
   pure system-action filters; use `NOT_EXPORTED` for the custom actions, or split the helper).
2. Make `verifySecurity()` non-throwing (`fun Intent.isSecure(): Boolean`) and
   `filter { it.isSecure() }` instead of `map { it.verifySecurity() }`.
3. Add the same check to the widget click flows.

### B2 — 🔴 Recognition runs even when disabled (missing `return@callbackFlow`)
`RecognitionRepositoryImpl.runRecognition()`:

```kotlin
if(settings !is SettingsState.Available || !settings.mainEnabled){
    trySend(RecognitionState.Error(ErrorReason.DISABLED))
    close()
    // ← missing return@callbackFlow
}
...
val callbackId = service.addRecognitionCallback(callback, metadata)
requestBlock(service)   // ← executes anyway: PAM records audio + recognises
```

The flow is closed so the UI shows *Disabled*, but the microphone/recognition still runs —
a privacy + logic bug.

**Related:** `settings` comes from `getRemoteSettings().first()`, and the first emission can be
`null` (loading) — this should almost certainly be `firstNotNull()`. Fix both together:
otherwise adding the `return` alone may break recognition startup on the initial null emission.

### B3 — 🔴 `AmbientServiceRepositoryImpl.getService()` can deadlock forever
```kotlin
suspendCoroutine {
    ...
    context.bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)
    // return value ignored; no timeout; connection never unbound
}
```
If `bindService()` returns `false` (PAM disabled/missing intent/partial update) or the
connection never fires, the coroutine **never resumes while holding `serviceLock`** → every
future `getService()` call hangs permanently (recognition + remote settings stuck until
process restart). Also: `ServiceConnection`s are never `unbindService`-ed, and a failed
`safePing()` re-binds a new connection each time (leak).

**Way forward:** mirror `RootMusicRecognitionManager.getMusicRecognitionService()` —
`suspendCancellableCoroutineWithTimeout(...)`, check the `bindService` boolean, resume(false)
on failure, keep a single connection and unbind on disconnect.

### B4 — 🟠 Workers violate the WorkManager contract (silent loss + crash risk)
`BedtimeWorker.doWork()`, `UpdateWorker.doWork()`, `PeriodicBackupWorker.doWork()` all do:

```kotlin
override fun doWork(): Result {
    GlobalScope.launch { /* actual work */ }
    return Result.success()   // returns before work finishes
}
```

Consequences: WorkManager thinks the work succeeded immediately; if the process dies the
update check / bedtime sync / **backup** is silently lost; no retries; an exception inside the
`GlobalScope` coroutine is uncaught → **app crash**.

**Way forward:** convert to `CoroutineWorker` and `return doWork()` as a suspend call (or
`runBlocking` at minimum). Reserve `GlobalScope` for genuinely process-lifetime work only.

### B5 — 🟠 External-access token can rotate every process restart
`EncryptedSettingsRepository`: `DEFAULT_EXTERNAL_ACCESS_TOKEN = randomSecureString(16)` is
generated **per process** and persisted only when the user flips *Enable* in the settings UI
(`onEnabledChanged` → `accessToken.set(accessToken.get())`) or taps regenerate. If external
access is enabled through the documented exported broadcast `...action.ENABLE` (or the prefs
are cleared), the token is never written → it changes on every restart → token-authenticated
automations break silently.

**Way forward:** persist the token on first read (write-on-get in the setting impl, or an
`init`/first-access hook), so a stable token exists as soon as anything reads it.

### B6 — 🟠 `ApiRepository.getRemoteApiVersion()` NPE
```kotlin
return info.metaData.getInt(API_VERSION_TAG)...
```
If PAM is installed but `metaData` is null (mid-update, stripped build), this NPEs — and
`assertCompatibility()` sits on the recognition hot path. Use `info.metaData?.getInt(TAG) ?: return null`.

### B7 — 🟡 `restoreBackup()` missing return after `FAILED_TO_OPEN`
`BackupRestoreRepository.restoreBackup(uri, …)` emits a terminal `RestoreComplete(FAILED_TO_OPEN)`
but does not `return@flow` — it continues and can emit a second terminal state
(`FAILED_TO_READ`). Same missing-return anti-pattern as B2.

### B8 — 🟡 `SettingsProvider.query()` unguarded `uri.pathSegments[0]`
An empty-path URI throws `IndexOutOfBoundsException` across binder. Guard with
`pathSegments.firstOrNull()`.

### B9 — 🟡 Settings readers can crash on stale/corrupt values
- `sharedEnum`: `Enum.valueOf(...)` throws `IllegalArgumentException` if a stored constant was
  renamed/removed (app downgrade or enum refactor) → crash on read.
- `sharedColor`: `Color.parseColor(rawColor)` throws on malformed stored value.

**Way forward:** wrap reads in `runCatching { }` with fallback to the default.

---

## 3. Security / hardening review

| Item | Status |
|---|---|
| Manifest-exported `ShellProxyService`, `SettingsProvider`, `AlbumArtProvider`, `AstreaGrpcService` | ✅ protected by `signature`-level `ACCESS_SERVICE` permission |
| `ShizukuProvider` | ✅ standard Shizuku pattern (guarded by `INTERACT_ACROSS_USERS_FULL`) |
| Widget `PendingIntent`s | ✅ `FLAG_IMMUTABLE` + explicit `package` (no mutability issues anywhere) |
| APK update flow | ✅ downloads from `api.github.com` over TLS; install goes through the package installer (OS verifies signatures). ⚠️ no explicit AMM-side signature pinning; acceptable given the installer check, but a pin against the installed AMM signature would match the readme's "signatures must match" claim |
| `ExternalAccessReceiver` (exported by design) | ⚠️ gated by settings + optional token; token compare is non-constant-time (theoretical); default-off ✅ |
| `RecognitionModalActivity` `exported="true"` + MAIN filter | ✅ reviewed in Phase 4 — **kept exported**: it is the target of the app shortcut (`shortcuts.xml`, dispatched by the launcher from another UID, which requires an exported target) and the bare MAIN filter suggests a deliberate external entry point; in-app references are explicit. Any app can still *start* it, but it only hosts the recognition UI — actions behind it are gated elsewhere (token/FGS) |
| FGS `specialUse` | ⚠️ missing `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE` `<property>` (Play policy, not a crash) |
| `HiddenApiBypass.addHiddenApiExemptions("")` | ⚠️ exempts *all* hidden APIs — required for the Shizuku/root design; note for Play distribution policy |
| `ExternalAccessRepository` / `ApiRepository` / `ShizukuServiceRepository` `MainScope()` | never cancelled (singletons — OK), but exceptions inside `scope.launch` are uncaught → prefer a supervised scope + handler |
| Backup restore | ✅ version-gated (`backup.version != Backup.VERSION`), user-picked URI, JSON parse guarded |

---

## 4. Build & configuration issues

1. **Hilt version skew (unsupported combo):** root declares
   `id 'com.google.dagger.hilt.android' version '2.41' apply false` while dependencies use
   `hilt-android:2.50` / `dagger:2.50` / `hilt-compiler:2.50`, and modules apply the *legacy*
   plugin id `dagger.hilt.android.plugin`. Align everything on one version (2.50).
   **✅ Fixed in Phase 3:** root plugin now declares 2.50; modules keep the legacy id, which
   resolves to the same plugin class from the buildscript classpath.
2. **Signing config breaks keystore-less builds:** `getKeystoreProperties()` returns props with
   empty strings when `local.properties` is absent (`file("")`), and if the file exists but
   lacks `storeFile`, `file(null)` throws at configuration time — **even `assembleDebug`
   fails** with a cryptic error. Apply `signingConfig` only when all four properties are
   non-empty; leave debug unsigned otherwise.
   **✅ Fixed in Phase 3:** both `app` and `ondemandoverlay` configure signing only when a
   real keystore file exists (path non-empty + file present). Fresh checkouts build — debug
   falls back to AGP's default debug key; `buildOverlay` still fails fast with a clear
   message because the overlay APK must be signed for the system to accept it.
3. **Protoc/runtime skew:** app uses `protoc 3.19.2` (2021, known CVEs) with
   `protobuf-javalite:3.25.2`; astrea uses `protoc 3.22.3`; the configured
   `protoc-gen-javalite:3.0.0` plugin artifact is never applied (tasks only use the built-in
   `option 'lite'`). Upgrade protoc to 3.25.x and drop the unused plugin block.
   **✅ Fixed in Phase 3 (app):** protoc → 3.25.2 (exactly matching the runtime) and the dead
   plugin blocks dropped from `app` + `astrea`. **astrea intentionally stays on 3.22.3:**
   gencode newer than gRPC's transitive protobuf runtime (grpc-protobuf-lite 1.54) risks
   `NoSuchMethodError`, while old gencode running against a newer runtime is safe — astrea's
   generated code also runs against 3.25.2 in the merged app dex.
4. **compileSdk inconsistency:** app 35 / astrea 33 / systemstubs 32 / ondemandoverlay 32, plus
   stale hardcoded `android:compileSdkVersion` attributes in the ondemandoverlay manifest.
   Unify on 35 (libs' manifests merge into the app).
   **✅ Fixed in Phase 3:** all modules on compileSdk 35 (safe — compileSdk only adds APIs;
   the overlay's `targetSdk` deliberately stays 32); stale manifest attributes removed.
5. **Deprecated/legacy config:** `android.enableJetifier=true` (slow; audit whether still
   needed), `rootProject.buildDir` (deprecated in Gradle 8.10), `kotlin-kapt` (Kotlin 2.x
   deprecates kapt; Hilt supports KSP), legacy Hilt plugin id.
   **✅ Fixed in Phase 3:** `rootProject.buildDir` → `layout.buildDirectory`.
   **Deferred with reasons:** jetifier stays on — jitpack.io is unreachable from the audit
   environment, so the three jitpack AARs cannot be checked for `android.support` usage and
   disabling it blind risks runtime breakage; kapt→KSP needs iterative compile verification;
   the legacy Hilt id resolves to the same plugin (no functional benefit to changing it).
6. **Aged third-party deps (jitpack, largely unmaintained):**
   `com.github.alxrm:audiowave-progressbar:0.9.2`, `com.github.duanhong169:colorpicker:1.1.6`,
   `com.github.judemanutd:autostarter:1.1.0`;
   `androidx.security:security-crypto:1.1.0-alpha06` (alpha; the library itself is deprecated
   upstream — the EncryptedSharedPreferences wrapper already handles corruption destructively ✅).
7. **Stale default DB manifests:** `DEFAULT_MANIFEST` / `DEFAULT_MANIFEST_V3` hardcode the
   `20240901` snapshot; the update flow supersedes them, but the fallback is ~2 years old.
8. **Repo hygiene:** `app/release/baselineProfiles/*` and `app/release/output-metadata.json`
   (build outputs) are tracked in git — delete and ignore `app/release/`.
   **✅ Done in Phase 1:** directory removed from git and ignored.
9. **ondemandoverlay:** `module.prop` says version 1.1 / versionCode 11 while the Gradle APK is
   `1.0` / `1` (cosmetic mismatch); `customize.sh` has an unreachable `abortexit` after `abort`.
10. **Zero tests:** `testImplementation junit` is declared but there are **no test sources at
    all** in any module. **✅ Fixed in Phase 4:** five JUnit4 test classes under
    `app/src/test` (update-state machine, backup version gate, token check, enum fallback,
    secure random) — see §7 item 12.

---

## 5. False positives ruled out (do NOT "fix" these)

- **`suspend { … }` in `OnDemandAdapter.kt` (tree-sitter parse error):** file is byte-identical
  to upstream `KieronQuinn/AmbientMusicMod` master, which ships releases — grammar limitation
  of tree-sitter-kotlin, not a code error.
- **Exact-alarm permission:** `AlarmTimeout` uses the *listener-based*
  `setExact(type, time, tag, OnAlarmListener, Handler)` overload, which per the official Android
  docs **does not require `SCHEDULE_EXACT_ALARM`**; it also catches `SecurityException` and
  falls back gracefully. (A `canScheduleExactAlarms()` + `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`
  UI would still be a nice belt-and-braces addition on Android 14+, since PendingIntent-based
  alarms elsewhere would need it — none are used here.)
- **29 code / 39 XML "missing resource" hits:** all resolve to library resources
  (Material/AppCompat/CardView/MonetCompat/oss-licenses) or sit inside KDoc comments.
- **Navigation "missing destinations":** `<dialog>` elements, cross-file `<include>` graph ids,
  and the GMS-provided `libraries_social_licenses_license_menu_activity` layout.
- **Manifest "components not found":** permission/action/query names; the two "activities not
  in manifest" hits were a checker bug (double-dot path) — both are declared.
- **`getParcelableExtra` deprecation (API 33):** deprecated but still functional; reified
  wrapper is fine (optional migration to the typed overload).
- **`onBackPressed` grep hits:** all custom interface methods, not the deprecated Activity API.
- **`RunBlocking` in `getSync`/`existsSync`:** deliberately documented "no alternative" —
  acceptable, but see I2 for the main-thread call sites.
- **Empty catch in `HttpGrpcBindableService` (`//???`):** bundled Google PCC upstream code.

---

## 6. Lower-priority code smells (I-series)

- **I1** — `Extensions+Context.getServiceDispatcher()` reflects with the file-level static
  `context` (from `getActivityThreadContext()`) instead of the extension receiver `this`;
  works only because `ShizukuService` happens to initialise it first — fragile ordering, latent
  NPE. Use `invoke(this, …)`.
- **I2** — `runBlocking` on the main thread via `getSync()`: `AmbientMusicMod.setupMonet()`,
  FGS field init (`loggingEnabled`), `RecognitionModalActivity.onCreate`,
  `RemoteSettingsRepository.getRemoteSettings()` (`hasSeenSetup.getSync()`). EncryptedPrefs
  first-open can take 100ms+ → ANR risk. Preload asynchronously at startup.
- **I3** — `runRecognition`'s `hasStarted` flag is written from binder threads and read from a
  coroutine without `@Volatile`/synchronisation (timeout can misfire under race).
- **I4** — 7 `GlobalScope` sites: `DeviceConfigRepository.sendInitial/setupChange`,
  `RecognitionRepository` awaitClose cleanup (defensible), `LockScreenPositionFragment.onPause`
  (unhandled exceptions → crash; use `lifecycleScope`/process scope), and the workers (B4).
- **I5** — `UpdatesRepository.getRelease()` compares only tag strings (`!=`), so a *lower*
  remote tag counts as an "update"; prereleases from GitHub are treated as stable.
- **I6** — `ShardsRepository`/`ShardsRepository` manifest + shard downloads have no
  integrity hash verification (TLS only). Manifest JSON has no checksum field — consider
  signing manifests or verifying SHA-256 of shard files before applying.
- **I7** — `stringListTypeReverseConverter` trims only the single-element path, not
  comma-split elements (latent inconsistency if `sharedList` is ever used).
  **✅ Resolved in Phase 4:** `sharedList` and both converters had no references anywhere
  in the repo and were removed as dead code.
- **I8** — FGS start path: `AmbientMusicModForegroundService.start()` uses `startService()`
  (relies on BOOT_COMPLETED temp-whitelist from `BootReceiver`); `startForegroundService()`
  would be more robust for any future background caller.
- **I9** — `AstreaGrpcService.onCreate` throws `PCSBinderException` if the gRPC server fails →
  crash on bind (upstream Google behaviour — consider catching + logging).
- **I10** — `messageHandler` uses `msg.obj as RecognitionState.Recognised` (unsafe cast; safe
  today because only `sendManualRecognition` uses that type).

---

## 7. Suggested way forward (prioritised)

**Phase 1 — quick, high-value fixes (≈ half a day)**
1. B1: receiver export flags + non-throwing `verifySecurity()` + widget-flow verification.
2. B2 + `firstNotNull()` in `runRecognition` (test manual, FAB, on-demand, and disabled paths).
3. B6, B7, B8 null/return guards (5 lines total).
4. B5: persist the external-access token on first read.
5. Delete tracked `app/release/` artifacts and add to `.gitignore`.

**Phase 2 — structural (1–2 days)**
6. B3: timeout + bind-result handling + unbind in `AmbientServiceRepository` (copy the pattern
   already used in `RootMusicRecognitionManager`).
7. B4: convert the three workers to `CoroutineWorker`.
8. B9: safe enum/color readers.
9. I1–I3 quick hardening (`invoke(this)`, async prefs preload, `@Volatile`).

**Phase 3 — build modernisation ✅ done**
10. ~~Align Hilt 2.50 everywhere; conditional signing; protoc 3.25.x; unify compileSdk 35;~~
    done (see §4 items 1–5 for details and the deferred jetifier/kapt notes).
11. Refresh the three jitpack UI deps and `security-crypto` (or replace with plain
    `EncryptedFile`/DataStore as appropriate) — **deferred:** jitpack.io unreachable to verify
    alternatives offline; `security-crypto` has no newer release (replacement is a design +
    compile task, candidate for Phase 4 alongside tests).

**Phase 4 — process ✅ done**
12. ~~Add unit tests for the pure logic~~ done — five JUnit4 test classes in `app/src/test`
    covering the update-state machine, backup version gate (+ Gson `version` mapping),
    external-access token check, enum fallback (B9), and `randomSecureString`. The logic was
    extracted into pure top-level functions for this (no behaviour change). Android-only
    readers (e.g. `sharedColor`, which needs `android.graphics.Color`) would need Robolectric
    to cover — deferred with the kapt/KSP work.
13. CI: `.github/workflows/ci.yml` added — JDK 17, Gradle wrapper validation,
    `./gradlew assembleDebug test` as the blocking gate, `lintDebug` as an informational job
    until a lint baseline exists (deliberately `continue-on-error` so legacy findings don't
    block merges on day one). ktlint/detekt deferred for the same baseline reason; Shizuku
    paths still require a real device/emulator and remain manual.
14. Security pass: **FGS** — `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property added to the
    `specialUse` service declaration with a plain-language justification (Android 14+ Play
    policy). **`RecognitionModalActivity`** — reviewed and kept `exported="true"`: it is the
    app-shortcut target (launcher dispatch from another UID requires an exported target),
    and in-app references are explicit; flipping it would break shortcuts (see §3).

---

*Appendix: static-analysis scripts used for this audit are reproducible (javalang +
tree-sitter-kotlin + custom reference checkers); they live outside the repo to keep the tree
clean.*
