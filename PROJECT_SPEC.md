# TeleVault product and architecture

## Vision

A calm Photos and Files experience backed by the user's own Telegram account, with separate Backup and Settings destinations. Intended for personal/family usability, with future provider extensibility. Free private-use Phase 1: no advertisements, analytics, payments, hosted service, bot backend, or automatic sharing. Independent from Telegram; its limits and terms apply.

Primary navigation is Photos, Files, Backup, and Settings. Files is the cloud document browser with search, name/date/size sort, nested logical folders, SAF upload, transfer progress/retry, verified download, secure open, and verified export. Users can create folders, rename them, navigate the hierarchy, and move uploaded files without re-uploading. Cloud deletion and bulk operations remain unavailable. Downloaded originals stay in app-private storage; export creates a user-selected copy.

## Current architecture

Single Android app module; Kotlin, Compose Material 3, MVVM/StateFlow, Hilt, Room, DataStore, Navigation Compose, Coil, MediaStore/Photo Picker/SAF, and WorkManager.

- `core/navigation`: app graph and current screen composables; move screen implementations into their feature packages as they grow.
- `core/common`: DI module; `core/security`: Android Keystore-wrapped TDLib database key.
- `feature/home`: ViewModel and UI action/state coordination.
- `domain/model`: provider-neutral cloud/auth/transfer models, transfer transition rules, validated versioned file captions.
- `domain/repository`: `CloudStorageProvider` and `AuthenticationRepository` boundaries.
- `domain/usecase`: recovery algorithm isolated for credential-free testing.
- `data/local`: Room files, logical folder foundation, transfers, backup confirmations, application metadata, and bounded opt-in MediaStore loading.
- `data/preferences`: DataStore onboarding, appearance, transfer constraints, per-account destination and creation intent.
- `data/repository`: queue/staging/hash/duplicate/recovery orchestration and a WorkManager worker using Hilt entry points.
- `telegram/client`: official JNI JSON binding adapter, one update receiver, request correlation, auth state mapping, version/commit guard, and sanitized errors.
- `telegram/storage`: private-channel validation, actual document sends, server acknowledgement, durable reference resolution, downloads, scan, and deletion.

Photos keeps the Room cloud list in memory for its lazy grid, but memoizes date sections and key positions. Local/cloud matching uses maps instead of repeated cross-list scans; thumbnail demand is calculated from the bounded visible-neighbor slice. Gallery badge state ignores byte-progress-only transfer updates. Room v3 adds an account/destination/date index through a non-destructive v2→v3 migration. Incremental Room paging remains a future option if physical-device profiles show the current 10,000+ item list exceeds memory or frame-time budgets.

## Storage and durability

An explicitly selected private channel owned by the user, with exactly one member, no public username, no linked discussion/direct-message chat, and auto-delete off. TeleVault never creates a destination without consent. A persisted creation intent prevents repeated automatic channel creation after a lost response. Existing destination references are per-account; after local data loss, discovery loads TDLib's main and archived lists before searching loaded chat titles for TeleVault candidates, then verifies each candidate. Users may explicitly supply a channel ID if the channel was renamed or cannot be discovered. Transient load/search failures stay errors and are never presented as an empty result.

Photos and all other files are sent as documents to preserve bytes. A `TeleVault/1` caption carries validated UUID, original display name, MIME, byte count, original timestamp when supplied by MediaStore/document providers, SHA-256, and logical folder path. Durable account/chat/message references are indexed in Room. Telegram file IDs are resolved again through messages for downloads; they are not the sole recovery key. Current selection timestamps are used where original creation metadata is unavailable.

Room is a cache, and DataStore's per-account destination ID is only a convenience. Reinstallation recovery authenticates the same account, discovers candidate channels from fully loaded main/archive lists, lets the user select a verified destination, and immediately pages only that history. Only valid TeleVault documents become cloud records. Each successful scan has a generation marker; pruning happens only after the complete scan and an account recheck. Unknown/malformed metadata is ignored rather than treated as a backup. Full-index scans currently precede duplicate verification and are intentionally conservative; scalable remote lookup is future work. The channel must retain `TeleVault` in its title for automatic discovery; known channel IDs remain a manual recovery path.

Logical folders are TeleVault metadata, not a native Telegram filesystem. Room stores stable folder IDs, parent links, timestamps, and account/destination scope. File captions store the logical path; moving a file or renaming a populated folder edits captions through TDLib without re-uploading the document, and a completed cloud-index rebuild reconstructs those paths. Rename intent is journaled in Room and retried during the next index rebuild after interruption. Empty folders have no file caption to carry them and remain local-only; they do not recover after local app data is lost. Legacy files with blank paths appear at root. Room migration 4→5 adds `folderId` to cloud files and a separate managed-folder table without removing the legacy folder table or existing file/transfer/backup rows. Cloud caption changes are remote operations and have not been live-verified.

## Transfers and backup

Durable states: QUEUED → PREPARING → UPLOADING/DOWNLOADING → VERIFYING → COMPLETED, with FAILED/CANCELLED exits and explicit requeue. PREPARING may complete a verified duplicate. Upload intent is persisted before sending to cover response-loss windows. A failed/interrupted transfer does not imply successful upload. An uncertain send is reconciled by scan before any user decision to select that file again. Download completion requires full size and SHA-256 agreement.

Manual and opt-in automatic photo/video backup use one account- and destination-scoped WorkManager/Room transfer path. Automatic backup starts off, requires a successful cloud index recovery, previews the initial count and folders, and uses MediaStore generation checkpoints on API 30+ with a date-watermark fallback on older Android versions, plus periodic full reconciliation and full scans after access/selection changes or invalid checkpoints. Changed MediaStore generations participate in candidate identity, so edits that retain a URI, filename, size, or timestamp can be reconsidered on supported versions. Unchanged generations are not enumerated during ordinary resume. Existing candidates and confirmed transfer records are reused; only an actual changed/new candidate creates a queue record. Each upload uses the existing private staging, SHA-256 duplicate check, durable-send marker, Telegram server acknowledgement, and resolvable-message verification. Runs are batched (10 uploads per worker), serialized by the transfer mutex, constrained by network/charging/storage, and use WorkManager foreground notifications. Android can defer or interrupt work; uncertain sends are reconciled before a resend, permissions may limit coverage, and no instant or continuous execution is promised. Checkpoints use existing app metadata; additive Room migration 3→4 adds a MediaStore generation field and source-URI lookup index while preserving all prior transfer, candidate, and cloud records.

Cloud media opens in the viewer and downloads to a private LRU cache before display/playback. Cache copies require exact size and a trusted caption SHA-256, are protected while viewed, and have selectable 256 MB–2 GB budgets. The cache budget covers only TeleVault's verified-media cache; it excludes TDLib's managed downloads and Coil previews. Video playback uses Android's player after full download; streaming is not implemented. A cloud record without a valid original hash is not automatically displayed as verified.

The Photos grid resolves Telegram document thumbnail metadata from each selected cloud message on demand, so thumbnail references remain recoverable after reinstall without Room schema changes. New image and video uploads attach a locally generated thumbnail using TDLib `inputThumbnail` (maximum 256 KiB); the gallery downloads Telegram thumbnail files up to 2 MiB. Visible items and six nearby entries are requested, with at most two in flight. The account-scoped thumbnail LRU is capped at 96 MiB and is cleared independently of original local media and Telegram cloud files. A missing/invalid image thumbnail can use an already cached, size/SHA-256 verified local original. For legacy visible images only, a verified full-file fallback is capped at 8 MiB per item and 16 MiB per process. Absent video thumbnails show a placeholder without downloading the original video.

## Security and privacy requirements

No external credential server or authentication logging. Official TDLib stores the session in app-private no-backup directories; Android Keystore wraps the random database encryption key. Native publisher provenance plus exact version/commit agreement are required. Never treat a native library's self-reported version as proof of trust. App backup and device transfer are excluded. Secrets remain outside source control. Screenshots/recents capture is disabled for personal media/authentication.

Photo access is opt-in and selected-photo aware. Uploads require an explicit picker/backup action. SAF exports require a verified cached copy. Original device files are never deleted. Files are never exposed by raw filesystem path: a narrowly scoped FileProvider exposes only retained verified downloads and grants read access to the selected viewer. Keep an independent backup; Telegram cloud storage is not end-to-end encrypted and is subject to account/retention/policy restrictions.

## Planned priorities

### Backup throughput constraints

Automatic queue ordering favors smaller items, with six-hour aging to prevent starvation. Before each automatic upload, the queue checks for explicitly user-selected uploads. Progress writes are rate-limited to 750 ms or 256 KiB, while completion persists the final count. The settings panel reports sampled current and batch-average throughput, confirmed files per minute, and confirmed bytes. ETA is omitted until a stable estimator is available. Upload concurrency remains one until a live one-versus-two upload benchmark demonstrates a sustained benefit without additional rate-limit failures. Telegram cooldowns are honored.

Telegram rate limits reuse the account-scoped `cooldown_<account>` Room metadata as the single source of truth. Known waits persist wall-clock and monotonic deadlines; the Backup screen derives an HH:MM:SS or MM:SS countdown at display time and refreshes it while foregrounded. Same-boot enforcement uses the monotonic deadline so a forward wall-clock adjustment cannot shorten the wait; after reboot the wait is conservatively rebased. Unknown waits show a waiting state without a fabricated countdown. A unique delayed WorkManager request uses the existing `backup-now` work name to resume eligible automatic backup after expiry; the UI timer never starts uploads.

1. Verify fresh-install destination discovery and automatic index rebuild against a disposable live Telegram file; the user reports live authentication and file transfers already succeeded.
2. Temporary disconnection, expired sessions, cancellation races, and process-death verification on an actual Android device.
3. Foreground long transfers, durable partial-send reconciliation, pagination for the cloud index/UI, and Telegram thumbnail caching.
4. Telegram thumbnail gallery loading is implemented with a bounded account-scoped local cache and message-based recovery. Cloud index/gallery paging, candidate retention policy, Android job-quota behavior, and real-device performance/rate-limit verification remain future work.
5. Future client-side encryption with an independent key-recovery design, albums, additional providers, and carefully consented family access. No sharing or encryption claims before those features exist.

## TDLib verification status (2026-10-26)

TeleVault pins TDLib 1.8.69 JSONJava at commit `ea3f69ce11aef458bfbb09869b809ede4447486f`. Official-source Android native libraries for `arm64-v8a` and `x86_64` are built and included in debug/release APKs; see `docs/TDLIB_INTEGRATION.md` for toolchain pins, hashes, and repeatable build instructions. Source/schema verification and native artifact inspection passed. The x86_64 emulator previously loaded JNI and confirmed the pinned version and commit; a later Android 17 x86_64 16 KB emulator run crashed in the native smoke test and needs investigation on the earlier supported emulator image. The user reports successful live login/upload/download; fresh-install recovery remains to be validated.
