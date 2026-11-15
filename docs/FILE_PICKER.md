# TeleVault in Android's file picker

Implemented 2026-11-15; external-app/device verification is outstanding.

## Choose a photo or file

1. Connect your account and select your existing private storage destination in TeleVault. Allow its cloud index to finish recovering.
2. In another app or a browser upload form, choose **Files**, **Browse**, or the system file picker.
3. Open the picker's side menu and choose **TeleVault**. Browse **Photos and videos** or **All files**, or search by filename.
4. Select the required files. TeleVault prepares and verifies each original before the receiving app reads it.

This implements Android's [Storage Access Framework documents provider](https://developer.android.com/guide/topics/providers/create-document-provider). Apps that use only their own gallery or Android's media-only Photo Picker may not offer document sources; use their Files/Browse option when available. TeleVault does not become a system Photo Picker cloud-media provider through this change.

## Access and behavior

- The source is read-only, with photo/video thumbnails, filename search and recent files. All files is a flat catalog, including files inside TeleVault folders. It does not advertise external upload/write/delete/create or folder-tree support.
- Only the currently connected account and explicitly selected destination are queried. Signing out or changing destination prevents subsequent opens through previous document IDs. Android controls selected-document URI grants; credentials and session files are never exposed.
- Documents refer to durable account/destination/message identities. Bin entries and historical items without a trustworthy SHA-256 are excluded. Refresh/recovery happens in TeleVault; opening the picker does not scan other Telegram chats or create destinations.
- Original reads validate the selected private destination, reuse leased verified cache entries or retained downloads, and otherwise verify a Telegram original while holding the shared operation gate. Files larger than the preview-cache limit use the original download without creating an extra preview-cache copy. The original must pass size and SHA-256 checks before a readable, seekable descriptor is returned. Cancellation closes any descriptor that has not been returned successfully. No original bytes are streamed to a receiver before verification.
- Downloads can take time, use data and require free device storage. Telegram cooldowns and the existing serialized cloud-operation gate apply. Already handed-over bytes cannot be revoked from another app.
- Android discovers the provider under the application-specific `.documents` authority. `MANAGE_DOCUMENTS` protects its exported entry point; the system grants other apps access only to the selected document URI. No broad filesystem permission is added.

## Verification still needed

The host tests cover durable document-ID parsing and malformed references. Android tests cover actual Room catalog filtering/search/pagination, provider manifest protection, byte/hash validation and account/destination changes during download; APK packaging alone does not execute them. Verify a cold-start picker, image and PDF uploads, multiple selection, cancellation, offline errors, account/destination changes and large files using real receiving apps on a device. See `IMPLEMENTATION_STATUS.md` for the final build results.
