# Camera features

## Done
- Resolution: 4K or FHD in Settings; recording steps down the 4K > FHD > HD > SD ladder when the lens or encoder cannot take the pick.
- Frame rate: 30 or 60 fps in Settings. 60 fps is used only when the lens advertises a fixed 60 fps AE range and the encoder takes 60 fps at the chosen size; otherwise the take records at 30 fps with a note. The video-mode viewfinder runs at the same rate.
- Constant frame rate (Settings toggle, off by default): the shutter never goes slower than 1/fps, so fps holds in the dark; dark scenes record darker and noisier instead (no digital brightness boost yet). Pinning the AE fps range alone is not enough on Pixel (and on the ultrawide/tele sensors, whose ISO tops out lower), and the Pixel camera does not advertise Android 16 exposure-time-priority AE (`aePriorityModes=[0]` on every lens), so `domain/ConstantFpsController` takes over exposure itself: after 3 results with a shutter longer than 1/fps it switches to manual exposure (frame duration exactly 1/fps, starting from AE's exposure product) and steers the exposure from the mean luma of the analysis frames (15 times per second by default, small multiplicative steps toward the brightness AE had). Manual mode carries AE's last post-RAW digital gain (`CONTROL_POST_RAW_SENSITIVITY_BOOST`), which the HAL drops with AE off (take-over looked ~35% darker without it), and the hand-back point is re-measured once the loop first settles. Each exposure maps to shutter exactly 1/fps with ISO inside the active physical camera's range; past the ISO ceiling the image just gets darker, and at the ISO floor the shutter gets faster (only a fallback for sudden bright light before the release below). The take-over point is where AE started stretching the shutter (the ISO AE used then, at a one-frame shutter); once the light is a set factor past it (default 1.5x) for the release delay, the controller hands back to AE, which trades shutter and ISO as usual (pointing at a bright window releases well before ISO reaches its floor). A change of active physical camera also resets it. Applies to the video viewfinder and to recording. Manual shutter/ISO bypass it. ISO tops out at the sensor range (no `CONTROL_POST_RAW_SENSITIVITY_BOOST`, so the main lens is darker than AE's 20k+ digital gain). `ConstantFps` logcat lines show every enter/exit and ISO step (at most one per second).

  While the toggle is on, Settings shows the loop's main knobs (with Reset). The viewfinder picks changes up live; a recording uses the values at its start.

  | Setting | Range | Default | Effect |
  |---|---|---|---|
  | Take over after N slow frames | 1-10 | 3 | Lower = manual mode engages sooner, more readily |
  | Adjust brightness by up to X EV per second | 0.5-6 | 3 | Higher = follows scene changes faster, but can pump |
  | Recalculate brightness X times per second | 5-30 | 15 | Higher = reacts sooner, but may overshoot (a change reaches the frames 2-3 frames later); speed and delay stay per second |
  | Ignore brightness changes under X% | 1-10 | 4 | Higher = steadier, less accurate |
  | Hand back to auto at X× the light of the take-over point | 1.0-4.0 | 1.5 | Lower = released sooner (closer to auto behaviour), but more re-entries in light near the threshold |
  | ...after X s of bright light | 0.2-3 | 1.0 | Longer = fewer hand-backs on brief bright moments |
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
