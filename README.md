# TeleVault

An independent Android app for browsing and manually backing up original files through your own Telegram account. Kotlin, Compose Material 3, MVVM/StateFlow, Hilt, Room, DataStore, Navigation Compose, Coil, and WorkManager. Package: `com.allen.televault`; Android 8.0/API 26+.

**Current readiness:** the app includes TDLib 1.8.69 JSONJava native libraries built from the pinned official source for `arm64-v8a` and `x86_64`. Both are packaged in the APK. The x86_64 Android emulator loaded JNI successfully and confirmed the reported version and commit. The user has reported successful real Telegram login, upload, and download. Reinstall recovery previously failed and is being addressed by loading TDLib's main and archived chat lists before searching; the updated recovery path still needs a live reinstall test. There is no production mock backend or demo cloud data.

## Implemented

- Four-screen first-run onboarding, persistent light/dark/system appearance, Photos/Drive/Transfers/Settings navigation.
- Opt-in MediaStore browsing (up to 500 recent granted images/videos), Android selected-photo access, and permission-free Photo Picker for manual upload selection.
- Date-grouped adaptive photo grid, image viewer with pinch zoom and paging, local/cloud labels; original video download, without an in-app video player.
- Drive search, sorting, list/grid, multi-selection, file details, confirmed deletion, and browsing recovered logical folder metadata. Rename/move/folder creation are not implemented.
- Room records scoped by Telegram account/destination, durable transfer queue, hash duplicate detection, persisted progress, cancel and explicit retry/reconciliation.
- Real TDLib JSON authorization adapter: initialization, phone, code, password, email/code, restored sessions, logout/cancellation, and explicit unsupported-state errors.
- Private single-member owner-only channel validation, explicit creation consent, discovery after loading main and archived TDLib chat lists, and durable ambiguous-creation protection.
- Document uploads with original bytes, versioned recovery captions, server-acknowledged message references, SHA-256 verified downloads, and Android document-picker export.
- Full designated-channel index reconstruction; a partial/failed scan never prunes prior cached records.
- Android Keystore-wrapped TDLib database encryption key, disabled OS backups, no credentials in logs, and private session/staging storage.

The cloud capabilities above describe implemented code, **not successful live Telegram verification**. See [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md).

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

Verified on 2026-10-26: debug/release builds, **44 JVM tests**, lint, and Android test APK assembly passed. The prior Android API 37 x86_64 run passed all **8 instrumented tests** and loaded the pinned native library. The current authorized Android 17 16 KB emulator passed two instrumented tests but crashed during the native smoke test; see [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md). The user has reported that Telegram login, upload, and download work. Updated recovery code passed compilation and JVM coverage, but the reinstall flow still needs live account verification.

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
- Only TeleVault version-1 document captions are reconstructed. Editing/removing captions or deleting the channel can prevent recovery. Empty logical folders are not recoverable in this phase.
- A conservative **2,000,000,000-byte** file limit applies; actual account restrictions may be lower. Files stage in private storage and need sufficient local free space.
- Manual transfers use WorkManager, run serially, and obey preferences captured when queued. There is an eight-minute network-operation timeout and Android may stop a worker. Large/slow transfers require a future foreground-service design. No continuous/background automatic backup is promised or enabled.
- Cancellation requests TDLib cancellation/revocation where possible. If a send result is lost, the transfer says so; retry scans first and never blindly resends an upload with an uncertain result. Check the approved channel before selecting that file again.
- A persistent ambiguous channel-creation marker prevents duplicate channels. If Telegram did not create a channel, resolve this manually before clearing the marker/application preferences; automatic repeated creation is intentionally disabled.
- Cloud thumbnails require a locally downloaded original in Phase 1. Device thumbnails use Coil's bounded image decoding. No fake thumbnails or placeholder cloud photos are shown.
- Device originals are never automatically removed. Clear cache removes Coil/preview cache, not TDLib sessions or stored downloads. OS data backup and device transfer exclude app data.

More architecture and future work: [PROJECT_SPEC.md](PROJECT_SPEC.md). Development rules: [AGENTS.md](AGENTS.md).
