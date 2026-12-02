# Galaxy S25 saved-pixel verification

Test handset Samsung Galaxy S25 SM-S931W. Both APKs were installed over the existing packages on November 29, 2026. Android returned the same SHA-256 digests as the local builds. Camera controls and files were exercised on the handset. The source catalog covers 94 models. The measurements on this page apply to this S25 firmware. [Model catalog](../../core/src/main/resources/phone-camera-resolutions.txt)

## Saved files by mode

The table lists distinct encoded dimensions across the tested settings. The evidence file records the selected aspect, size, format, lens, run and dimensions for each capture. The ordinary camera comparison used the rear 1× lens, with the separate Super Steady session requesting the ultrawide. Samsung measurements used the JPEG frame header, MP4 video sample entry or DNG image directory. DiveControl measurements used the saved JPEG bounds, the saved MP4 track or the DNG image directory. [Per-capture data](S25_SAVED_PIXEL_EVIDENCE.json)

| Mode | Samsung files | Installed DiveControl files |
|---|---|---|
| Pro Video | 7680 × 4320, 3840 × 2160, 1920 × 1080, 1280 × 720, 1920 × 824, 1440 × 1440, 2336 × 1080 | 640 × 360, 640 × 480, 640 × 296, 1280 × 720, 960 × 720, 1280 × 590, 1920 × 824, 1920 × 1080, 1440 × 1080, 1920 × 886, 3840 × 1772, 3840 × 2160, 3648 × 2736 |
| Slow Motion | 3840 × 2160, 1920 × 1080 | 1280 × 720, 1920 × 824, 1920 × 1080, 3840 × 2160 |
| Hyperlapse | 1920 × 1080, 3840 × 2160 | 1920 × 1080, 3840 × 2160 |
| Video | 1920 × 1080, 2560 × 1440, 7680 × 4320, 3840 × 2160, 1280 × 720, 1440 × 1440, 2336 × 1080 | 3840 × 2160, 2160 × 2160, 3840 × 1772, 1920 × 1080, 1080 × 1080, 1920 × 886, 1280 × 720, 720 × 720, 1280 × 590, 640 × 360, 360 × 360, 640 × 296 |
| Portrait Video | 1920 × 1080, 3840 × 2160 | 1920 × 1080, 1080 × 1080, 1920 × 886, 3840 × 2160, 2160 × 2160, 3840 × 1772 |
| Photo | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848, 3392 × 2544, 3392 × 1908, 2544 × 2544, 8160 × 3768, 6112 × 6112, 8160 × 4592, 8160 × 6120 | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848, 3648 × 2736, 3648 × 2052, 2736 × 2736, 3648 × 1684 |
| Portrait | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 |
| Food | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 |
| Night | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 |
| Expert RAW | 4000 × 3000, 4000 × 3000 DNG, 5712 × 4284, 5712 × 4284 DNG, 8160 × 6120, 8160 × 6120 DNG | 4000 × 3000 DNG, 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 |
| Pro Photo | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848, 8160 × 6120, 8160 × 4592, 6112 × 6112, 8160 × 3768 | 4000 × 3000, 4000 × 2252, 2992 × 2992, 4000 × 1848 |
| Panorama | 3568 × 7424 | 9072 × 2592 |

## S25 recording failure

Samsung saved 7680 × 4320 in Video and Pro Video. The DiveControl recorder started, but received zero encoded video buffers, including during a 16-second capture. Android reported a muxer stop error (−1007). The rear wide camera advertised 8K in a vendor table while its public MediaRecorder output sizes ended below 8K. The S25 row now requires an 8K public recorder stream before displaying the option. This prevents the observed failure on the tested firmware. The system camera also saved 50 MP photos. The rear wide Camera2 JPEG and RAW streams available to this app end at 4080 × 3060. [Public camera outputs](S25_CAMERA2_OUTPUTS.json)

## Expert RAW calibration

Samsung Expert RAW saved a 4000 × 3000 processed linear DNG at 12 MP. The installed DiveControl app saved four 4000 × 3000 Bayer DNGs with JPEG companions at the selected aspect. On a real unmodified S25 source, LibRaw and tifffile independently decoded the original and cropped DNG. All 12,000,000 retained samples matched. Forty-five tags were identical. Comparing four gain maps and the distortion transform at a 21 × 15 point grid gave a maximum gain-grid error of 3.6 × 10⁻¹⁵ and a maximum warp error below 10⁻¹² pixels. An unrecognized DNG layout falls back to the original RAW file. [Calibration coordinates and handset evidence](S25_SAVED_PIXEL_EVIDENCE.json)

## Earlier pixel-verification preview and temperature

| Rear 1× Photo, about 56 seconds on USB | Samsung | DiveControl |
|---|---:|---:|
| Skin sensor | 39.8 → 42.4 °C (+2.6) | 39.9 → 41.5 °C (+1.6) |
| Battery sensor | 40.8 → 42.5 °C (+1.7) | 41.0 → 42.0 °C (+1.0) |
| Android thermal severity | Light → Moderate | Light → Light |
| Displayed camera frame rate | 29.62 fps | 14.99 fps |

Brightness was 0.311 for both apps. Samsung exposed a dedicated SurfaceView. DiveControl’s composed activity surface ran at 22.13 fps and includes HUD redraws. Its camera-frame counter recorded 1,036 new presentations in 69.112 seconds with zero source stalls and zero runtime failures. The warm-preview policy skips display draws separated by less than 63 ms. That explains the lower preview cadence while the phone warmed less in this comparison. A 56-second Photo preview does not predict the battery rise during a sustained UHD60 recording or a dive. [Earlier sustained UHD60 measurements](S25_SHUTTER_AND_BATTERY_FOLLOWUP.md)

## Verification boundaries

The underlying camera session, encoder, lens and aspect determine the available choices. Some options automatically lock the aspect or frame rate. Where Samsung exposes a native-only size, its saved file is still included. The detailed evidence distinguishes attempted configurations, effective settings and actual outputs. A missing file supplies no pixel evidence. Checks on one S25 do not validate every model, lens, scene or combination of settings.

The Samsung sweep saved a 3568 × 7424 JPEG. DiveControl’s horizontal sweep produced a 9072 × 2592 stitch and reached review 391 ms after Stop. The verification runner closed the review before Save. The original staged JPEG was recovered byte-for-byte to the Camera album and indexed by Gallery. Its SHA-256 was unchanged. Sweep direction and distance affect the stitched dimensions.

Four rear-wide Expert RAW + JPEG exposures per build gave a median of 870 ms from exposure to both saved callbacks before the crop change and 346.5 ms on the shipping build. The measurement includes encoding and publication. Separate sessions and the small sample limit attribution to a particular operation. Individual image timings are in the evidence file.

## Autofocus, controls and builds

On the physical rear wide lens, switching Pro manual focus from 0.200 to 0.800 moved the reported lens from 13.577 to 3.394 diopters and moved the actuator from 3467 to 1407. Switching back to AF restored Camera2 continuous autofocus. The core JVM suite passed 655 tests. The Android unit suites passed 312 tests for regular, 314 for Depth Lab and 312 for release. The same model catalog bytes were packaged in all three APKs. [Feature verification checklist](../FEATURE_REGRESSION_CHECKLIST.md)

During the earlier physical Photo tracking run, 178 distinct lens readbacks covered 1.53–4.76 diopters and actuator positions 1037–1600. AF mode values were [3]. The measurements describe the lens response. They do not measure image sharpness or underwater subject tracking.

Samsung Expert RAW produced both JPEG and linear DNG files at 5712 × 4284 (24 MP) and 8160 × 6120 (50 MP). Both dimensions were read from the encoded images. The S25’s public RAW stream on the rear wide lens supports the 12 MP class.

The matched wide-angle selfie lens produced 4000 × 3000, 4000 × 2252, 2992 × 2992 and 4000 × 1848 in both apps. Samsung also offers a tighter front framing. For the indoor 3× comparison, Samsung EXIF identifies the 5.4 mm wide camera and 3× digital zoom. DiveControl used the 7.0 mm physical telephoto and saved its 3648 × 2052 native 16:9 frame.

The restored autofocus behavior, exact-output sharpness tests and final APK measurements are documented separately. [Historical and installed autofocus comparison](S25_AUTOFOCUS_COMPARISON.md)

## Earlier Samsung comparison before autofocus restoration

Both rear 1× Photo previews started with a 40.9 °C battery at equal brightness. Over 56 seconds, DiveControl’s skin temperature rose 1.4 °C and its battery rose 0.7 °C. Samsung’s skin temperature rose 2.5 °C and its battery rose 1.2 °C. DiveControl presented 15.00 camera frames/s with zero source stalls and zero runtime failures. Samsung’s dedicated camera surface presented 29.60 frames/s. DiveControl’s composed surface, including HUD redraws, presented 22.29 frames/s.
