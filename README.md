# TeleVault

An independent Android app for browsing and backing up original files through your own Telegram account. Manual uploads remain available; an opt-in automatic photo/video backup is now implemented in code and awaits real-device validation. Kotlin, Compose Material 3, MVVM/StateFlow, Hilt, Room, DataStore, Navigation Compose, Coil, and WorkManager. Package: `com.allen.televault`; Android 8.0/API 26+.

**Current readiness:** the app includes TDLib 1.8.69 JSONJava native libraries built from the pinned official source for `arm64-v8a` and `x86_64`. Both are packaged in the APK. The x86_64 Android emulator loaded JNI successfully and confirmed the reported version and commit. The user has reported successful real Telegram login, upload, and download. Reinstall recovery previously failed and is being addressed by loading TDLib's main and archived chat lists before searching; the updated recovery path still needs a live reinstall test. There is no production mock backend or demo cloud data.

## Implemented

- Four-screen first-run onboarding, persistent light/dark/system appearance, Photos/Files/Backup/Settings navigation.
- Opt-in MediaStore browsing (up to 500 recent granted images/videos), Android selected-photo access, and permission-free Photo Picker for manual upload selection.
- Date-grouped adaptive photo grid, image viewer with pinch zoom and paging, local/cloud labels; Telegram document thumbnails load for visible cloud items and nearby prefetch items, with retryable error states for failed image loads.
- Files search, name/date/size sorting, list/grid, nested folder navigation, folder creation/rename, and move for uploaded documents. Moving and renaming update TeleVault metadata captions without re-uploading file bytes. Tapping a cloud image or video opens the existing in-app viewer/player; media is downloaded, size/SHA-256 verified, and held in the bounded temporary viewing cache before display/playback. A verified retained download is reused directly. Other document types keep the existing Download & verify, Open, and export flow. Cloud deletion and bulk actions are not exposed.
- Backup screen leads with completed-versus-discovered progress and clear paused/waiting/error states, followed by existing setup controls and individual transfers. Percent/counts come from actual backup candidates and completed records.
- Telegram rate limits appear in Backup as a live countdown using the persisted account cooldown; an exact wait schedules one delayed WorkManager resume, while an unknown wait is shown without an invented duration.
- Room records scoped by Telegram account/destination, durable transfer queue, hash duplicate detection, persisted progress, cancel and explicit retry/reconciliation. Interrupted uploads are checked by their durable Telegram message reference and cloud metadata; if they remain uncertain, retry requires the user to confirm the file is absent from the storage channel.
- Folder metadata uses Room-managed stable IDs and parent relationships. File paths are recovered from private Telegram captions after a cloud-index rebuild; interrupted folder renames keep a Room recovery marker for that rebuild. Empty folders are local-only and are not restored after app data loss. Folder caption updates are implemented but await live Telegram validation.
- Real TDLib JSON authorization adapter: initialization, phone, code, password, email/code, restored sessions, logout/cancellation, and explicit unsupported-state errors.
- Private single-member owner-only channel validation, explicit creation consent, discovery after loading main and archived TDLib chat lists, and durable ambiguous-creation protection.
- Document uploads with original bytes, versioned recovery captions, server-acknowledged message references, SHA-256 verified downloads retained in app-private storage, FileProvider-based Open, and Android document-picker export.
- Full designated-channel index reconstruction; a partial/failed scan never prunes prior cached records.
- Automatic backup code: explicit initial count/folder confirmation, MediaStore generation-based incremental discovery on API 30+ (date-watermark fallback on API 26–29), periodic and invalid-checkpoint full reconciliation, per-account/destination Room candidates, persistent batching over the existing Telegram transfer pipeline, Wi-Fi/charging constraints, foreground worker notification, pause/resume and dashboard counts. Unchanged generation records are reused without queue recreation; generation changes produce a new candidate for content verification. It remains off until explicitly enabled and waits for cloud recovery.
- Cloud images and videos open in the viewer and download automatically. Size and SHA-256 must pass before display; verified media uses a configurable 256 MB–2 GB private LRU cache. Viewing data stays in cache and is not recorded as an offline download. Videos play after full download. No streaming claim is made.
- Android Keystore-wrapped TDLib database encryption key, disabled OS backups, no credentials in logs, and private session/staging storage.

Automatic backup, automatic media viewing, and video playback are implemented code, **not successful live-device/background verification**. See [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md).

## Build and run

Open this folder in Android Studio. The existing AGP 9.3.3, Gradle 9.5.0, Kotlin Compose plugin 2.2.10, and SDK 37 configuration is preserved. The wrapper daemon configuration requests JDK 25. Install the matching SDK/build tools, accept licenses, and allow Gradle to resolve dependencies from Google Maven/Maven Central.

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:assembleDebugAndroidTest
# With a connected phone or configured emulator:
.\gradlew.bat :app:connectedDebugAndroidTest
```

Install `app/build/outputs/apk/debug/app-debug.apk` or run `app` from Android Studio. A build without Telegram configuration remains useful for navigation, onboarding, appearance, and opt-in local photo browsing. Settings explains the missing connection setup.

Validation on 2026-10-27 for the My Drive media viewer update: debug and unsigned release builds, **104 JVM tests**, lint, Android test APK assembly, and `git diff --check` passed. Instrumentation compiled but was not run because `adb` is unavailable in the build environment. The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. No device was installed or operated. Telegram cooldown display and automatic resume have not been live rate-limit tested. The user reports that Telegram login, upload, and download work; updated recovery and automatic-backup behavior still need live account/device verification.

## Telegram API configuration — keep this local

1. Sign in at **https://my.telegram.org** and open **API development tools** to create your application: https://my.telegram.org/apps. Official instructions: https://core.telegram.org/api/obtaining_api_id.
2. Copy `telegram.properties.example` to **`telegram.properties` in the project root**.
3. Set `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` in that local file. Environment variables with the same names override it.
4. Rebuild the app. Do not paste credentials into chat, put them in Android resources, or commit the local file. API configuration is embedded in the installed app as required by Telegram, so APKs should also be shared thoughtfully; it is not an APK-proof secret store.

## TDLib native setup

Read **[docs/TDLIB_INTEGRATION.md](docs/TDLIB_INTEGRATION.md)** before installing a library. No suitable general-purpose, version-verifiable official Android binary was found during this implementation. The official `tdlib/td` releases API returned no releases. Telegram X's official prebuilt bundle explicitly discourages use outside Telegram X and uses a different interface/version; it has not been substituted.

The checked-in official JSON Java binding and schema come from exactly **TDLib 1.8.69**, commit **`ea3f69ce11aef458bfbb09869b809ede4447486f`**. Gradle checks both source hashes. The app checks native `version` **and** `commit_hash` before setting authentication parameters. A binary of the same version with a different commit is rejected.

The native libraries in `app/src/main/jniLibs/` were built from the pinned official TDLib commit with the **JSONJava** interface. The repeatable WSL build script and exact tool/source hashes are documented in [docs/TDLIB_INTEGRATION.md](docs/TDLIB_INTEGRATION.md). A plain `libtdjson.so` or `libtdjni.so` is not interchangeable. No native compilation is attempted by the app's ordinary Gradle build.

## First live verification

After native/API setup: open Settings, authenticate an **existing** Telegram account, choose an existing eligible channel or explicitly approve creation, then choose a small document from Drive. Verify its transfer completes and the original appears in that channel. Download it and save the verified copy; compare its SHA-256 to your original. Close/reopen the app. Finally clear app data or reinstall, reconnect the same account, select the original channel, and rebuild the cloud index. Do this with noncritical test files before trusting important memories.

## Limits and behavior

- TeleVault is not affiliated with Telegram. Telegram's terms, account restrictions, API rate limits, and file-size policies apply. Storage is not guaranteed unlimited or permanently free.
- Regular Telegram cloud documents are **not end-to-end encrypted**. TeleVault does not implement client-side file encryption yet. Keep another backup.
- Only the destination you choose is scanned for stored messages. Discovery loads TDLib's main and archived chat lists, searches loaded chats for names containing TeleVault, then validates each candidate as a private owner-only channel. It does not read unrelated conversation histories. An explicitly supplied existing channel ID can also be validated and selected. Selecting a verified destination starts a cloud index rebuild, and Settings retains an explicit Rebuild cloud index action for later retries.
- Only TeleVault version-1 document captions are reconstructed. Editing/removing captions or deleting the channel can prevent recovery. Empty logical folders are not recoverable in this phase. Verified downloads are kept in app-private storage; use Save a verified copy to export a copy outside TeleVault. App-private downloads are removed if app data is cleared or the app is uninstalled.
- A conservative **2,000,000,000-byte** file limit applies; actual account restrictions may be lower. Files stage in private storage and need sufficient local free space.
- Transfers use a serial WorkManager pipeline and obey Wi-Fi/charging constraints. Automatic backup runs in bounded batches and uses foreground notifications; Android may defer or stop it. Long uploads remain subject to Android 15/16 foreground/job quotas and OEM background limits. No continuous execution is promised.
- Cancellation stops local work. Telegram may already have accepted an upload, so the app reconciles its durable message reference before any retry and never blindly resends an uncertain upload.
- A persistent ambiguous channel-creation marker prevents duplicate channels. If Telegram did not create a channel, resolve this manually before clearing the marker/application preferences; automatic repeated creation is intentionally disabled.
- Cloud grid thumbnails use Telegram document thumbnails when available (including thumbnails recovered from Telegram messages after reinstall); new image and video uploads include a small thumbnail through TDLib's `inputThumbnail`. Missing thumbnails can use a locally cached verified image original. Legacy cloud images without either preview can use a controlled full-file fallback only while visible, capped at 8 MiB per image and 16 MiB per app process, with size and SHA-256 verification. Requests are limited to visible items plus six nearby gallery entries, two at a time, and each downloaded source thumbnail is capped at 2 MiB. The account-scoped thumbnail cache uses a 96 MiB LRU budget. Missing video thumbnails remain placeholders; original videos are never fetched to create a preview.
- Cloud-only gallery cells no longer try an old `localPath` as an unverified preview. Transient thumbnail reads retry at most three times; Telegram flood waits use the account cooldown. A stale message metadata reference triggers a targeted lookup and in-place Room refresh, preserving backup history. Failed previews show Retry; device-media load failures offer a MediaStore refresh. Failed downloads can be retried from the viewer or transfer list and still require size and SHA-256 verification. Deleted/inaccessible Telegram messages and removed local originals require manual recovery. These paths have not been checked against individual phone errors.
- The configurable verified-media cache excludes Coil previews and TDLib-managed files. Clearing it never removes device originals, cloud messages, sessions, or TDLib downloads. OS data backup and device transfer exclude app data.

Automatic uploads remain serialized through the existing transfer gate. Progress is persisted to Room at most every 750 ms or 256 KiB (and at completion), while the Backup screen reports sampled current and batch-average bytes/second, confirmed files/minute, and confirmed bytes. The queue favors smaller items but promotes items waiting six hours to avoid starvation. There is no measured one-versus-two-upload benchmark yet, so concurrency remains one; Telegram cooldowns remain authoritative and are never bypassed. Thumbnail downloads use a separate bounded request pool and may still share device/network resources. See [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md) for the current verification state.

The Photos gallery caches its sorted month sections and key-to-position index, uses lookup maps when joining local media to cloud files/transfers, and only examines the bounded visible-neighbor range when requesting thumbnails. Local items query durable upload history for the current MediaStore URIs, independently of the Backup screen's 300-row transfer feed. A local tile is joined to a cloud tile only when a completed upload reference, scoped account/destination metadata, and the available local-version signature agree; uncertain matches remain visible separately. Gallery history lookup was indexed in Room migration 5→6. These source-level changes target repeated main-thread work; they do not establish frame-time or ANR improvements. The 10,000+ cloud-file list still loads from Room as a whole, and device scrolling/startup/backup-active performance require physical-device profiling.

More architecture and future work: [PROJECT_SPEC.md](PROJECT_SPEC.md). Development rules: [AGENTS.md](AGENTS.md).
