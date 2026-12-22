# AGENTS.md — camera/ (':camera')

> Scoped supplement. Global rules in root `AGENTS.md` apply. Stay inside `camera/` + allowed shared modules. Do not root-scan.

_Install: ./install camera (dev by default)._
- Gradle: :camera / dir: camera/
- Package roots present: ui, domain, platform, data, intents, sync
- Entry files: MainActivity.kt (sole launcher; routes watches to WearMainActivity), Route.kt (`Route.Camera` / `Route.Settings`), ui/WearMainActivity.kt
- Deps: :library:ml, :library:wearlink, :library:log, :library:xr, Wear Compose material
- Metadata: metadata_data/camera.md (present)
- Rust: yes / screenshotTest: yes (phone + large-tablet preview-rendered over a screenshot-only fake viewfinder scene)

## Overview
**Purpose:** The most featureful open-source camera app — usable as the system camera and from the lockscreen. 100% offline.
**Key features:**
- Photo + video capture on a direct Camera2 implementation (`platform/camera2/` driver, sessions, extension and high-speed sessions) with per-mode sessions: single, portrait, night, slo-mo, video
- Panorama stitching + night-burst alignment in the native Rust `camera_stitch` engine
- Photo-sphere capture: guide waypoints spaced from the active lens's measured FOV at 40% overlap (rows reach the poles, plus explicit zenith/nadir shots matched and drawn on pitch alone), heading/pitch from the fused rotation-vector sensor (gyro dead reckoning, then accelerometer+magnetometer, as fallbacks), stitch seeded with the HAL focal length, and output kept on the full 360×180 equirect canvas (never content-cropped like a flat panorama) whose GPano XMP describes that sphere (Google Photos renders it as a sphere)
- Portrait mode with on-device segmentation (MediaPipe selfie + MODNet matting on a Vulkan compute runtime, `.maml` assets)
- 2D-only code scanning (QR, Aztec, DataMatrix, PDF417 — no 1D linear barcodes) via `platform/QrBarcodeScanner` backed by a multi-stage stylized QR pipeline (`domain/StylizedQrPreprocess` adaptive integral binarizer + dot-bridging morphological close + `domain/StylizedQrDetector` concentric-blob finder + 3x3 area-averaged grid sampler into ZXing's ISO 18004 Reed-Solomon decoder) and optional GPS geotagging written into EXIF
**Architecture / data-flow:** Single-screen `ui/CameraScreen` + `platform/CameraViewModel` over per-mode `platform/` session objects on the `platform/camera2/` driver; `domain/` holds pure lens-selection and still-pipeline planning logic (`domain/still/StillModels.kt`), `platform/` holds capability queries and the unified still-capture/save pipeline (`platform/still/StillPipeline.kt`); heavy work (stitch, night align, bokeh, tiled ISOBMFF AVIF container mux) goes through Rust JNI (`platform/StitchNative`), OS `MediaCodec` AV1 encodes AVIF image tiles, and stills land in SAF (with Android 14+ frozen-provider retry) or MediaStore via `StillPipeline.saveStill` + `data/MediaStoreSaver`. `onCreateBeforeContent` validates exported capture intents via `intents/CameraLaunchIntent` (`ACTION_IMAGE_CAPTURE`, `ACTION_VIDEO_CAPTURE` with external `content://` `EXTRA_OUTPUT` validation, and `STILL_IMAGE_CAMERA_SECURE` lockscreen gating); `Content()` sits behind a camera+mic permission gate.
**Lens selection:** `platform/LensSelector.enumerateLenses` feeds `domain/LensDiscovery` with every top-level camera id plus each logical camera's `getPhysicalCameraIds()` sub-cameras (validated against their stream-configuration maps); the Camera2 preview always opens the facing's logical camera, so lens stops (sub-1x / tele included) are reached through the single continuous `ui/ZoomBar` row and pinch zoom, which apply the ratio to that session rather than opening a sub-camera id; live scrub/pinch moves go through `setZoomRatioLive` (no persistence, no lens sync), and only the committed final ratio (chip tap, scrub/pinch release, lens/Wear selection, via `setZoomRatio`, which glides from the current ratio to the target through `domain/ZoomGlide` and commits when it lands; any live zoom input cancels the glide) landing on a lens's nominal ratio syncs `selectedLens` to that lens (startup persistence + night-detection reset, via `syncSelectedLensToZoomStop`), while a ratio between stops leaves the selection alone. The zoom bar's pills come from `LensSelectionLogic.buildZoomLevels` (wide floor, 1x, 3x, plus the user's `CustomZoomStops` from Settings > Common, persisted under `camera_custom_zoom_stops`; `updateZoomLevels` republishes them when the list changes).
**Entry points + reading order:** `MainActivity.kt` → `Route.kt` (`Route.Camera`/`Settings`) → `ui/CameraScreen.kt` → `platform/CameraViewModel.kt` → `platform/CameraSessions.kt` → `platform/PanoramaEngine.kt` / `NightCaptureEngine.kt`.

## One APK, two form factors (phone + watch)
This module is the single Camera APK for phones and watches: same
`applicationId = "com.vayunmathur.camera"` and signing on both. The manifest deliberately declares no
`android.hardware.type.watch` feature (required=true would block
phones; required=false is disallowed for this feature), declares optional hardware features (`camera`, `camera.autofocus`, `screen.portrait`, `touchscreen`, `microphone`, `location`, `location.gps`, `wifi`) not-required (a watch has no camera; the watch
experience is a remote viewfinder streamed from the phone), and
carries `com.google.android.wearable.standalone=false`; distribution
is sideload/F-Droid, not Play's watch channel, so the APK installs on
phones and watches alike. `platform/FormFactor.kt` reads
`PackageManager.FEATURE_WATCH` at runtime: `MainActivity` (the sole
launcher entry) forwards watches to `ui/WearMainActivity` before any
phone state (CameraViewModel, phone wear sync, permission gate) is
touched; phones get the camera UI. `MainActivity`'s forward is the
form-factor gate for activities: the phone-side
`platform/WearCameraSync` starts only on the phone path, and the
watch-side `sync/WearLinkBridge` is created only by
`ui/WearMainActivity` (`exported=false`, no launcher filter). Two
manifest broadcast receivers (both exported only under the Watch
conduit's signature permission) serve the phone path:
`sync/ConduitSyncTriggerReceiver` starts the sync so queued conduit
ops replay, and `sync/OpenOnPhoneReceiver` launches `MainActivity`
for a direct open-on-phone broadcast.

## Android XR (same APK on headsets)
The build-logic app convention injects `android.software.xr.api.spatial` plus the XR controller/hand-tracking/eye-tracking input features, all `required="false"`, and `PROPERTY_XR_ACTIVITY_START_MODE=XR_ACTIVITY_START_MODE_FULL_SPACE_MANAGED` into the merged manifest (nothing XR is hand-written in this module's manifest); the camera and camera-autofocus features are `required="false"`, so the APK installs on headsets. `MainActivity.Content` wraps the permission gate hosting `MainNavigation` in `:library:xr`'s `SpatialAppHost`: on headsets with spatial UI the camera UI renders in a spatial panel; everywhere else it renders directly, unchanged. XR gives third-party apps no camera frames, Camera2 device or capture, so on a headset the panel shows the permission gate and then the viewfinder's existing bind-failed error/retry state — no fake viewfinder is shown. The watch routing in `MainActivity.onCreate` runs before any of this and the watch companion path is untouched, so the watch experience is unchanged.

## Wear sync (Watch conduit client)
**Protocol:** shared wire types live in `:library:wearlink` at `com.vayunmathur.library.wearlink.camera.WearCameraProtocol`; the golden-JSON tests in this module pin the shared code's wire format.
- Mirrored state + thumbnail: conduit data items (`/camera/state`, `/camera/thumbnail`, phone -> watch); the state carries `phoneOpen` (`MainActivity` is started in the foreground, tracked via `onStart`/`onStop`) and the phone's current mode
- Control ops + live viewfinder: conduit messages (`/camera/op` watch -> phone, `/camera/preview-frame` phone -> watch); `OPEN_ON_PHONE` on `/camera/op` is the open-on-phone handoff (phone launches `MainActivity` unless already open), capture ops are executed by the phone in its current mode
- **Transport: Watch conduit client** — phone side `platform/WearCameraSync.kt` and watch side `sync/WearLinkBridge.kt` both use `WearLinkClientNode` (Messenger to the Watch app's `watch_conduit` service, appId `camera`); this app owns no RFCOMM link and holds no Bluetooth permission for this channel, so neither entry activity prompts for Bluetooth. With the Watch app absent the node reports `NotInstalled`/`Unavailable` and the sync stays idle; state + thumbnail republish on conduit `Connected`.

## Watch experience (in this module)
- `ui/WearMainActivity` (a `WearShellActivity`) routes `ui/WearRoute` over exactly two screens, driven by the mirrored `phoneOpen` state plus frame liveness via the pure `domain/WearWatchPresentation`: `OpenOnPhone` (one centred filled "Open in phone" button with the phone icon while the phone Camera app is not open) and `Viewfinder` (only the streamed viewfinder plus one small capture button, themed by the phone's mode via `wearCaptureButtonSpec`/`wearCaptureOp`; recording shows the stop theme). The viewfinder requires frames to actually arrive: `data/WearCameraStore` stamps the wait for the first frame and each frame's arrival, the preview request is retried while on `Viewfinder` in `STARTED` with no frame held, and `wearWatchScreen` falls back to `OpenOnPhone` when no live frame has arrived within `WEAR_VIEWFINDER_FRAME_TIMEOUT_MS` (while keeping `Viewfinder` active during recording so Stop is never dropped) — there is no resting waiting state. The watch camera remote never opens a local camera and offers no other controls. Mirrored truth is in-memory only in `data/WearCameraStore` (no offline copy: nothing is usable without the phone).
- Wire protocol (`WearCameraProtocol`, WCF1 preview frames) lives in `:library:wearlink` at `com.vayunmathur.library.wearlink.camera`; this module's `WearCameraProtocolTest` pins the golden JSON/frame bytes (including the watch store's stale-frame rules). Live viewfinder frames travel as `/camera/preview-frame` messages (never the bounded STREAM primitive); phone drops frames latest-only, watch drops stale sequences (a lower sequence with a newer frame timestamp is a restarted phone stream and is accepted) and clears the live frame when the link drops or streaming stops — a frozen frame is never shown as live.
- Watch listing screenshots are the `group = "wear"` previews in `src/screenshotTest/.../ui/WearMetadataPreviews.kt`, collected by `:camera:metadata` into `metadata_data/photos/camera/wear/`; phone/tablet shots keep their buckets.
**Gotchas:**
- Capture code lives in `platform/` (the Camera2 driver in `platform/camera2/`); there is no `util/` root in this module
- Camera2 session reopen after a surface destroy (background/resume, size change) is serialized in `platform/camera2/`: a session parks a reopen until the previous device's real `onClosed` (device `close()` only initiates HAL teardown), and `PreviewSurfaceBridge.setPreviewStream` re-applies `setDefaultBufferSize` on every call (never skipped for an unchanged size), because TextureView resets a retained `SurfaceTexture`'s buffer to the view size on layer recreate (resume) and on resize without notifying the listener; a configure against that view-sized buffer under the pinned-size transform is a stretched viewfinder. A device/configure failure tears the session down to CLOSED (capture session, every output and the device are closed, never leaked) so the next surface/lifecycle open on the same session can succeed; bind-failure latches for every preview engine are cleared on manual retry and on each lifecycle STARTED entry (`clearBindFailuresOnResume`), otherwise a latched failure would keep its own preview branch uncomposed and could never re-arm
- Listing screenshots are preview-rendered (`:camera:metadata`): Layoutlib can't open a camera, so `src/screenshotTest` draws the deterministic `FakeCameraPreview` scene behind the real top bar/grid/shutter/mode controls. `Route.Settings` is captured from the stateless `CameraSettingsContent` slice in `ui/SettingsPage.kt` with literal fixtures. The `screenshotFakePreview` parameter on `CameraScreen`/`CameraPreviewSurface` is the same seam in `main` — production-default null, never passed by `MainActivity`, so no fake frame can appear on device
- `platform/camera2/CharacteristicsFacade` caches the camera id list, per-id `CameraCharacteristics` and the built facade (extension support included) for the process; read characteristics through `CharacteristicsFacade.characteristics`/`cameraIds`, never `CameraManager` directly. A failed extension probe is not cached. The reprocess ZSL ring (`ReprocessRingGate`) and RAW ring (`RawRingGate`) are compiled off for lens-init speed; JPEG/JPEG_R outputs are capped at `StreamSelection.MAX_STILL_PIXELS` and the viewfinder stream at 1080p area for 16:9-or-wider requests, or long edge 1920 for taller (open gate 4:3 → 1920x1440) requests (`selectSessionPreviewSize`, `selectRecordingPreviewSize`). Each session configures exactly one JPEG-class output — JPEG_R when the lens offers it, otherwise plain JPEG — because configuring both `ImageReader` outputs at the same size corrupts JPEG_R primary bytes on the Motorola Signature HAL (green vertical stripes); plain captures use the JPEG_R output when it is the only one, and `Camera2Session` routes to whichever output exists. `CameraInitTiming` logcat lines time each init stage. Constant frame rate (`CameraViewModel.constantFps`, Settings toggle) keeps AE on with the fixed fps range and adds the stock Motorola camera's vendor keys (`platform/camera2/ConstantFpsVendorKeys`: `IQdynamicFPS_enable = 0`, `dynamicFPSConfig = [2, 30, fps]`, `is_motcamera2 = 1`, `current_mode = 1`, `vstab_smarteis_enable` is not one of them), while the video stabilization choice (`ConstantFpsStabilization`: NO_OIS = OIS off + smart EIS 0 / OFF = OIS only + smart EIS 0 / EIS = `CONTROL_VIDEO_STABILIZATION_MODE_ON` + smart EIS 0 / EIS+ = `CONTROL_VIDEO_STABILIZATION_MODE_ON` + smart EIS 1 (its stock value, flipped to 0 off), each where the lens lists it; `StabilizationRequest` via `requestFor`; persisted under `camera_constant_fps_stabilization`) applies to every video request and session configure, with or without the toggle (the smart EIS key is the one vendor key sent in both cases), and changing it reopens the viewfinder session; each request key and the face detection FULL also has a Settings test row (`VendorKeyMode` Stock / Not sent / Flipped, `ConstantFpsVendorKeys.TUNABLE`, persisted under `camera_constant_fps_key_modes`; a change reopens the viewfinder session); `platform/CameraEventLog` logs result-field changes under `CameraEvents`), only where the lens lists them (`LensCharacteristicsSnapshot.constantFpsVendorKeys`). They are session keys, so `Camera2SessionConfigure` (video viewfinder, through `DeviceHandle.createCaptureSession(..., template, sessionParameters)`) and `Camera2VideoRecordingEngine` (via `SessionConfiguration.sessionParameters`) pass them at configure. `current_mode` repeats on the request only at 60 fps (the HAL needs it there for constant fps on 0.5x); at 30 fps it is configure-only because repeating it makes the Motorola HAL crop the viewfinder and recording to the video sensor mode (open gate FOV lost, band ~1.5x tighter). The other keys repeat on every request (`applyConstantFps(values, sessionConfigure = true)` at configure, `applyConstantFps(values)` on requests). 60 fps video is also cropped by the HAL sensor mode (same on the stock and PhotonCamera apps); open gate full FOV is expected at 30 fps
- Open gate aspect ratio (`CameraViewModel.openGate`, persisted under `camera_open_gate`, Video settings toggle) records the largest native-aspect PRIVATE stream per resolution class instead of the 16:9 tier (`StreamSelection.selectOpenGateVideoSize`: width within 10% of the tier, aspect matching the active array, capped at 2:1 so 21:9 streams are excluded). `resolveVideoPlan` carries the resolved `recordSize` into both recording paths (encoder config and preview stream via `StreamSelection.selectRecordingPreviewSize`), and `videoRecordSize` drives the video viewfinder aspect (`CameraScreenState.previewAspectRatio`); without a matching native-aspect or encoder-supported stream it falls back to the standard 16:9 tier
- Video mode with constant frame rate on records through the viewfinder session (`platform/CameraSessionRecording.kt`, `SessionRecordingEngine`, `platform/camera2/Camera2SessionRecording.kt`, `ui/Camera2PreviewSessionRecording.kt`), like the stock app: `CameraViewModel.startSessionRecordingSync` keeps one prepared `Camera2RecordingCore` (EXTERNALLY_OWNED, one take each) whose encoder input surface is published as `sessionRecordingSurface`; `Camera2Preview` hands it to `Camera2PreviewSession`, which configures it as an output of the viewfinder session (reopening that session when the surface changes) together with preview + JPEG and no analysis stream (so no watch live frames and no scene-motion adaptive bitrate while this path serves). A record press only starts the codec/muxer and `Camera2Session.setEncoderActive(true)` adds the surface to the repeating request, which then uses `TEMPLATE_RECORD` (`ResolvedRequestParams.videoTemplate`: CONTINUOUS_VIDEO AF, HAL-default NR/edge/tonemap). `startSessionRecording` returns false unless the live session holds the prepared core's surface for the same settings; the separate-session `Camera2VideoRecordingEngine` path then serves. A configure failure drops the recording surface sticky (`Camera2Session.recordingDropped`). A take leaves the viewfinder on screen (`sessionRecordingActive`), unlike the old path's recording preview
- Recording audio is AAC by default (`AudioCodec`, carried in `CustomRecordingConfig.audioCodec`); `Camera2RecordingCore` uses AAC without asking `AudioEncoderPolicy`, which still governs Opus (the other Settings choice; video-only when the device has no Opus encoder). Some muxers reject an Opus track in MP4 and the take then drops to video-only with an error log, so AAC is the default. Both choices travel as `AudioRecordingSettings` (codec + `stereo`, persisted under `camera_audio_codec` / `camera_audio_stereo`); stereo asks `AudioRecord` for `CHANNEL_IN_STEREO`, clears the preferred input device so the system routes across the built-in mics, and drops to mono when stereo input is unavailable
- Video look (`CameraViewModel.videoLookEnabled`, persisted under `camera_video_look_enabled`, and `videoLook`, a `domain/VideoLook` persisted under `camera_video_look`; Settings > Video look) is an optional GL stage inside `Camera2RecordingCore`: with the switch on, the core is built with a `look` provider, `prepareEncoderSurface` starts a `platform/videolook/VideoLookRenderer` on the codec's input surface and exposes the renderer's encoder-usage YUV `ImageReader` surface instead, so both the viewfinder-session path and the separate-session `Camera2VideoRecordingEngine` path feed the camera into the shader (exposure, contrast, saturation, temperature, tint, vignette) before the encoder. The `USAGE_VIDEO_ENCODE` flag on that surface keeps the Motorola HAL treating the stream as a video recorder output, which preserves EIS+ smart-EIS wide crop (a plain `SurfaceTexture` lacks the flag and the HAL falls back to regular EIS crop). The provider is read per frame, so slider moves apply mid-take; the switch is part of `SessionRecordingKey`, so toggling it prepares a new core. The codec format is tagged BT.709/SDR/limited range while the stage is on. A GL setup failure falls back to the codec surface (no look). `signalVideoEos` drains the renderer (`finish`) before the encoder EOS and `release` tears the renderer down before the codec. Slo-mo cores never get a look, and the separate-session path only builds the stage in main Video mode (Cinematic and Timelapse record without it). At 60 fps with constant FPS on, the viewfinder session also targets the renderer's ImageReader in idle repeating requests (`Camera2Session.recordingIdleTarget`, set via `sessionRecordingIdleTarget`): without that target the Motorola HAL drops preview to ~34 fps on 0.5x/3x while look is on (look off stays 60). The renderer closes idle frames without drawing until `startVideoCodec` marks encoding active. The viewfinder preview does not show the look
- The exposure sent to the HAL is one value, `CameraViewModel.totalExposureEv` (`platform/CameraControls.kt`): the viewfinder EV slider (normalized -1..1, each half scaled to its own end of the lens EV range) plus the per-lens offset from `domain/LensEvOffsets` (ultra-wide / 1x / 3x anchors, blended linearly in log zoom, held outside the outer anchors; persisted under `camera_lens_ev_offsets`; Settings > Common), clamped to the lens EV range. The viewfinder session (`CameraPreviewSurface` passes it as `Camera2Preview.exposureCompEv`, so a zoom glide or scrub re-evaluates it), `applyExposureCompensation` and the separate-session recording config (`CameraVideoRecording`, evaluated once at record start) all use it, so stills carry it too. The slider itself never shows the offset. The night and slo-mo previews do not apply it
- Volume keys act as the shutter, gated on the camera route being foreground; Esc/space covers desktop keyboards
- `.maml` model assets ship uncompressed (`noCompress`) — never compress them
- Capture rotation is one decision in `domain/CaptureRotation.kt` (sensor orientation from characteristics + physical display rotation + facing), consumed by stills (`StillCapturePlanner`), analysis frames, and video/slo-mo/Motion-Photo muxer hints. The activity is portrait-locked, so the window display rotation is always 0 and must never orient captures: the physical quadrant comes from the `OrientationEventListener` (fed to sessions via `CameraViewModel.setCaptureDisplayRotationDegrees`); the committed quadrant is stabilised in `CaptureRotation.stableDisplayRotationForOrientationAngle` (a new quadrant commits only once the angle is 10° past its boundary — effective switch points 55/125, 145/215, 235/305, 325/35 — and an unknown angle holds the last quadrant). Every still-capture entry snapshots the ViewModel's rotation synchronously at shutter time (`captureDisplayRotationSnapshot`) and threads that value explicitly through the session capture to `StillCapturePlanner`, which logs one line per shot (sensor, display quadrant, facing, mirrored, rotation, EXIF tag); the session's volatile rotation field is never re-read for a shot already pressed. Preview sizing/metering keep the window rotation. The live preview adds no rotation in its view layer: its stream texture transform (`domain/PreviewTransform.computeTextureAffine`) is the single preview rotation, so `ui/CameraPreviewSurface` never rotates the surface with the physical quadrant. Only the ZoomBar numbers and the config-row icons rotate with that quadrant — glyph rotation only, never a second capture or preview rotation. Metadata convention: JPEG/JPEG_R keep sensor pixels + EXIF orientation (flip-carrying for mirrored raw front pixels), AVIF bakes rotation/mirror into pixels with EXIF Normal and no `irot`, MP4 carries only the muxer orientation hint, night/pano RGB outputs bake pixels upright. No DNG writer is wired (`DngMetadata` only assembles requirements)

## Key files
### Root — entry + navigation
- com/vayunmathur/camera/MainActivity.kt
- com/vayunmathur/camera/Route.kt
### intents/ — validated launch contracts
- com/vayunmathur/camera/intents/CameraLaunchIntent.kt — validates exported `ACTION_IMAGE_CAPTURE` / `ACTION_VIDEO_CAPTURE` `EXTRA_OUTPUT` URIs (external `content://` only) and `STILL_IMAGE_CAMERA_SECURE` lockscreen launches
### domain/ — pure lens-selection logic
- com/vayunmathur/camera/domain/LensModel.kt
- com/vayunmathur/camera/domain/LensDiscovery.kt — offered-lens computation over pure `LensCandidate`s: every session-configurable camera the HAL exposes (top-level ids plus logical cameras' physical sub-cameras) is offered; a physical ultra-wide is never dropped for overlapping the logical zoom range; on logical-only devices the logical camera's zoom-ratio range synthesizes the ultra-wide (sub-1x) and telephoto (2x) stops no camera id exposes, anchored to the logical id (`PhysicalLens.synthesizedFromZoomRange`)
- com/vayunmathur/camera/domain/LensSelectionLogic.kt
- com/vayunmathur/camera/domain/LensEvOffsets.kt — per-lens EV offsets (ultra-wide / 1x / 3x), log-zoom blending, clamped sum with the slider EV, non-throwing persisted encoding
- com/vayunmathur/camera/domain/VideoLook.kt — the video look values (exposure EV, contrast, saturation, temperature, tint, vignette), their shader factors and the non-throwing persisted encoding
- com/vayunmathur/camera/domain/ArgbToI420Converter.kt — bulk ARGB→YUV 4:2:0 for the Motion Photo clip
- com/vayunmathur/camera/domain/MotionClipTiming.kt — per-frame clip PTS from actual ring-buffer capture timestamps (duration = captured span plus one interval; no uniform-rate clamp), consumed by `MotionPhotoEncoder`
- com/vayunmathur/camera/domain/MotionSaveQueue.kt — bound on Motion Photos still saving after the shutter
- com/vayunmathur/camera/domain/StillCaptureModePolicy.kt — ZSL vs MINIMIZE_LATENCY choice
- com/vayunmathur/camera/domain/CaptureRotation.kt — the one capture-rotation decision (sensor + physical display + facing) and EXIF convention
- com/vayunmathur/camera/domain/AnalysisRotation.kt — analysis-frame rotation (same formula as CaptureRotation)
- com/vayunmathur/camera/domain/PanoXmp.kt
- com/vayunmathur/camera/domain/SphereWaypoints.kt — FOV-derived photo-sphere waypoint layout + fused-orientation yaw/pitch math
- com/vayunmathur/camera/domain/MotionPhotoWriter.kt — GCamera XMP + assembly for both containers: JPEG (XMP injected, MP4 trailer) and AVIF (XMP item + MP4 trailer via the Rust mux); an AVIF still carries both a `tmap` gain map and a motion clip (gain-map encode first, motion mux appends the MP4 as the EOF trailer; JPEG_R Motion Photo bytes on any gain-map failure)
- com/vayunmathur/camera/domain/GainMapMath.kt — ISO 21496-1 gain-map params + encode/decode + linear Android `Gainmap` conversion math for AVIF Ultra HDR; `StillFormatRouting.stillSaveRoute` and `planStillPipeline` send Ultra HDR sources under AVIF to the `tmap` encoder (JPEG_R bytes on any gain-map failure)
- com/vayunmathur/camera/domain/ExifTimestamp.kt — EXIF 2.31 `OffsetTime*` (`±HH:MM`) and `DateTime*` formatting used by capture EXIF stamping so MediaScanner never infers a wrong timezone from a stale GPS fix
- com/vayunmathur/camera/domain/StillDimensions.kt — true still dimensions parsed from the image buffer (JPEG SOF, AVIF primary `ispe`, TIFF tags); every save path derives dimensions from the actual buffer so file metadata and MediaStore never record 0x0
- com/vayunmathur/camera/domain/StylizedQrPreprocess.kt — integral-image local adaptive binarizer, percentile contrast stretch, morphological dot-bridging + soft smoothing, 2x downscale, and center-crop helpers for stylized QR codes
- com/vayunmathur/camera/domain/StylizedQrDetector.kt — shape-invariant concentric-blob finder pattern localizer + 3x3 area-averaged affine grid sampler feeding ZXing's ISO 18004 Reed-Solomon decoder for circular/rounded/squircle finder eyes and center-logo QR codes
### domain/still/ — pure still-pipeline models and planner
- com/vayunmathur/camera/domain/still/StillModels.kt — Android-free still pipeline types (`PixelOrientation`, `CameraAspectRatio`, `ColorAdjustments`, `CaptureCoordinates`, `StillSourceTag`, `CapturedStillMeta`, `StillProcessingSpec`, `StillSaveStage`) and deterministic `planStillPipeline(...)` decision function choosing between `PASS_THROUGH_JPEG`, `DECODED_PIPELINE`, and `ULTRA_HDR_AVIF`
### platform/ — capability queries
- com/vayunmathur/camera/platform/CameraCapabilities.kt
- com/vayunmathur/camera/platform/WearCameraSync.kt — phone conduit client node; mirrored state/thumbnail publish, op handling, preview streaming; wire protocol `com.vayunmathur.library.wearlink.camera.WearCameraProtocol` (WCF1 frames) in `:library:wearlink`; this module's `WearCameraProtocolTest` pins the golden JSON/frame bytes
- com/vayunmathur/camera/platform/LensSelector.kt
### ui/ — single screen + settings + panes
- com/vayunmathur/camera/ui/CameraScreen.kt
- com/vayunmathur/camera/ui/CameraScreenState.kt
- com/vayunmathur/camera/ui/CameraScreenKit.kt
- com/vayunmathur/camera/ui/CameraScreenEffects.kt
- com/vayunmathur/camera/ui/CameraPreviewBox.kt
- com/vayunmathur/camera/ui/CameraPreviewOverlays.kt
- com/vayunmathur/camera/ui/CaptureFlashOverlay.kt
- com/vayunmathur/camera/ui/CameraOverlays.kt
- com/vayunmathur/camera/ui/QrActionCards.kt
- com/vayunmathur/camera/ui/CameraPanoramaOverlay.kt
- com/vayunmathur/camera/ui/CameraTopBar.kt
- com/vayunmathur/camera/ui/CameraBottomControls.kt
- com/vayunmathur/camera/ui/CameraShutterPane.kt
- com/vayunmathur/camera/ui/CameraShutterRow.kt
- com/vayunmathur/camera/ui/CameraModeBars.kt
- com/vayunmathur/camera/ui/CameraModesPane.kt
- com/vayunmathur/camera/ui/CameraSettingsBars.kt
- com/vayunmathur/camera/ui/CameraSettingsColumn.kt
- com/vayunmathur/camera/ui/CameraStatusIndicators.kt
- com/vayunmathur/camera/ui/CameraWideLayout.kt
- com/vayunmathur/camera/ui/ZoomBar.kt — the single zoom row (shown by default in `CameraSettingsColumn` when no setting pane is selected, hidden in zoom-locked panorama/photosphere; there is no zoom entry in the config row below it): continuous relative scrub (live via `setZoomRatioLive`, committed on release) + lens-stop chips, numbers rotating with device orientation. Scrub mapping is the pure `domain/ZoomScrub.kt` (log-scale, slop-compensated, monotonic across lens stops, chip set frozen mid-scrub)
- com/vayunmathur/camera/ui/SettingsPage.kt — the settings form (`CameraSettingsContent`, stateless) is five groups in this order (Video look, `CameraVideoLookGroup`: the look pipeline switch, six adjustment sliders and Reset, sits right after Video), each a titled tonal plate (`SettingsGroup`) of `SettingsItem` (primary-coloured title + control) and `SettingsToggleRow` (same title colour, smaller description, switch) rows with no dividers: Video (`CameraVideoGroup`: frame rate and resolution merged on one line under a shared "Frame rate · Resolution" heading, open gate aspect ratio, bitrate 5–80 Mbps at 4K / 5–30 at FHD, stabilization, Constant FPS, AWB lock, then `CameraCodecSettings` video codec + audio input/codec/stereo), Photo (`CameraPhotoGroup`: format, noise reduction, edge sharpening, Motion Photo), Common (`CameraCommonSettings`: save folder, custom zoom levels, per-lens exposure offsets (`CameraLensExposureSettings`), selfie mirroring, location), System (`CameraSystemGroup`: debug overlay + `CameraVendorKeySettings` request-key test rows)
- com/vayunmathur/camera/ui/CameraQuickSettingsPanel.kt — floating VIDEO quick-settings panel over the viewfinder, opened from the `IconTune` button in the right slot of `BottomBar` (`CameraBottomControls` passes `onQuickSettingsClick`/`quickSettingsOpen` only in VIDEO mode; the left slot is the settings gear): line 1 frame rate + resolution pill, line 2 stabilization pill (each a bordered wide pill holding all option labels, active option highlighted; the stabilization cells use one equal width measured from the widest label, EIS+), line 3 Constant FPS switch, line 4 AWB lock switch (label + switch right-aligned together to the panel edge); writes the same `CameraViewModel` settings as `SettingsPage`; closes on outside tap, recording start or mode change, and both it and the main settings gear are hidden while recording. Frame rate (with Constant FPS), stabilization and vendor-key changes are session parameters, so they reopen the viewfinder session; `Camera2Preview` applies controls and the recording surface in one effect (controls set before the single reopen, fps included in the tuning snapshot) and coalesces rapid changes (300 ms): reopening per tap or applying a 60 fps request before the reconfigure races the previous close and the HAL returns CAMERA_ERROR, degrading the profile ladder to the bind error. `Camera2PreviewSession.reconfiguring` is true from the reopen until the configured session streams and darkens the viewfinder with a translucent tint while the old frame is frozen; `startVideoRecordSizeSync` also refreshes `boundVideoQualityTier`, which the debug overlay shows, so resolution changes appear before recording starts
- com/vayunmathur/camera/ui/CameraPostProcessingSettings.kt
### platform/ — ViewModel, sessions, engines
- com/vayunmathur/camera/platform/CameraViewModel.kt
- com/vayunmathur/camera/platform/CameraViewModelActions.kt
- com/vayunmathur/camera/platform/CameraViewModelTypes.kt
- com/vayunmathur/camera/platform/BackCameraPolicy.kt — back-camera-only modes (PANORAMA/PHOTOSPHERE/SLOW_MO): entering one forces the back lens and the flip button is hidden inside one
- com/vayunmathur/camera/platform/CameraStartup.kt
- com/vayunmathur/camera/platform/CameraSessions.kt
- com/vayunmathur/camera/platform/CaptureOrientation.kt — pushes the physical display rotation to live sessions
- com/vayunmathur/camera/platform/CameraSingleCapture.kt
- com/vayunmathur/camera/platform/CameraPhotoCapture.kt
- com/vayunmathur/camera/platform/CameraCaptureProcessing.kt
- com/vayunmathur/camera/platform/CameraVideoRecording.kt
- com/vayunmathur/camera/platform/Camera2VideoRecordingEngine.kt
- com/vayunmathur/camera/platform/Camera2SloMoGlue.kt
- com/vayunmathur/camera/platform/CameraManualControls.kt
- com/vayunmathur/camera/platform/CameraControls.kt
- com/vayunmathur/camera/platform/CameraNightMode.kt
- com/vayunmathur/camera/platform/CameraNightCapture.kt
- com/vayunmathur/camera/platform/NightCaptureEngine.kt
- com/vayunmathur/camera/platform/PanoramaEngine.kt
- com/vayunmathur/camera/platform/GpuStitcher.kt
- com/vayunmathur/camera/platform/StitchNative.kt — JNI bridge into `camera_stitch`
- com/vayunmathur/camera/platform/PortraitBokeh.kt
- com/vayunmathur/camera/platform/BokehAnalyzer.kt
- com/vayunmathur/camera/platform/PhotoAnalyzer.kt
- com/vayunmathur/camera/platform/MotionPhotoEncoder.kt
- com/vayunmathur/camera/platform/VideoProcessor.kt
- com/vayunmathur/camera/platform/CodecSupport.kt
- com/vayunmathur/camera/platform/GainMapExtractor.kt — extracts the HAL JPEG_R gain map (`Bitmap.gainmap`, API 34+) as a grayscale `GainMapFrame` for the AVIF `tmap` mux; OS `MediaCodec` AV1 encodes the base and gain-map tiles and Rust (`src/main/rust/src/avif_container.rs`, `avif_av1c.rs`, `avif_mux.rs`) packs the tiled ISOBMFF AVIF container with EXIF, `tmap`, and optional Motion Photo XMP+trailer
### platform/videolook/ — GL look stage for video
- com/vayunmathur/camera/platform/videolook/VideoLookRenderer.kt — EGL ES3 context on the encoder surface plus an encoder-usage YUV `ImageReader` input on its own GL thread; uploads the Y/U/V planes (interleaved NV12 or planar) into GLES3 textures, draws each camera frame through the look shader (BT.601 full-range YUV to RGB) and stamps the camera timestamp as the presentation time; idle repeated frames are closed without drawing until the take starts. YUV rows stay top-first (vertical flip only) so the raw sensor orientation reaches the encoder and the muxer hint is not applied twice
### platform/still/ — unified still processing and save sink
- com/vayunmathur/camera/platform/still/StillPipeline.kt — single cohesive `StillPipeline` owning still decoding, single-pass `PixelOrientation.Sensor -> Upright` orientation baking, aspect crop, portrait bokeh, colour adjustments, `StillEncoder` encoding (OS JPEG or OS `MediaCodec` AV1 + tiled AVIF container), unified EXIF/offset/fresh-GPS stamping, optional Motion Photo muxing, and `saveStill` (SAF with single 150ms retry on Android 14+ frozen `ExternalStorageProvider` errors + MediaScanner scan, or MediaStore with `DATE_TAKEN` and `WIDTH`/`HEIGHT`)
### platform/camera2/ — Camera2 driver
- com/vayunmathur/camera/platform/camera2/Camera2Driver.kt
- com/vayunmathur/camera/platform/camera2/Camera2Session.kt
- com/vayunmathur/camera/platform/camera2/Camera2SessionRingCapture.kt
- com/vayunmathur/camera/platform/camera2/Camera2ExtensionSession.kt
- com/vayunmathur/camera/platform/camera2/Camera2HighSpeedSession.kt
- com/vayunmathur/camera/platform/camera2/StillCapture.kt
- com/vayunmathur/camera/platform/camera2/StreamSelection.kt — deterministic Camera2 stream planning: still sizes (`JPEG`/`JPEG_R`) include `getHighResolutionOutputSizes` (kept out of preview/analysis/ring streams, with a standard-rate degrade rung) and prefer the sensor's native aspect ratio (active array or 4:3) over wider height-capped screen ratios; `selectOpenGateVideoSize` picks the largest native-aspect stream per video resolution class (no 21:9) and `selectRecordingPreviewSize` picks a supported aspect-matching preview (1080p area cap, or long edge 1920 for taller-than-16:9 aspects such as open gate 4:3 → 1920x1440)
### Watch experience (ui/ + data/ + sync/)
- com/vayunmathur/camera/ui/WearMainActivity.kt — watch entry (WearShellActivity)
- com/vayunmathur/camera/ui/WearRoute.kt, WearOpenOnPhoneScreen.kt, WearViewfinderScreen.kt
- com/vayunmathur/camera/domain/WearWatchPresentation.kt — pure two-screen state machine + capture-button theme/op mapping
- com/vayunmathur/camera/sync/OpenOnPhoneReceiver.kt, ConduitSyncTriggerReceiver.kt — phone broadcast entries (open launch / sync wake)
- com/vayunmathur/camera/platform/FormFactor.kt — watch detection (`FEATURE_WATCH`)
- com/vayunmathur/camera/data/WearCameraStore.kt — mirrored phone state + newest preview frame/thumbnail (in-memory only)
- com/vayunmathur/camera/sync/WearLinkBridge.kt — watch conduit client node; mirrored state/thumbnail receive, preview frames, op sends
### data/ — settings + saving
- com/vayunmathur/camera/data/MediaStoreSaver.kt
- com/vayunmathur/camera/data/CameraSettings.kt
- com/vayunmathur/camera/data/CameraSaveLocation.kt
- com/vayunmathur/camera/data/CameraSaveRouting.kt

## Verify (this module only)
```
./gradlew :camera:compileDevKotlin
./gradlew :camera:lint
./gradlew :camera:checkMetadata
```
