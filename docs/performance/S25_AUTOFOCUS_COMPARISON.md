# Galaxy S25 focus, preview and recording verification

Both apps ran on the same SM-S931W on November 29, 2026. The historical reference was the last published GitHub mainline commit available three weeks earlier, dated September 24. The next mainline commit was November 19. The installed regular and Depth Lab APKs share the same camera implementation. [Historical source](https://github.com/diveair/MobileDiveControl/tree/211cb8f37c9e17114408afeee8b0bcfff98ef587) · [Next mainline commit](https://github.com/diveair/MobileDiveControl/commit/a7d7515)

## Legacy autofocus and the retained macro range

| Behavior | Legacy | Installed |
|---|---|---|
| Reframing | Release on the first gyro reading at 0.10 rad/s. Allow 320 ms to settle after motion. | Same decision and timing, using squared speed. |
| Stationary housing | Start monitoring 120 ms after a hold. Check at most once per 80 ms. Two consecutive readings below 78% of the reference release focus. | Same pixels, release conditions, threshold and reference update. |
| Acquisition | 650 ms initial settling and a 900 ms fallback for missing hardware feedback. | Same policy, including the original fallback. |
| Focus calculation | Read both ends of each adjacent pixel pair. | Reuse the shared pixel. A 640 × 480 frame needs 2,160 luminance evaluations instead of 4,240. Skip hold monitoring on fixed-focus lenses. |
| Manual focus | Named rear 1× used the S25’s declared 10 D range. | The November 22 calibrated macro range and manual wheel are retained. |
| Submitting requests | Individual camera paths wrote their own standard focus keys. | App-controlled paths share one writer. Releasing a hardware lock preserves CameraX’s tagged request when the mode and distance are already correct. |

The two compiled focus policies made identical decisions for 100,000 gyro inputs and 100,000 sharpness-loss inputs including values beside the thresholds. All policy constants matched. A separate test reproduced historical scores exactly across 112 image layouts. The older build used CameraX 1.5.3 and the current app uses 1.7.0. [Sharpness implementation](../../app/src/main/kotlin/com/mobiledivecontrol/ui/camera/FocusSharpness.kt) · [November 22 calibration change](https://github.com/diveair/MobileDiveControl/commit/42c628041b62554bd436d81579c686280a512769)

Direct-buffer CPU timing on the S25 used four 640 × 480 buffers per pixel format. After warm-up, eight counterbalanced batches of 400 passes per implementation were timed on the same thread.

| Input | Historical median | Optimized median | Time saved |
|---|---:|---:|---:|
| YUV | 115.3 µs | 53.7 µs | 53.4% |
| RGBA | 290.8 µs | 143.5 µs | 50.6% |

At the maximum held-plane monitoring rate, this saves approximately 0.8 ms of CPU time per second for YUV or 1.8 ms for RGBA. The focus calculation accounts for little of the sustained camera workload. Active focus pulls can sample more often.

## Actual lens movement

The same S25 rear 1× lens was swept through the manual wheel in tenths. Each entry is the median over the last 550 ms of available settled hardware results at that position. A larger diopter value focuses closer.

| Dial | Legacy lens distance | Installed lens distance |
|---:|---:|---:|
| 0.0 | 10.000 D | 16.971 D |
| 0.1 | 9.000 D | 15.274 D |
| 0.2 | 8.000 D | 13.577 D |
| 0.3 | 7.000 D | 11.880 D |
| 0.4 | 6.000 D | 10.183 D |
| 0.5 | 5.000 D | 8.486 D |
| 0.6 | 4.000 D | 6.788 D |
| 0.7 | 3.000 D | 5.091 D |
| 0.8 | 2.000 D | 3.394 D |
| 0.9 | 1.000 D | 1.697 D |
| 1.0 | 0.100 D | 0.100 D |

The autofocus test started both builds at the same physical planes. A steady scene was observed before moving the lens manually, then the app was switched back to AF. Settling means at least 500 ms within 0.15 D of the last two-second median. The time includes the camera graph handoff. The range over the final four seconds indicates how much the lens continued to move.

| Mode and starting plane | Legacy time | Installed time | Legacy final range | Installed final range |
|---|---:|---:|---:|---:|
| Photo, 8 D | 1,698 ms | 1,676 ms | 0.000 D | 0.000 D |
| Photo, 2 D | 1,689 ms | 1,258 ms | 0.000 D | 0.000 D |
| Pro Photo, 8 D | 3,040 ms | 2,577 ms | 0.000 D | 0.098 D |
| Pro Photo, 2 D | 7,419 ms | 559 ms | 7.396 D | 0.000 D |

The timing table uses one paired observation per starting plane and mode. Lens readback shows actuator movement. It cannot establish that the diver’s intended subject is sharp or that underwater moving-subject tracking feels identical. The evidence retains the camera’s reported AF states, including unsuccessful locks. [Android camera metadata monitor](https://source.android.com/docs/core/camera/debugging)

## Preview cadence and heat

The earlier viewfinder dropped three of every four 60 fps input images when warm. The installed display path accepts natural 24–30 fps preview frames and alternate 60 fps frames. At ordinary native viewfinder rates, Food, Night, Panorama and Video with no shader controls send the preview directly to CameraX’s PreviewView. Other modes retain live peaking and exposure aids. The shader skips coarse texture reads when an edge cannot receive a peaking highlight. Display-only frame skipping is limited to dedicated preview outputs. Recording surfaces keep their source cadence. [Android SurfaceTexture API](https://developer.android.com/reference/android/graphics/SurfaceTexture)

| S25 rear 1× Photo preview | Before preview change | Installed | Samsung Camera |
|---|---:|---:|---:|
| Camera viewfinder fps | 15.00 | 29.51 | 29.63 |
| Median frame interval, ms | 66.64 | 33.35 | 33.32 |
| 95th-percentile interval, ms | 83.90 | 50.41 | 33.33 |
| Skin temperature | 38.6 → 40.8 °C | 39.7 → 41.2 °C | 39.8 → 42.4 °C |
| Battery temperature | 39.6 → 40.9 °C | 40.8 → 41.5 °C | 40.9 → 42.3 °C |

USB, the rear 1× lens and fixed brightness (0.311) were used throughout. DiveControl timing comes from individual new images consumed by TextureView. Samsung timings come from SurfaceFlinger on its dedicated camera layer. The respective SurfaceFlinger measurements for DiveControl’s composed HUD are also preserved in the evidence. Thermal readings cover about 56 seconds. The two final apps started within 0.1 °C of one another on both sensors. The previous DiveControl trial started cooler.

An earlier UHD60 viewfinder trace recorded 59.2 camera buffers per second and zero encoder buffers while skin temperature rose 3.1 °C and battery temperature rose 1.6 °C. The sensor, image processor, viewfinder and display were active throughout. Recording adds the UHD stream, hardware encoder, audio and continuous writes. Per-component power rails were unavailable. [Original UHD60 traces](S25_SHUTTER_AND_BATTERY_FOLLOWUP.md)

## Saved footage and images

The installed Pro Video app saved 89.9 seconds of 3840 × 2160 AVC at 59.96 fps with AAC audio, peaking and AF enabled. The video payload averaged 52.18 Mbit/s. Its 5,390 frame timestamps had a median interval of 16.68 ms, a 95th percentile of 16.69 ms and a maximum of 33.36 ms. There were 2 intervals over 25 ms and 0 duplicate timestamps. The recording completed with zero camera errors.

| Pro Video UHD60, 90 s plus startup and tail | Before preview change | Installed | Earlier two Samsung runs (average rise) |
|---|---:|---:|---:|
| Skin | 38.0 → 42.8 °C (+4.8) | 38.0 → 42.8 °C (+4.8) | +3.25 °C |
| Battery | 38.9 → 42.6 °C (+3.7) | 38.9 → 42.5 °C (+3.6) | +1.90 °C |

Both installed APKs matched the reference pixel hashes for 32 combinations of rotation, peaking and exposure assistance, covering 196,608 pixels per APK. Full JPEG decoding and luminance checks passed for the saved stills. Three frames from a separate saved UHD60 clip decoded with distinct image data. Live image data advanced across Photo, Food, Night, Panorama, Video and the return to Photo. The Depth Lab capture also saved a 4000 × 3000 Bayer DNG with its JPEG companion.

The measurements establish encoded dimensions, delivery, rendered chart fidelity and temperatures under the tested conditions. Scene-dependent sharpness, motion blur, noise, color and endurance in the housing require real footage. [Measurements and APK digests](S25_SAVED_PIXEL_EVIDENCE.json)

The core suite passed 655 tests. The Android unit suites passed 312 regular, 314 Depth Lab and 312 release tests with zero failures or skipped tests. The regular and Depth Lab APK digests on the S25 matched the laptop builds.
