# TeleVault product and architecture

## Vision

A calm Photos + Drive experience backed by the user's own Telegram account. Intended for personal/family usability, with future provider extensibility. Free private-use Phase 1: no advertisements, analytics, payments, hosted service, bot backend, or automatic sharing. Independent from Telegram; its limits and terms apply.

## Current architecture

Single Android app module; Kotlin, Compose Material 3, MVVM/StateFlow, Hilt, Room (five entities), DataStore, Navigation Compose, Coil, MediaStore/Photo Picker/SAF, and WorkManager.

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

## Storage and durability

An explicitly selected private channel owned by the user, with exactly one member, no public username, no linked discussion/direct-message chat, and auto-delete off. TeleVault never creates a destination without consent. A persisted creation intent prevents repeated automatic channel creation after a lost response. Existing destination references are per-account; after local data loss, discovery loads TDLib's main and archived lists before searching loaded chat titles for TeleVault candidates, then verifies each candidate. Users may explicitly supply a channel ID if the channel was renamed or cannot be discovered. Transient load/search failures stay errors and are never presented as an empty result.

Photos and all other files are sent as documents to preserve bytes. A `TeleVault/1` caption carries validated UUID, original display name, MIME, byte count, original timestamp when supplied by MediaStore/document providers, SHA-256, and logical folder path. Durable account/chat/message references are indexed in Room. Telegram file IDs are resolved again through messages for downloads; they are not the sole recovery key. Current selection timestamps are used where original creation metadata is unavailable.

Room is a cache, and DataStore's per-account destination ID is only a convenience. Reinstallation recovery authenticates the same account, discovers candidate channels from fully loaded main/archive lists, lets the user select a verified destination, and immediately pages only that history. Only valid TeleVault documents become cloud records. Each successful scan has a generation marker; pruning happens only after the complete scan and an account recheck. Unknown/malformed metadata is ignored rather than treated as a backup. Full-index scans currently precede duplicate verification and are intentionally conservative; scalable remote lookup is future work. The channel must retain `TeleVault` in its title for automatic discovery; known channel IDs remain a manual recovery path.

Logical folders are caption metadata, not a native Telegram filesystem. Recovered folder paths can be browsed; empty folders, rename/move, and folder creation are deferred.

## Transfers and backup

Durable states: QUEUED → PREPARING → UPLOADING/DOWNLOADING → VERIFYING → COMPLETED, with FAILED/CANCELLED exits and explicit requeue. PREPARING may complete a verified duplicate. Upload intent is persisted before sending to cover response-loss windows. A failed/interrupted transfer does not imply successful upload. An uncertain send is reconciled by scan before any user decision to select that file again. Download completion requires full size and SHA-256 agreement.

Manual photo/document backup uses a WorkManager queue, private file staging, hashes, and confirmed backup records. Newly queued operations capture Wi-Fi/charging preferences. Android can interrupt work; operations have bounded timeouts, no automatic ambiguous resend, and no promise of continuous execution. Periodic automatic backup, foreground support for long transfers, a proper resumable transfer reconciler, and richer retry scheduling remain future work.

## Security and privacy requirements

No external credential server or authentication logging. Official TDLib stores the session in app-private no-backup directories; Android Keystore wraps the random database encryption key. Native publisher provenance plus exact version/commit agreement are required. Never treat a native library's self-reported version as proof of trust. App backup and device transfer are excluded. Secrets remain outside source control. Screenshots/recents capture is disabled for personal media/authentication.

Photo access is opt-in and selected-photo aware. Uploads require an explicit picker/backup action. SAF exports require a verified cached copy. Original device files are never deleted. Remote deletion needs confirmation and the index updates only after TDLib accepts deletion. Keep an independent backup; Telegram cloud storage is not end-to-end encrypted and is subject to account/retention/policy restrictions.

## Planned priorities

1. Verify fresh-install destination discovery and automatic index rebuild against a disposable live Telegram file; the user reports live authentication and file transfers already succeeded.
2. Temporary disconnection, expired sessions, cancellation races, and process-death verification on an actual Android device.
3. Foreground long transfers, durable partial-send reconciliation, pagination for the cloud index/UI, and Telegram thumbnail caching.
4. Recoverable folder/rename/move metadata, in-app video playback, backup status/last success, and opt-in periodic backup with Android-compliant constraints.
5. Future client-side encryption with an independent key-recovery design, albums, additional providers, and carefully consented family access. No sharing or encryption claims before those features exist.

## TDLib verification status (2026-10-26)

TeleVault pins TDLib 1.8.69 JSONJava at commit `ea3f69ce11aef458bfbb09869b809ede4447486f`. Official-source Android native libraries for `arm64-v8a` and `x86_64` are built and included in debug/release APKs; see `docs/TDLIB_INTEGRATION.md` for toolchain pins, hashes, and repeatable build instructions. Source/schema verification and native artifact inspection passed. The x86_64 emulator previously loaded JNI and confirmed the pinned version and commit; a later Android 17 x86_64 16 KB emulator run crashed in the native smoke test and needs investigation on the earlier supported emulator image. The user reports successful live login/upload/download; fresh-install recovery remains to be validated.
