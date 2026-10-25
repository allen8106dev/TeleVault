# TeleVault development rules

- Preserve `com.allen.televault`, Kotlin DSL, and the existing compatible build configuration. Minimum API 26. One app module is intentional for Phase 1.
- Kotlin/Compose MVVM. StateFlow drives UI; Room and network/file work must remain off the main thread. Hilt supplies the sole production provider, `TelegramStorageProvider`.
- Keep TDLib JSON inside `telegram/`; UI/domain use provider-neutral models and `CloudStorageProvider`. Never bind a fake/demo backend into production. Fakes belong only in test sources.
- TDLib pin, provenance, reproducible native build, and exact setup are in `docs/TDLIB_INTEGRATION.md`. Run `verifyTdlibSources` when changing bindings/schema. Native version and commit must both match. Do not install unverified binary packages or mix schema versions.
- Secrets belong in ignored `telegram.properties` or environment variables. Never print API hashes, codes, passwords, session material, TDLib requests, or TDLib logs. Session keys are wrapped by Android Keystore; sessions are excluded from OS backup/device transfer.
- Only scan the explicitly chosen storage destination. Validate owner-only private channel, member count, linked discussions, and auto-delete before operations. Creation and deletion require UI consent. Preserve the durable creation-intent marker on ambiguous failures.
- A Room row is not evidence of backup. Upload completion requires TDLib server success plus a resolvable durable message with valid metadata. Downloads require size and SHA-256 verification. Store account/destination/message references, not only transient file IDs.
- Versioned document captions are the recovery source. Failed/partial scans must never prune the existing cache. Avoid account-crossing queries and unbounded SQLite `IN` lists.
- WorkManager serializes transfers; ambiguous uploads must not be blindly retried. Cancellation and process death are not successful completion. Never automatically delete device originals.
- Use SAF/Photo Picker; request library permissions only when the user chooses device browsing. Respect Android selected-photo access. No broad filesystem permissions.
- Every visible button must act or explain an unavailable feature. Do not show fake cloud records, optimistic backup labels, unlimited-storage claims, or end-to-end encryption claims.
- Required checks: `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest`. Run `connectedDebugAndroidTest` only with a real device/AVD. Do not claim instrumented/live Telegram tests ran without evidence.
- Add meaningful tests for metadata validation, transfer transitions, recovery failure safety, duplicate/account scoping, and actual repository behavior. Avoid UI tests that merely duplicate layout implementation.
- Update README, PROJECT_SPEC, and IMPLEMENTATION_STATUS with verified results and remaining gaps. Keep cloud code implemented-but-unverified distinct from user-tested functionality.
- Future priority: live auth/upload/download/reinstall recovery, interruption tests, then thumbnail paging and larger-transfer foreground support. Automatic backup is not enabled in Phase 1.
