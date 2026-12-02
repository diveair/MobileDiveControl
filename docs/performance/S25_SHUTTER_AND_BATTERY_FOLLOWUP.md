# Galaxy S25 shutter latency and UHD60 heat

The same USB-connected Galaxy S25 SM-S931W ran the previously installed DiveControl APK, the candidate and Samsung Camera. The UHD60 comparisons below used the rear 1× camera, 3840 × 2160, a 60 fps request, microphone audio and a fixed display brightness of 192/255. Measurements were taken on the bench outside the housing.

Across two 90-second Pro Video recordings per app, the installed DiveControl build averaged a 2.65 °C battery rise and a 4.40 °C skin rise. Samsung Camera averaged 1.90 °C and 3.25 °C respectively. The isolated release build averaged 2.45 °C battery rise and 4.05 °C skin rise. These readings are whole-device temperatures. All runs retained their requested frame rate, dimensions and audio.

Pro Photo JPEG and Photo PNG had shorter median shutter-to-file times. Ordinary Photo JPEG was within 1 ms of the reference. Portrait JPEG and Photo HEIF each took about 14 ms longer end to end. All five published faster after exposure. The physical data below separate those gains from the time spent on autofocus, metering and flash.

## Five physical shutter profiles

Elapsed time starts at the production shutter command and ends when a completed, non-pending file of the expected type becomes visible in MediaStore. The exposure callback splits each shot into two intervals. Column medians need not sum to the total median. Each installation restored the saved camera selections. The flash setting for ordinary Photo, PNG and HEIF was Auto. Portrait and Pro used Off.

| Profile | Shutter to file ms | Difference ms | Shutter to exposure ms | Exposure to file ms | Output MiB, before → final |
| --- | --- | --- | --- | --- | --- |
| Photo JPEG | 2739 → 2739 | -0.2 | 2385 → 2400 | 357 → 337 | 1.79 → 1.82 |
| Portrait JPEG | 914 → 928 | +13.5 | 311 → 344 | 592 → 575 | 3.02 → 3.06 |
| Pro Photo JPEG | 863 → 753 | -109.8 | 96 → 115 | 746 → 652 | 4.45 → 4.51 |
| Photo PNG | 4581 → 4489 | -92.2 | 2120 → 2085 | 2420 → 2317 | 3.14 → 3.25 |
| Photo HEIF | 2685 → 2698 | +13.5 | 2076 → 2126 | 639 → 556 | 0.14 → 0.16 |

Each build contributed eight physical shots per profile in two adjacent build comparisons, final–reference and reference–final. The earlier series had substantially different exposure timing and image sizes. All individual measurements are in the archive, including those earlier runs. The experiment below separately varies flash mode.

| Profile | Original pre-slowdown build ms, four captures | Final ms, eight paired captures | Earlier exploratory reference → first candidate ms² |
| --- | --- | --- | --- |
| Photo JPEG | 2469 | 2739 | 2268 → 3365 |
| Portrait JPEG | 983 | 928 | 861 → 841 |
| Pro Photo JPEG | 849 | 753 | 742 → 755 |
| Photo PNG | 4376 | 4489 | 4372 → 4402 |
| Photo HEIF | 2717 | 2698 | 2475 → 2736 |

² The two earliest reference runs and first candidate run occurred at different times. For example, scene content and flash decisions changed enough to alter output sizes. These figures retain the conflicting observations and indicate how far timings can move on this handset. The original pre-slowdown APK was also rerun on the same bench for the first column.

| Ordinary Photo profiles | Auto flash, reference → final ms¹ | Flash Off, reference → final ms¹ |
| --- | --- | --- |
| Photo JPEG | 3301 → 2453 | 1706 → 1651 |
| Photo PNG | 4270 → 3983 | 3706 → 3445 |
| Photo HEIF | 2651 → 2646 | 1965 → 1891 |

¹ Four actual captures per cell. The Auto pair and flash-Off pair used the same instrument that reads EXIF after measuring publication. Flash Off was used only for this experiment.

One 6,110 ms PNG on the intermediate build before the HEIF change exposed at 3,973 ms. CameraX spent about 3.5 s acquiring its focus and metering conditions. Of the logged samples during that interval, 126 satisfied exposure alone, 16 satisfied focus alone, and 96 satisfied neither. Another 2,137 ms elapsed from exposure to visible PNG. Exposure-to-file includes camera readout and JPEG development as well as PNG encoding and publication. This trace pinpoints the long wait in this particular capture. Similar delays in other captures require their own trace.

## A fixed image through each save path

Both methods started with separate copies of one 4080 × 1883 JPEG. Each of three runs had one warm-up and four measured encodes per method and format in interleaved order, giving twelve measured encodes per cell. All thirty outputs per format decoded to the same pixel hash and dimensions. Both PNG paths used Android’s lossless bitmap encoder. Both HEIF paths used the same encoder quality of 95.

| Format | Elapsed ms, before → final | Process CPU ms, before → final |
| --- | --- | --- |
| PNG | 1324 → 1256 | 1260 → 1202 |
| HEIF | 396 → 359 | 206 → 206 |

| Finished JPEG-sized payload | Copy elapsed ms, 1 KiB → Android file copy | Thread CPU ms, 1 KiB → Android file copy |
| --- | --- | --- |
| 2 MiB | 31.72 → 3.65 | 30.01 → 1.94 |
| 5 MiB | 65.69 → 5.66 | 63.99 → 3.79 |

Five paired copies per size verified the entire output by SHA-256. This microbenchmark times writing an already allocated pending row. It excludes exposure, image processing, insertion and publication.

In the preceding build, direct HEIF publication alone left the paired physical shutter median 42 ms slower than the previous APK. Overlapping JPEG decode with just the MediaStore insert varied between a 4 ms gain and a 1 ms loss in two runs. Starting the HEIF encoder from the header as well saved 38 and 40 ms in two eight-sample-per-method trials. Both produced the same decoded pixels and lowered process CPU. The final APK includes the header overlap.

## UHD60 temperatures and battery current

| Mode and build | Skin start → peak °C | Battery start → peak °C | Active median net battery current mA | Active app CPU % of one core |
| --- | --- | --- | --- | --- |
| Intermediate before callback fix | 37.8 → 42.2 | 38.5 → 41.3 | -475 | 93.4 |
| Previously installed | 37.8 → 42.2 | 38.7 → 41.2 | -484 | 93.9 |
| Before HEIF change, run 1 | 37.8 → 42.3 | 38.6 → 41.3 | -512 | 92.4 |
| Before HEIF change, run 2 | 37.7 → 42.3 | 38.5 → 41.3 | -518 | 91.8 |
| Installed build, cold start | 35.3 → 40.5 | 35.0 → 39.2 | -591 | 101.1 |
| Installed build, warm run 1 | 37.6 → 42.2 | 38.3 → 41.1 | -553 | 93.3 |
| Installed build, warm run 2 | 37.8 → 42.0 | 38.5 → 41.0 | -495 | 91.4 |
| Samsung, last repeat | 37.7 → 40.8 | 38.4 → 40.1 | -286 | — |
| Samsung 1 | 37.8 → 41.1 | 38.5 → 40.6 | -331 | — |
| Samsung 2 | 37.8 → 41.2 | 38.6 → 40.7 | -311 | — |
| Previous, viewfinder only | 37.8 → 41.1 | 38.4 → 40.6 | -365 | 56.3 |
| Before HEIF change, viewfinder only | 37.7 → 40.9 | 38.3 → 40.3 | -337 | 53.9 |
| AVC/HEVC test, Video AVC | 37.8 → 42.2 | 38.6 → 41.3 | -520 | 90.3 |
| AVC/HEVC test, Video HEVC | 37.8 → 42.3 | 38.5 → 41.5 | -526 | 87.6 |
| Diagnostic, platform MP4 writer | 37.8 → 42.1 | 38.6 → 41.0 | -462 | 84.5 |
| Release, run 1 | 37.6 → 41.6 | 38.4 → 40.7 | -441 | 65.9 |
| Release, run 2 | 37.8 → 41.9 | 38.6 → 41.2 | -488 | 65.2 |
| Installed build, viewfinder only | 37.8 → 40.9 | 38.6 → 40.2 | -323 | 55.2 |
| Samsung, viewfinder only | 37.8 → 39.8 | 38.6 → 39.4 | -41 | — |

Each run had a 90-second active window plus preview startup and a 12-second tail. Temperatures in this table come from the live thermal service and battery service on both apps. Negative current means net battery discharge while USB power was connected. Battery current excludes power supplied directly over USB and cannot identify electrical power for individual hardware components. The DiveControl instrument ran inside its process and contributes to its CPU counter. Samsung Camera was operated through its controls and sampled from outside its process. The ordinary Video codec runs used the build immediately before the HEIF-only change. The two ordinary Video runs isolate DiveControl’s user-selectable codec under that mode. Pro Video kept its existing AVC output and focus peaking. Samsung Pro Video used HEVC.

One additional recording of the shipping build began at 35.3 °C skin and 35.0 °C battery after the camera had cooled. Its lower absolute peaks and larger rises show why the warm comparisons use separate observations. The initial exploratory series also captured both the sticky Android battery broadcast and a two-second external battery-service sampler. The two sources sometimes had different starting temperatures. The direct-service table above avoids mixing the two sources. Cooler starting temperatures can also produce larger rises even with similar peak temperatures.

The installed build’s viewfinder-only run raised skin temperature 3.1 °C and battery temperature 1.6 °C with zero recorder frames. The Samsung viewfinder-only check raised skin temperature 2.0 °C and battery temperature 0.8 °C. The 1440 × 1080 DiveControl preview, sensor, autofocus and display were already active. Recording adds a separate 3840 × 2160 camera stream, compression on the Qualcomm hardware encoder, audio and continuous MP4 writes. The per-app CPU counter excludes the ISP, GPU, camera provider and display. Device power rails were unavailable.

Two camera-service snapshots during the idle DiveControl run counted 620 additional preview buffers over 10.470 s, or 59.2 per second. Both snapshots reported exactly zero encoder buffers. Samsung exposed the active camera ID but omitted its stream counters in this dump, so its sensor cadence cannot be inferred. Net median battery current in the matched viewfinder checks was −323 mA for DiveControl and −41 mA for Samsung. This isolates a gap before MP4 packaging begins.

In an earlier CPU sample 53 of 329 stacks included Media3 AVC sample conversion. To gauge its contribution we made one diagnostic recording with the platform MP4 writer. App CPU was 84.5% of one core versus 92.3% for the installed build. Battery rise was 2.4 °C versus 2.65 °C. One recording cannot distinguish a small temperature difference from run-to-run variation. The two shipping APKs retain CameraX’s interruption-resilient MP4 writer.

The signed release experiment used an isolated application ID on this handset before the last still-image change, with the same recording source, saved controls, brightness, lens and peaking. Android reported speed-profile compilation for both release runs. Comparison of the two builds found all 713 other debug application classes byte-identical, including the recording and focus code. The APK in the user’s regular slot is the debuggable build. Samsung and DiveControl expose different camera graphs and use different Pro Video codecs. These experiments identify real sources of work but cannot attribute the residual heat gap to a specific vendor component.

In ordinary Video, AVC wrote 677 MB and HEVC wrote 500 MB over the same window. Both sustained 59.96 fps or better. Battery temperature rose 2.7 °C with AVC and 3.0 °C with HEVC. Selecting Samsung’s codec alone did not reproduce its thermal result on this phone.

## What changed

The pinned CameraX still writer copies a finished JPEG into MediaStore in 1 KiB blocks. On Android 10 and later the app now accepts CameraX’s finished JPEG in a unique private file and copies it to the pending public destination through Android file descriptors. JPEG publication can proceed independently of movie finalization. PNG and HEIF encode directly into pending MediaStore items, eliminating a second complete file write and read. HEIF starts the hardware encoder from the JPEG header while a CPU worker decodes the image. The two operations join before the bitmap enters the encoder. Both the original lossless PNG format and the HEIF quality setting are preserved. Source cleanup includes decode failures. [Android shared-media publication](https://developer.android.com/training/data-storage/shared/media) · [HEIF writer file-descriptor support](https://developer.android.com/reference/androidx/heifwriter/HeifWriter.Builder)

During a failed low-light Auto-flash capture, CameraX continued waiting for exposure convergence after focus had met its condition. Motion and scene-loss autofocus recovery replaced the tagged repeating request during that wait. The exposure callback never arrived during the 15-second observation. The fix keeps the CameraX repeating request in ordinary continuous autofocus, sends the existing one-shot unlock and re-applies CameraX controls only when releasing a commanded lens plane.

A diagnostic build counted 3,780 UHD60 callback deliveries. Exactly 1,890 immediately repeated the identical TotalCaptureResult object. The final build keeps callbacks on all use cases for handoffs and discards the duplicate before reading HAL metadata and updating focus, white balance and exposure. The catalog also reuses the resolved settings for the same immutable camera-state instance. The heading arrow now reuses its paths, gradient and stroke while drawing each incoming pose.

## Autofocus, interface and settings validation

| Setting | Reference diopters / actuator | Final diopters / actuator | Final Camera2 AF mode |
| --- | --- | --- | --- |
| AF | 10.000 / 4062 | 0.100 / 967 | 3 |
| 0.750 | 4.243 / 1569 | 4.243 / 1569 | 0 |
| 0.250 | 12.728 / 3286 | 12.728 / 3286 | 0 |
| 0.750 | 4.243 / 1569 | 4.243 / 1569 | 0 |
| AF | 10.000 / 4063 | 0.100 / 772 | 3 |

The manual settings produced the same focus distances and actuator positions. Both runs returned to Camera2 continuous-video AF (mode 3). The earlier reference run settled at 10.0 diopters in AF and the current run at 0.1. The target distance was uncontrolled, so this test verifies the handoff and manual control. It cannot establish equal sharpness or tracking speed on a moving subject.

Seven heading/tilt fixtures matched the reference pixel hashes. The same 75-update benchmark took 9.13 → 7.23 ms of main-thread CPU per pose, using medians of five sequences. Both installed variants matched all 196,608 preview test pixels over 32 combinations of rotation, focus peaking and exposure assistance.

Seventeen physical capture profiles exercised all twelve modes plus 120/240 fps slow motion, PNG, HEIF and simultaneous RAW + JPEG. The archive lists each profile’s option-list and selected-setting comparison, file type, dimensions, audio/video tracks and runtime errors. Panorama on this stationary phone exercised entry and acquisition. A moving underwater subject, a full panorama sweep, an enclosed dive and the Cartesian product of all settings were outside this bench test.

All eight EXIF orientations produced identical reference and shipping pixel hashes for each of PNG and HEIF. The malformed-source cases returned errors and left zero pending test rows. The core, regular, Depth Lab and release test suites passed 1,569 tests. The settings replay matched all 36 reference checksums across 27,852 inputs. The controlled regular and Depth Lab camera builds were generated from the same production camera source. APK inspection found the USB simulation classes only in Depth Lab.

Installed SHA-256 for the regular APK is `9dfecd65e19fb10beb132fee838cfbc340075a5d382c070e16240b9af02049f9`. Installed SHA-256 for Depth Lab is `62587ce9c4f1d611007b0f82f277188538a4ccaea6e1c6010824ae193cf4dd11`. The saved camera, housing and dive preferences were checked, the original display and USB wake settings were restored, and the camera was closed after measurement.

[Per-sample measurements and test fixtures](S25_SHUTTER_AND_BATTERY_EVIDENCE.zip)
