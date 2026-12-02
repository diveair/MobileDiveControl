# Camera capture resolutions

Checked November 29, 2026. Dimensions below are landscape file pixels. Portrait rotation can exchange width and height. A Full or square crop can change the saved dimensions, even when the selected video quality stays the same.

## Startup lookup

The regular and USB Depth Lab APKs bundle the same [phone model catalog](../core/src/main/resources/phone-camera-resolutions.txt). It covers 94 named models. The catalog includes Apple, Samsung, Google, Xiaomi and OPPO phones. Global bestseller coverage uses Counterpoint’s published annual rankings for 2022–2025 and its first-half 2026 results. The catalog also includes additional Galaxy S, Pixel and individual iPhone models. [2022](https://counterpointresearch.com/en/insights/top-smartphones-global-2022) · [2023](https://counterpointresearch.com/en/insights/apple-captures-top-7-spots-in-global-top-10-best-selling-smartphones) · [2024](https://counterpointresearch.com/en/insights/top-10-best-selling-smartphones-in-2024) · [2025](https://counterpointresearch.com/en/insights/iphone-16-worlds-best-selling-smartphone-in-2025-apple-takes-7-spots-in-top-10-models) · [2026](https://counterpointresearch.com/en/insights/global-smartphone-sales-top-10-best-sellers)

Each row supplies the manufacturer, model identifiers, video capture sizes, nominal still megapixel classes, source link and any measured JPEG crop dimensions. Android resolves the handset identity on launch. The camera then intersects the row with the active lens, still format, mode and recording rates. An unknown handset uses the generic row and requires a positive camera probe. Published camera maxima do not establish every lens or crop. The Apple rows serve as a reference for this Android project.

## Video sizes in DiveControl

| Selection | Width × height at the native aspect | Capture path |
|---|---|---|
| SD 480p | Device profile, commonly 720 × 480 or 640 × 480 | Existing compatibility setting on cameras that advertise SD |
| HD 720p | 1280 × 720 | CameraX HD or the matching high-speed stream |
| FHD | 1920 × 1080 | CameraX FHD or the matching direct recorder |
| FHD 1920×824 | 1920 × 824 | Separate wide high-speed stream on lenses that expose it |
| QHD | 2560 × 1440 | Video with Super Steady, rear ultrawide, subject to camera session and encoder support |
| UHD 4K | 3840 × 2160 | CameraX UHD or the matching direct recorder |
| 8K | 7680 × 4320 | Camera2 with an advertised 8K recording configuration and compatible HEVC encoder |

For QHD, DiveControl first checks the manufacturer recording profile. Where the profile omits QHD, it queries CameraX's codec-backed profile and tests a preview plus recording session. The selector offers 30 or 60 fps only when the camera and encoder expose that rate. On the SM-S931W tested here, Samsung Camera recorded QHD with Super Steady. The stabilizer capability exposed to DiveControl was unavailable on both the selected wide and ultrawide routes, so the app offered its ordinary recording sizes. The release and USB Depth Lab builds use the same selector and recorder. [Android camera quality definitions](https://developer.android.com/reference/androidx/camera/video/Quality) · [Android recorder capability sources](https://developer.android.com/reference/androidx/camera/video/Recorder)

## Base Galaxy models

| Phone | Rear wide / ultrawide / telephoto | Front | Highest published video | Published slow motion | Manufacturer |
|---|---|---|---|---|---|
| S23, SM-S911 | 50 / 12 / 10 MP | 12 MP | 7680 × 4320 at 30 fps | 1920 × 1080 at 240 and marketed 960 fps | [Samsung S23 specs](https://www.samsung.com/ae/business/smartphones/galaxy-s/galaxy-s23-cream-128gb-sm-s911bzebmea/) |
| S24, SM-S921 | 50 / 12 / 10 MP | 12 MP | 7680 × 4320 at 30 fps | 1920 × 1080 at 240, 3840 × 2160 at 120 fps | [Samsung S24 specs](https://www.samsung.com/ca/business/smartphones/galaxy-s/galaxy-s24-amber-yellow-128gb-sm-s921wzyaxac/) |
| S25, SM-S931 | 50 / 12 / 10 MP | 12 MP | 7680 × 4320 at 30 fps | 1920 × 1080 at 120/240, 3840 × 2160 at 120 fps | [Samsung S25 specs](https://www.samsung.com/ca/business/smartphones/galaxy-s/galaxy-s25-sm-s931wzsexac/) |
| S26, SM-S942 | 50 / 12 / 10 MP | 12 MP | 7680 × 4320 at 30 fps | 1920 × 1080 at 120/240, 3840 × 2160 at 120 fps | [Samsung S26 specs](https://www.samsung.com/ca/business/smartphones/galaxy-s/galaxy-s26-sm-s942wzdexac/) |

Samsung lists HD, FHD, UHD and 8K for the S23 series. Its US S23 sheet also specifies 8K at 24 fps and 4K at 60 fps on front and rear. Its S25 sheet lists 4K60 and 8K30. Mode, frame rate, lens and stabilization determine which rows the stock camera offers. The S23's advertised 960 fps alone cannot establish a 960 fps sensor readout. [S23 recording options](https://www.samsung.com/ae/support/mobile-devices/can-s23-series-support-4k-and-8k-video-recording-and-does-the-display-support-8k-videos/) · [US S23 specification sheet](https://image-us.samsung.com/SamsungUS/samsungbusiness/mobile/phones/galaxy-s/galaxy-s23/hhp-s23-spec-vzw_apr23.pdf) · [US S25 specification sheet](https://images.samsung.com/is/content/samsung/assets/us/business/mobile/phones/galaxy-s25/10102025/S25_Series_B2B_spec_sheet_update_c.pdf)

### Exact Galaxy photo dimensions

The four specification sheets give camera megapixels. None provides a complete table of saved JPEG, HEIF and DNG widths and heights for every lens and aspect. On the four base Galaxy families, DiveControl now selects the lens's advertised 4000 × 3000 stream for a 12 MP JPEG when available. For a 16:9 or Full crop it uses a matching, full-width JPEG height reported by that lens, allowing for JPEG block alignment. Switching aspect updates the existing capture object. PNG and HEIF conversions that use this JPEG receive the same input geometry. RAW, combined RAW + JPEG and Ultra HDR retain their format-specific capture paths.

Samsung Camera produced the following JPEG frame dimensions on the rear wide camera of the SM-S931W. The installed DiveControl APK produced all four 12 MP sizes. Samsung's 50 MP files establish the native camera's output. On this firmware the Camera2 still streams exposed to DiveControl top out at 4080 × 3060 on this lens.

| Rear wide photo setting | 4:3 | 16:9 | 1:1 | Full |
|---|---|---|---|---|
| 12 MP | 4000 × 3000 | 4000 × 2252 | 2992 × 2992 | 4000 × 1848 |
| 50 MP | 8160 × 6120 | 8160 × 4592 | 6112 × 6112 | 8160 × 3768 |

Samsung Expert RAW and the installed DiveControl app both saved a 4000 × 3000 DNG on the rear 1× lens at the matched 12 MP setting. Samsung stores a processed linear image. DiveControl retains the Bayer samples, shifting the lens-shading and distortion coordinates to the cropped raster. JPEG companions honor the selected aspect. The RAW raster covers the full 4:3 crop. [Mode-by-mode S25 file measurements](performance/S25_SAVED_PIXEL_VERIFICATION.md)

Samsung Camera also saved 7680 × 4320 video. DiveControl's vendor-advertised recording configuration delivered zero encoded frames on this firmware. The Galaxy S25 row therefore requires a public 8K recorder stream before offering the size. [Camera2 stream inventory](performance/S25_CAMERA2_OUTPUTS.json)

## Five individual iPhones

The selection is by first retail availability. The iPhone 17, Air, 17 Pro and 17 Pro Max reached stores on the same day. The base iPhone 17 fills the fifth slot here. [Apple's 2025 release lineup](https://www.apple.com/newsroom/2025/09/the-latest-iphone-apple-watch-and-airpods-arrive-in-apple-store-locations/) · [iPhone 18 Pro release](https://www.apple.com/newsroom/2026/09/apple-debuts-iphone-18-pro-and-iphone-18-pro-max/) · [iPhone Duo release](https://www.apple.com/newsroom/2026/09/apple-unveils-iphone-duo/)

| Phone | Rear photo cameras | Front | Rear 3840 × 2160 fps | Rear 1920 × 1080 fps | Rear 1280 × 720 fps | Manufacturer |
|---|---|---|---|---|---|---|
| iPhone Duo | 48 MP main and ultrawide | 12 MP outer, separate inner FaceTime camera | 24, 25, 30, 60, 100, 120 | 25, 30, 60, 120 | 30 | [Apple Duo specs](https://www.apple.com/iphone-duo/specs/) |
| iPhone 18 Pro Max | 48 MP main, ultrawide and telephoto | 18 MP | 24, 25, 30, 60, 100, 120 | 25, 30, 60, 120 | 30 | [Apple 18 Pro Max specs](https://www.apple.com/iphone-18-pro/specs/) |
| iPhone 18 Pro | 48 MP main, ultrawide and telephoto | 18 MP | 24, 25, 30, 60, 100, 120 | 25, 30, 60, 120 | 30 | [Apple 18 Pro specs](https://www.apple.com/iphone-18-pro/specs/) |
| iPhone 17e | 48 MP main | 12 MP | 24, 25, 30, 60 | 25, 30, 60 | 30 | [Apple 17e specs](https://www.apple.com/iphone-17e/specs/) |
| iPhone 17 | 48 MP main and ultrawide | 18 MP | 24, 25, 30, 60 | 25, 30, 60 | 30 | [Apple 17 specs](https://www.apple.com/iphone-17/specs/) |

Apple defines the exact standard video sizes in AVFoundation. For Duo and the two 18 Pro models, 4K100/120 and ordinary 1080p120 are specified for Fusion Main. The front cameras in the table, including Duo's outer camera, support 4K at 24/25/30/60 and 1080p at 25/30/60, with 1080p120 for slow motion. Duo's inner camera records 1080p at 30/60. [Apple HD preset](https://developer.apple.com/documentation/avfoundation/avcapturesession/preset/hd1280x720) · [Apple FHD preset](https://developer.apple.com/documentation/avfoundation/avcapturesession/preset/hd1920x1080) · [Apple 4K preset](https://developer.apple.com/documentation/avfoundation/avcapturesession/preset/hd4k3840x2160?language=objc) · [Duo camera specifications](https://www.apple.com/iphone-duo/specs/)

| Special capture | Published limits |
|---|---|
| Slow motion | Duo and both 18 Pro models reach 1080p240 and 4K120 on the main camera. Both 17 models list 1080p120/240. |
| Cinematic, Action, dual capture | Duo and both 18 Pro models list Cinematic up to 4K60, Action up to 2.8K60 and dual capture up to 4K30. iPhone 17 lists Cinematic 4K30, Action 2.8K60 and dual capture 4K30. Apple gives a nominal 2.8K Action size. |
| Spatial, ProRes | Both 18 Pro models and iPhone 17 support spatial video at 1080p30. The 18 Pro models support external ProRes up to rear 4K120 or front 4K60, plus ProRes RAW. |
| High-resolution photos | All five list 24 and 48 MP on their main camera and a 12 MP 2× crop. The 18 Pro models also list a 12 MP 8× crop. Panorama reaches 63 MP, with the final width determined by the sweep. |

Apple exposes exact still widths and heights for each camera format through AVFoundation's `supportedMaxPhotoDimensions`. The product pages do not specify every crop. This Android repository contains the regular and Depth Lab apps. Applying the iPhone rows on a handset requires the iOS capture target. [Apple photo capture guidance](https://developer.apple.com/videos/play/wwdc2026/304/) · [Apple photo mode settings](https://support.apple.com/en-mide/guide/iphone/iphb362b394e/27/ios/27)

## Earlier candidate validation

The regular, Depth Lab and release APKs built successfully. The core suite passed 652 tests. The regular, Depth Lab and release Android JVM suites passed 307, 309 and 307 respectively. The new tests exercise the QHD capability gates, 30/60 fps selection through housing controls, return to FHD, native JPEG crop rounding and unavailable sizes. A replay of 27,852 archived setting states produced the same 36 reference checksums. This replay predates the on-device model catalog and pixel comparison. Current handset results are in [the saved-pixel verification](performance/S25_SAVED_PIXEL_VERIFICATION.md).
