# Galaxy S25 camera thermal audit

The Galaxy S25 ran the twelve modes below in order on the original and optimized debug builds. The app uses the sensor, image processor and viewfinder even before recording. Pro Video adds the encoder at UHD 60. The earlier dive reached a skin-sensor reading of 45.1 °C immediately before the camera disconnected. In this bench test, Android entered moderate thermal stress during preview alone. [Earlier dive measurement](OPTIMIZATION_RANKING.md)

The comparison used the same rear 1× lens, a charging phone, the existing thermal policy and three 2.2-second windows per mode after the camera settled. The chart reports median app CPU as a percentage of one CPU core. Frame counts come from the app’s displayed-frame counter, or its direct-preview counter for Expert RAW. These counters measure different stages of the preview pipeline. Neither measures video encoding speed.

| Mode | Main sustained or capture-specific work | App CPU before → after | Preview fps before → after |
|---|---|---:|---:|
| 1. Pro Video | UHD 60 sensor and ISP, manual focus and exposure feedback, stabilization and encoding during capture | 71.8 → 68.5% | 15.0 → 15.0 |
| 2. Slow Motion | High-speed Camera2 session, high-rate sensor delivery and encoding. Independent playback timing can add file processing | 48.4 → 46.2% | 15.0 → 15.0 |
| 3. Hyperlapse | Sensor and preview stay live between saved frames. The Night setting adds GPU frame accumulation | 38.0 → 38.1% | 15.0 → 15.0 |
| 4. Video | UHD 30 sensor and ISP in the test. Recording adds encoding, optional audio and selected stabilization | 44.6 → 44.3% | 15.0 → 15.0 |
| 5. Portrait Video | Subject segmentation, mask upload and background compositing. Recording can require separate display and encoder draws | 72.1 → 69.6% | 15.0 → 15.0 |
| 6. Photo | Continuous preview, enabled gesture and focus processing. Pressing the shutter adds still encoding | 64.1 → 62.4% | 15.0 → 15.0 |
| 7. Portrait | The S25 selected Samsung bokeh at 1×. Other supported settings can select software tracking and compositing | 55.4 → 48.9% | 30.0 → 30.0 |
| 8. Food | Normal preview plus colour-temperature requests. The radial-blur control was unavailable in this configuration | 59.7 → 60.3% | 15.0 → 15.0 |
| 9. Night | Continuous preview before the shutter. Night capture can add longer exposure and device processing | 62.0 → 64.2% | 15.0 → 15.4 |
| 10. Expert RAW | RAW and JPEG outputs, optional multiframe blending and aperture processing. Sky Guide adds sensor work when enabled | 66.2 → 55.9% | 30.0 → 30.0 |
| 11. Pro Photo | Continuous manual-control feedback. Output format, aperture and enabled capture metadata add work at the shutter | 62.8 → 57.9% | 15.0 → 15.0 |
| 12. Panorama | High-resolution YUV, viewfinder thumbnail conversion and tone mapping. An active sweep adds motion tracking and stitching | 75.8 → 81.3% | 15.0 → 15.0 |

Both preview passes reported zero camera runtime failures in their measurement windows. The initial comparison includes the first settings optimization and the Expert RAW change. The Panorama-specific optimization and the dial refinement were made after that comparison. A 2.2-second sample at 15 fps has approximately 33 frames. A one-frame difference changes the reported rate by 0.45 fps. The initial Pro Video pass started at moderate thermal stress on the original build and light stress on the optimized build. The short measurements establish workload and frame delivery. They cannot establish thermal equilibrium inside a housing.

## Settings and image processing

The reducer, camera callbacks and HUD requested the full settings catalog on routine meter updates. Building it filters the ISO ladder, applies lens and frame-rate constraints, and resolves pipeline compatibility. The optimized code retains up to eight recently resolved lists. Each match checks the mode, device variant, lens inventory, hardware capabilities and the selections that govern control limits. A focus movement can reuse the list and still read the newly selected focus value. Frequent individual camera setting lookups now use a suffix index. Lookups that accept several legacy names retain catalog order.

Both foreground passes produced the same 178 control records, including selected value, availability and ordered options. An on-device fixture also replayed each of the 3,689 enumerated options one at a time through the original and updated catalog code. The fixture used the app’s default capability inputs and the settings observed on the S25. All twelve mode checksums matched across the resolved control descriptions and effective selections. Physical camera tests used the configurations in the inventory. They do not cover the Cartesian product of all setting combinations. [Complete setting inventory and workload by control](S25_CAMERA_SETTING_THERMAL_AUDIT.csv)

| Operation on the S25 | Original CPU time | Optimized CPU time | Output check |
|---|---:|---:|---|
| Resolve unchanged control limits on a meter update | 1.09–10.92 µs per call, depending on mode | 0.043–0.265 µs | Identical settings replay checksums |
| Resolve limits and read a changed dial value in each mode | 1.16–9.34 µs per change | 0.20–1.51 µs | Same values at every tested dial position |
| Merge three 640 × 480 JPEGs, Add | 40.53 ms | 10.06 ms | Identical decoded pixel checksum |
| Same merge, Average | 36.15 ms | 10.30 ms | Identical decoded pixel checksum |
| Same merge, Bright | 38.60 ms | 10.25 ms | Identical decoded pixel checksum |
| Same merge, Dark | 31.93 ms | 10.26 ms | Identical decoded pixel checksum |
| Panorama HDR tone mapping, 209,088 pixels | 4.90 ms | 3.37 ms | Identical checksum across all 16,777,216 RGB inputs |
| Panorama Log tone mapping, same input count | 4.88 ms | 3.49 ms | Identical checksum across all 16,777,216 RGB inputs |

The JPEG merger now writes packed colour values directly and reuses its two row buffers throughout a capture. With 8-bit channels, the weighted average at any history weight of 255 or higher rounds to the same value as weight 255. Bounding the weight prevents multiplication overflow. An independent calculation checked 589,824 channel and weight combinations, including the maximum possible frame index. The Panorama code builds a 256-entry transfer table for each active colour profile. Off still passes the original pixel through.

The operation timings are medians of seven trials for the meter lookup, eleven for dial changes, and five for JPEG merges. For Panorama, the original and final APKs ran in interleaved order four times each, with nine trials per invocation. The Off path took 0.83 ms on both. These are CPU measurements on the handset. They exclude sensor and ISP power, heat transfer through the housing, and charging power.

## Physical capture verification

The original-build capture run published four videos before USB monitoring disconnected and interrupted the run. Android’s media extractor read the following sample timings directly from the temporary files. Presentation rate reflects the output timeline. Hyperlapse deliberately creates a shorter timeline.

| Mode | Encoded format | Frames | Presentation fps |
|---|---|---:|---:|
| Pro Video | AVC, 3840 × 1772 | 371 | 59.98 |
| Slow Motion | HEVC, 1920 × 1080 | 360 | 59.81 |
| Hyperlapse | HEVC, 1920 × 1080 | 13 | 30.00 |
| Video | AVC, 3840 × 1772 | 184 | 30.00 |

The exact optimized APK subsequently completed 90-second camera tests in all twelve modes on the unlocked S25. The highest skin temperature was 43.7 °C in Pro Video at UHD 60. The phone reached moderate thermal stress during that recording. The original short preview comparison above measured higher CPU in Food, Night and Panorama, and approximately the same CPU in Hyperlapse. The sustained tests measured temperature on the optimized build. [Per-mode temperatures and output files](S25_MODE_TEMPERATURE_VERIFICATION.md) · [Original device measurements and benchmark fixtures](S25_CAMERA_BENCHMARK_EVIDENCE.zip)

## HUD recomposition, recording clock and lab build (2 December 2026)

A second pass measured the Depth Lab build on the same S25 (Android 17, USB-powered, screen unlocked, stationary indoor scene, Pro Video UHD 3840 × 2160 at 60 fps) with no hands on the phone: the lab's on-screen housing panel was driven over ADB, the thermal service was read from its live HAL section, per-thread CPU came from two-sample `top` averages over the whole window, HUD frame statistics from `gfxinfo`, and the saved file was verified by parsing its MP4 index. Both sessions started the measurement window at a 39.2 °C skin reading after a 20-second warm-up: 60 seconds of viewfinder, then 120 seconds of recording. The baseline was the debuggable lab build with the revised thermal policy only; the comparison build added the changes below and was installed non-debuggable (ART will not optimise a debuggable process).

The changes: the camera HUD no longer recomposes on every metered-exposure reading (the Auto ISO, shutter, white-balance and EV chips read the live value through a composition local while the rest of the tree sees a state with that field cleared, and the camera controller still receives every tick); the recording clock reaches Compose once per displayed second instead of once per encoded frame; a metered reading equal to the stored one no longer runs the reducer; the Sky Guide feature asks for a GNSS fix at most every two minutes instead of on every state pass; the lab build type is non-debuggable and profileable, with the lab-only hooks gated by a compile-time `ENGINEERING` flag; a compass gyro-staleness sentinel that wrapped on subtraction was fixed; and the thermal policy stops the camera only at the platform's critical level (see the policy paragraph in [OPTIMIZATION_RANKING.md](OPTIMIZATION_RANKING.md)).

| 60 s viewfinder, % of one core | Baseline (debuggable) | Revised (non-debuggable) |
|---|---:|---:|
| App process | 53.6 | 39.5 |
| App main thread | 12.3 | 6.6 |
| GL focus-peaking thread | 8.8 | 8.1 |
| RenderThread | 3.1 | 3.2 |
| Binder threads | 8.8 | 7.7 |
| Vendor camera provider | 202 | 210 |
| cameraserver | 28.8 | 29.7 |
| SurfaceFlinger | 12.2 | 12.4 |
| Whole device user + sys (of 800) | 342 | 329 |
| HUD frames drawn per second | 10.8 | 10.6 |
| HUD frame time p50 / p90 / p99 (ms) | 8 / 12 / 25 | 7 / 9 / 12 |
| Janky HUD frames | 33 (5.1 %) | 0 |
| Skin start → end (°C) | 39.2 → 40.8 | 39.2 → 41.2 |

| 120 s UHD60 recording, % of one core | Baseline (debuggable) | Revised (non-debuggable) |
|---|---:|---:|
| App process | 90.8 | 63.1 |
| App main thread | 16.8 | 7.4 |
| GL focus-peaking thread | 8.7 | 8.4 |
| RenderThread | 3.9 | 4.2 |
| MediaCodec threads | 4.6 | 4.5 |
| Binder threads | 11.6 | 10.2 |
| Vendor camera provider | 208 | 217 |
| cameraserver | 28.6 | 29.3 |
| media.hwcodec | 10.8 | 11.1 |
| SurfaceFlinger | 13.2 | 13.3 |
| Whole device user + sys (of 800) | 411 | 394 |
| HUD frames drawn per second | 11.7 | 11.7 |
| HUD frame time p50 / p90 / p99 (ms) | 8 / 12 / 19 | 7 / 10 / 13 |
| Janky HUD frames | 50 (3.6 %) | 1 (0.07 %) |
| Skin start → end (°C) | 41.0 → 43.4 | 41.6 → 43.9 |
| Battery start → end (°C) | 40.3 → 43.1 | 41.3 → 43.8 |
| Highest Android thermal status | moderate | moderate |
| Saved file | 7,840 frames in 130.99 s (59.85 fps), 3840 × 2160 AVC, 48 kHz AAC, 17 doubled intervals | 7,835 frames in 130.96 s (59.83 fps), 3840 × 2160 AVC, 48 kHz AAC, 20 doubled intervals |

The app's own CPU fell by about 14 points of a core in the viewfinder and 28 points while recording, the main thread by roughly half, and HUD jank disappeared, while the chips kept printing the live Auto readouts (for example `A 1/125`, `A 300`, `AC 6700K`) and the saved file kept its frame rate, resolution and audio. The skin and battery temperature trajectories did not change within the run-to-run variation: the vendor camera provider, cameraserver, the hardware encoder and the display account for roughly 270 of the 390–410 busy percentage points during recording, and the provider itself moved by about the same amount as the app saved. Recording continued through the moderate level in both sessions; under the earlier policy the baseline would have throttled at the light level or the first 0.85 headroom forecast.

## UHD60 endurance: revised policy against the stock camera (2 December 2026)

Method: Galaxy S25 SM-S931W on Android 17, charging over the cable, driven only over adb. Each run began after a forced cool-down to 37.9 °C skin, selected the 1× lens and recorded 3840 × 2160 at 60 fps until the app itself stopped or 720 s elapsed. Skin and battery temperatures were read every 10 s from the live HAL section of `dumpsys thermalservice`. The Depth Lab run used the non-debuggable build with the revised policy (half-rate viewfinder from the severe level, stop only at critical). The reference run used the Samsung Camera in Video mode; its Super steady option had to be switched off because UHD is not offered while it is on. Frame counts come from the saved files' `moov` boxes.

| Minute | Depth Lab skin / battery °C (Android status) | Samsung Camera skin / battery °C (Android status) |
|---:|---|---|
| 0 | 39.7 / 39.8 (none) | 40.1 / 39.9 (light) |
| 1 | 42.4 / 42.0 (moderate) | 42.0 / 41.7 (moderate) |
| 2 | 43.2 / 43.0 (moderate) | 43.3 / 43.3 (moderate) |
| 3 | 44.1 / 44.1 (moderate) | 43.9 / 43.9 (moderate) |
| 4 | 44.8 / 44.9 (moderate) | 45.2 / 45.2 (severe) |
| 5 | 45.5 / 45.6 (severe) | 46.3 / 46.2 (severe) |
| 6 | 46.3 / 46.3 (severe) | 46.9 / 46.9 (critical, recording already ended) |
| 7 | 46.6 / 46.8 (severe) | – |

| | Depth Lab (revised policy) | Samsung Camera |
|---|---|---|
| Severe level reached | 263 s | 224 s |
| Critical level reached | 430 s (47.0 °C) | 335 s (47.0 °C) |
| Recording ended | 430 s, stopped by the app at critical; segment saved and published | 342 s, "Storage full" dialog (1.9 GB left on the 101 GB phone) |
| Saved file | 25,711 frames in 432.08 s (59.51 fps), AVC 3840 × 2160, 48 kHz AAC, 2.61 GB (48 Mbit/s), 205 doubled frame intervals | 20,268 frames in 341.53 s (59.34 fps), HEVC 3840 × 2160, 48 kHz AAC, 5.13 GB (120 Mbit/s), 2 doubled frame intervals |
| Viewfinder during the run | Full rate to 263 s, half rate afterwards; never dimmed or paused | Samsung's own behaviour, not instrumented |

Before the policy revision the same build stopped the same recording after about a minute, at the light level and 44.5 °C battery. With the revision it recorded for 7 min 10 s and stopped only when Android reported critical, which is the level at which the platform itself intervenes. The two applications heat the handset along the same curve: at every minute the readings agree within 1 °C, and the stock camera reached the severe and critical levels earlier, in part because it writes two and a half times the bitrate. The stock camera's own thermal stop point was not reached because the storage filled first, so the comparison establishes that Depth Lab heats the phone no faster than the stock camera, not how long the stock camera would have continued.

Both runs were charging, which adds heat that a sealed housing in water does not; in-housing endurance must be measured separately. The saved files kept their resolution, frame rate and audio in both cases. The lower Depth Lab bitrate (48 against 120 Mbit/s) is the existing encoder configuration and was not changed by this work. Auto keeps it; an explicit Video bitrate can now raise it. [Video bitrate and codec](#video-bitrate-and-codec-3-december-2026)

Open items noted by the review of this change set, none of them regressions: every accepted housing pressure packet still recomposes the HUD root through the telemetry timestamps (the HUD copy clears only the metered readout), so the same CompositionLocal pattern could be extended once a streaming housing is available for measurement; the preview host still recomposes on each metered tick because it reads the live state during composition; and the direct Camera2 recorder deletes its prepared file when the HAL evicts the camera mid-take instead of finalizing it, a pre-existing path on the 8K, high-speed and hyperlapse routes.

## Video bitrate and codec (3 December 2026)

Comparing each video mode with the legacy app found three recording regressions from the thermal work. A per-resolution table replaced CameraX's own bitrate for SDR video, Pro Video recorded HEVC instead of AVC, and Video defaulted to HEVC instead of H.264. Each is restored:

- Video bitrate Auto, the default in Video, Pro Video, Slow Motion, Hyperlapse and Portrait Video, sets no CameraX target. The Recorder again uses its profile-derived rate, which the S25 runs above recorded as 48 Mbit/s for UHD60 AVC and 60 Mbit/s for UHD60 HDR HEVC. LOG keeps its 100 Mbit/s target, and the prepared, high-speed and 8K recorders keep their own rates.
- Pro Video records AVC in SDR, as the legacy app did and as the earlier S25 comparisons measured. HDR remains HEVC Main 10.
- Video format defaults to H.264. A saved HEVC choice is kept.

An explicit Video bitrate from 8 to 160 Mbit/s can be chosen in Options. Slow Motion, Hyperlapse and Portrait Video now show the Options tile at the start of their rails, as Video already did. The runtime clamps the choice to the encoder's advertised window for the actual codec, size and rate, and says so when it does. Samsung LOG and the S24's dedicated UHD routes require Auto. The choice is fixed for a whole take, and a shutter press made while a recording-setting change is still pending now waits for the replacement recorder instead of starting on the outgoing one.

A higher bitrate writes more data and adds encoder and storage work and heat. This has not been measured on the S25. Before recommending a high value for long takes, compare the time to the Cooling stop at UHD60 for Auto against 160 Mbit/s under the conditions in the endurance section above.
