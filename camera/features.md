# Camera features

## Primary
- Resolution, frame rate and codec: choose from lens- and encoder-supported options (4K / 1080p / 720p); automatic frame rate prefers 60 fps when supported, otherwise 30; cinematic stays 30 fps.
- Bitrate: automatic bitrate adapts to scene motion, free storage and heat; manual bitrate slider (Mbps) caps at 100 Mbps for UHD and 30 Mbps below.
- Stabilization: software EIS toggle for video; holds frame steady using preview stabilization when available, falls back to standard video stabilization, plus OIS where listed; turned off records raw unstabilized video.
- HDR (HLG10): records 10-bit HLG video with BT.2020 tags; wider dynamic range in highlights and shadows; can be turned off for standard SDR.
- Shutter lock: locks exposure time to 1/fps so frame rate cannot sag in the dark; lets ISO absorb brightness changes instead.
- ISO limit: caps the maximum ISO the camera can use; pills show biggest first, "Auto" means no ceiling.
- Camera open: remembers the working output profile per lens and mode; rejected richer profiles are not retried every launch.
- Zoom stops: defaults are wide, 1x, 3x; custom stops can be added/removed in Settings as ratios relative to the 1x lens (e.g. .5, 1, 3).
- Quick menu: floating panel over the viewfinder with resolution, frame rate, stabilization, HDR, ISO limit / shutter lock, debug overlay toggles.
- Settings groups: settings organized into Video, Photo, Photo and video, System sections with thin dividers.
- Remember last used mode (photo/video)
- Debug overlay: shows measured vs target fps, shutter, ISO, focal length, resolution, codec, bitrate, stabilization.

## Optional / To-verify
- Record video on the viewfinder session; starting a take does not reopen the camera.
- Zoom, torch, exposure compensation, tap focus and AE lock keep working during a take.
- Duplicate lenses sharing the same physical camera are collapsed into one entry.
- Lens switching during a take: tapping a zoom stop during recording glides the ratio smoothly instead of jumping instantly between lenses.
- RAW stream is disabled (`RawRingGate.ENABLED = false` in `platform/camera2/RawRingSource.kt`). Needed because RAW configure fails with `DataSpace override not allowed for format 0x20`, which caused lens hangs, gallery-return viewfinder warp and slow lens init. Cost: night mode loses the RAW burst merge. Revisit later.
