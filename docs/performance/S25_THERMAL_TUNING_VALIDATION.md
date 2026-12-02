# Galaxy S25 validation of the camera thermal changes

[November 28 follow-up on the five shutter profiles and UHD60 battery heating](S25_SHUTTER_AND_BATTERY_FOLLOWUP.md)

Across two 90-second full UHD60 recordings per build, the updated app averaged a 4.80 °C rise at the skin sensor, compared with 5.15 °C on the backup. Average app CPU fell from 100.05% to 96.65% of one core. Average battery temperature rise increased from 2.75 to 3.65 °C. All twelve modes completed their thermal run with zero camera runtime errors or thermal stops on the updated build.

At the same display brightness and 1× lens, Samsung Pro Video recorded UHD60 HEVC with a 3.6 °C skin-temperature rise and a 42.5 °C peak. The updated DiveControl recordings retained AVC, audio and focus peaking. Samsung ran cooler in this comparison.

The same USB-powered SM-S931W ran the backed-up DiveControl build, the tuned build and Samsung Camera. Temperatures below are readings from the Android skin and battery sensors. The phone was stationary outside the housing. The regular and Depth Lab variants share the changed source.

During the November 26 dive, the phone recorded a skin temperature of 45.1 °C at 12:57:47 local time. Android’s camera history recorded the camera closing at 12:57:48. The installed field APK’s UHD guard checked Android thermal status 3 (severe) and a cooldown. Those independent observations are consistent with a thermal interruption. The exact UI event is absent from the saved trace. The last verified preceding clip contained 4,874 AVC frames at 3840 × 1772 and averaged 59.50 fps.

The regular USB-installed DiveControl debug package was reported as `run-from-apk` by Android Runtime. Samsung Camera and Samsung Expert RAW were both `speed-profile`. For each of the twelve comparisons below, the backup ran at the brightness recorded during the candidate capture. Both versions used the same instrumentation and sampled stream configuration once during preview and once during capture. The additional paired UHD60 trials held brightness at 192/255. The earlier adaptive-brightness reference series is preserved separately. [Android baseline profile installation](https://developer.android.com/topic/performance/baselineprofiles/debug-baseline-profiles)

## Temperature by mode

Each mode had a 90-second active window. Video modes recorded, still modes received three shutter presses and Panorama began a stationary sweep. The camera closed between modes to let skin and battery temperatures recover. Each cell lists skin temperature before camera launch and the observed peak, including the 12-second capture tail. The first two columns use the same DiveControl selections. Samsung’s saved aspect ratios, codecs, effects and Slow Motion capture rate can differ.

| Mode | Reference °C | Tuned °C | Samsung °C | Battery rise, reference / tuned °C | Active app CPU, reference / tuned % of one core |
|---|---:|---:|---:|---:|---:|
| Pro Video | 38.9 → 44.2 | 39.0 → 44.3 | 39.4 → 42.4 | 3.9 / 3.5 | 100.4 / 100.8 |
| Slow Motion | 38.9 → 42.2 | 38.9 → 42.2 | 38.9 → 42.5 | 2.0 / 1.3 | 45.0 / 43.0 |
| Hyperlapse | 38.9 → 41.2 | 38.8 → 41.1 | 39.0 → 40.8 | 0.0 / 1.2 | 42.0 / 40.2 |
| Video | 38.9 → 42.2 | 38.9 → 42.5 | 38.8 → 42.2 | 1.3 / 1.0 | 84.1 / 79.9 |
| Portrait Video | 38.8 → 41.7 | 38.9 → 41.9 | 38.9 → 41.9 | 1.2 / 2.0 | 98.7 / 96.4 |
| Photo | 38.9 → 41.5 | 38.9 → 41.6 | 38.9 → 42.7 | 1.2 / 0.7 | 64.1 / 61.7 |
| Portrait | 39.0 → 42.8 | 38.9 → 42.2 | 38.9 → 42.6 | 2.4 / 2.1 | 54.8 / 54.1 |
| Food | 39.0 → 41.9 | 38.8 → 41.5 | 38.9 → 41.6 | 1.2 / 0.1 | 63.8 / 62.2 |
| Night | 38.8 → 41.9 | 38.8 → 41.6 | 38.9 → 41.8 | 1.1 / 1.2 | 63.7 / 64.5 |
| Expert RAW | 39.0 → 42.3 | 39.0 → 41.6 | 38.9 → 40.9 | 2.1 / 1.0 | 71.7 / 70.5 |
| Pro Photo | 38.4 → 41.4 | 38.8 → 41.5 | 38.9 → 41.6 | 2.6 / 1.2 | 61.6 / 61.5 |
| Panorama | 38.9 → 42.6 | 39.0 → 42.4 | 38.8 → 41.0 | 1.8 / 2.3 | 83.5 / 83.7 |

The tuned build had a smaller peak rise in 6 modes, the same rise in 3, and a larger rise in 3. The median paired difference was -0.10 °C. Each mode had one matched pair, with the tuned build tested first. The repeated Pro Video recordings below provide a separate comparison.

The Pro Video trace shows the sensor feeding a 1440 × 1080 preview and a separate 3840 × 2160 recording stream at the same time. The Qualcomm hardware encoder compresses the video. The app also handles AVC packaging, live camera controls and focus-peaking display. Slow Motion runs a high-speed capture session. Hyperlapse keeps the camera live between its saved frames. Portrait Video adds a subject mask and composites the effect.

Photo, Portrait, Food and Night keep the sensor and preview active between shutter presses. Their capture work differs with the selected effect, exposure and encoder. Expert RAW additionally writes DNG and JPEG, Pro Photo can do the same, and Panorama keeps its motion and stitching pipeline ready during acquisition. The camera service, image processor, display and power supplied over USB all contribute to whole-handset temperature. The workload inventory lists the mode-specific settings and paths. [Per-mode code and physical measurements](S25_CAMERA_THERMAL_AUDIT.md) · [Control-by-control inventory](S25_CAMERA_SETTING_THERMAL_AUDIT.csv)


## Repeated UHD 60 at 16:9

DiveControl kept focus peaking enabled and recorded 3840 × 2160 AVC with audio on the 1× rear lens. The alternating runs below are independent of the original 12-mode series. The matched Samsung repeat used HEVC. Sensor temperatures summarize whole-phone behavior, including the display, camera hardware and external power. The device exposed no calibrated rail-energy samples in the Perfetto check.

| Run | Skin start → peak °C | Rise °C | Battery start → peak °C | Encoded fps | Active CPU % |
|---|---:|---:|---:|---:|---:|
| Tuned 1 | 38.9 → 44.1 | 5.2 | 40.0 → 43.8 | 59.95 | 97.2 |
| Reference 2 | 38.7 → 43.9 | 5.2 | 40.1 → 42.9 | 59.91 | 99.7 |
| Tuned 3 | 38.9 → 43.3 | 4.4 | 39.9 → 43.4 | 59.88 | 96.1 |
| Reference 4 | 38.9 → 44.0 | 5.1 | 40.8 → 43.5 | 59.92 | 100.4 |
| Samsung first | 39.4 → 42.4 | 3.0 | 39.7 → 42.2 | 59.63 | — |
| Samsung unlocked repeat | 38.9 → 43.3 | 4.4 | 40.0 → 43.4 | 59.63 | — |
| Samsung fixed brightness | 38.9 → 42.5 | 3.6 | 40.0 → 42.5 | 59.63 | — |

| Matched UHD60 mean of two runs | Reference | Tuned |
|---|---:|---:|
| Peak skin rise (°C) | 5.15 | 4.80 |
| Mean rise above initial skin reading, first 105 s (°C) | 3.28 | 3.11 |
| Peak battery rise (°C) | 2.75 | 3.65 |
| App CPU (% of one core) | 100.05 | 96.65 |

The 105-second average uses trapezoidal integration of measured skin temperature above each run’s start. Sensor temperature measures heat at the handset surface. Two repeats per build cannot establish a long-dive temperature ceiling.

Samsung ordinary Video also recorded 3840 × 2160 HEVC at 30.00 fps with Super steady off and the 1× lens. Skin temperature rose from 38.8 to 41.8 °C at the fixed 192/255 brightness setting. DiveControl’s ordinary Video row used its saved Full crop and a brighter panel.

## Android Runtime profile experiment

During a separate UHD60 recording, 53 of 329 CPU samples included Media3’s AVC sample conversion. This code packages frames already encoded by the Qualcomm hardware encoder. Two signed release-test APKs had identical application bytecode. One added five ahead-of-time compilation rules for this recording path. Each variant was installed with its matching Android dex metadata, and Android reported speed-profile compilation for both. The four recordings ran at 192/255 display brightness in reference, additional rules, additional rules, reference order.

| 3840 × 2160 AVC + audio | Start → peak °C | Mean rise, first 105 s °C | App CPU % | Encoded fps |
|---|---:|---:|---:|---:|
| Reference 1 | 38.9 → 43.5 | 3.00 | 63.9 | 59.96 |
| Additional rules 2 | 38.8 → 43.3 | 2.80 | 60.6 | 59.91 |
| Additional rules 3 | 38.9 → 43.4 | 2.79 | 63.2 | 59.89 |
| Reference 4 | 39.0 → 43.4 | 2.76 | 63.4 | 59.96 |

The additional compilation rules were excluded from the app. They lowered mean app CPU from 63.65% to 61.90% of one core. Mean peak skin rise stayed at 4.50 °C, and the battery rise increased from 2.15 to 2.70 °C. These four runs did not demonstrate a thermal advantage for the extra rules.


## Focus, preview and saved media

The same seven input poses gave matching pixel hashes in the camera heading and depth region. They exercise tilt, on-target and off-target directions, absent target and absent pose. In five 75-update sequences, median UI-thread CPU per tilt update was 9.819 → 9.126 ms.

| File publication to MediaStore | Buffered CPU / elapsed ms | Android file copy CPU / elapsed ms |
|---|---:|---:|
| 8 MiB | 18.44 / 20.77 | 5.71 / 7.75 |
| 64 MiB | 52.77 / 55.01 | 38.45 / 40.70 |

These are five interleaved trials per size and implementation using private staged files and pending MediaStore destinations on this S25. SHA-256 matched for every completed copy. The optimization applies when the app publishes the encoded file.

The S25 calibration calculation took 4,154 ns per lookup before and 1,188 ns after, using medians of eleven 10,000-call trials. All tested lens profiles, fallback cases and 201 dial positions per profile produced identical numerical outputs. Both builds also returned the expected values in 4,500 concurrent accesses. The live actuator is still sampled on every handoff.

| Focus setting | Reference diopters / actuator | Tuned diopters / actuator |
|---|---:|---:|
| AF | 10 / 4063 | 10 / 4062 |
| 0.750 | 4.2427783 / 1569 | 4.2427783 / 1569 |
| 0.250 | 12.728334 / 3286 | 12.728334 / 3286 |
| 0.750 | 4.2427783 / 1569 | 4.2427783 / 1569 |
| AF | 10 / 4058 | 10 / 4063 |

Android camera-service telemetry saw 21 distinct actuator positions during the AF-to-manual handoff on each build. Both returned to continuous-video autofocus (Camera2 AF mode 3). Target acquisition in moving water was outside this stationary bench test.


On the S25 the frame-dispatch fixture used 917 → 451 ns of CPU per callback. Repeated EGL surface selection used 463 → 3 ns per frame while correctly switching real surfaces every 600 frames. The shipped peaking fragment shader matches the backed-up source byte for byte. A different shader that saved work on flat areas slowed the noisy scene and was discarded.

On the S25, the regular and Depth Lab builds before and after tuning rendered the same 32 GPU test images. The test covered four display rotations and four exposure-assist states with peaking on and off. All 196,608 pixel positions produced identical RGBA output across the four APKs.

The separate functional camera run checked physical captures, the first and last decoded frames in videos, lens settings, four deterministic panorama stitches and alternate 120/240 fps, PNG, HEIF and RAW + JPEG selections. Shutter timings use one observation per mode and poll for completion at 150 ms intervals. Noise, exposure and scene content vary between physical captures.

| Mode or alternate profile | Settings agree | File formats and sizes agree¹ | Runtime errors | Preview CPU before / after % | Shutter action before / after ms |
|---|---:|---:|---:|---:|---:|
| ProVideo | True | True | 0 | 58.7 / 61.4 | 602 / 603 |
| SlowMotion | True | True | 0 | 41.8 / 40.4 | 451 / 452 |
| Hyperlapse | True | True | 0 | 32.1 / 32.0 | 453 / 452 |
| Video | True | True | 0 | 36.4 / 38.9 | 603 / 603 |
| PortraitVideo | True | True | 0 | 67.3 / 67.0 | 601 / 603 |
| Photo | True | True | 0 | 61.2 / 57.3 | 1148 / 1139 |
| Portrait | True | True | 0 | 52.8 / 49.0 | 1179 / 999 |
| Food | True | True | 0 | 55.6 / 54.1 | 814 / 1126 |
| Night | True | True | 0 | 58.0 / 57.6 | 966 / 1131 |
| ExpertRaw | True | True | 0 | 60.8 / 58.4 | 827 / 980 |
| Pro | True | True | 0 | 56.9 / 56.1 | 669 / 796 |
| Panorama | True | True | 0 | 75.9 / 75.6 | 152 / 151 |
| FHD120to30 | True | True | 0 | — | 453 / 451 |
| FHD240to30 | True | True | 0 | — | 452 / 452 |
| PhotoPng | True | True | 0 | — | 3528 / 2525 |
| PhotoHeif | True | True | 0 | — | 972 / 1124 |
| ProRawPlusJpeg | True | True | 0 | — | 819 / 1165 |

¹ Compares pixel dimensions, MIME type, track layout, decoder success and RAW dimensions where applicable. Compressed file byte counts depend on the scene. The raw evidence contains dimensions, frame counts, presentation rates, byte counts and capture times.

### Repeated shutter-to-publication timings

The second test timed 108 physical still captures across nine profiles. It used the same display brightness and lens, tested the builds in reference–tuned–tuned–reference order, and waited for every expected output to become visible in MediaStore. A MediaStore change observer woke the test when files changed, with a 60 ms polling fallback. Each build produced six timings per profile. RAW + JPEG timings include publication of both files.

| Profile | Reference median ms (range) | Tuned median ms (range) | Difference ms |
|---|---:|---:|---:|
| Photo | 836 (806–958) | 844 (756–908) | +8 |
| Portrait | 735 (642–801) | 831 (639–906) | +96 |
| Food | 999 (914–1040) | 987 (902–1174) | -12 |
| Night | 987 (910–1020) | 940 (920–987) | -47 |
| ExpertRaw | 1011 (960–1043) | 996 (941–1046) | -15 |
| Pro | 654 (609–681) | 717 (636–843) | +63 |
| PhotoPng | 3508 (3434–3787) | 3771 (3476–3842) | +263 |
| PhotoHeif | 1179 (1097–1285) | 1211 (1175–1297) | +32 |
| ProRawPlusJpeg | 1001 (932–1012) | 942 (809–1039) | -58 |

Median shutter-to-publication time increased in 5 of nine profiles and decreased in 4. The largest increase was 263 ms. Focus, exposure and the photographed scene contribute to these end-to-end timings. These results do not establish uniform responsiveness across the tested modes.

### Encoding and saving identical stills

The same S25 also ran the backed-up PNG and HEIF save method and the updated method on copies of a single 4080 × 1883 synthetic JPEG. Each method had one warm-up and four timed runs per format, in interleaved order. Each output was published through MediaStore, decoded at full resolution and checked against the pixel hash for its format.

| Format | Reference elapsed ms | Tuned elapsed ms | Reference CPU ms | Tuned CPU ms |
|---|---:|---:|---:|---:|
| PNG | 1247.1 | 1236.0 | 1193.0 | 1175.0 |
| HEIF | 424.1 | 416.6 | 229.0 | 224.0 |

The updated method saved the fixed image faster in both formats. The 263 ms median increase for real PNG shots includes exposure, capture processing, compression of different image content, and publication. The evidence isolates the save method on one identical input. It does not identify the cause of the full shutter difference. The Portrait run used Samsung’s 1× bokeh extension.

The test suites ran 1,569 tests across the core, regular, Depth Lab and release configurations. The settings replay produced all 36 reference checksums across three capability profiles. All 540 entries in the core library matched the reference byte for byte. The shoot-through-housing case, a moving underwater subject, long dives and the full combination of hardware settings require separate physical validation.

Release vital lint passed. Seven Android lint checks covering API compatibility, threading, permissions, resource cleanup and argument validity returned the same 79 existing errors and 9 existing warnings on the backup and the tuned build. The complete debug lint run stopped because one bundled Compose detector supports Kotlin metadata through 2.0 and the project uses 2.2.

## Installed builds

- `com.mobiledivecontrol` SHA-256 `b7888a46c0bb859c218c1bc4b1891985f7aaa432026dab4c67c6485d01eef699`
- `com.mobiledivecontrol.depthlab` SHA-256 `3760998431d980f830fa8e8fd63c016043b4f34d4fd12ab88d33d140c1ce40a9`

The installed APK hashes were read back from Android. Camera settings and the saved housing and dive preferences were checked after the tests. USB depth simulation classes are present only in the Depth Lab APK.

Copies of the exact handset binaries are in [DiveControl](../../artifacts/verified-s25/DiveControl.apk) and [DiveControl Depth Lab](../../artifacts/verified-s25/DiveControl-Depth-Lab.apk). The standard Gradle build and its test suites also passed. The two linked APKs are the artifacts used for the device measurements.

[Settings and original capture verification](S25_MODE_TEMPERATURE_VERIFICATION.md) · [Samsung mode and settings comparison](S25_SAMSUNG_CAMERA_COMPARISON.md) · [Source backup](https://github.com/diveair/MobileDiveControl/tree/codex/backup-before-samsung-thermal-tuning-20261127) · [Measurement evidence](S25_THERMAL_TUNING_EVIDENCE.zip)

[Measured temperature curves for all twelve modes](S25_THERMAL_TUNING_CURVES.svg)
