# Viewer interactions and media editing

## Use the viewer

- Cross a month boundary while scrolling Photos for a subtle system haptic. Initial layout, idle refreshes and rapid repeats do not trigger pulses. Long-press a photo to select it with touch-and-hold feedback. Other selection surfaces retain Compose's standard long-press haptics. Device and system haptic settings are respected; no vibration permission or forced vibration is added.
- At fit zoom, drag down on the media area to move/shrink the viewer over the gallery and close it. Drag up to progressively reveal sharing apps; More apps opens the Android chooser through the existing sharing path. Horizontal swipes still page between items. Vertical actions wait for a deliberate distance and sharing waits for the current original to be ready.
- Tap the photo or video to show or hide controls. Double-tap to animate toward a detail or return to fit. Pinch around the point you want to inspect, then pan. While zoomed, a drag moves the image within its edges. At fit, drag down to close or up to share.
- GIF originals animate in the active viewer page and have a GIF badge in Photos. Grid thumbnails stay small and may be static. Coil's matching 3.3.0 GIF module uses platform animation decoding on API 28+ and its GIF decoder on API 26–27. See [Coil's GIF documentation](https://coil-kt.github.io/coil/gifs/).

Info opens filename, date, size, type and storage details. The bottom row has Share, Edit, Add to album and More. More shows applicable storage actions and Move to Bin. Drag the video timeline to select a time and release to seek. The viewer keeps one snapshot while open, including when Save copy refreshes the gallery.

## Edit a copy

Open a photo or video, wait for its original to load, then choose **Edit** in the bottom action bar. Editing is not a multi-selection action.

- **Crop:** drag a corner or move the crop; choose Full, square, 4:3, 16:9 or portrait 9:16. Rotate clockwise or flip horizontally. Rotation/flip reset the crop to avoid applying an old rectangle in a new coordinate space.
- **Filters** shows Original, Mono, Warm and Cool using your media.
- **Adjust** offers brightness, contrast and saturation. Choose an adjustment, then move its slider. Hold the photo preview to compare the original and release to return to your edits.
- **Video:** trim the start/end and mute audio. Live playback previews the selected trim and video effects; Crop uses a frame at the selected start time.
- **Undo** reverses one action or continuous drag. **Redo** restores it. **Reset** restores the original settings.
- **Save copy** opens Android's Create document flow. The original is never overwritten, deleted, renamed or automatically replaced in Telegram. JPEG/PNG image copies and H.264/AAC MP4 video copies are generated locally. PNG preserves transparency. Edited images retain full decoded resolution within a checked memory budget and have EXIF orientation applied to their pixels. Original location/camera metadata is not copied.

The editor uses a lifecycle-owned ViewModel and StateFlow. The photo preview draws the prepared bitmap directly with the selected transforms. Source reads, frame extraction, full-resolution rendering, encoding and document writes run off the main thread. Media3 handles video playback and export. Cloud originals pass selected-destination validation and size and SHA-256 verification. The staged copy is verified again. Account and destination are checked before preparation, saving and reporting success.

Inputs and complete encoded output are staged in private disposable editor sessions. Only the final copy is written to the user-created document. Cancellation/error does not show success and attempts to remove that new document. Closing stops exports and releases player resources. Abandoned private editor sessions older than a day are removed when the next edit starts. A foreground export is not resumable after process death; an interrupted document-provider write can leave a partial new document if that provider cannot remove it. The original remains intact.

## Limits and verification

Animated GIF/WebP editing is explicitly unavailable; it does not silently flatten an animation. Animation playback and original sharing remain available. Very large photos can exceed the full-resolution memory budget; unsupported video codecs/GPU/encoder combinations show an error. Video effects operate in Media3's video color pipeline, so still-image preview and HDR video appearance need device comparison. These are implementation limits, not claims of Google Photos editor parity.

Media3 is pinned to the official stable 1.11.1 release across transformer/effect/player modules. See [Media3 release notes](https://developer.android.com/jetpack/androidx/releases/media3) and [Transformer setup/threading](https://developer.android.com/media/media3/transformer/getting-started). Package remains `com.allen.televault`, minimum API remains 26, and TDLib/native pins are unchanged. About and drawer labels read the generated BuildConfig.

Host regressions cover month feedback gating, crop/rotation geometry, color coefficients, zoom bounds and swipe decisions. Android tests exercise actual photo pixels/alpha, the application's GIF decoder and real Media3 video export. Build/test outcomes and whether any device checks actually ran are recorded in `IMPLEMENTATION_STATUS.md`; packaging these tests alone is not device verification.
