# TeleVault architecture guide

This guide describes the current app structure and the boundaries to preserve when adding features. The project intentionally uses one Android app module for Phase 1. Keep changes within that module unless the project owner changes that constraint.

## Runtime shape

```text
Compose screens
    -> feature ViewModels / StateFlow
        -> data repositories and device data sources
            -> Room / DataStore / WorkManager / Android APIs
            -> CloudStorageProvider
                -> TelegramStorageProvider
                    -> TDLib JSON client and Telegram mapping
```

The UI and domain code must use provider-neutral models. Telegram JSON request and response shapes belong under `telegram/`. `TelegramStorageProvider` is the only production implementation bound by Hilt.

## Package ownership

| Package | Owns | Keep out |
| --- | --- | --- |
| `core/` | App startup, navigation, shared security and app-wide infrastructure | Feature workflows and Telegram JSON |
| `feature/photos/` | Photos UI, thumbnail request windows, and photo-specific presentation | Room queries and TDLib details |
| `feature/collections/` | Albums and Bin UI | Room access outside repository APIs |
| `feature/account/` | Account panel UI | Authentication protocol handling |
| `feature/backup/` | Backup presentation and backup-specific UI state | Direct WorkManager scheduling |
| `feature/home/` | Shared app state and currently centralized screen coordination | New unrelated feature workflows |
| `domain/model/` | Provider-neutral models and stable policies | Android, Room, WorkManager, TDLib types |
| `domain/repository/` | Provider-neutral contracts | Concrete Android or Telegram implementations |
| `domain/usecase/` | Reusable workflows/policies that need a domain-level name | Room entities and Android framework APIs |
| `data/local/` | Room schema/DAO and device media access | UI composition and TDLib JSON |
| `data/people/` | Opt-in local recognition, pinned model downloads, Keystore-encrypted embeddings and scoped index coordination; cloud originals reuse the verified media cache | TDLib JSON, direct cloud downloads and UI composition |
| `domain/people/` | Pure embedding, matching, alignment and suppression math | Android, Room, model downloading and UI |
| `data/preferences/` | DataStore-backed preferences | Screen rendering |
| `data/repository/` | Coordination of durable data sources and cloud operations; `CollectionsRepository` owns local albums and Bin operations; `CloudDestinationRepository` owns account-scoped destination lifecycle; `CloudCatalogRepository`, `CloudFolderRepository`, and `CloudIndexRepository` own catalog observation, logical folders, and index rebuilding; `CloudMediaRepository` owns verified previews and thumbnails | Compose UI and Telegram JSON |
| `telegram/` | TDLib client, Telegram JSON, mapping and provider implementation | UI and Room schema |

Some current files cross these intended boundaries. In particular, screens and `VaultViewModel` still use some Room entity types, `VaultViewModel` coordinates multiple features, and `VaultRepository` remains the facade for transfer work. The destination, catalog, folder, index, and media collaborators share its state, serialized operation gate, and caches where needed; they do not create independent transfer paths. Transfer orchestration stays cohesive because staging, cancellation, durable send intent, reconciliation, verification, and WorkManager scheduling must remain coordinated. Treat UI entity use and cross-feature ViewModel coordination as gradual follow-up work; do not expand those patterns when adding new work.

## Feature change path

For a new capability, follow this path:

1. Put user-visible state and actions in the owning `feature/<name>/` package. Expose immutable `StateFlow` state to Compose.
2. Put reusable, provider-neutral rules in `domain/model/` or a focused use case. Keep Android and Room types out of domain contracts.
3. Put persistence and Android API access behind a focused data source or repository API.
4. Use `CloudStorageProvider` for cloud operations. Do not make UI or domain code depend on `TelegramStorageProvider`.
5. Keep transfer work serialized through the established WorkManager pipeline. Preserve account/destination scoping, cancellation, reconciliation, hash verification, and completion evidence.
6. Add focused tests for policy and repository behavior, especially account scoping and failure recovery. Update project status documents only with checks or device results that were actually observed.

Prefer small edits along one vertical feature path. Avoid introducing another app-wide ViewModel or adding unrelated responsibilities to `VaultRepository`. If a feature needs data that currently crosses a layer boundary, introduce a focused model or API rather than making the UI depend on a new Room entity.

## Refactor sequence

Refactor incrementally while preserving the one-module setup and all user-visible behavior:

1. **Done:** moved Photos, Files, Backup, Settings, and Free up space composables into feature packages; split Collections screens by workflow; extracted local collection persistence and backup presentation. Keep route selection and app-level navigation in `core/navigation/`.
2. **Partially complete:** `BackupFeatureState` owns backup preference, count, activity, index, throughput, cooldown, and preview state, scoped to the active account/destination. `PhotosThumbnailState` owns shared thumbnail request windows/retry state and depends on injected operations. `VaultViewModel` remains the compatibility facade; move other screen state/actions only where the existing account/destination and busy-operation ownership can be kept explicit.
3. **Complete for destination/catalog/media boundaries:** `CloudDestinationRepository`, `CloudCatalogRepository`, `CloudFolderRepository`, `CloudIndexRepository`, and `CloudMediaRepository` split destination lifecycle, observation, and cloud workflows from `VaultRepository`, sharing existing state, gate, and caches. Keep transfer scheduling, durable send intent, reconciliation, and verification cohesive unless a future extraction can preserve their single-operation invariants.
4. **Partially complete:** backup screens receive a feature presentation model for transfer rows. Other screens still consume some Room entities. Convert those boundaries feature by feature and move data-layer-dependent policies out of domain only when behavior and account scoping remain explicit.

Each step should preserve behavior and be reviewed independently. Do not combine this cleanup with changes to Telegram protocol, Room schema, backup scheduling, transfer ordering, or user-facing behavior.

### Automatic People ownership (2026-11-14)

`PeopleAutomation` owns scoped WorkManager scheduling, MediaStore/cloud-catalog change triggers, consent/pause constraints and bounded worker discovery. `PeopleWorker` uses a Hilt entry point and a normal bounded execution budget. `VaultRepository.preparePeopleDestination` validates only the saved destination under the shared operation gate and persists rate limits. `PeopleRepository` owns per-photo scan commits, retained sample matching, persistent review rejections, scope-safe merge/split/forget and progress StateFlow. `PeoplePolicy` owns stable ranking, scan priority and conservative multi-sample matching. `PeopleScreen` requests a review only while displayed and presents actual scoped face covers. Production provider bindings and serialized uploads are unchanged.

`FaceGroupPolicy` now separates automatic consolidation from optional review. It compares group sample support, respects scoped exclusions and conflicting names, and prevents unsupported similarity bridges. `PeopleRepository` applies automatic merges under its existing gate and Room transaction, including negative-relationship remapping, and persists a daily review interval. Background batches reconcile existing groups even without new inference. The People overflow menu owns routine controls; explanatory state lives in the options dialog.
