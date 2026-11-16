# Audio playback and WhatsApp storage

## Audio player

Open **Files**, optionally select the **Audio** filter, then tap an audio file. TeleVault prepares the original using its existing account-scoped verified media path. Size and SHA-256 must match before playback; an unverified Room path is not passed to the decoder. The existing temporary cache limit applies. This is a full verified download, not streaming from Telegram.

The player provides play/pause, replay after completion, a position slider, elapsed/total time, ten-second skips, and 0.75–2× speed. Files with generic MIME types recognize MP3, M4A, AAC, Ogg/Opus voice notes, WAV, FLAC and AMR extensions. Successful decoding depends on Media3/device support; failures expose retry and file details/download.

Playback is owned by a dialog-scoped ViewModel and StateFlow. Media3 manages audio focus and pauses when an audio output disconnects. Leaving the foreground pauses playback; returning does not automatically resume it. Closing releases the player before releasing the cache lease. No background playback service, lock-screen controls, playlist, or new media library permission is added.

Host regressions cover audio routing, generic MIME fallback, audio filtering and the existing verification gate. A device regression creates a real PCM WAV file and exercises preparation, seeking, speed, playback, pause and release. Building that test APK does not mean the device test ran. See IMPLEMENTATION_STATUS for actual validation results.

## WhatsApp feasibility (reviewed 2026-11-16)

The requested workflow was to bypass WhatsApp's local storage, back up directly to TeleVault's Telegram destination, and have WhatsApp retrieve attachments transparently from that destination.

No supported integration for that workflow was found in the official material reviewed. WhatsApp documents Android chat backup to a Google Account and its own restore flow. Android prevents ordinary apps from reading another app's private data directory. A documents provider gives cooperating apps a picker-accessible cloud source; it does not redirect another app's private database or storage operations. Consequently TeleVault cannot implement a transparent replacement for WhatsApp's local storage through those interfaces. This conclusion is an integration assessment, not a claim that WhatsApp's documentation exhaustively lists every internal API.

Exporting a chat produces an archive of text and optionally recent media. WhatsApp explicitly says exported text cannot be re-imported as a backup. Copying accessible WhatsApp media to TeleVault can preserve files, but it does not preserve a restorable WhatsApp chat database or make missing attachments reopen inside WhatsApp.

The user selected **audio playback only; document the WhatsApp limitations**. No WhatsApp folder scanner, share-import receiver, chat database access, storage redirection, or automatic original deletion is implemented. Keep WhatsApp's supported backup enabled if you need chat restoration. Existing TeleVault file uploads can archive user-selected accessible exports/media; retrieve those copies in TeleVault, subject to the usual verification and temporary storage requirements.

Official references:

- [WhatsApp: Google Account backups](https://faq.whatsapp.com/407643231403807/?cms_platform=android&locale=en_US)
- [WhatsApp: export chat history and re-import limitation](https://faq.whatsapp.com/1180414079177245/?cms_platform=android&locale=en_US)
- [Android: app-private storage restrictions](https://developer.android.com/about/versions/11/privacy/storage)
- [Android: user-selected documents and cloud providers](https://developer.android.com/training/data-storage/shared/documents-files)
- [Android: Media3 playback, audio focus and output disconnect handling](https://developer.android.com/media/implement/playback-app)
