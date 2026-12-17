# Camera features

## Done
- Resolution: 4K or FHD in Settings; recording steps down the 4K > FHD > HD > SD ladder when the lens or encoder cannot take the pick.
- Frame rate: 30 or 60 fps in Settings. 60 fps is used only when the lens advertises a fixed 60 fps AE range and the encoder takes 60 fps at the chosen size; otherwise the take records at 30 fps with a note. The video-mode viewfinder runs at the same rate.
- Constant frame rate (Settings toggle, off by default): video keeps its frame rate in the dark; the camera raises ISO instead of slowing the shutter, so dark scenes are noisier instead of dropping frames. Done the way the stock Motorola camera does it (read from its live request with `adb shell dumpsys media.camera`): plain AE with the fixed fps range, `com.lenovo.moto.control.IQdynamicFPS_enable = 0`, `org.codeaurora.qcamera3.sessionParameters.dynamicFPSConfig = [2, 30, fps]` (the stock app sends `[2, 30, 60]` at 60 fps; the first value's meaning is unknown), and, added after a first test, the rest of the stock recording request's Motorola settings: `is_motcamera2 = 1`, `current_mode = 1`, `vstab_smarteis_enable = 1` and video stabilization ON (the first two keys alone were accepted by the HAL but did not stop the drop: in the same dark scene, light index ~355, the stock app held 1/60 s at ISO 2202 while this app stretched to 1/33 s at ISO 798; EIS crops the frame a little). With all of them (EIS on) the camera holds 60 fps on all three lenses, but the viewfinder is zoomed in about 1.5-2x (EIS crop) and the recording stutters every 3-5 s in the dark with a lens-motor chirp, so Settings has a stabilization choice under the toggle (None / Smart EIS / EIS). With **None** (default; smart EIS key 0, video stabilization off) a dark recording holds 1/60 s for the whole take (ISO up to 25600, shutter 1/64-1/66 once it gets brighter), with no crop and no chirp, so EIS is not needed to hold the rate; `adb logcat -s CameraEvents` logs every change of physical camera, focus state, lens state, AE state and applied stabilization with the frame's shutter and ISO. With None the camera still stutters when moving between light zones: the log shows ISO pinned at exactly 1600 for ~0.35 s (the shutter cannot lengthen) and then jumping to 8715-25600 within ~0.13 s, a sudden gain step in the HAL; `CameraEvents` also logs `frame gap` lines (a frame much later than the typical interval, dropped or delayed) to tell a brightness step from dropped frames. Not yet narrowed down: which of `is_motcamera2`, `current_mode` and the explicit smart-EIS 0 the HAL needs (the first test without them still dropped). The keys are session keys, so the video viewfinder and the recording session pass them at configure and every repeating request repeats them. Only keys the lens lists are written (`constantFpsVendorKeys` in the `CameraInitTiming` facade log), so other phones are unaffected. To verify: record in a dark room with the debug overlay on, toggle on, on all three lenses; `adb logcat -s ConstantFps` prints the keys in use. An earlier attempt took over exposure with our own manual ISO/shutter loop and was dropped: it could not match the HAL's exposure processing (visible brightness dip at take-over, never handed back).
- Bitrate: Auto adapts to scene motion, free storage and heat; manual slider per resolution, 10-50 Mbps for 4K and 5-30 Mbps for FHD. A manual value holds for the whole take (motion never moves it); low storage or heat can still cap it.
- Zoom stops: defaults are wide, 1x, 3x (fixed list, no custom stops yet).
- Remember last used mode (photo/video); back-camera-only modes (panorama, photosphere, slo-mo) are not restored.
- Debug overlay (Settings toggle): measured vs target fps, shutter, ISO, focal length, resolution, codec, bitrate.
- Gallery button: opens the last capture, or the newest live item in the save folder when the last capture was deleted or trashed; the thumbnail refreshes on every return to the app.
- Viewfinder: fills the screen under the controls with a 16:9 box in video mode; stays undistorted after returning from the gallery, another app or the home screen. The preview stream is capped at 1080p on every lens (was 3264x1836 on Pixel LEVEL_3 lenses) to save ISP bandwidth and power.
- Lens init: camera characteristics, extension support and the camera id list are read from the HAL once per app process and reused by every session build, mode switch and recording start. Still outputs are capped at 12.6 MP so HALs that list 50-200 MP sizes in the default map do not slow every configure. `CameraInitTiming` logcat lines time each stage (`adb logcat -s CameraInitTiming`).

## Planned
- Codec choice limited to lens- and encoder-supported options; cinematic stays 30 fps.
- Stabilization: software EIS toggle for video; holds frame steady using preview stabilization when available, falls back to standard video stabilization, plus OIS where listed; turned off records raw unstabilized video.
- Shutter lock: locks exposure time to 1/fps so frame rate cannot sag in the dark; lets ISO absorb brightness changes instead.
- ISO limit: caps the maximum ISO the camera can use; pills show biggest first, "Auto" means no ceiling.
- Quick menu: floating panel over the viewfinder with resolution, frame rate, stabilization, HDR, ISO limit / shutter lock, debug overlay toggles.
- Settings groups: settings organized into Video, Photo, Photo and video, System sections with thin dividers.
- Debug overlay: add the active stabilization mode.
- Lens init: keep camera characteristics across app restarts (today they are cached per process only).

## Optional / To-verify
- HDR (HLG10): records 10-bit HLG video with BT.2020 tags; wider dynamic range in highlights and shadows; can be turned off for standard SDR.
- Camera open: remembers the working output profile per lens and mode; rejected richer profiles are not retried every launch.
- Custom zoom stops: add/remove in Settings as ratios relative to the 1x lens (e.g. .5, 1, 3).
- Record video on the viewfinder session; starting a take does not reopen the camera.
- Zoom, torch, exposure compensation, tap focus and AE lock keep working during a take.
- Duplicate lenses sharing the same physical camera are collapsed into one entry.
- Lens switching during a take: tapping a zoom stop during recording glides the ratio smoothly instead of jumping instantly between lenses.

## Disabled
- RAW stream (`RawRingGate.ENABLED = false` in `platform/camera2/RawRingSource.kt`). RAW configure fails with `DataSpace override not allowed for format 0x20`, which caused lens hangs and slow lens init. Cost: night mode loses the RAW burst merge. Revisit later.
- Reprocess ZSL ring (`ReprocessRingGate.ENABLED = false` in `platform/camera2/ReprocessRing.kt`). A reprocessable capture session (input stream + YUV ring) configures noticeably slower on many HALs, so it is off to speed up lens init. Cost: stills take the direct capture path instead of handing back an already-exposed ring frame, so shutter lag is a little higher. Revisit with `CameraInitTiming` numbers.
