# Viewer interactions and media editing — 2.2

## Use the viewer

- Cross a month boundary while scrolling Photos for a subtle system haptic. Initial layout, idle refreshes and rapid repeats do not trigger pulses. Long-press a photo to select it with touch-and-hold feedback. Other selection surfaces retain Compose's standard long-press haptics. Device and system haptic settings are respected; no vibration permission or forced vibration is added.
- At fit zoom, drag down on the media area to move/shrink the viewer over the gallery and close it. Drag up to progressively reveal sharing apps; More apps opens the Android chooser through the existing sharing path. Horizontal swipes still page between items. Vertical actions wait for a deliberate distance and sharing waits for the current original to be ready.
- Double-tap an image/GIF to zoom toward the tapped point; double-tap again to fit. Pinch and pan remain available. Panning is bounded to the fitted media, including portrait/landscape letterboxing. Close/share swipes are disabled while zoomed in.
- GIF originals animate in the active viewer page and have a GIF badge in Photos. Grid thumbnails stay small and may be static. Coil's matching 3.3.0 GIF module uses platform animation decoding on API 28+ and its GIF decoder on API 26–27. See [Coil's GIF documentation](https://coil-kt.github.io/coil/gifs/).

Info expands filename, date, size, type and storage details inside the viewer. Video playback has an elapsed/total time bar, play/pause and draggable seeking. The viewer keeps a stable media snapshot while open, including when Save copy refreshes the gallery.

## Edit a copy

Open a photo or video, wait for its original to load, then choose **Edit** in the bottom action bar. Editing is not a multi-selection action.

- **Crop:** drag a corner or move the crop; choose Full, square, 4:3, 16:9 or portrait 9:16. Rotate clockwise or flip horizontally. Rotation/flip reset the crop to avoid applying an old rectangle in a new coordinate space.
- **Filters:** Original, Mono, Warm and Cool.
- **Adjust:** brightness, contrast and saturation.
- **Video:** trim the start/end and mute audio. Live playback previews the selected trim and video effects; Crop uses a frame at the selected start time.
- **Undo** restores recent edit states; **Reset** restores the original settings.
- **Save copy** opens Android's Create document flow. The original is never overwritten, deleted, renamed or automatically replaced in Telegram. JPEG/PNG image copies and H.264/AAC MP4 video copies are generated locally. PNG preserves transparency. Edited images retain full decoded resolution within a checked memory budget and have EXIF orientation applied to their pixels. Original location/camera metadata is not copied.

The editor is an internal activity with a lifecycle-owned ViewModel and StateFlow. Source reads, image rendering, encoding and document writes run off the main thread. Media3's thread-affine controls run on the main thread while its codec/effect work runs internally in the background. Cloud originals pass through the existing selected-destination validation and size/SHA-256 verification, and the staged copy is verified again. Account/destination checks run before preparing/saving and before declaring success. The shared Telegram operation gate and cooldown handling remain in force.

Inputs and complete encoded output are staged in private disposable editor sessions. Only the final copy is written to the user-created document. Cancellation/error does not show success and attempts to remove that new document. Closing stops exports and releases player resources. Abandoned private editor sessions older than a day are removed when the next edit starts. A foreground export is not resumable after process death; an interrupted document-provider write can leave a partial new document if that provider cannot remove it. The original remains intact.

## Limits and verification

Animated GIF/WebP editing is explicitly unavailable; it does not silently flatten an animation. Animation playback and original sharing remain available. Very large photos can exceed the full-resolution memory budget; unsupported video codecs/GPU/encoder combinations show an error. Video effects operate in Media3's video color pipeline, so still-image preview and HDR video appearance need device comparison. These are implementation limits, not claims of Google Photos editor parity.

Media3 is pinned to the official stable 1.11.1 release across transformer/effect/player modules. See [Media3 release notes](https://developer.android.com/jetpack/androidx/releases/media3) and [Transformer setup/threading](https://developer.android.com/media/media3/transformer/getting-started). Package remains `com.allen.televault`, minimum API remains 26, and TDLib/native pins are unchanged. Version is 2.2 / 13; About and drawer labels read generated BuildConfig.

Host regressions cover month feedback gating, crop/rotation geometry, color coefficients, zoom bounds and swipe decisions. Android tests exercise actual photo pixels/alpha, the application's GIF decoder and real Media3 video export. Build/test outcomes and whether any device checks actually ran are recorded in `IMPLEMENTATION_STATUS.md`; packaging these tests alone is not device verification.
