# Brief for the `TheRealJK1116/NowPlaying` agent

**Repo:** `TheRealJK1116/NowPlaying` (fork of `KieronQuinn/NowPlaying`), branch `main`
**Counterpart:** PR #3 in `TheRealJK1116/AmbientMusicMod`, branch `arena/fb09ff86-ambientmusicmod`
**Goal:** the AMM side is building an in-app *build & install Now Playing* feature. This brief covers everything the NowPlaying side must do so the two halves agree.

Work only in `TheRealJK1116/NowPlaying`. Do **not** touch the AmbientMusicMod repo — that half is already in progress.

---

## 1. Why this repo has to change

Both apps guard their exported components with an Android `signature` permission, and they **cross-request each other's**:

| Defined by | Permission | Guards |
|---|---|---|
| NowPlaying (`overlay/src/main/AndroidManifest.xml`) | `com.kieronquinn.app.pixelambientmusic.ACCESS_SERVICE` | `RecognitionService`, `SettingsProvider`, `LevelDbProvider`, both history providers, one activity |
| Ambient Music Mod (`app/src/main/AndroidManifest.xml`) | `com.kieronquinn.app.ambientmusicmod.ACCESS_SERVICE` | `ShellProxyService`, `settings` provider, `albumart` provider |

Both are currently `protectionLevel="signature"`. The Android package manager grants a `signature` permission only to apps signed with the **same certificate as the app that declared it**. So AMM and Now Playing must carry identical signing certs, or:

- AMM gets `SecurityException` binding Now Playing's `RecognitionService` / providers, and
- Now Playing gets `SecurityException` binding AMM's `ShellProxyService`.

The new AMM feature breaks the cert match **by design**: it builds Now Playing on the device and signs it with either (a) a keystore the user supplies, or (b) a key AMM generated and keeps. Neither matches AMM's own cert.

**AMM is flipping its own permission to `normal` in the same PR.** This repo must do the same, or scenario B still fails.

---

## 2. Task 1 — the required change (core)

**File:** `overlay/src/main/AndroidManifest.xml`

```diff
     <permission
         android:name="com.kieronquinn.app.pixelambientmusic.ACCESS_SERVICE"
         android:icon="@drawable/ic_media_stream_on_gblue"
         android:label="Access Now Playing"
-        android:protectionLevel="signature" />
+        android:protectionLevel="normal" />
```

**Do not change anything else:**

- Keep every `<uses-permission>` line, including `com.kieronquinn.app.ambientmusicmod.ACCESS_SERVICE`.
- Keep the `android:permission="com.kieronquinn.app.pixelambientmusic.ACCESS_SERVICE"` attributes on the services/providers/activity. The permission stays *defined* and still *guards* the components — only its protection level is relaxed, so AMM's existing `uses-permission` declaration remains valid and the diff stays one line.

**Security trade-off — state it explicitly in your PR description:**

With `protectionLevel="normal"`, any installed app that declares `uses-permission` is granted it automatically, so **any app on the device can now bind Now Playing's recognition service, read history/favourites, and read/write its settings**. This is a real downgrade from the previous cert-based gate.

AMM's compensation (implemented in AMM PR #3): after every install AMM records the installed package's SHA-256 signer fingerprint in encrypted storage and **re-verifies it on every launch**, so AMM itself will detect and refuse a swapped-out Now Playing. That does **not** close the hole for third-party apps — only a caller-side check inside Now Playing would (out of scope here, see §5).

---

## 3. Task 2 — the on-device build contract

AMM's builder will do this on the phone:

1. Download this repo's source archive (`https://github.com/TheRealJK1116/NowPlaying/archive/refs/heads/main.zip`), strip the single top-level folder.
2. Provision a JDK 17 and an Android SDK under a shell-writable directory (it runs the build through Shizuku as the `shell` user, because Android blocks executing downloaded binaries from app-private storage).
3. Write a `local.properties` at the project root.
4. Run **`./gradlew buildApkRelease`**.
5. Pick up **`build/out-release.apk`**, push it to `/data/local/tmp`, and `pm install -r` it.

### 3.1 Contract this repo must satisfy

| Item | Value |
|---|---|
| Gradle task | `buildApkRelease` — **not** `installApkRelease` (that one shells out to `adb install`, which is wrong on-device) |
| Output APK | `<root>/build/out-release.apk` |
| Signing | Performed by this repo's own `signOutApkRelease` task, reading `local.properties` — AMM supplies its chosen keystore through that file, so **no signing change is needed here** |
| `local.properties` keys | `sdk.dir`, `storeFile`, `keyAlias`, `storePassword`, `keyPassword`, `build.tools.version` |
| JDK | 17, and **on `PATH`** — `decompileBase` and `decompileOverlay` invoke bare `java` via `Exec` |
| Required non-repo inputs | `base.apk` at the repo root, `tools/apktool.jar` |

### 3.2 Verify these (Task 2 checklist)

- [ ] `./gradlew tasks --all` (or reading `apktool.gradle.kts`) confirms **`buildApkRelease` exists** and its chain ends at `signOutApkRelease`. If for any reason it doesn't, add a build-only task that stops after signing and does not invoke `adb`.
- [ ] Confirm the final artifact path is exactly `build/out-release.apk` (`getOutAlignedApk("Release")` in `apktool.gradle.kts`).
- [ ] `getLocalProperty()` currently does `FileInputStream(File(rootProject.rootDir, "local.properties"))` with no existence check — a fresh clone without the file throws a raw `FileNotFoundException`. Make it throw a clear, actionable message (`"local.properties not found — see README"`). AMM always writes the file, but the failure mode should be readable.
- [ ] `getSignApkConfig(release = true)` already fails fast with a decent message when `storeFile` is missing — good, leave as is.
- [ ] Check whether the native libraries under `overlay/src/main/lib/{armeabi-v7a,x86_64}/` are actually tracked in git. The root `.gitignore` contains bare entries (`libsense.so`, `libsense_nnfp_v3.so`, `libleveldbjni.so`, `libmodeleditor-jni.so`) which ignore those files **in any directory**. If they are absent, a build from a clean clone produces an APK missing those `.so`s — either commit them or add them to the asset list in §4.

### 3.3 BLOCKING DECISION — how `base.apk` and `apktool.jar` reach the device

Both are gitignored (`base.apk`, `tools/*`) and both are required before `buildApkRelease` can run:

- **`tools/apktool.jar`** — Apache-2.0, freely redistributable, from https://github.com/iBotPeaches/Apktool/releases
- **`base.apk`** — Google's Android System Intelligence, build `U.0.droidfood.pixel6.514591756`, per the README. Proprietary; the repo already redistributes a derivative work, but **the maintainer must make this call**.

Recommended resolution (and what AMM's builder is designed to consume): **attach both files as assets on a GitHub release in this repo** — AMM already talks to the GitHub Releases API and can download them exactly like it downloads the built APK. Two viable shapes:

- **One release** containing `base.apk`, `apktool.jar`, and the built `NowPlaying.apk`, or
- **A separate pinned release** (e.g. tag `build-inputs`) holding `base.apk` + `apktool.jar`, plus normal versioned releases for the built APK.

If neither is acceptable, the fallback is: AMM asks the user to pick `base.apk` from storage with the file picker (same UI as the keystore picker). Say which one you chose in your PR so the AMM side can implement the matching fetch.

---

## 4. Task 3 — release publishing requirements (AMM consumes these)

AMM's downloader (`GitHubRelease.toRelease()` in AMM) will point at `https://api.github.com/repos/TheRealJK1116/NowPlaying/`. It will silently fail unless releases meet **all** of these:

- [ ] **The APK asset must be uploaded with `Content-Type: application/vnd.android.package-archive`.** AMM selects the first asset with exactly that content type and returns `null` if none matches — a `.apk` uploaded as `application/octet-stream` will make AMM report "no release available". (`gh release upload` infers the type from the extension, so a `.apk` filename is usually enough — verify it in the API response.)
- [ ] Release is **not** marked prerelease — AMM skips `prerelease: true`.
- [ ] `tag_name`, `name`, `body`, and `html_url` are all populated (AMM dereferences `tag!!` and `body!!`).
- [ ] Release APK is signed with **the same key as the AMM release APK**, so scenario A (prebuilt AMM downloads prebuilt Now Playing) keeps working with no certificate friction.
- [ ] Version ordering is sane: `tag_name` must be a dotted-numeric version (e.g. `1.3.6`), because AMM compares tags to decide whether a release is newer.

The maintainer publishes the releases — the agent does not need to create them, only to make sure the repo is ready for them and that §3.2/§4 checklists are satisfied.

---

## 5. Task 4 — documentation

- [ ] `README.md`: the note *"If you are building Now Playing yourself, you **must** also build Ambient Music Mod, since the signatures have to match for security reasons"* is now false. Replace it with an explanation that signatures no longer need to match, that AMM records and re-verifies the installed signer on every launch, and (if §2's change lands) the residual risk that any app can bind Now Playing's components.
- [ ] Document the `buildApkRelease` → `build/out-release.apk` contract from §3.1 so the AMM side and any human builder share one source of truth.

---

## 6. Explicitly out of scope

- Do **not** modify anything in `TheRealJK1116/AmbientMusicMod`.
- Do **not** change `applicationId` / package name — AMM binds `com.kieronquinn.app.pixelambientmusic` by name in ~15 places.
- Do **not** add a caller package/UID check inside Now Playing's code (that would be the *strong* fix for §2's trade-off, but it is a separate, larger change against smali/Java in an external codebase).
- Do **not** publish releases — that's the maintainer's job.

---

## 7. Acceptance criteria

1. `overlay/src/main/AndroidManifest.xml` shows `android:protectionLevel="normal"` on `com.kieronquinn.app.pixelambientmusic.ACCESS_SERVICE`; file remains well-formed XML; no other lines changed.
2. `buildApkRelease` existence and `build/out-release.apk` output path verified (or a build-only task added).
3. §3.3 blocking decision recorded in the PR description — either "assets on a release" or "user picks base.apk".
4. §4 release checklist verified against a real release response once one exists (or documented as pending).
5. README updated.
6. PR opened against `TheRealJK1116/NowPlaying` `main`, with the security trade-off from §2 written into the description.

## 8. Useful commands

```bash
# Inspect the current manifest
gh api repos/TheRealJK1116/NowPlaying/contents/overlay/src/main/AndroidManifest.xml --jq '.content' | base64 -d

# List Gradle tasks (run in a clone)
./gradlew tasks --all | grep -i apk

# Check whether a release asset carries the right content type
gh api repos/TheRealJK1116/NowPlaying/releases --jq '.[].assets[] | {name, content_type}'

# Check whether the native libs are tracked
git ls-files overlay/src/main/lib
```

## 9. What the AMM side is doing (for your awareness)

- Flipping `com.kieronquinn.app.ambientmusicmod.ACCESS_SERVICE` to `normal` in its own manifest.
- Pointing `GitHubProvider` at `TheRealJK1116/NowPlaying` (instead of `KieronQuinn/NowPlaying`).
- On launch, checking whether Now Playing is missing / has a newer release / no longer matches the signer fingerprint AMM recorded, then prompting the user to pick one of: **download prebuilt release**, **build with my keystore** (file picker), or **build with a generated key** (generated once, stored AES-GCM-encrypted with the key in the Android Keystore, fingerprint re-verified every launch).
- Running the §3 build pipeline on-device through Shizuku.
