# Implementation status

Updated: 2026-10-26, Asia/Calcutta.

## Completed application code

- Package/build preservation, API 26 minimum, Hilt DI, MVVM/StateFlow, Navigation Compose.
- Four onboarding pages and DataStore completion; persistent light/dark/system theme and transfer constraints.
- Photos/Drive/Transfers/Settings using repositories; opt-in bounded MediaStore browsing, Android selected-photo access and Photo Picker/SAF.
- Image grid/viewer, file search/sort/list/grid/multi-select/details, deletion confirmation, recovered logical folder browsing, progress and error UI.
- Room files/transfers/folders/backup records/app metadata; account/destination scoping and exported schema.
- WorkManager manual queue, private staging, streaming SHA-256, conservative 2 GB limit, free-space checks, duplicate verification, explicit retry/cancel/reconciliation.
- Keystore-wrapped TDLib database encryption key, disabled OS backup/device transfer, private sessions, no sensitive logs or production mocks.
- Versioned recovery captions and recovery use case with safe final pruning after a complete scan.
- Official TDLib binding/schema pinned by source hashes; native version and commit checked at initialization.
- README, architecture spec, future-agent rules, exact TDLib provenance and setup requirements.

## Implemented but not live verified

- Real TDLib initialization/auth (phone, code, password, email, restore/logout/cancel).
- Single-member private-channel discovery/validation/consented creation and durable ambiguous-creation guard.
- Actual document send, TDLib progress, server acknowledgement, durable message verification, download/cancellation, hash verification, and confirmed deletion.
- Reinstall recovery from designated-channel history; updated discovery loads TDLib main and archive lists and starts index rebuilding after the user selects a verified destination. This updated behavior is code-only until live reinstall validation.

**Telegram status:** matching official-source native libraries are built and packaged (details and hashes in `docs/TDLIB_INTEGRATION.md`). The user reports successful real Telegram login, upload, and download. The reported uninstall/reinstall recovery failure motivated the current fix; updated discovery and automatic index rebuilding have not yet been exercised against the live account. Unit tests are not live Telegram verification.

## Partial and missing

- Manual backup/confirmed-record foundation exists; periodic automatic backup and a dedicated BackupRepository are not implemented.
- MediaStore loads at most 500 granted items. Cloud metadata currently loads its Room list rather than Paging; full scans are not yet optimized for very large libraries.
- Cloud thumbnails require downloaded originals. In-app video playback is missing; image pinch zoom/paging is basic.
- Recovered folder paths can be browsed. Rename, move, folder creation, empty-folder cloud persistence, and albums are missing.
- Transfer constraints apply at enqueue time. Foreground long-transfer support is missing; eight-minute network timeout and WorkManager limits apply.
- Uncertain sends are deliberately conservative: reconciliation can recover a found object but will not automatically resend when the outcome remains ambiguous.
- Discovery looks for `TeleVault` in TDLib-loaded main and archived chats. If a channel is renamed so its title no longer contains `TeleVault`, enter its known channel ID in Settings. The pinned schema does not expose an API to enumerate all custom folders for loading.
- Cache usage/clear covers previews, not TDLib file storage. Storage quota telemetry and detailed last-backup status are not implemented.
- Unsupported Telegram authorization requirements (registration, premium purchase, other-device confirmation/passkeys) receive an explicit explanation; use an existing account with a supported login flow.

## Known issues and remaining risks

- A process crash between inserting a queued Room row and scheduling its WorkManager request can leave an orphaned QUEUED row. Cancel it and explicitly retry; startup queue reconciliation is future work.
- The combined gallery can show separate local and cloud tiles for the same original; status labels distinguish their source, but visual merging is not implemented.
- Live post-reinstall discovery/index reconstruction, authorization edge cases, remote deletion confirmation, and process-death/network-interruption behavior still need real-account/device validation. Unit tests are not a substitute for those checks.

## Verification (2026-10-26)

- No suitable general-purpose official prebuilt was available, so the native libraries were built from the exact pinned TDLib source using its Android JSONJava CMake interface. No third-party binary was used.
- `app/src/main/jniLibs/arm64-v8a/libtdjsonjava.so` and `x86_64/libtdjsonjava.so` were inspected as ELF64 for the expected architectures, SONAME, Android system dependencies, and 16 KB page alignment. Their SHA-256 hashes and build receipt are in `docs/TDLIB_INTEGRATION.md` and ignored local build logs.
- Debug and unsigned release APKs built and contained both ABI libraries. Pinned binding/schema verification passed.
- Baseline JVM suite: **38 tests passed**. Android lint passed. Android test APK compilation passed.
- Instrumented suite: **8 tests passed**, including the native JNI smoke test on an Android API 37 x86_64 emulator. It loaded `libtdjsonjava.so`, checked TDLib version and commit at runtime, and exercised JSONJava client creation/close without `UnsatisfiedLinkError` or JNI errors. Seven existing app tests also passed. The onboarding navigation test was adjusted to wait for its asynchronous DataStore update before asserting the home screen.
- Actual Telegram login, upload, and download have been reported successful by the user and were not independently repeated in this session. Post-reinstall discovery and index reconstruction remain **not verified against Telegram**. Current recovery code passed builds and JVM tests; only live verification remains.

### Recovery fix verification (2026-10-26)

- Root cause: the destination ID is stored only in per-account DataStore and the file index only in Room. Both disappear on uninstall. Existing discovery called `searchChatsOnServer` before loading chats; the pinned schema defines this as a search over chats already known to TDLib. After reinstall the relevant private channel may not be known, so discovery returned no candidate. Selecting a destination also did not rebuild Room automatically.
- Recovery now loads every page of TDLib's main and archived lists, then uses local `searchChats` over the populated chat cache. Only verified owner-only private channels are offered. 404 means list exhaustion; other Telegram/network errors propagate. Discovery happens after authentication if no local destination restores. Selecting a candidate starts index reconstruction immediately; completed generation scans remain idempotent and partial scans preserve the prior index. No destination is auto-created or auto-selected.
- Debug/release builds, `testDebugUnitTest` (**44 tests passed**, including 6 new chat-list discovery tests), `lintDebug`, and `assembleDebugAndroidTest` passed.
- `connectedDebugAndroidTest` on the only authorized emulator (`sdk_gphone16k_x86_64`, Android 17, 16 KB page image) did **not** complete: the native JNI smoke-test process received SIGABRT inside `libtdjsonjava.so`; two instrumented tests completed and passed before the runner stopped. The remaining five did not complete. This image differs from the earlier Android API 37 emulator run documented above; investigate the native crash on a supported emulator image. The recovery changes do not touch native code.
- The user reports real login, upload, and download work. No live destination discovery, index reconstruction, or reinstall recovery was performed in this session. These still require account-level verification; fake-provider tests do not establish live recovery.

## Next highest priority

Repeat the reported uninstall/reinstall scenario with the same Telegram account and a disposable image. Verify destination discovery, selection, index reconstruction, and download/hash after recovery. Prioritize resulting bugs over additional UI features.
