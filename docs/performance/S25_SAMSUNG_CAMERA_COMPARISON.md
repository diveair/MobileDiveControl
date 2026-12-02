# Samsung Camera versus DiveControl on the Galaxy S25

On this SM-S931W, Samsung Camera is version 17.0.00.43 and Samsung Expert RAW is 6.0.02.8. The installed optimized DiveControl debug APK was tested on the same handset. The phone used external power and the rear 1× camera where available. Each main run included 90 seconds of recording or camera use. Each still mode received three shutter presses. The camera closed for cooldown between modes. Start and peak readings below are from Samsung’s live skin sensor. Android thermal status and published media provide independent checks on what actually ran.

| Mode | DiveControl skin start → peak °C | Samsung skin start → peak °C | DiveControl / Samsung peak Android status | Verified Samsung output |
|---|---:|---:|---|---|
| Pro Video | 39.5 → 43.7 | 39.4 → 42.4 | Moderate / Moderate | 3840 × 2160 hvc1, 59.63 fps, 90.6 s |
| Slow Motion | 38.7 → 42.0 | 38.9 → 42.5 | Moderate / Moderate | 1920 × 1080 hvc1, 29.59 fps, 362.0 s |
| Hyperlapse | 38.6 → 40.5 | 39.0 → 40.8 | Light / Light | 1920 × 1080 hvc1, 30.00 fps, 6.2 s |
| Video | 38.9 → 41.9 | 38.8 → 42.2 | Light / Moderate | 2560 × 1440 hvc1, 59.98 fps, 90.3 s |
| Portrait Video | 38.8 → 41.3 | 38.9 → 41.9 | Light / Light | 1920 × 1080 hvc1, 30.00 fps, 90.4 s |
| Photo | 38.6 → 40.9 | 38.9 → 42.7 | Light / Moderate | 3 × jpeg (4000 × 2252) |
| Portrait | 39.1 → 42.3 | 38.9 → 42.6 | Moderate / Moderate | 3 × jpeg (4000 × 2252) |
| Food | 38.9 → 41.4 | 38.9 → 41.6 | Light / Light | 3 × jpeg (4000 × 2252) |
| Night | 38.6 → 41.2 | 38.9 → 41.8 | Light / Light | 3 × jpeg (4000 × 2252) |
| Expert RAW | 38.9 → 41.4 | 38.9 → 40.9 | Light / Light | 3 × jpeg (4000 × 3000) + 3 × x-adobe-dng (4000 × 3000) |
| Pro Photo | 38.9 → 41.3 | 38.9 → 41.6 | Light / Light | 3 × jpeg (4000 × 2252) |
| Panorama | 38.7 → 42.3 | 38.8 → 41.0 | Moderate / Light | Stationary acquisition |

The latest tuning pass includes further UHD60 comparisons and per-mode tests at matched display brightness. [Latest S25 validation](S25_THERMAL_TUNING_VALIDATION.md)

## Settings found on the phone

These are the selections visible when the Samsung controls were first opened in this test. They establish the current phone configuration. They do not identify the settings of an earlier Samsung recording.

| Mode | Saved DiveControl setting | Samsung setting as found |
|---|---|---|
| Pro Video | UHD 60, Full, focus peaking On | HD 30 |
| Slow Motion | FHD 60, playback matches capture | UHD 120 |
| Hyperlapse | FHD, Auto speed, Day | UHD |
| Video | UHD 30, Full | QHD 60 |
| Portrait Video | FHD 30, Full, Blur 4 | UHD |

The first stock Video run used Samsung’s existing QHD 60 selection at 0.6×. Its resolution menu offered QHD and FHD. DiveControl’s first Video run used UHD 30 at 1×. These two rows describe the modes as configured, with different optics and capture rates.

## Where the CPU work ran

Each percentage is relative to one logical CPU core. App and camera-provider work run in separate processes. GPU, ISP, codec, display, and charging power are outside these counters. The Samsung CPU sample spans the active interval. DiveControl’s provider sample covers approximately 28 seconds for Slow Motion and generally 75–85 seconds for the subsequent modes. The first DiveControl Pro Video run has no provider sample.

A separate Perfetto probe received six battery samples. The power-rail packet contained a session identifier and zero rail descriptors or energy readings. The subsystem energy list was also empty. Individual camera, GPU and ISP watts cannot be recovered from this measurement. [Perfetto power counters](https://perfetto.dev/docs/data-sources/battery-counters)

| Mode | App CPU %, DiveControl / Samsung | Samsung camera-provider CPU %, DiveControl / Samsung | Battery peak °C, DiveControl / Samsung |
|---|---:|---:|---:|
| Pro Video | 101.9 / 28.8 | — / 202.7 | 42.1 / 42.2 |
| Slow Motion | 43.6 / 28.6 | 181.3 / 93.1 | 41.3 / 42.5 |
| Hyperlapse | 41.5 / 14.0 | 127.7 / 158.0 | 39.7 / 41.2 |
| Video | 82.7 / 17.5 | 122.2 / 156.4 | 41.3 / 42.3 |
| Portrait Video | 100.7 / 12.9 | 117.2 / 194.7 | 41.1 / 42.2 |
| Photo | 60.2 / 18.3 | 132.0 / 192.5 | 40.8 / 43.0 |
| Portrait | 58.4 / 17.1 | 120.2 / 185.7 | 42.0 / 42.9 |
| Food | 60.6 / 21.7 | 136.7 / 194.9 | 41.1 / 42.1 |
| Night | 62.5 / 21.2 | 138.5 / 210.3 | 40.9 / 42.2 |
| Expert RAW | 70.5 / 12.7 | 125.1 / 77.6 | 40.9 / 41.3 |
| Pro Photo | 63.4 / 23.6 | 123.9 / 186.2 | 40.9 / 41.9 |
| Panorama | 81.3 / 71.2 | 146.5 / 98.0 | 42.1 / 41.4 |

## Pro Video

Samsung Pro Video opened at HD 30. At UHD 60, skin temperature rose from 39.4 to 42.4 °C. DiveControl rose from 39.5 to 43.7 °C. Both reached Moderate. The battery peaks during the test were 42.2 °C for Samsung and 42.1 °C for DiveControl. The S25 continued to record in both apps.

Samsung produced a 3840 × 2160 HEVC file at 59.63 fps, averaging 119.5 Mb/s including audio and container overhead. DiveControl’s saved Full aspect ratio produced 3840 × 1772 AVC at 59.96 fps and 49.5 Mb/s. Samsung’s larger output still had the lower observed skin peak. Android identified DiveControl’s AVC encoder as the hardware Qualcomm encoder. Samsung Camera opened logical camera ID 56.

Over the active window Samsung Camera used 28.8% of one CPU core and the Samsung camera-provider service used 202.7%. DiveControl’s app process used 101.9%. A matching provider sample for DiveControl Pro Video was unavailable in the original thermal pass. Process counters show where CPU work ran. They do not give total energy use or isolate a cause of the temperature difference.

At Samsung’s original HD 30 setting the skin sensor went from 38.9 to 41.3 °C. The saved output was 1280 × 720 hvc1, 30.02 fps, 90.4 s. This was an additional 90-second run.

## Matched follow-up recordings

All rows below used the normal unlocked camera apps. The extra DiveControl runs selected settings through the real capture pipeline. Its original settings were saved for restoration. The CPU columns come from the common external process-counter sampler when available. This measures app and provider work over the same interval in each recording.

| Camera and setting | Skin start → peak °C | Battery peak °C | Android | App / provider CPU % | Actual video |
|---|---:|---:|---|---:|---|
| Samsung Pro Video, UHD 60 repeat | 38.9 → 43.3 | 43.4 | Moderate | 29.0 / 198.0 | 3840 × 2160 hvc1, 59.63 fps, 90.9 s |
| DiveControl Slow Motion, FHD 120, playback matches capture | 38.9 → 41.9 | 41.7 | Light | 44.0 / 88.2 | 1920 × 1080, video/hevc, 118.64 fps, 89.9 s |
| DiveControl Pro Video, UHD 60, 16:9, peaking Off | 38.9 → 43.7 | 43.6 | Moderate | 98.7 / 208.5 | 3840 × 2160, video/avc, 59.96 fps, 89.9 s |
| DiveControl Pro Video, UHD 60, 16:9, peaking On | 38.8 → 44.2 | 43.0 | Moderate | 93.0 / 206.6 | 3840 × 2160, video/avc, 59.90 fps, 89.9 s |

Thread samples below are CPU percentage points of one core. Multiple threads with the same Linux thread name were summed. Values come from pairs of observations during active capture. Android can truncate thread names.

- **Samsung Pro Video, UHD 60 repeat** (82 s). `Background` 5.5%, `RenderThread` 5.1%, `roid.app.camera` 2.7%, `HeapTaskDaemon` 2.1%, `binder:11701_4` 2.0%.
- **DiveControl Pro Video, UHD 60, 16:9, peaking On** (83 s). `CameraX-camerax` 27.2%, `biledivecontrol` 27.1%, `RenderThread` 7.8%, `MediaCodec_loop` 4.7%, `GL-FocusPeak` 3.3%.
- **DiveControl Pro Video, UHD 60, 16:9, peaking Off** (83 s). `CameraX-camerax` 25.7%, `biledivecontrol` 23.5%, `RenderThread` 7.8%, `CXCP-Camera-H` 5.4%, `CameraX-core_ca` 4.9%.
- **DiveControl Slow Motion, FHD 120, playback matches capture** (83 s). `biledivecontrol` 20.8%, `CameraDeviceExe` 4.5%, `RenderThread` 3.6%, `binder:27878_5` 2.6%, `HeapTaskDaemon` 2.1%.

## Differences in the camera paths

- **Pro Video.** DiveControl’s tested setting had focus peaking On. Its display shader reads eight immediate neighbours for the edge gradient and four more pixels for its sharpness test. The warm preview already limits display updates to about 15 fps and preserves the 60 fps encoder. Android rejected the separate analysis surface for this UHD 60 configuration. The app bound the supported configuration in 50 ms.
- **Slow Motion.** DiveControl’s saved FHD setting captured and played at about 60 fps. It also exposes separate capture and playback rates. Samsung lists FHD 120 and 240 fps on this model. A 60 fps result and a 120/240 fps result exercise different sensor loads.
- **Hyperlapse.** DiveControl Auto produced 6.03 seconds at 30 fps from 90 seconds of wall time. Compare saved frame counts and the resulting time compression. Two Auto selections can choose different rates.
- **Video.** DiveControl used UHD 30, a Full crop, AVC and audio. The housing viewfinder and its live overlays run alongside the recorder. Android first reported Moderate during the cooldown after this mode.
- **Portrait Video.** DiveControl rendered the selected Blur effect at strength 4. Its pipeline estimates a subject mask and composites preview and encoder surfaces. Samsung’s stock background effects run through its own camera pipeline. Matching the effect name does not establish matching segmentation, image quality or processor use.
- **Photo.** DiveControl saved three 4080 × 1883 JPEGs. Its regular preview supports gesture, focus and underwater-colour analysis. A prior on-device Photo CPU profile attributed 3.50% of inclusive samples to converting camera YUV into RGB.
- **Portrait.** DiveControl successfully used Samsung’s public BOKEH extension at 1× for its preview and JPEG, with analysis disabled in that session. This mode already delegates subject blur to Samsung.
- **Food.** DiveControl maps the colour-temperature control to its white-balance renderer. The hardware inventory marked radial blur unavailable. Samsung’s Food mode provides food-specific processing and a blur control.
- **Night.** DiveControl reported its capture-time control unavailable and delivered three JPEGs through the tested camera path. Samsung Night is a low-light mode. Shooting in the same bench scene does not qualify dark-scene image quality or exposure stacking.
- **Expert RAW.** DiveControl produced three sensor DNGs and three JPEG companions, with astrophotography and Ocean Mode off. Samsung ships Expert RAW as a separate application and documents linear 16-bit DNG output. File extension alone cannot establish equivalent image data or processing.
- **Pro Photo.** DiveControl used manual-control feedback and its selected JPEG format. The alternate-format tests separately exercised RAW + JPEG. Exposure, aspect ratio, histogram and file format affect the workload.
- **Panorama.** DiveControl runs motion tracking and live guide updates and can use Samsung’s engine with an app stitching fallback. The stationary test exercises acquisition. A complete physical sweep, direction changes and a full-size stitched panorama require movement.

Samsung documents its mode families and the S25 slow-motion rates. Samsung describes Expert RAW’s JPEG and linear DNG output separately. [Samsung S25 camera modes](https://www.samsung.com/us/support/answer/ANS10004601/) · [Galaxy S25 camera specifications](https://www.samsung.com/ca/business/smartphones/galaxy-s/galaxy-s25-sm-s931wzrexac/) · [Samsung Expert RAW](https://www.samsung.com/uk/support/mobile-devices/professional-photography-with-galaxy-expert-raw-app/)

The runs use one USB-powered phone, a stationary scene, a single pass per configuration, and a short observation window. Published file geometry, capture rate, processing effects and codecs can differ. The stock camera used its ordinary lock-screen shortcut where indicated in the data. DiveControl ran in the foreground unlocked. Samsung’s proprietary algorithms and individual hardware power consumption were not measured. [DiveControl results, captures and settings](S25_MODE_TEMPERATURE_VERIFICATION.md)
