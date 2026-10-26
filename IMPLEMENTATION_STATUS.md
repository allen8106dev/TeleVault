# Implementation status

Updated: 2026-10-26, Asia/Calcutta.

## Completed application code

- Package/build preservation, API 26 minimum, Hilt DI, MVVM/StateFlow, Navigation Compose.
- Four onboarding pages and DataStore completion; persistent light/dark/system theme and transfer constraints.
- Photos/Files/Backup/Settings navigation; opt-in bounded MediaStore browsing, Android selected-photo access and Photo Picker/SAF.
- Space-efficient photo grid/viewer, Files search/sort/list/grid/multi-select/details, picker upload, deletion confirmation, recovered logical folder browsing, visual backup progress and transfer errors.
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

**Telegram status:** matching official-source native libraries are built and packaged (details and hashes in `docs/TDLIB_INTEGRATION.md`). The user reports successful real Telegram login, upload, and download. Updated discovery/index rebuilding and Phase 3 behavior have not yet been exercised against the live account/device. Unit tests are not live Telegram verification.

## Partial and missing

- Automatic backup is implemented in code as documented in the Phase 3 update below; live and background behavior are still unverified.
- Photos browsing shows at most 500 granted device items. Automatic backup scanning is paged, but has no overall library cap. Cloud metadata currently loads its Room list rather than Paging.
- Cloud thumbnails now resolve from Telegram document thumbnail metadata on the message when a visible gallery window requests them. Requests are limited to visible items plus six nearby entries, with two concurrent requests and a 2 MiB per-thumbnail cap. Files are account scoped in a 96 MiB LRU cache. Missing image thumbnails can be generated from an already cached, size/SHA-256 verified original; missing video thumbnails use a placeholder. Full originals are never downloaded for thumbnail generation. Gallery/index paging remains absent. In-app video playback downloads the full file first; streaming is missing.
- Recovered folder paths can be browsed. Rename, move, folder creation, empty-folder cloud persistence, and albums are missing.
- Transfer constraints apply to scheduled work. Automatic batches use foreground WorkManager execution; Android job quotas, the eight-minute Telegram operation timeout and OEM background limits remain.
- Uncertain sends are deliberately conservative: reconciliation can recover a found object but will not automatically resend when the outcome remains ambiguous.
- Discovery looks for `TeleVault` in TDLib-loaded main and archived chats. If a channel is renamed so its title no longer contains `TeleVault`, enter its known channel ID in Settings. The pinned schema does not expose an API to enumerate all custom folders for loading.
- Verified-media cache usage/clear is bounded by the selected budget. Coil previews and TDLib file storage remain separate; Telegram quota telemetry is not implemented.
- Unsupported Telegram authorization requirements (registration, premium purchase, other-device confirmation/passkeys) receive an explicit explanation; use an existing account with a supported login flow.

## Known issues and remaining risks

- A process crash between inserting a queued Room row and scheduling its WorkManager request can leave an orphaned QUEUED row. Cancel it and explicitly retry; startup queue reconciliation is future work.
- Gallery matching merges a local item with a cloud copy when the account, destination, stable MediaStore metadata identity and byte size agree. Changed or unavailable local identities can still appear as separate items.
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

## Phase 3 implementation update (2026-10-26)

The following Phase 3 capabilities have now been added to the codebase. They are **implemented but not yet verified on a real device or live Telegram account**:

- Automatic backup defaults off. Setup requires a ready Telegram account, selected storage destination, completed cloud-index generation, media permission request, initial eligible count, album/folder selection, and a final explicit confirmation.
- MediaStore scanning runs on IO, includes image/video choice, folder filtering, pending/trashed exclusion, permission rechecks and incremental modified/added timestamps. It processes pages of 100 rather than materializing the entire library. Selected-photo access is reported as limited; individual Photo Picker/manual uploads remain available. Full scanning is revisited at least daily and after access changes; WorkManager periodic work is a minimum 15-minute interval, not an immediate-execution promise.
- Room migration 1→2 adds account/destination-scoped discovered-candidate records. Stable local metadata identity avoids repeat enqueue for unchanged media; changed metadata is re-evaluated and SHA-256 plus verified remote message resolution decides content duplicates. Candidate inserts and queue rows are transactional. Batches contain at most ten queued transfers and use the existing verified Telegram uploader. A failed or ambiguous pending send is reconciled by a destination history scan and never automatically resent. Automatic retry is bounded to three transient attempts and honors parsed Telegram wait intervals.
- WorkManager workers use foreground transfer notifications and network, charging, and storage constraints. Android may defer work and Android 15/16 plus device-maker background limits still apply. There is no claim of continuous or instant backup. Sign-out and storage switching suspend the prior automatic policy. Device originals are never removed.
- Tapping a cloud image/video keeps the viewer open while downloading automatically, reports progress, checks size and SHA-256, caches the verified bytes, and shows an actual error with Retry/Cancel. Older records without a trusted hash are rejected for automatic display. Video playback is after full download; progressive streaming is not implemented.
- A private verified-media LRU supports 256 MB, 512 MB, 1 GB and 2 GB limits. Active viewer leases are protected. Low space, failed download, hash mismatch and cache clear are handled. The limit covers only this verified cache; Coil previews and TDLib-managed downloads have separate storage.
- Backup counts, visual completion progress, last verified completion, last index rebuild, current activity, account/destination, constraints, limited-access hint, pause/resume, back-up-now, and failed-item safe retry are exposed on Backup. Network, cache, and account controls remain in Settings.

Automated coverage added for backup identity/account isolation, metadata changes, duplicate names, folder/video filtering, partial media access, failed-scan checkpoint safety, uncertain-send requeue rules, verified-media cache reuse/corruption/missing hashes/size/budget/leases/cancellation, and Room candidate/transfer transactions and counts.

Phase 3 validation: debug and unsigned release APK builds passed; all **61 JVM tests passed**; `lintDebug` passed with 14 advisory warnings (dependency update notices, storage-space API suggestion, and KTX usage); `assembleDebugAndroidTest` passed. `git diff --check` passed. Both ADB emulator transports were offline, so instrumented tests were not run. No live periodic upload, permission-revocation, process-death, low-storage, Telegram rate-limit, reinstall/reconciliation, notification, video playback, or cache behavior has been user-tested. Cloud viewing requires a trustworthy SHA-256; an older item without one cannot be automatically verified. The current media UI can select folders included in the initial preview; changing the set requires disabling and repeating setup. The manual picker remains available when permission is declined.

Cloud thumbnail implementation: Photos now requests thumbnails for visible items and six nearby gallery entries, with at most two in-flight requests. Telegram document thumbnail metadata is resolved from the durable chat/message reference on demand, so reinstall recovery uses Telegram message state rather than relying on Room thumbnail columns or old file IDs. New image/video uploads attach a locally generated preview via TDLib `inputThumbnail` (at most 256 KiB); existing Telegram thumbnails are preferred when available and each downloaded source is limited to 2 MiB. The account-scoped LRU disk cache is capped at 96 MiB. Missing Telegram thumbnails use an existing verified local image original when available. As a limited legacy-image fallback, only a visible image up to 8 MiB can trigger a full download; app-process fallback bandwidth is capped at 16 MiB and the original must pass size/SHA-256 verification. Missing video thumbnails remain placeholders; full video originals are never fetched to create previews. **Validation on 2026-10-26:** 69 JVM tests passed; `assembleDebug`, `assembleRelease`, `lintDebug`, and `assembleDebugAndroidTest` passed; TDLib source verification also passed. Instrumented tests and live Telegram/device thumbnail availability, scrolling smoothness, bandwidth, and rate limiting still require real-device verification.

## Backup throughput update (2026-10-26)

Static audit confirms one active provider operation at a time via `VaultRepository`'s one-permit operation gate; the automatic worker processes batches of at most ten, while user-selected transfers have individual WorkManager requests. TDLib reports per-file upload progress; the app previously wrote each callback to Room. Progress persistence is now limited to the first update, every 750 ms or 256 KiB, and completion. Automatic work checks for queued user-selected uploads before starting another item. Within each bounded candidate page, smaller files run first and items waiting six hours are aged ahead of the size preference.


## UI simplification update (2026-10-26)

Primary navigation is now Photos, Files, Backup, and Settings. The existing Drive browser is relabeled Files; its search, sorting, logical folders, picker upload, download, and confirmed deletion remain available. Backup now leads with completed-versus-discovered progress, percentage only when there is a known denominator, short state messaging, accessible pause/resume and setup controls, then the existing transfer list. Settings no longer repeats backup status or controls; account/storage, network, appearance, cache, and about remain available. Photos loses the redundant screen heading so the gallery receives more space. Navigation continues to use saved/restored tab state.

On 2026-10-26 the debug and release APKs, 73 JVM tests, lint, Android test APK assembly, TDLib source verification, and `git diff --check` passed; lint reported 0 errors and 16 warnings. The final connected test run passed the updated navigation test on the Android 17 AVD but failed the TDLib native smoke test and stopped the remaining tests. Installing the test APK on the connected M2101K7BI device was rejected by Android (`INSTALL_FAILED_USER_RESTRICTED`); another emulator remained unauthorized. The native libraries were not changed. No live Telegram, background reliability, or performance claim follows from these checks.

## Responsiveness audit (2026-10-26)

Source inspection confirmed a high-cost Photos gallery rebuild: for up to 500 device photos, gallery composition linearly searched the transfer list and cloud-file list per photo. With a 10,278-row cloud index, fallback matching alone could examine roughly 5.1 million rows per rebuild, before sorting and month grouping. The thumbnail viewport collector also searched the full gallery for each visible key, recreated the full key list, and filtered the full gallery on each scroll emission. These are confirmed algorithmic costs in the implementation; no device timing or ANR trace was available to prove they caused the reported ANRs.

The gallery now constructs account/destination-scoped lookup maps, caches sorted date sections and key positions, and forms thumbnail requests from only the bounded visible-neighbor slice. Byte-progress-only Room updates are projected out of gallery badge state, so upload progress does not rebuild the gallery list. MediaStore scans triggered by startup, permission callback, and Activity resume are deduplicated while a scan is active. An additive Room 2→3 migration creates an index matching the account/destination/date gallery query; an instrumented regression test checks a v2 cloud record survives. No backup record, duplicate check, upload verification, or Telegram cooldown behavior changed. The 10,000+ cloud metadata list remains a whole-list Room flow; Paging 3 is not yet implemented.

No before/after startup, frame-time, memory, or throughput measurements were obtained. No ANR trace was captured. On 2026-10-26, `:app:assembleDebug`, `:app:assembleRelease`, `:app:testDebugUnitTest` (**75 tests passed**), `:app:lintDebug` (0 errors, 16 warnings), `:app:assembleDebugAndroidTest`, TDLib source verification, and `git diff --check` passed. `:app:connectedDebugAndroidTest` was attempted on the authorized Android 17 AVD but the instrumentation process crashed before running any tests (0/0); the second emulator was unauthorized. This does not verify runtime responsiveness.

Physical-device validation procedure: install the debug APK over the existing installation without clearing app data; use the same account, destination, permission scope, and 10,278-item library. Capture a cold launch through first visible thumbnails and repeat the exact run with Android Studio System Trace/CPU and Memory profiling. Record time to first content, frame jank during a fixed gallery scroll, peak memory, and navigation return time. Repeat with backup paused and then active while the same network is stable; record completed files/minute, uploaded bytes/second, battery and thermal state. Preserve Logcat/bugreport immediately if an ANR occurs. Compare old and new APKs on the same device and repeat each scenario several times before attributing improvement. Do not clear app data or Telegram sessions for this test.
