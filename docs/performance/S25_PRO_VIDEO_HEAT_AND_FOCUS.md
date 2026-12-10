# Galaxy S25 Pro Video measurements, November 30, 2026

## Findings

Both installed apps include the measured manual far-end calibration and faster metering lookups. Samsung retained the lower temperature rise and faster warm viewfinder in the matched Pro Video tests. Two direct-encoder experiments reduced heat but increased recorded-frame gaps. Both installed APKs retain the original HDR recording route. The 180-second warm-start trial reached thermal protection after approximately 169 seconds of saved footage.

### Verified automatic exposure comparison

| Rear 1× Pro Video, 90 s | Skin rise °C | Battery rise °C | Preview p95 ms | File p95 ms | Saved fps |
| --- | --- | --- | --- | --- | --- |
| Samsung HDR | 4.0 | 2.8 | 16.66 | 16.656 | 60.04 |
| DiveControl HDR | 5.8 | 4.7 | 33.33 | 16.678 | 59.85 |
| Samsung SDR | 4.3 | 3.2 | 16.66 | 16.656 | 60.04 |
| DiveControl SDR | 5.0 | 3.8 | 33.33 | 16.678 | 59.97 |
| DiveControl HDR repeat | 5.8 | 4.2 | 33.33 | 16.678 | 59.87 |
| Samsung HDR repeat | 4.4 | 3.4 | 16.66 | 16.656 | 60.04 |

The checks used the same handset, fixed display brightness, UHD60, rear 1×, autofocus, automatic ISO, shutter and white balance, and Log off. Each sensor rise is the observed peak less the first reading. Each row represents one run. The camera faced the same hillside. Framing drifted, and a person passed through the foreground during the first DiveControl HDR capture. DiveControl ran the installed debuggable APK with an in-process test fixture. Samsung ran its distributed APK under external automation. Saved video codec, bitrate and color range are reported separately below.

The first Samsung-versus-DiveControl hillside pair used different exposure controls. Its readings are retained in the full table for traceability. The later runs explicitly reselected auto ISO, auto shutter and continuous auto white balance and checked the selections before interpreting the temperatures.

On this S25 the earlier manual endpoint visibly softened the distant ridge. Two broad brackets and a finer bracket placed the sharp region inside the previous dial travel. The original endpoint and the measured replacement were checked against recorded pixels. The manual calibration, physical readbacks and stationary autofocus handoffs are documented below.

## Test conditions

The S25 SM-S931W was stationary on USB, outside its housing. Tests used rear 1× Pro Video, a 3840 × 2160 request at 60 fps, microphone audio and display brightness 192/255. The early quality and CPU trials used continuous auto white balance, autofocus, focus peaking and automatic ISO and shutter. Later runs used the settings recorded in their individual evidence files. Samsung used its own encoder and camera pipeline. Cold and warm starts are listed separately.

The sequence separated idle display, active viewfinder and recording, sampled native threads and managed methods during recording, then changed one component per build. A–B–B–A measured the controls experiment. File inspection covered actual codec, presentation times, tracks and decoded frames. The focus comparison used the exact November 22 checkout. Matched warm runs started near 38 °C skin and 38.8 °C battery. The test runner monitored Android’s thermal status throughout.

## Whole-device temperatures and frame delivery

| Run | Skin start → peak °C | Battery start → peak °C | App CPU, % of one core | Preview p95 ms | Saved fps | Saved gaps >25 ms |
| --- | --- | --- | --- | --- | --- | --- |
| Samsung cold start, original preset | 32.8 → 38.9 | 31.9 → 37.4 | — | 16.67 | 59.803 | — |
| Samsung warm start, original preset | 38.0 → 42.3 | 38.8 → 42.0 | — | 16.67 | 59.796 | — |
| DiveControl, preview only | 38.2 → 41.7 | 38.9 → 41.4 | 52.1 | — | — | — |
| Original A1, SDR | 37.9 → 42.6 | 38.7 → 42.2 | 89.1 | 33.33 | 59.94 | 4 |
| Controls experiment B1, SDR | 38.0 → 42.6 | 38.8 → 42.2 | 87.7 | 33.33 | 59.90 | 7 |
| Controls experiment B2, SDR | 38.0 → 43.0 | 38.8 → 42.5 | 90.0 | 33.33 | 59.92 | 5 |
| Original A2, SDR | 38.0 → 42.7 | 38.8 → 42.2 | 89.1 | 33.33 | 59.96 | 2 |
| Original, SDR quality run | 37.9 → 42.8 | 38.8 → 42.2 | 89.4 | 33.33 | 59.94 | 4 |
| MP4 scanner experiment, SDR | 38.0 → 42.7 | 38.8 → 42.2 | 84.4 | 33.33 | 59.90 | 7 |
| MP4 scanner experiment, HDR requested | 38.0 → 44.0 | 38.8 → 43.0 | 99.0 | 33.33 | 59.81 | 15 |
| Original, HDR requested | 38.0 → 43.7 | 38.8 → 43.3 | 106.5 | 33.33 | 59.84 | 13 |
| Installed metering update, SDR | 38.0 → 43.0 | 38.9 → 42.3 | 88.6 | 33.33 | 59.95 | 3 |
| Installed update, longer HDR request | 38.0 → 45.1 | 38.7 → 44.6 | 108.0 | 33.33 | 59.44 | 92 |
| Distant scene, Samsung HDR | 37.8 → 43.2 | 38.9 → 42.9 | — | 16.66 | 60.04 | — |
| Distant scene, DiveControl HDR | 38.0 → 43.9 | 38.9 → 43.6 | 103.8 | 33.33 | 59.86 | 11 |
| Distant scene, Samsung SDR | 38.0 → 42.8 | 38.9 → 42.6 | — | 16.66 | 60.04 | — |
| Distant scene, DiveControl SDR | 38.0 → 42.8 | 38.9 → 42.5 | 87.5 | 33.33 | 59.96 | 2 |
| Final scene, installed optical update HDR | 38.0 → 43.8 | 38.8 → 43.2 | 102.9 | 33.33 | 59.96 | 2 |
| Final scene, hardware stream tuning trial HDR | 38.0 → 44.3 | 38.8 → 43.6 | 102.4 | 33.33 | 59.96 | 2 |
| Samsung, verified automatic HDR | 38.0 → 42.0 | 38.8 → 41.6 | — | 16.66 | 60.04 | 0 |
| DiveControl, verified automatic HDR | 37.9 → 43.7 | 38.5 → 43.2 | 103.4 | 33.33 | 59.85 | 12 |
| Samsung, verified automatic SDR | 37.9 → 42.2 | 38.7 → 41.9 | — | 16.66 | 60.04 | 0 |
| DiveControl, verified automatic SDR | 38.0 → 43.0 | 38.8 → 42.6 | 88.2 | 33.33 | 59.97 | 1 |
| DiveControl, repeat automatic HDR | 38.0 → 43.8 | 38.8 → 43.0 | 105.3 | 33.33 | 59.87 | 10 |
| Samsung, repeat automatic HDR | 38.0 → 42.4 | 38.8 → 42.2 | — | 16.66 | 60.04 | 0 |
| Isolated direct HDR encoder | 38.0 → 43.3 | 38.9 → 42.6 | 104.7 | 33.33 | 59.66 | 29 |
| Isolated direct HDR encoder with stream hints | 38.0 → 42.9 | 38.8 → 42.4 | 106.1 | 33.33 | 59.61 | 33 |

SurfaceFlinger provided preview presentation times. MediaExtractor provided DiveControl movie timestamps. A camera sensor and encoder can continue at 60 fps while the warm viewfinder presents updates at 30 fps. Skin is Android’s exterior-temperature estimate. The handset exposed no lens thermometer or per-component energy counters. USB charging current cannot establish total device power.

## Where work occurred

The standalone viewfinder produced 2,699 fresh display frames in 90 seconds with zero recording-stream buffers. Skin rose 3.5 °C and battery rose 2.5 °C before any video packets were written. Recording also engaged the UHD stream, video and audio encoders, MP4 writer and storage. The display-only home control cooled from a higher starting temperature.

During 12 seconds of UHD60 recording, simpleperf collected 2,292 CPU samples. The main thread contributed 24.2%, a CameraX worker 23.0%, the focus-peaking GL thread 8.9%, the CameraX camera handler 6.5% and the codec loop 4.3%. In a separate ART sample, MP4 writing accounted for 11.7% inclusive CPU time, including 5.3% in video packet scanning. Building recovery metadata accounted for 4.7%. Compose recomposition accounted for about 13.9%. Parent and child percentages overlap. These figures identify CPU work. They cannot assign degrees Celsius to methods.

Native Samsung used camera ID 56 and HEVC on the initial preset. Its accessible state descriptions later showed Log enabled and manual focus at 0.00. HDR was disabled by Log. The original-preset runs cannot serve as matched HDR or autofocus controls. The public DiveControl SDR path used ID 0 and AVC, with a separate 1440 × 1080 viewfinder and 3840 × 2160 recording stream.

In the HDR capture, Android exposed a 640 × 480 analysis stream beside the 1440 × 1080 preview and the UHD recording stream. The camera-service snapshot counted 1,171 analysis buffers, 1,171 preview buffers and 600 recording buffers over different stream lifetimes. The app requests RGBA for this analyzer, so CameraX converts incoming YUV before app code decides whether a particular function needs the frame. One packed 640 × 480 RGBA frame contains 1,228,800 bytes. The UHD HDR path also had a SurfaceTexture consumer. These observations establish additional work and potential memory traffic. Neither stream counts nor byte sizes assign a temperature rise to that work. [CameraX image analysis](https://developer.android.com/media/camera/camerax/analyze)

## Automatic UHD60 HDR CPU profile

Twelve seconds of simpleperf sampling on the DiveControl process yielded 2503 samples. A separate ART sample resolved managed stacks. These percentages apply to this process on the debug APK.

| Sampled thread | CPU share |
| --- | --- |
| CameraX-camerax | 26.57% |
| com.mobiledivecontrol | 20.54% |
| CameraX-GL Thre | 6.99% |
| GL-FocusPeak | 5.99% |
| CXCP-Camera-H | 5.27% |
| pool-7-thread-1 | 4.63% |
| MediaCodec_loop | 3.72% |
| CameraX-core_ca | 3.36% |

| Nearest app method on the managed stack | Sampled CPU share |
| --- | --- |
| com.mobiledivecontrol.ui.camera.CameraShellScreenKt.BottomBarChip | 1.36% |
| com.mobiledivecontrol.MainActivity.onCreate$lambda$0 | 0.93% |
| com.mobiledivecontrol.ui.camera.CameraRuntimeController.startRecordingSegmentNow$lambda$5 | 0.62% |
| com.mobiledivecontrol.ui.CameraHudOverlayKt.CameraHudOverlay | 0.58% |
| com.mobiledivecontrol.ui.camera.FocusPeakingSurfaceProcessor.draw | 0.55% |
| com.mobiledivecontrol.platform.CompassHeadingMonitor.onSensorChanged | 0.39% |

The native image-processing library accounted for 1.68% of CPU samples. The managed sample attributed 11.18% inclusive time to writing MP4 samples, including 6.85% scanning encoded data for NAL units. Compose recomposition occupied 9.49%. The two graphics threads in the table ran even with focus peaking switched off. The preview renderer also presents the viewfinder. These shares exclude GPU, ISP and encoder hardware power.

## Saved footage

| Run | Encoded format | Bits Y/C | Android color standard / transfer | Video Mb/s | Saved p95 ms | Duplicate PTS | Decoded patches |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Original, SDR quality run | AVC | 8/8 | 1 / 3 | 48.11 | 16.678 | 0 | 5 |
| MP4 scanner experiment, SDR | AVC | 8/8 | 1 / 3 | 48.09 | 16.678 | 0 | 5 |
| MP4 scanner experiment, HDR requested | HEVC | 10/10 | 6 / 7 | 59.96 | 16.678 | 0 | 0 |
| Original, HDR requested | HEVC | 10/10 | 6 / 7 | 59.91 | 16.678 | 0 | 5 |
| Installed metering update, SDR | AVC | 8/8 | 1 / 3 | 48.05 | 16.678 | 0 | 5 |
| Installed update, longer HDR request | HEVC | 10/10 | 6 / 7 | 59.96 | 16.678 | 0 | 5 |
| Distant scene, Samsung HDR | hvc1 | 10/10 | ISO primaries 9 / transfer 18 | 120.14 total | — | — | 5 |
| Distant scene, DiveControl HDR | HEVC | 10/10 | 6 / 7 | 60.05 | 16.678 | 0 | 5 |
| Distant scene, Samsung SDR | hvc1 | 8/8 | ISO primaries 1 / transfer 1 | 119.69 total | — | — | 5 |
| Distant scene, DiveControl SDR | AVC | 8/8 | 1 / 3 | 48.13 | 16.678 | 0 | 5 |
| Final scene, installed optical update HDR | HEVC | 10/10 | 6 / 7 | 60.00 | 16.678 | 0 | 5 |
| Final scene, hardware stream tuning trial HDR | HEVC | 10/10 | 6 / 7 | 60.06 | 16.678 | 0 | 5 |
| Samsung, verified automatic HDR | hvc1 | 10/10 | ISO primaries 9 / transfer 18 | 120.03 total | 16.656 | 0 | 5 |
| DiveControl, verified automatic HDR | HEVC | 10/10 | 6 / 7 | 60.08 | 16.678 | 0 | 5 |
| Samsung, verified automatic SDR | hvc1 | 8/8 | ISO primaries 1 / transfer 1 | 119.64 total | 16.656 | 0 | 5 |
| DiveControl, verified automatic SDR | AVC | 8/8 | 1 / 3 | 48.11 | 16.678 | 0 | 5 |
| DiveControl, repeat automatic HDR | HEVC | 10/10 | 6 / 7 | 60.08 | 16.678 | 0 | 5 |
| Samsung, repeat automatic HDR | hvc1 | 10/10 | ISO primaries 9 / transfer 18 | 120.10 total | 16.656 | 0 | 5 |
| Isolated direct HDR encoder | HEVC | 10/10 | 6 / 7 | 60.08 | 16.678 | 0 | 5 |
| Isolated direct HDR encoder with stream hints | HEVC | 10/10 | 6 / 7 | 60.10 | 16.678 | 0 | 5 |

Android color standard 6 is BT.2020. Transfer 6 is ST 2084 (PQ) and 7 is HLG. Bit depth was parsed from the actual encoded sequence parameter set. The decoded patches verify that the gallery file contains detail. The scene and decoded 8-bit metrics do not establish highlight latitude or cinematic grading accuracy.

### Playback color metadata

In UHD60 HDR, the Android track and encoded HEVC headers agree on full-range BT.2020 HLG, both before and after the optimization. Samsung HDR signals limited-range BT.2020 HLG. In DiveControl SDR, Android reports limited-range BT.709, while the encoded AVC sequence header says full range, BT.470BG primaries and matrix, and SMPTE 170M transfer. FFmpeg reads the latter. Both the original and updated apps exhibit this discrepancy. Samsung SDR signals limited-range BT.709. Players can consequently interpret DiveControl SDR differently. The recorded pixel values need a known color reference to establish which SDR description is correct. Relabeling the file without that check could change blacks and color.

Android’s thumbnail retriever returned no bitmap for the first HDR sample. The reference file was independently decoded with FFmpeg at five positions, using its native 10-bit luma plane. The decoder identified HLG, BT.2020 and HEVC Main 10. The evidence includes the measured patch ranges, contrast and edge response.

For the hillside comparison, Samsung used Pro Video with rear wide 1×, Center AF, auto ISO, shutter and white balance, and Log off. HDR was turned on for one run and off for the other. DiveControl used rear 1× with shared autofocus and peaking off. Its optical test choices persisted as fixed ISO 25, 1/250 s and 5400 K. The hillside pair therefore has an exposure-control mismatch. The later stream-tuning trial used ISO 25, 1/125 s and 5300 K. The selected bitrate profiles differed. Samsung saved approximately 120 Mb/s using HEVC for both ranges. DiveControl saved approximately 48 Mb/s AVC in SDR and 60 Mb/s Main 10 HEVC in HDR. Five decoded samples per file confirmed detail and transfer characteristics. Encoding equivalence and identical subject selection cannot be inferred from matching resolution.

The longer warm-start HDR run requested 180 seconds. The gallery file contained 168.92 seconds. Recording was already inactive at 44.9 °C skin with sampled Android status moderate. Android then reported severe at 45.1 °C skin and 44.6 °C battery. The controller finalized and published the clip. The app’s protective policy can act on forecast thermal headroom before the severity change. The samples do not identify which input first crossed the threshold.

## MP4 experiment

| Requested range | Packets per replay | Reference write CPU ms | Experimental write CPU ms | Both builds match including interrupted file | Final payloads and timestamps match input |
| --- | --- | --- | --- | --- | --- |
| SDR | 853 | 583.6 | 272.7 | True | True |

Both writers received the same 8-second source per range. A snapshot taken at 5 seconds, before finalization, checked recoverable samples. A separate JVM comparison matched 847 recorded HEVC payloads and 25,000 generated cases covering boundaries, slices and malformed data. The production packages use the unmodified upstream muxer.

## Installed metering change

| Installed app | Reference CPU µs/pair | Installed CPU µs/pair | Reference elapsed µs/pair | Installed elapsed µs/pair |
| --- | --- | --- | --- | --- |
| regular | 111.89 | 4.18 | 112.98 | 4.20 |
| depthLab | 93.14 | 3.41 | 93.57 | 3.43 |

An on-device test timed one white-balance lookup and one shutter lookup per pair after warm-up. Both implementations used the same 521 metered pairs and real S25 shutter choices. Runs alternated order. The displayed labels and result checksums matched. The standard Kelvin scale uses integer rounding with the original lower tie. The shutter scale reuses parsed durations. Custom and clipped scales preserve their original option order.

## Stationary autofocus against November 22

| Start plane | November 22, two returns | Current, two returns |
| --- | --- | --- |
| 7.993 D | 772, 782 ms | 464, 529 ms |
| 2.003 D | 698, 818 ms | 457, 718 ms |

The camera returned to continuous-video autofocus on a stationary subject after a manual offset. Settling required at least 500 ms within 0.15 D of the final plane. Both builds showed zero late spread and zero measured reversals in those pulls. A startup metadata step of 8.16 D occurred in both. These results do not measure motion-picture appearance during a moving-subject focus pull. The November 22 reference is Git commit 0c03f39.

Before optical calibration, the dial requested zero diopters at 1.000. This S25 returned approximately 0.100 D at that endpoint, 1.697 D at 0.900 and 16.971 D at the near endpoint. Android documents temperature dependence for lenses reporting approximate calibration. A motor command alone cannot establish optical infinity. [Android lens calibration](https://developer.android.com/reference/android/hardware/camera2/CameraMetadata#LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE)

## Recorded focus on the hillside

The operator confirmed a distant hillside at least 100 m away. Early runs included a nearer table in the center. They were excluded from the infinity calibration. During the later manual brackets, shutter, ISO and white balance were held fixed within each run. Full-resolution 3840 × 2160 recordings supplied the luma frames. Normalized cross-correlation tracked the same ridge and woodland patches through camera drift. The edge measure is mean Sobel magnitude divided by local luminance standard deviation. Full numeric results include correlation, contrast, clipping and location for each patch.

| Application and sequence | Dial | Lens readback D | Ridge response | Woodland response | Skin range °C |
| --- | --- | --- | --- | --- | --- |
| Depth Lab, original, cooler | AF | 2.604, 2.203 | 0.037, 0.051 | —, — | 38.0–42.3 |
| Depth Lab, original, cooler | 1.000 | 0.100, 0.100 | 0.047, 0.056 | 0.195, — | 38.0–42.3 |
| Depth Lab, original, cooler | 0.950 | 0.849 | 0.118 | 0.423 | 38.0–42.3 |
| DiveControl, original, warmer | AF | 1.565, 3.003 | 0.190, 0.061 | —, — | 41.7–43.5 |
| DiveControl, original, warmer | 1.000 | 0.100, 0.100 | —, 0.076 | —, 0.171 | 41.7–43.5 |
| DiveControl, original, warmer | 0.950 | 0.849 | 0.184 | 0.358 | 41.7–43.5 |
| DiveControl, fine bracket | AF | 1.802, 4.950 | 0.082, 0.020 | —, — | 37.8–42.7 |
| DiveControl, fine bracket | 0.950 | 0.849, 0.849 | 0.115, 0.106 | —, — | 37.8–42.7 |
| DiveControl, fine bracket | 0.935 | 1.103 | 0.121 | — | 37.8–42.7 |
| DiveControl, fine bracket | 0.960 | 0.679 | 0.101 | — | 37.8–42.7 |
| DiveControl, fine bracket | 0.945 | 0.933 | 0.121 | 0.408 | 37.8–42.7 |
| DiveControl, fine bracket | 0.955 | 0.764 | 0.110 | — | 37.8–42.7 |
| DiveControl, fine bracket | 0.930 | 1.188 | 0.109 | 0.359 | 37.8–42.7 |
| DiveControl, fine bracket | 0.965 | 0.594 | 0.090 | 0.336 | 37.8–42.7 |
| DiveControl, fine bracket | 0.940 | 1.018 | 0.106 | — | 37.8–42.7 |
| DiveControl, fine bracket | 1.000 | 0.100 | 0.053 | — | 37.8–42.7 |
| DiveControl, first correction | AF | 4.950, 2.639 | 0.018, — | —, — | 37.9–41.9 |
| DiveControl, first correction | 1.000 | 0.933, 0.933 | 0.089, 0.098 | 0.246, — | 37.9–41.9 |
| DiveControl, first correction | 0.950 | 1.126 | 0.090 | — | 37.9–41.9 |
| DiveControl, first correction | 0.900 | 1.705 | 0.062 | — | 37.9–41.9 |
| DiveControl, first correction | 0.970 | 1.003 | 0.107 | — | 37.9–41.9 |
| DiveControl, first correction | 0.000 | 16.971 | 0.014 | — | 37.9–41.9 |
| Depth Lab, first correction | AF | 5.025, 3.003 | 0.017, 0.037 | —, — | 42.1–43.3 |
| Depth Lab, first correction | 1.000 | 0.933, 0.933 | 0.123, 0.124 | 0.418, — | 42.1–43.3 |
| Depth Lab, first correction | 0.970 | 1.003 | 0.130 | 0.426 | 42.1–43.3 |
| Depth Lab, first correction | 0.900 | 1.705 | 0.082 | — | 42.1–43.3 |
| Depth Lab, first correction | 0.950 | 1.126 | 0.138 | 0.452 | 42.1–43.3 |
| Depth Lab, first correction | 0.000 | 16.971 | 0.012 | — | 42.1–43.3 |

Each comma-separated value is a separate acquisition. An empty score indicates correlation below 0.90. Camera drift changed the visible hillside between runs, so edge scores are compared within a registered patch and bracket. Skin temperature is a proxy for the handset’s condition. The S25 exposes no lens thermometer. This field target tests practical landscape focus. Distance beyond the target and star-field performance remain unmeasured.

The saved far-end correction is 1.103 Android lens-command diopters for this physical rear 1× module. Each app stores its own measured profile in private no-backup storage, keyed to the model, physical camera ID and factory calibration table. An app data wipe or uninstall removes that calibration. Unmeasured modules use their existing mapping. Only the final portion of manual travel changes. The housing wheel, slow racks and handoff use the same reversible curve. Autofocus can park the glass beyond the measured infinity, at about 0.100 D, which the curve cannot express. Leaving AF from there starts the pull at the glass and closes that difference linearly over the pull, at the selected Focus Ramp rate. Native continuous autofocus still chooses its own subject. As in the legacy app, a one-shot lock holds the lens when the camera reports FOCUSED_LOCKED or NOT_FOCUSED_LOCKED, or after 900 ms without a final state. The gyro and the sharpness monitor release the hold.

![Original and measured far-end ridge crops](S25_PRO_VIDEO_DISTANT_FOCUS.png)

The left crop shows the original 1.000 endpoint at 0.100 D readback. The right shows the same ridge at 1.103 D in the fine bracket. Both are native-size grayscale crops from saved UHD footage with the same shutter, ISO and white balance. The ridge texture and rock edges are visible without added sharpening.

Automatic subject selection varied with the foreground. In the earlier warm DiveControl sequence the first automatic ridge score was 0.190 and the best tested manual score was 0.184. Later the automatic readback moved closer and the ridge score fell to 0.061. A person and other near objects entered the frame. These observations support keeping native continuous autofocus in control of subject choice. They do not demonstrate a universal improvement in automatic distant focus.

### Distant scene autofocus handoff

| Build, distant scene | Starting diopters | Settling ms | Final diopters | Late range D | Reversals ≥0.25 D |
| --- | --- | --- | --- | --- | --- |
| nov22 | 7.993 | 436 | 4.926 | 2.723 | 0 |
| nov22 | 2.003 | 367 | 4.950 | 0.000 | 0 |
| current | 7.993 | 316 | 1.835 | 0.371 | 0 |
| current | 2.003 | 174 | 1.869 | 0.471 | 2 |

### Final installed dial readback

| Installed app | Requested dial | Measured lens D | Skin start → peak °C |
| --- | --- | --- | --- |
| DiveControl | 1.000 | 1.103, 1.103 | 38.0 → 41.1 |
| Depth Lab | 1.000 | 1.103, 1.103 | 38.4 → 41.6 |

These first command checks faced overhead fixtures. The separate hillside tests below supply the optical measurements.

### Final hillside verification on the installed apps

| Hillside sequence | Dial or AF | Median lens D | Ridge response | Second slope response |
| --- | --- | --- | --- | --- |
| Original mapping, Depth Lab | 1.000 | 0.100 | 0.036 | 0.050 |
| Original mapping, Depth Lab | 0.935 | 1.103 | 0.082 | 0.103 |
| Original mapping, Depth Lab | 1.000 | 0.100 | 0.034 | 0.047 |
| Original mapping, Depth Lab | AF | 1.295 | 0.077 | 0.096 |
| Installed DiveControl | 1.000 | 1.103 | 0.053 | — |
| Installed DiveControl | AF | 0.100 | 0.050 | 0.081 |
| Installed DiveControl | 1.000 | 1.103 | 0.070 | 0.077 |
| Installed DiveControl | 0.970 | 1.162 | 0.065 | 0.074 |
| Installed DiveControl | 0.900 | 1.756 | 0.041 | 0.047 |
| Installed DiveControl | 0.000 | 16.971 | 0.011 | 0.012 |
| Installed Depth Lab | 1.000 | 1.103 | 0.071 | — |
| Installed Depth Lab | AF | 0.100 | 0.065 | — |
| Installed Depth Lab | 0.970 | 1.162 | 0.099 | — |
| Installed Depth Lab | 1.000 | 1.103 | 0.103 | 0.125 |

The Depth Lab control temporarily used its original dial mapping on the same lens. It recorded the old endpoint, the calibrated physical plane, the old endpoint again and then autofocus. The correction more than doubled the normalized edge response on both ridge sections relative to the average of the two original endpoint measurements. Each bracket used a single shutter speed, ISO and white balance. Shutter speed and framing varied between brackets. The table omits individual patches with correlation below 0.90.

In the final autofocus clips both apps delivered landscape detail. The rear module reported continuous-video AF, an inactive result state and 0.100 D throughout each measured recording window. The original-mapping control reported passive focus at 1.295 D. These results verify automatic footage in the scene but do not verify repeatable acquisition of the sharpest far plane. The camera’s reported calibration is APPROXIMATE.

### Repeated stationary autofocus

| Round | Similar final plane | Start D | Nov 22 → current final D | Settling ms | Largest adjacent step D | Reversals |
| --- | --- | --- | --- | --- | --- | --- |
| 3 | False | 7.99 | 4.93 → 1.83 | 436 → 316 | 0.47 → 0.67 | 0 → 0 |
| 3 | False | 2.00 | 4.95 → 1.87 | 367 → 174 | 0.56 → 2.04 | 0 → 2 |
| 4 | False | 7.99 | 5.21 → 7.35 | 1979 → 3027 | 7.48 → 7.96 | 18 → 1 |
| 4 | False | 2.00 | 4.85 → 7.97 | — → — | 2.81 → 2.34 | 17 → 3 |
| 5 | False | 7.99 | 4.98 → 8.06 | — → 7383 | 7.53 → 8.10 | 12 → 2 |
| 5 | False | 2.00 | 5.95 → 6.76 | — → 3746 | 2.34 → 2.81 | 7 → 6 |

Rounds 4 and 5 reversed app order. A comparable pair required starts within 0.05 D and final planes within 0.25 D. The lens readback measures motion at the camera-service sampling cadence. It cannot rate the appearance of a moving-subject pull.

### Distant detail during automatic recording

| Gallery file | Position | Ridge correlation | Normalized edge response |
| --- | --- | --- | --- |
| DiveControl SDR | 10% | 0.938 | 0.071 |
| DiveControl SDR | 50% | 0.944 | 0.055 |
| DiveControl SDR | 90% | 0.942 | 0.059 |
| DiveControl HDR repeat | 10% | 0.951 | 0.080 |
| DiveControl HDR repeat | 50% | 0.950 | 0.070 |
| DiveControl HDR repeat | 90% | 0.979 | 0.068 |
| Samsung HDR repeat | 10% | 0.935 | 0.045 |
| Samsung HDR repeat | 50% | 0.937 | 0.048 |
| Samsung HDR repeat | 90% | 0.938 | 0.052 |
| Direct encoder experiment | 10% | 0.962 | 0.039 |
| Direct encoder experiment | 50% | 0.967 | 0.044 |
| Direct encoder experiment | 90% | 0.961 | 0.046 |

The samples use the same hillside template at three positions in each 90-second gallery file. A dash indicates a rejected match. Motion, subject selection, sharpness processing, transfer function and exposure can all affect the result. The absolute scores alone cannot establish which camera has sharper optics.

## Camera path comparison

| Stage | DiveControl | Samsung Camera |
| --- | --- | --- |
| Session | CameraShellScreen → StateDrivenCameraPreview → CameraRuntimeController.attach and CameraX bindToLifecycle, public camera ID 0 | Pro Video on camera ID 56. Internal function implementations were unavailable. |
| Preview | Preview effect and display-clock scheduler → dedicated SurfaceView → hardware composer. The warm policy selects 30 fresh frames/s. | SurfaceFlinger measured the native camera display layer at 60 fresh frames/s. |
| HDR capture | A 1440 × 1080 preview, a 640 × 480 analysis stream and an independent 3840 × 2160 encoder path. | Saved Main 10 HLG HEVC UHD60. Camera service did not expose the vendor stream list for this session. |
| File | AAC audio and Media3 recoverable MP4. Capture timestamps come from the stored video samples. | AAC and HEVC in the native gallery file. Presentation rate and color tags came from the saved file. |

## Hardware stream tuning experiment

The isolated trial requested Android PREVIEW for viewfinder and image analysis, and VIDEO_RECORD for the encoder on the S25 UHD60 HDR graph. The camera service reported DEFAULT for all three streams in both builds. The pair had identical values and option lists across all 25 Pro Video controls. At identical 38.0 °C skin and 38.8 °C battery starts, the installed build peaked at 43.8 °C skin and 43.2 °C battery. The trial reached 44.3 °C and 43.6 °C. Both files had 16.678 ms p95 frame spacing, two gaps over 25 ms and zero duplicate timestamps. The trial provided no measured reason to ship the stream hints. They were left out of both installed APKs.

## Why the S25 uses an additional graphics stage in HDR

The CameraX 1.7.0 source used by this build identifies the Galaxy S25 in HdrRepeatingRequestFailureQuirk, Android issue 403450605. Samsung repeating requests can fail when a 4:3 preview and 16:9 HDR encoder are connected directly. CameraX uses a SurfaceTexture and GPU copy for HDR on affected models because the video use case cannot inspect the preview aspect ratio. The installed DiveControl graph had a 1440 × 1080 preview and 3840 × 2160 HDR encoder. The S25 trace confirmed the recording SurfaceTexture and the second graphics thread. The SDR encoder received camera buffers directly. [AndroidX S25 HDR workaround](https://android.googlesource.com/platform/frameworks/support/+/76bbb9b4e1a06b3242a7e27e2962a2cf159fd488/camera/camera-video/src/main/java/androidx/camera/video/internal/compat/quirk/HdrRepeatingRequestFailureQuirk.java)

### Direct HDR encoder experiment

| HDR recording path | Skin rise °C | Battery rise °C | Actual fps | Long gaps >25 ms | Capture graph | 10-bit HLG signal range |
| --- | --- | --- | --- | --- | --- | --- |
| Installed 1 | 5.8 | 4.7 | 59.85 | 12 | Extra graphics stage | Full |
| Installed 2 | 5.8 | 4.2 | 59.87 | 10 | Extra graphics stage | Full |
| Direct | 5.3 | 3.7 | 59.66 | 29 | Direct to encoder | Limited |
| Direct with hardware stream hints | 4.9 | 3.6 | 59.61 | 33 | Direct to encoder | Limited |

The experiment requested a 1920 × 1080 preview, kept the 640 × 480 analysis stream and sent the 3840 × 2160 10-bit camera buffers directly to the hardware encoder. The 12-second readiness check produced video, audio and a live preview. All 25 control records matched. The table uses separate 90-second recordings with automatic exposure. The first direct trial reduced heating while increasing the frequency of gaps in saved frames. Its registered hillside samples also had lower edge response and different luminance from the installed run. Changing light and automatic exposure prevent attributing that image difference to the route alone.

With explicit PREVIEW and VIDEO_RECORD requests, the HAL still reported the default stream use case on all three outputs. The second direct trial recorded 33 gaps over 25 ms, compared with 12 and 10 on the installed build. Both direct trials had lower measured heat rise. Neither met the recorded-frame requirement, so both installed apps retain the validated recording route. All four recording runs exposed identical selected values and available options for the 25 Pro Video controls.

Samsung Pro Video was returned to its original UHD60 Log preset. The native controls confirmed manual focus at 0.00 and HDR disabled while Log was enabled.

The follow-up tests aligned saved frame gaps with individual sensor timestamps and compared sustained UHD60 recordings on the same S25. [Sensor timing and five-minute thermal measurements](S25_UHD60_SENSOR_TIMING.md)

## Verification

| Gradle target | Tests | Failures | Errors |
| --- | --- | --- | --- |
| core/test | 656 | 0 | 0 |
| app/testDebugUnitTest | 314 | 0 | 0 |
| app/testDepthLabUnitTest | 316 | 0 | 0 |
| app/testReleaseUnitTest | 314 | 0 | 0 |

For nov30FinalSDR, all 25 Pro Video control records matched the original, including the selected values, option order and reported support.

For nov30LongHDR, all 25 Pro Video control records matched the original, including the selected values, option order and reported support.

For nov30FarMatchedFinalHDR, control records differed from the original: ['pro_video.white_balance', 'pro_video.shutter_speed']

| Installed package | On-device APK SHA-256 |
| --- | --- |
| regular | `e134776520fc39a6f5c0c18162909bf88cda10ba606a22e3fe7d7713b4e4ad0f` |
| depthLab | `95eea5d75212deb3cda46058a21648632a91e65e7d816391953ac6e54d1d5ed1` |
| November 22 reference | `b83d69b206a6d412eb5ac2b186e5813dfbb77bec29705d3a118aef42188a3a6c` |

The display and USB stay-awake settings matched their pre-test values at readback.

The final HDR capture exposed the same 25 control definitions, options, labels and support states as the reference capture. Selected values that differed between the two test presets were Focus Assist.

The saved HDR codec, profile, pixel dimensions, color range, primaries/transfer tags and 48 kHz stereo AAC format matched the reference. Measured video bitrate was 59.9 Mb/s on the reference and 60.1 Mb/s on the installed build. Changing scene content prevents a same-input comparison of compression artifacts.

The final SDR capture exposed the same 25 control definitions, options, labels and support states as the reference capture. Selected values that differed between the two test presets were Focus Assist.

The saved SDR codec, profile, pixel dimensions, color range, primaries/transfer tags and 48 kHz stereo AAC format matched the reference. Measured video bitrate was 48.1 Mb/s on the reference and 48.1 Mb/s on the installed build. Changing scene content prevents a same-input comparison of compression artifacts.

The two app preference maps were read back after the optical fixture ended. ISO, shutter, white balance, HDR and peaking were checked against their saved values, and all other persisted camera selections were verified against the pre-restoration maps.

[Numeric evidence and test fixtures](S25_PRO_VIDEO_HEAT_AND_FOCUS_EVIDENCE.zip) · [Previous full dial measurements](S25_AUTOFOCUS_COMPARISON.md)
