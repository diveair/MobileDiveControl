# Galaxy S25 camera temperature and regression verification

Measured on November 27, 2026 on one USB-connected Galaxy S25 (SM-S931W). The regular debug build was SHA-256 `14b5680c0e647ec8b51adfc7cb5645def26e2d87ec54d3e2bdd11016d119a2c1`. The physical capture comparison used the pre-optimization build `5a88e30c2e8120301b80fb4f0943069dcd059dca279276bf2ad5220105ae77b1`. Both APKs used the same application ID. [Pre-optimization source on GitHub](https://github.com/diveair/MobileDiveControl/commit/b380d6ce114874ae415ed5759b0990f8135c9437)

The subsequent camera changes have a separate comparison with matched display brightness, repeated UHD60 recordings and focus measurements. [Latest S25 validation](S25_THERMAL_TUNING_VALIDATION.md)

## Temperature and capture

Skin is the live Samsung thermal HAL’s SKIN sensor. Battery is Android’s battery temperature. The start reading precedes camera launch. The reported peaks include preview, capture, and the first 12 seconds after capture. Each mode ran on the rear 1× camera, in order, with the phone stationary and the housing disconnected. The battery was full at the beginning and Android reported external power in every sample. Ambient temperature was uncontrolled. Camera protection remained enabled.

| Mode | Skin start → peak °C | Battery start → peak °C | Peak Android status | Highest skin / battery °C after camera closed | Output during 90 s |
|---|---:|---:|---|---:|---|
| Pro Video | 39.5 → 43.7 | 39.8 → 42.1 | Moderate | 43.7 / 43.5 | 3840 × 1772, 59.96 fps, 89.90 s, avc + AAC |
| Slow Motion | 38.7 → 42.0 | 39.7 → 41.3 | Moderate | 42.1 / 42.3 | 1920 × 1080, 59.75 fps, 89.88 s, hevc + AAC |
| Hyperlapse | 38.6 → 40.5 | 39.7 → 39.7 | Light | 40.5 / 40.8 | 1920 × 1080, 30.00 fps, 6.03 s, hevc |
| Video | 38.9 → 41.9 | 39.7 → 41.3 | Light | 42.0 / 42.2 | 3840 × 1772, 30.00 fps, 89.80 s, avc + AAC |
| Portrait Video | 38.8 → 41.3 | 39.9 → 41.1 | Light | 41.3 / 41.6 | 1920 × 886, 30.00 fps, 89.93 s, avc + AAC |
| Photo | 38.6 → 40.9 | 39.6 → 40.8 | Light | 41.0 / 41.1 | 3 × jpeg (4080 × 1883) |
| Portrait | 39.1 → 42.3 | 40.8 → 42.0 | Moderate | 42.4 / 42.7 | 3 × jpeg (4080 × 1883) |
| Food | 38.9 → 41.4 | 39.9 → 41.1 | Light | 41.5 / 41.8 | 3 × jpeg (4080 × 1883) |
| Night | 38.6 → 41.2 | 39.6 → 40.9 | Light | 41.2 / 41.5 | 3 × jpeg (4080 × 1883) |
| Expert RAW | 38.9 → 41.4 | 40.9 → 40.9 | Light | 41.4 / 41.7 | 3 × x-adobe-dng (4080 × 3060), 3 × jpeg (4080 × 1883) |
| Pro Photo | 38.9 → 41.3 | 40.9 → 40.9 | Light | 41.4 / 41.7 | 3 × jpeg (4080 × 1883) |
| Panorama | 38.7 → 42.3 | 40.9 → 42.1 | Moderate | — | Acquisition started, review available, 0 saved |

![S25 skin and battery temperature sampled over time in twelve camera modes](S25_MODE_TEMPERATURE_CURVES.svg)

The phone cooled with the camera closed between runs. Each run included approximately 10 seconds of live preview, a 90-second capture interval and 12 seconds for media publication. Video modes recorded continuously, still modes received three shutter presses 30 seconds apart, and Panorama started a stationary sweep. The test used the saved camera settings except for its isolated test album, 1× lens, shutter timer off and optional capture metadata off. It preserved normal warm-preview behavior. Encoded fps was computed from video sample presentation timestamps. Hyperlapse compresses wall time onto a shorter output timeline.

The phone recorded 576 temperature samples during the twelve runs. It reported 0 camera runtime failures and 0 severe-temperature test stops. All twelve camera pipelines delivered preview frames. A separate measurement during cooldown showed that the battery after Pro Video reached 43.5 °C. Android also first reported Moderate after the UHD 30 Video capture window. The next mode started after the phone cooled.

## Features and settings

The on-device inventory covered 178 control records and 3,689 listed choices. 12 of 12 final thermal runs reproduced the original ordered control records exactly, including label, status, effective selection and ordered options. A second same-device capture comparison matched the settings in 12 of 12 modes. The JVM comparison matched across 27,852 camera states, exercising every inventoried option individually, three capability profiles, meter updates, front and rear lens selections, resolution/FPS/ISO combinations, and invalid saved selections. All 36 mode/profile fingerprints matched for resolved controls and both settings menus.

Of 547 entries in the APK, 545 were byte-identical and two DEX files changed. The manifest, compiled resources, all 385 resource files, 22 assets, and 12 native libraries matched. Fresh tests passed with zero failures, errors or skips across 649 core, 304 regular debug, 306 Depth Lab and 304 release test executions.

The single-setting lookup used by the camera controller also matched the former ordered search in all 600 comparisons of 50 literal control suffixes across the 12 original hardware inventories, including 144 lookups that returned a setting.

The following second pass used the same handset with the backup and optimized APK in turn. Video validation decoded images from the start and near the end of each file, inspected the track formats, and counted video samples. JPEG validation decoded the output. RAW validation inspected DNG tags and dimensions. Files were created and removed in a dedicated test album. Times below are single observations with polling at 150 ms. For videos they include reaching a running recording clock above 250 ms. For stills they include MediaStore publication. They cannot establish a change in latency by themselves.

| Mode | Same media format and geometry | Camera failures, backup → final | Action time, ms, backup → final |
|---|---|---:|---:|
| Pro Video | Yes | 0 → 0 | 604 → 602 |
| Slow Motion | Yes | 0 → 0 | 452 → 451 |
| Hyperlapse | Yes | 0 → 0 | 469 → 453 |
| Video | Yes | 0 → 0 | 602 → 603 |
| Portrait Video | Yes | 0 → 0 | 602 → 601 |
| Photo | Yes | 0 → 0 | 1133 → 1148 |
| Portrait | Yes | 0 → 0 | 1311 → 1179 |
| Food | Yes | 0 → 0 | 961 → 814 |
| Night | Yes | 0 → 0 | 1130 → 966 |
| Expert RAW | Yes | 0 → 0 | 829 → 827 |
| Pro Photo | Yes | 0 → 0 | 827 → 669 |
| Panorama | See sweep fixture | 0 → 0 | 153 → 152 |

The phone started physical Panorama acquisition on the backup and optimized builds (True, True). Images from 4 of four generated overlapping sweeps produced byte-identical stitched JPEGs across builds. The fixtures cover left, right, up and down, with HDR and Log processing. These are synthetic frames processed by the handset. A physical moving sweep in a housing remains untested.

### Other physical camera settings

| Case | Backup file inspection | Optimized file inspection |
|---|---|---|
| FHD120to30 | 1920 × 1080, 756 samples, 29.73 presentation fps, 2 decoded frames checked | 1920 × 1080, 756 samples, 29.73 presentation fps, 2 decoded frames checked |
| FHD240to30 | 1920 × 1080, 1396 samples, 27.55 presentation fps, 2 decoded frames checked | 1920 × 1080, 1387 samples, 27.32 presentation fps, 2 decoded frames checked |
| PhotoPng | image/png, 4080 × 1883, decoded=True | image/png, 4080 × 1883, decoded=True |
| PhotoHeif | image/heic, 4080 × 1883, decoded=True | image/heic, 4080 × 1883, decoded=True |
| ProRawPlusJpeg | DNG, 4080 × 3060 + image/jpeg, 4080 × 1883, decoded=True | DNG, 4080 × 3060 + image/jpeg, 4080 × 1883, decoded=True |

The 120 and 240 settings requested real-time capture at the selected high rate and playback at 30 fps. The fps in this table is the measured playback timeline. It should be read alongside sample count and clip duration in the evidence files.

## Measured preview performance

For each APK and mode the separate capture test collected five consecutive 2.2-second preview windows after a 4.1-second settling interval. Each cell reports the median over those windows. Percent CPU uses one logical core as 100%. Preview fps counts the displayed frames or direct-preview frames for that pipeline. The active capture CPU and Samsung camera provider columns come from the longer optimized-build run above. They quantify work during different workloads from the idle preview columns. The Slow Motion provider sample covered part of the capture and Pro Video has no provider sample.

| Mode | Preview CPU %, backup → final | Preview fps, backup → final | Android status, backup / final | App / Samsung provider CPU % during 90 s test |
|---|---:|---:|---|---:|
| Pro Video | 63.7 → 58.7 | 15.0 → 15.0 | Light / Light | 101.9 / — |
| Slow Motion | 40.2 → 41.8 | 15.0 → 15.0 | Light–Moderate / Light–Moderate | 43.6 / 181.3 |
| Hyperlapse | 34.4 → 32.1 | 15.0 → 15.0 | Light / Light | 41.5 / 127.7 |
| Video | 40.9 → 36.4 | 15.0 → 15.0 | Light / Light | 82.7 / 122.2 |
| Portrait Video | 66.7 → 67.3 | 15.4 → 15.0 | Light / Light | 100.7 / 117.2 |
| Photo | 56.0 → 61.2 | 15.0 → 15.0 | Light / Light | 60.2 / 132.0 |
| Portrait | 55.5 → 52.8 | 30.0 → 30.0 | Light–Moderate / Light–Moderate | 58.4 / 120.2 |
| Food | 58.9 → 55.6 | 15.0 → 15.0 | Light / Light | 60.6 / 136.7 |
| Night | 60.8 → 58.0 | 15.0 → 15.0 | Light / Light | 62.5 / 138.5 |
| Expert RAW | 61.2 → 60.8 | 30.0 → 30.0 | Light / Light | 70.5 / 125.1 |
| Pro Photo | 57.2 → 56.9 | 15.0 → 15.0 | Light / Light | 63.4 / 123.9 |
| Panorama | 76.1 → 75.9 | 15.0 → 15.0 | Light–Moderate / Moderate | 81.3 / 146.5 |

## Remaining work that could reduce heat

Android media metrics identify the Qualcomm AVC encoder (`c2.qti.avc.encoder`, hardware flag 1) in the two sustained 3840 × 1772 sessions and the 1920 × 886 Portrait Video session. These recordings already used hardware video encoding. The sensor, image processor, viewfinder and encoder were active together. Their individual power shares were not measured.

1. **Shared analysis frames.** A previous Photo CPU profile attributed 3.50% of inclusive samples to the native YUV-to-RGB conversion. The camera requests RGBA before deciding which frames need gesture, colour or focus analysis. A targeted candidate is to convert only when an actual colour consumer needs the frame. A benchmark must preserve autofocus, exposure feedback, underwater colour correction and gesture response. On this S25 the initial UHD 60 configuration with an analysis surface was rejected and the compatible configuration bound in 50 ms, so that conversion does not explain the sustained heat in the successful UHD 60 run. [Camera analysis and binding](../../app/src/main/kotlin/com/mobiledivecontrol/ui/camera/CameraRuntimeController.kt)
2. **Panorama thumbnails.** While previewing, the code can create an oriented 264-pixel sample, crop it and scale it to 132 × 88. Reusing a crop- and stride-specific coordinate map or temporary storage could reduce allocation and sampling work while preserving the full-resolution source for stitching. Rotation, stride, HDR/Log output and action latency need direct comparison. [Panorama thumbnail path](../../app/src/main/kotlin/com/mobiledivecontrol/ui/camera/CameraRuntimeController.kt)
3. **Portrait Video mask uploads.** Each new mask sets four texture parameters that belong to the same OpenGL texture for its lifetime. Initializing the parameters when the texture is created could remove redundant driver calls. The saving needs measurement against mask timing and encoded edges on a moving subject. [Mask upload](../../app/src/main/kotlin/com/mobiledivecontrol/ui/camera/PortraitVideoEffect.kt)

## Interpreting the thermal result

A single short run per mode on one USB-powered phone establishes the observed temperatures on the optimized APK. The measurements cannot establish a temperature reduction against the backup, equilibrium inside a sealed housing, or a bound on longer recordings. The four short whole-app CPU comparisons flagged in the earlier audit still need repeated matched trials before claiming equal or faster performance in every mode. Underwater housing input, a live moving subject and every combination of hardware settings were outside this run. [Earlier before/after CPU and output measurements](S25_CAMERA_THERMAL_AUDIT.md)

The evidence includes time series for both temperature sensors, per-mode media records, buffer and decode checks, settings fingerprints, test code, and camera-service CPU samples where available. CPU is relative to one core. Several services can run concurrently. CPU counters identify active components but do not apportion electrical power or heat. [Measurement evidence and fixtures](S25_MODE_TEMPERATURE_EVIDENCE.zip)
