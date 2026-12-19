# Camera features

## Done
- Resolution: 4K or FHD in Settings; recording steps down 4K > FHD > HD > SD ladder when the lens or encoder cannot take the pick.
- Frame rate: 30 or 60 fps in Settings; 60 fps is used only when the lens advertises a fixed 60 fps AE range and the encoder takes 60 fps at the chosen size, otherwise the take records at 30 fps with a note. The video-mode viewfinder runs at the same rate.
- Constant frame rate (Settings toggle, off by default): video keeps its frame rate in the dark by raising ISO instead of slowing the shutter, using plain AE with the fixed fps range. Adds the stock Motorola vendor keys (`com.lenovo.moto.control.IQdynamicFPS_enable = 0`, `org.codeaurora.qcamera3.sessionParameters.dynamicFPSConfig = [2, 30, fps]`, `com.lenovo.moto.clientapp.current_mode = 1`, `is_motcamera2 = 1`, `vstab_smarteis_enable = 1`), face detection FULL, and explicit zeros for `SATFallback.W2UW`, `super_zoom`, `ExtendedMaxZoom`. Session keys are passed at configure and every repeating request, only where the lens lists them (`constantFpsVendorKeys`, `ConstantFps` logcat). Stabilization choice Off / OIS / EIS (default Off: OIS only, smart EIS 0); EIS holds fps with 1.5-2x crop and stutters with a lens chirp, while Off holds 1/60 s on 1x in dark. Remaining 1x pauses sit on the HAL's ISO 1600 gain crossover and `aeState` re-search; 0.5x and 3x hold steady, and light-zone moves still step gain (ISO pinned at 1600, then a jump). Long-press focus parks the lens at the settled distance, takes keep it, and the EV slider carries into the take. With constant fps on, recording tries hidden camera 4 (logical back sibling) first and falls back to the normal id. An earlier manual ISO/shutter loop was dropped. `CameraEvents` logs focus, lens, AE changes, shutter/ISO and frame gaps.
- Bitrate: Auto adapts to scene motion, free storage and heat; manual slider per resolution, 10-50 Mbps for 4K and 5-30 Mbps for FHD. A manual value holds for the whole take (motion never moves it); low storage or heat can still cap it.
- Zoom stops: defaults are wide, 1x, 3x (fixed list, no custom stops yet).
- Remember last used mode (photo/video); back-camera-only modes (panorama, photosphere, slo-mo) are not restored.
- AWB lock (Settings toggle, off by default): every video take sets `CONTROL_AWB_LOCK = true` from take start to stop (separate-engine and viewfinder-session recording paths), so white balance stays fixed for the take and is released afterwards.
- Debug overlay (Settings toggle): three rows showing fps, shutter, ISO, approximate AWB colour temperature in K, focal length, focus distance, resolution, codec, bitrate and recorded size while recording.
- Gallery button: opens the last capture, or the newest live item in the save folder when the last capture was deleted or trashed; the thumbnail refreshes on every return to the app.
- Viewfinder: fills the screen under the controls with a 16:9 box in video mode; stays undistorted after returning from the gallery, another app or the home screen. The preview stream is capped at 1080p on every lens (was 3264x1836 on Pixel LEVEL_3 lenses) to save ISP bandwidth and power.
- Lens init: camera characteristics, extension support and the camera id list are read from the HAL once per app process and reused by every session build, mode switch and recording start. Still outputs are capped at 12.6 MP so HALs that list 50-200 MP sizes in the default map do not slow every configure. `CameraInitTiming` logcat lines time each stage (`adb logcat -s CameraInitTiming`).
- Quick menu: floating panel over the viewfinder with resolution, frame rate, stabilization, HDR, ISO limit / shutter lock, debug overlay toggles.
- Lens init: keep camera characteristics across app restarts (today they are cached per process only).
- Record video on the viewfinder session; starting a take does not reopen the camera.
- Audio codec choice in Settings: AAC (default) or Opus. The Opus-only rule (`AudioEncoderPolicy`) stays in the code but is ignored when AAC is chosen, which is the default. Needed because some phones' MediaMuxer rejects an Opus track in MP4 (Motorola Signature: `Failed to add the track to the muxer`), which left takes silent.
- Stereo audio switch in Settings (off by default): two-channel recording from the built-in microphones; it ignores the chosen input device and falls back to mono when the platform offers no stereo input. Whether the phone's two microphones really give separate channels is not verified; the `audio channels=… mics=[…]` log line shows what the take used.
- Settings grouped into Common, Video, Photo and System, each on its own rounded tonal plate. Video stabilization (Off / OIS / EIS) works with or without Constant FPS. Manual bitrate: 5–80 Mbps at 4K, 5–30 Mbps at FHD.
- Noise reduction for video: choose the camera's noise reduction mode (Off, Fast, High quality, Minimal, Zero shutter lag) and edge mode in Settings instead of the HAL default of the record template. Reference: the Photon Camera fork defaults video to high-quality noise reduction with fast edge.

## Planned
- Open gate aspect ratio: record the full sensor aspect (largest stream the lens offers for the chosen resolution) instead of 16:9; no 21:9.
- Performance, overall and Settings menu: scrolling Settings sometimes drops frames and the menu feels slow. Suspects, not yet profiled: the viewfinder, analysis stream and per-frame event logging keep running under Settings; a fresh install runs interpreted until background optimisation finishes (try `adb shell cmd package compile -m speed -f com.vayunmathur.camera`); first open probes encoders and reads the audio device list on the main thread; the page is one non-lazy column that recomposes entirely on any state change. Profile with `adb shell dumpsys gfxinfo com.vayunmathur.camera framestats` or the Android Studio profiler, then fix in order of cost.
- GL pipeline for video (optional "look" mode): camera frames go through a `SurfaceTexture` and an OpenGL stage before the encoder, which would allow LUTs, colour adjustments and a 10-bit output surface. Today video goes straight from the camera to the encoder surface, which keeps frame pacing simple, so this stays a separate mode and is checked for frame stalls first. Reference for ideas only: the Photon Camera fork's `RealtimeVideoRenderer` (EGL context on the encoder surface, `RGB10_A2` surface when 10-bit).
- Custom zoom stops: add/remove in Settings as ratios relative to the 1x lens (e.g. .5, 1, 3).
- HDR (HLG10): records 10-bit HLG video with BT.2020 tags; wider dynamic range in highlights and shadows; can be turned off for standard SDR.
- Camera open: remembers the working output profile per lens and mode; rejected richer profiles are not retried every launch.
- Duplicate lenses sharing the same physical camera are collapsed into one entry.
- Smooth lens switching during a take: tapping a zoom stop during recording glides the ratio smoothly instead of jumping instantly between lenses.
- Sometimes the gallery opens a produced photo as a corrupt green-striped image. Cause not known yet; revisit later.

## Optional / To-verify
- HDR (HLG10): records 10-bit HLG video with BT.2020 tags; wider dynamic range in highlights and shadows; can be turned off for standard SDR.
- Camera open: remembers the working output profile per lens and mode; rejected richer profiles are not retried every launch.
- Custom zoom stops: add/remove in Settings as ratios relative to the 1x lens (e.g. .5, 1, 3).
- Record video on the viewfinder session; starting a take does not reopen the camera.
- Duplicate lenses sharing the same physical camera are collapsed into one entry.
- Settings are grouped into Common, Video, Photo and System, each on its own rounded tonal plate. Video stabilization (Off / OIS / EIS) works with or without Constant FPS. Manual bitrate: 5–80 Mbps at 4K, 5–30 Mbps at FHD.
- Audio codec choice in Settings: AAC (default) or Opus. The Opus-only rule (`AudioEncoderPolicy`) stays in the code but is ignored when AAC is chosen, which is the default. Needed because some phones' MediaMuxer rejects an Opus track in MP4 (Motorola Signature: `Failed to add the track to the muxer`), which left takes silent.
- Stereo audio switch in Settings (off by default): two-channel recording from the built-in microphones; it ignores the chosen input device and falls back to mono when the platform offers no stereo input. Whether the phone's two microphones really give separate channels is not verified; the `audio channels=… mics=[…]` log line shows what the take used.
- Lens switching during a take: tapping a zoom stop during recording glides the ratio smoothly instead of jumping instantly between lenses.
- Sometimes the gallery opens a produced photo as a corrupt green-striped image. Cause not known yet; revisit later.

## Disabled
- RAW stream (`RawRingGate.ENABLED = false` in `platform/camera2/RawRingSource.kt`). RAW configure fails with `DataSpace override not allowed for format 0x20`, which caused lens hangs and slow lens init. Cost: night mode loses the RAW burst merge. Revisit later.
- Reprocess ZSL ring (`ReprocessRingGate.ENABLED = false` in `platform/camera2/ReprocessRing.kt`). A reprocessable capture session (input stream + YUV ring) configures noticeably slower on many HALs, so it is off to speed up lens init. Cost: stills take the direct capture path instead of handing back an already-exposed ring frame, so shutter lag is a little higher. Revisit with `CameraInitTiming` numbers.
