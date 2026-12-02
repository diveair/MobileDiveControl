# Galaxy S25 Pro Video UHD60 preview and heat

The original 49.35 ms was the 95th-percentile interval between camera image updates in the live viewfinder. The median was 33.15 ms. Samsung’s corresponding display-layer measurements were 16.66 ms at both the median and 95th percentile. At 60 Hz a refresh lasts 16.67 ms. The original warm policy skips alternate 60 fps preview images. An update delayed by one more refresh produces a gap near 50 ms. The original saved AVC video had a 16.678 ms 95th-percentile frame interval.

## Physical measurements

Pro Video, rear wide 1×, 3840 × 2160 at the selected 60 fps, audio enabled, stationary scene, fixed brightness 192/255. Each capture ran for about 90 seconds. Temperatures are Android’s reported skin and battery sensor readings, from the first sample through the highest sample including the post-record tail. Percentiles describe gaps between successive fresh images. Original DiveControl used camera-image callbacks from its TextureView. Dedicated surfaces and Samsung use actual presentation timestamps from SurfaceFlinger. These are adjacent observation points in the display pipeline. The encompassing HUD has separate updates.

| Run | Preview fps | p50 ms | p95 ms | p99 ms | Skin start → peak °C | Battery start → peak °C | App CPU, % of one core |
|---|---:|---:|---:|---:|---:|---:|---:|
| Samsung Pro Video | 59.20 | 16.66 | 16.67 | 33.32 | 38.0 → 42.1 | 38.8 → 41.6 | — |
| Original DiveControl, first run | 31.56 | 33.15 | 49.35 | 51.32 | 37.2 → 42.4 | 37.7 → 41.8 | 95.3 |
| Original DiveControl, matched start | 29.89 | 33.26 | 49.92 | 52.41 | 38.0 → 43.0 | 38.8 → 42.4 | 98.1 |
| Dedicated display surface | 29.98 | 33.32 | 49.98 | 49.99 | 38.0 → 42.8 | 38.8 → 42.1 | 88.4 |
| Display clock | 30.00 | 33.32 | 49.99 | 49.99 | 38.0 → 42.6 | 38.9 → 41.9 | 88.8 |
| Full-rate warm experiment | 44.89 | 16.66 | 33.33 | 49.99 | 38.0 → 42.6 | 38.8 → 41.9 | 91.3 |
| Intermediate release build, before timing correction | 30.30 | 33.32 | 49.99 | 49.99 | 37.9 → 42.6 | 38.7 → 42.1 | 60.4 |
| Display timing, installed debug configuration (selected) | 30.00 | 33.32 | 33.33 | 33.33 | 38.0 → 42.8 | 38.7 → 42.3 | 91.2 |
| Deferred preview-buffer acquisition experiment | 30.01 | 33.32 | 33.33 | 33.33 | 38.0 → 42.7 | 38.8 → 42.1 | 89.7 |
| Selected code in non-debuggable release | 30.00 | 33.32 | 33.33 | 33.33 | 38.0 → 42.8 | 38.7 → 42.4 | 59.2 |

The installed build used 6.9 percentage points less process CPU during recording than the original. Skin temperature rose 4.8 °C and the battery rose 3.6 °C. The original rises were 5.0 °C and 3.6 °C. Samsung’s rises were 4.1 °C and 2.8 °C. The installed build reached a lower skin peak than the original, while the battery rise matched the original. Samsung retained the lowest heat rise on both sensors.

In the matched-start original run, 11.1% of camera-image intervals were 45–55 ms. No interval in that range appeared in the 2,292 consecutive gaps sampled from the installed build’s display layer. Samsung occasionally needed a second refresh, as its 33.32 ms 99th percentile shows.

## Preview and recording paths

The original peaking renderer wrote its image into a TextureView that Android composited inside the window with the HUD. The updated fixed-rate UHD60 path gives the viewfinder its own SurfaceView. The S25 composition trace shows the hardware composer handling that surface. The shader still supplies focus peaking and exposure aids. Display-clock callbacks coalesce pending preview work. The encoder receives its own camera stream. Other modes select their existing preview implementation when changing modes.

Presentation traces from the intermediate display-clock build include intervals where the GPU had finished the image before its requested time and the panel presented it one refresh late. Display scheduling explains those particular long gaps. Samsung’s proprietary pipeline exposed camera ID 56 and saved HEVC. DiveControl used the public camera stream on ID 0 and saved AVC. These runs cannot apportion the remaining heat difference between the ISP, codecs, peaking, display pipeline and other services.

## Saved footage and regression checks

The selected APK saved 3840 × 2160 AVC with AAC audio at 59.90 fps and 48.87 Mb/s. The saved p95 frame interval was 16.678 ms, with 0 duplicate timestamps and 7 intervals over 25 ms. Three decoded frames at the beginning, middle and end had green-channel intensity ranges of 255, 255, 250 on a 0–255 scale. The selected values, option lists and status matched the original APK for all 25 Pro Video controls.

The physical lens matched all 11 points on the November 22 manual-focus curve to within 0.025 diopters. The near endpoint reported 16.971 diopters.

The UHD60 stationary-target test collected 2198 camera-service focus samples. The two manual positions measured 7.993 and 2.003 diopters. The evidence contains the AF mode counts for each stage. Subjective tracking on a moving target was outside this stationary comparison.

All five mode transitions produced advancing frames and a nonblank live viewfinder. Tested order was ProVideo → Photo → Video → Panorama → ProVideo.

The debug app matched all 32 reference chart hashes across 196,608 rendered pixels.

The depthLab app matched all 32 reference chart hashes across 196,608 rendered pixels.

Unit test executions by target were core/test 655 (0 failed), app/testDebugUnitTest 312 (0 failed), app/testDepthLabUnitTest 314 (0 failed), app/testReleaseUnitTest 312 (0 failed).

The comparison covers this phone, scene and run length. Thermal sensors have 0.1 °C reporting resolution. A single pair cannot establish small temperature differences for other scenes or longer dives.

[Android frame pacing](https://developer.android.com/games/sdk/frame-pacing/) · [CameraX preview implementations](https://developer.android.com/media/camera/camerax/preview) · [Timestamp and thermal evidence](S25_UHD60_PREVIEW_EVIDENCE.zip)
