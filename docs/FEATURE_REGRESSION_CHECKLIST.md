# DiveControl feature regression checklist

Use a fresh copy for each candidate. Check a box after exercising that behavior on the candidate. For camera settings, compare the available choices, saved selection, live effect and captured output against the reference build.

The twelve capture modes contain 183 control IDs. The archived S25 configuration exposed 169 as available and 9 as unavailable. The five Video bitrate controls were added after that run and have not yet been checked on the S25. Each ID was cross-checked against the current camera catalog. Capability and combination restrictions apply to each mode, lens, output format and frame rate. The camera inventory includes the names of the saved options and their order. [S25 options by control](performance/S25_CAMERA_SETTING_THERMAL_AUDIT.csv)

[Capture resolutions by device](CAMERA_CAPTURE_RESOLUTIONS.md) · [Preview path and validation](performance/S25_PREVIEW_PATH.md)

## Shared camera and preview

- [ ] Enter and exit the live viewfinder, suspend and resume it, recover after an interrupted session, and switch modes and lenses while preserving the last frame through the transition.
- [ ] Check preview crop, aspect ratio, guides, rotation and front-camera mirroring. Compare framing and orientation with the saved photo or video.
- [ ] Move a target toward and away from the camera. Check continuous AF, reacquisition on motion, lens switching, AF-to-manual handoff and return to AF.
- [ ] Exercise intermediate manual-focus positions, the focus curve, near limit, autofocus and fixed-focus lenses. Check focus peaking against the same edge at the same focus distance.
- [ ] Switch peaking and exposure assistance while viewing. Check zebras at both thresholds, false colour, histogram and guides wherever the control is offered.
- [ ] Compare auto, manual and underwater colour, including transitions between them, pressure-dependent correction and depth-filter selections. Check metering, ISO, exposure time and EV against camera readback.
- [ ] Use the housing and touch to navigate mode and options rails, sliders and fine adjustments. Restore per-mode selections after a restart. Check unavailable selections and saved settings from older versions.
- [ ] Exercise still capture, timer, thumbnail, supported file formats and output dimensions. Check orientation, timestamps, selected dive/camera metadata and simultaneous RAW plus JPEG where available.
- [ ] Start, pause, resume, stop and finalize supported recordings. Check the clock, audio, frame count and cadence, playback timing, saved destination, cancellation and interrupted-file handling.
- [ ] Check hardware-dependent lens, resolution, FPS, stabilization, HDR and Samsung LOG combinations. Confirm normal fallbacks and file metadata at supported settings.
- [ ] Record each video mode at Video bitrate Auto and at an explicit value. Auto must match the reference build's codec and file bitrate, and an explicit value must reach the saved file within encoder tolerance. The choice must be refused while recording or paused and read Auto on Samsung LOG and the S24's dedicated UHD routes. A shutter press straight after a format, size or bitrate change must record with the new setting.
- [ ] Verify Photo/Video guide overlays, the recording HUD, thermal load reduction, cooling shutdown and recovery, and the distinction between viewfinder and saved-video frame rate.
- [ ] Exercise Track Heading and pointing recognition on the live preview. Verify front-camera mirroring, heading acquisition, tracking and reacquisition without changing camera mode.

## Media and gallery

- [ ] Open the latest capture or the gallery, browse albums and media with touch and housing buttons, and inspect a photo or video and its details.
- [ ] Play, pause and loop video. Move between adjacent items and return to the originating view.
- [ ] Create an album, move or rename media, and confirm or cancel item and album deletion. Check storage permissions and results in Android MediaStore.

## Housing, controls and seal

- [ ] Complete startup permissions and the housing button tutorial. Exercise short presses, holds, chords and repeated input in the camera, menus and safety prompts.
- [ ] Discover the housing, verify its identity, connect, subscribe, receive pressure and button packets, and reconnect after signal loss. Check Bluetooth-off, degraded, disconnected and battery-empty presentations.
- [ ] Read phone and housing battery levels, current and maximum depth, pressure, water temperature and compass heading. Verify stale, missing and restored readings.
- [ ] Run the housing vacuum and seal workflow, including stabilization, verification, leak monitoring, sensor disagreement, cover/release indications and alarm acknowledgement.
- [ ] Use Shut Down and the housing standby/reconnect path. Check that the housing can resume control and the app does not request a phone screen lock.
- [ ] Verify alarm priority and button focus. Acknowledging an alert must consume its button press without also opening a settings menu.

## Dive profile and safety stops

- [ ] Start, continue and finish a profile from measured depth. Check dive time, maximum depth, surface confirmation, gaps and restoration after restart or link loss.
- [ ] Configure stop depth and duration and select gas and fractions. Check active-dive setting locks and metric/imperial presentation.
- [ ] Exercise normal countdown, the quiet band, deeper guidance, motion-unavailable guidance, shallow ascent and recovery, and the deep pause. Test the exact depth boundaries in both directions.
- [ ] Minimize and reopen a stop, check arrow colours, flashing and direction, and verify the compact seal-status position and the expanded layout.
- [ ] At the continuation cutoff verify the single reserve confirmation, short OK/MENU ownership, episode re-arming and uninterrupted dive calculations.
- [ ] During a connected stop, verify the lost-depth manual timer and backup instructions. Disconnect the housing with the stop expanded and minimized, reconnect without pressure, then restore pressure. Check the separate stop-complete and ceiling notices.
- [ ] Verify NDL, tissue persistence, decompression ceiling priority, gas fractions, oxygen partial pressure, CNS exposure and rolling OTU displays against the existing model fixtures.
- [ ] Browse the current and saved dive logs, elapsed-time/depth charts, gaps, maximum/minimum readings and saved stop outcomes. Exercise deletion and legacy logs with missing values.

## Air alerts and gas tracking

- [ ] Configure Off, Remind only, Track air and Live receiver; exercise repeating, one-time and sequenced reminders, prompts, message text, styling and dismissal.
- [ ] Enter manual pressure, confirm units, slider range, starting pressure and reserve. Exercise background reminders and pressure entry during camera use and recording.
- [ ] Verify estimated consumption, bottom time, reserve and planned-ascent alerts, critical gas warnings, second-tank entry and explicit buddy-air confirmation.
- [ ] Check camera air readouts, missing or stale readings, stop/air alert priority, and isolation between simulated and live gas state.
- [ ] Exercise the experimental BLE receiver discovery, characteristic mapping, reconnect and freshness behavior with the camera housing still connected. Receiver support depends on compatible hardware.

## Diagnostics and development builds

- [ ] Open Diagnostics, inspect link, firmware and live sensor data, capture pressure diagnostics and export the diagnostic bundle.
- [ ] Exercise debug simulation and scripted scenarios, including malformed packets, duplicates, loss of telemetry and recovery.
- [ ] In Depth Lab, set and vary simulated depth live over laptop USB while retaining the real housing Bluetooth connection. Disconnect the controller and verify source restoration.
- [ ] Check that the normal APK excludes the USB simulator and that the separately installed Depth Lab package keeps its own app data.

## Camera settings by mode

Each available control has its own box below. The final section lists the nine capability checks for the archived S25 configuration. Short option lists show the recorded choices. Longer lists and all numeric detents are preserved in the linked inventory.

### Pro Video

- [ ] White balance (pro_video.white_balance).
- [ ] ISO (pro_video.iso).
- [ ] Focus (pro_video.manual_focus).
- [ ] Focus Assist (pro_video.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (pro_video.focus_curve).
- [ ] Shutter (pro_video.shutter_speed).
- [ ] Exposure Value (pro_video.exposure_value).
- [ ] Resolution — SD 480p, HD 720p, FHD 1920×824, FHD, UHD 4K, 8K (pro_video.resolution).
- [ ] Capture FPS — 15fps, 24fps, 26fps, 27fps, 30fps, 60fps (pro_video.frame_rate).
- [ ] Playback FPS (pro_video.playback_fps).
- [ ] Video bitrate — Auto, 8, 10, 15, 20, 30, 40, 50, 60, 80, 100, 120, 160 Mbps (pro_video.video_bitrate).
- [ ] Aspect ratio — 16:9, 4:3, Full (pro_video.aspect_ratio).
- [ ] Flash / Torch — Off, Torch (pro_video.flash).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (pro_video.lens).
- [ ] Metering — Matrix, Center, Spot (pro_video.metering).
- [ ] Guides (pro_video.guides).
- [ ] Exposure display — Off, Zebra ≥70 IRE, Zebra ≥95 IRE, False colour (pro_video.exposure_display).
- [ ] HDR video (pro_video.hdr).
- [ ] Samsung LOG (experimental) (pro_video.log).
- [ ] Video stabilization — Off, Standard (pro_video.video_stabilization).
- [ ] Microphone audio (pro_video.audio_recording).
- [ ] Dive depth metadata (pro_video.metadata_depth).
- [ ] Water temperature metadata (pro_video.metadata_temperature).
- [ ] Heading metadata (pro_video.metadata_heading).
- [ ] Pressure metadata (pro_video.metadata_pressure).
- [ ] Exposure metadata (pro_video.metadata_exposure).

### Slow Motion

- [ ] Video size — HD 720p, FHD 1920×824, FHD, UHD 4K, 8K (slow_motion.resolution).
- [ ] Aspect ratio (slow_motion.aspect_ratio).
- [ ] Capture FPS (slow_motion.frame_rate).
- [ ] Playback FPS (slow_motion.playback_fps).
- [ ] Video bitrate — Auto, 8, 10, 15, 20, 30, 40, 50, 60, 80, 100, 120, 160 Mbps (slow_motion.video_bitrate).
- [ ] Audio recording (slow_motion.audio_recording).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (slow_motion.lens).
- [ ] Flash / Torch — Off, Torch (slow_motion.flash).
- [ ] EV (slow_motion.exposure).
- [ ] Focus (slow_motion.manual_focus).
- [ ] Focus Assist (slow_motion.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (slow_motion.focus_curve).
- [ ] White balance (slow_motion.white_balance).
- [ ] Focus — Continuous AF, Single AF (slow_motion.focus_mode).
- [ ] Guides (slow_motion.grid).

### Hyperlapse

- [ ] Flash / Torch — Off, Torch (hyperlapse.flash).
- [ ] Video size — FHD, UHD 4K (hyperlapse.resolution).
- [ ] Aspect ratio (hyperlapse.aspect_ratio).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (hyperlapse.lens).
- [ ] EV (hyperlapse.exposure).
- [ ] Video format — H.264, HEVC / H.265 (hyperlapse.video_format).
- [ ] Video bitrate — Auto, 8, 10, 15, 20, 30, 40, 50, 60, 80, 100, 120, 160 Mbps (hyperlapse.video_bitrate).
- [ ] Recording time — ∞, 10m, 30m, 60m, 120m, 180m, 300m (hyperlapse.recording_time).
- [ ] Speed — Night 45x, Night 15x, Auto, 5x, 10x, 15x, 30x, 60x (hyperlapse.speed).
- [ ] Day / Night — Day, Night (hyperlapse.day_night).
- [ ] Focus (hyperlapse.manual_focus).
- [ ] Focus Assist (hyperlapse.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (hyperlapse.focus_curve).
- [ ] Guides (hyperlapse.grid).

### Video

- [ ] Video size — 8K, UHD 4K, FHD, HD 720p, SD 480p, plus QHD when Super Steady and the ultrawide recorder support it (video.resolution).
- [ ] Capture FPS — 15fps, 24fps, 26fps, 27fps, 30fps, 60fps (video.frame_rate).
- [ ] Playback FPS (video.playback_fps).
- [ ] Video bitrate — Auto, 8, 10, 15, 20, 30, 40, 50, 60, 80, 100, 120, 160 Mbps (video.video_bitrate).
- [ ] Aspect ratio — 16:9, 1:1, Full (video.aspect_ratio).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (video.lens).
- [ ] Flash / Torch — Off, Torch (video.flash).
- [ ] EV (video.exposure).
- [ ] Auto FPS — Off, 30fps, 30/60fps (video.auto_fps).
- [ ] Video format — H.264 (default), HEVC (video.video_format).
- [ ] Video stabilization — Off, Standard (video.video_stabilization).
- [ ] HDR (video.hdr).
- [ ] Log (video.log).
- [ ] Audio recording (video.audio_recording).
- [ ] Filters (video.filters).
- [ ] Guides (video.grid).

### Portrait Video

- [ ] Lens — Auto, 0.6x, 1x, 3x, front (portrait_video.lens).
- [ ] Aspect ratio — 16:9, 1:1, Full (portrait_video.aspect_ratio).
- [ ] Video size — FHD, UHD 4K (portrait_video.resolution).
- [ ] Frame rate (portrait_video.frame_rate).
- [ ] Video bitrate — Auto, 8, 10, 15, 20, 30, 40, 50, 60, 80, 100, 120, 160 Mbps (portrait_video.video_bitrate).
- [ ] Flash / Torch — Off, Torch (portrait_video.flash).
- [ ] EV (portrait_video.exposure).
- [ ] Portrait Video Effects — Blur, Big circle, Colour point, Glitch (portrait_video.background_effect).
- [ ] Focus (portrait_video.manual_focus).
- [ ] Focus Assist (portrait_video.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (portrait_video.focus_curve).
- [ ] Audio recording (portrait_video.audio_recording).
- [ ] Guides (portrait_video.grid).

### Photo

- [ ] Flash — Auto, Off, On (photo.flash).
- [ ] Photo MP (photo.megapixels).
- [ ] Photo format — JPEG, PNG, HEIF, RAW, RAW + JPEG (photo.save_format).
- [ ] Aspect ratio — 4:3, 16:9, 1:1, Full (photo.aspect_ratio).
- [ ] Timer — Off, 2s, 5s, 10s (photo.timer).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (photo.lens).
- [ ] Focus (photo.manual_focus).
- [ ] Focus Assist (photo.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (photo.focus_curve).
- [ ] EV (photo.exposure_compensation).
- [ ] Filters (photo.filters).
- [ ] Guides (photo.grid).

### Portrait

- [ ] Flash (portrait.flash).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (portrait.lens).
- [ ] Timer — Off, 2s, 5s, 10s (portrait.timer).
- [ ] Aspect ratio — 4:3, 16:9, 1:1, Full (portrait.aspect_ratio).
- [ ] EV (portrait.exposure).
- [ ] Background effect — Blur, Studio, High-key mono, Low-key mono, Backdrop, Color point (portrait.background_effect).
- [ ] Effect strength — 0, 1, 2, 3, 4, 5, 6, 7 (portrait.effect_strength).
- [ ] Guides (portrait.grid).

### Food

- [ ] Lens — Auto, 0.6x, 1x, 3x, front (food.lens).
- [ ] Colour temperature (food.color_temperature).
- [ ] EV (food.exposure).
- [ ] Aspect ratio — 4:3, 16:9, 1:1, Full (food.aspect_ratio).
- [ ] Guides (food.grid).

### Night

- [ ] Lens — Auto, 0.6x, 1x, 3x, front (night.lens).
- [ ] Exposure Value (night.exposure).
- [ ] Timer — Off, 2s, 5s, 10s (night.timer).
- [ ] Aspect ratio — 4:3, 16:9, 1:1, Full (night.aspect_ratio).
- [ ] Guides (night.grid).

### Expert RAW

- [ ] Flash — Auto, Off, On (expert.flash).
- [ ] Photo MP (expert.megapixels).
- [ ] Aspect ratio — 4:3, 16:9, 1:1, Full (expert.aspect_ratio).
- [ ] RAW / JPEG — RAW, JPEG, RAW + JPEG, PNG, HEIF (expert.save_format).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (expert.lens).
- [ ] White balance (expert.white_balance).
- [ ] ISO (expert.iso).
- [ ] Focus (expert.manual_focus).
- [ ] Focus Assist (expert.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (expert.focus_curve).
- [ ] Shutter (expert.shutter_speed).
- [ ] Exposure Value (expert.exposure_value).
- [ ] Exposure monitor (expert.exposure_monitor).
- [ ] Guidelines (expert.guidelines).
- [ ] Guides (expert.grid).
- [ ] HDR (expert.hdr).
- [ ] Virtual aperture (expert.virtual_aperture).
- [ ] ND filter — Off, 2 stops, 4 stops, 6 stops, 8 stops, 10 stops (expert.nd_filter).
- [ ] Astrophotography — Off, 4 min, 7 min, 10 min (expert.astrophotography).
- [ ] Sky Guide (expert.sky_guide).
- [ ] Astro Portrait (expert.astro_portrait).
- [ ] Multi Exposures (expert.multi_exposure).
- [ ] Multi Exposure shutter — Continuous, Manual (expert.multi_exposure_shutter).
- [ ] Multi Exposure overlay — Add, Average, Bright, Dark (expert.multi_exposure_overlay).
- [ ] Multi Exposure frames — 2, 3, 4, 5, 6, 7, 8, 9 (expert.multi_exposure_frames).
- [ ] Ocean Mode (expert.ocean_mode).
- [ ] Aqua tone (expert.aqua_tone).
- [ ] Capture interval — Off, 2s, 5s, 10s (expert.ocean_capture_interval).

### Pro Photo

- [ ] White balance (pro.white_balance).
- [ ] ISO (pro.iso).
- [ ] Focus (pro.manual_focus).
- [ ] Focus Assist (pro.focus_peaking).
- [ ] Focus Curve — Linear, SquareRoot, Logarithmic (pro.focus_curve).
- [ ] Shutter (pro.shutter_speed).
- [ ] Exposure Value (pro.exposure_value).
- [ ] Photo resolution (pro.megapixels).
- [ ] Photo format — JPEG, PNG, HEIF, RAW, RAW + JPEG (pro.save_format).
- [ ] Aspect ratio — 4:3, 16:9, 1:1, Full (pro.aspect_ratio).
- [ ] Timer — Off, 2s, 5s, 10s (pro.timer).
- [ ] Flash — Auto, Off, On (pro.flash).
- [ ] Lens — Auto, 0.6x, 1x, 3x, front (pro.lens).
- [ ] Metering — Matrix, Center, Spot (pro.metering).
- [ ] Histogram (pro.histogram).
- [ ] Filters (pro.filters).
- [ ] Guides (pro.guides).
- [ ] Exposure display — Off, Zebra ≥70 IRE, Zebra ≥95 IRE, False colour (pro.exposure_display).
- [ ] HDR photo (pro.hdr).
- [ ] Virtual aperture (pro.virtual_aperture).
- [ ] Dive depth metadata (pro.metadata_depth).
- [ ] Water temperature metadata (pro.metadata_temperature).
- [ ] Heading metadata (pro.metadata_heading).
- [ ] Pressure metadata (pro.metadata_pressure).
- [ ] Exposure metadata (pro.metadata_exposure).

### Panorama

- [ ] Lens — Auto, 0.6x, 1x, 3x, front (panorama.lens).
- [ ] Aspect ratio (panorama.aspect_ratio).
- [ ] EV (panorama.exposure).
- [ ] White balance (panorama.white_balance).
- [ ] HDR / LOG — Off, HDR, LOG (panorama.hdr_log).
- [ ] Guides (panorama.grid).
- [ ] Shutter sound (panorama.shutter_sound).

## S25 capability checks

These controls were unavailable in the recorded profile. Verify their disabled state there and test any supported combination separately.

- [ ] Slow Motion — HDR (slow_motion.hdr).
- [ ] Video — Super Steady (video.super_steady).
- [ ] Portrait Video — Effect strength (portrait_video.effect_strength).
- [ ] Portrait Video — HDR (portrait_video.hdr).
- [ ] Photo — Motion photo (photo.motion_photo).
- [ ] Portrait — Skin smoothness (portrait.beauty).
- [ ] Portrait — Lighting (portrait.lighting).
- [ ] Food — Blur effect (food.radial_blur).
- [ ] Night — Capture time (night.capture_time).

The mode rail exposes the twelve capture modes above. Additional catalog IDs and the placeholder phone cursor/target screens have no end-to-end camera-feature sign-off here. [Mode rail and settings](../core/src/main/kotlin/com/mobiledivecontrol/core/CameraCatalog.kt) · [Screen routing](../app/src/main/kotlin/com/mobiledivecontrol/ui/DiveControlScreen.kt) · [Dive profiles](DIVE_PROFILE.md) · [Air alerts](DIVE_ALERTS.md) · [Diagnostics](DIAGNOSTICS.md)
