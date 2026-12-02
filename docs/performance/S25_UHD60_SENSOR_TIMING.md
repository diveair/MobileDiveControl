# Galaxy S25 Pro Video UHD60 sensor timing

The SM-S931W ran Android 17, firmware S931WVLUDDZJB, on the SM8750 SoC. It recorded rear 1× Pro Video at 3840 × 2160 with continuous autofocus, automatic ISO, shutter and white balance, HLG and microphone audio except where a test specifies manual settings. The phone was stationary on USB outside the housing. Display brightness was set to 192/255. The benchmarks sampled Android's battery and skin temperature sensors. Results apply to this handset, scene and firmware.

## Sustained test results

Samsung completed five minutes at the coolest peak temperatures and presented a fresh preview image almost every display refresh in the sampled windows. The direct-encoder experiments missed camera frame intervals. The original DiveControl and both revised-meter packages were tested through their normal Pro Video recording and save paths.

| S25 rear 1× Pro Video | Saved video, s | Recorded fps | Video gaps >25 ms | Preview p95, ms | At 3 min, skin / battery °C | Peak skin / battery °C | Five-minute test |
| --- | ---: | ---: | ---: | ---: | --- | --- | --- |
| Samsung Pro Video | 300.66 | 60.041 | 0 | 16.665 | 42.6 / 42.2 | 43.6 / 43.6 | Completed |
| DiveControl before change | 239.05 | 59.683 | 71 | 33.328 | 44.0 / 43.6 | 45.1 / 44.8 | Test cutoff |
| DiveControl, revised meter | 246.83 | 59.530 | 110 | 33.330 | 44.1 / 43.8 | 45.0 / 44.8 | Test cutoff |
| Depth Lab, revised meter | 220.21 | 59.648 | 73 | 33.330 | 44.3 / 43.9 | 45.0 / 44.8 | Test cutoff |
| Direct encoder, recoverable MP4 and live assist renderer | 299.92 | 59.496 | 145 | 33.330 | 42.9 / 42.7 | 44.4 / 44.2 | Completed |
| Direct encoder and direct display | 299.92 | 59.533 | 134 | 33.327 | 42.9 / 42.7 | 44.6 / 44.4 | Completed |

Each row represents one uninterrupted attempt. The three-minute readings are the samples nearest 180 seconds in the active phase. The peaks include finalization when the test stayed below its cutoff. Samsung preview timing comes from the late window, with 16.664 ms p95 in the early window. The DiveControl preview figures exclude the first three seconds and stop two seconds before the saved duration, referenced to the first observed presentation. Samsung and DiveControl retained their respective encoder bitrates of approximately 120 and 60 Mbit/s. Both recorded 3840 × 2160 HEVC Main 10 with BT.2020 HLG and stereo AAC.

The benchmark ended a run when Android reported severe thermal status or skin reached 45.0 °C. The original app was already reporting recording off in two preceding samples. The revised regular app’s last active sample had an elapsed recording clock of 246.05 s. The next sample showed recording off at the guard threshold. Its finalized 246.83 s private MP4 was present. The first test runner exited during its gallery copy. The same APK published the retained single segment with the production publisher, Android indexed all samples, and FFmpeg decoded five distributed keyframes. The lab runner allowed the outstanding gallery copy to finish before inspection.

Across both revised packages, the test compared the values, options and support states of all 25 Pro Video controls against the original and checked saved video and audio format. The camera checks covered the rear 1× Pro Video preset at fixed brightness outside the housing. The moving-subject focus pull and other camera modes were outside this measurement.

During separate stationary UHD60 recordings, Camera2 returned continuous-video AF before and after both manual endpoints. The median lens readbacks were regular 1.103 D far and 16.971 D macro, lab 1.103 D far and 16.971 D macro. Three frames from each focus clip were decoded. These measurements check the retained calibrated range and AF mode.

The S25 was returned to its original DiveControl and Depth Lab APKs after testing. The revised exposure meter remains in the shared working tree for review. The measured function-level saving did not translate into a whole-phone thermal improvement. The test also read back both camera preference maps, the November 22 APK digest, the saved focus calibration and the display settings.

All 1,606 unit-test executions passed across core, debug, Depth Lab and release. [Numeric evidence](S25_UHD60_SENSOR_TIMING_EVIDENCE.json)

## Where the recorded intervals first appeared

The viewfinder and movie use different clocks. DiveControl’s existing warm-preview policy presents alternate 60 fps images, targeting 30 updates/s. That accounts for the sustained 33.33 ms preview spacing with the live renderer. The saved movie still targets 60 fps. Occasional missing movie intervals require a separate measurement at the camera sensor and in the file.

In the direct-encoder test the camera supplied a 1920 × 1080 preview, a 640 × 480 analysis stream and a 3840 × 2160 10-bit hardware encoder surface. The camera service first targeted all three streams on request 600. The table aligns Android's sensor timestamps to that frame and FFmpeg's video packet presentation timestamps to the start of the saved track.

| Gap | Saved video time (s) | Sensor time (s) | Sensor interval (ms) |
| --- | ---: | ---: | ---: |
| 1 | 1.417144 | 1.417162 | 33.345 |
| 2 | 21.857289 | 21.857647 | 33.345 |
| 3 | 28.809600 | 28.810080 | 33.345 |
| 4 | 29.176389 | 29.176875 | 33.345 |
| 5 | 46.182056 | 46.182801 | 33.345 |
| 6 | 54.551511 | 54.552396 | 33.345 |

At every listed interval the camera frame number advanced by one. The camera-service trace contained every frame number during recording. All six missing 60 Hz intervals therefore originated at or before sensor delivery. The stored video preserved each gap. This comparison localizes the affected stage. The sensor timestamp alone cannot distinguish firmware scheduling from backpressure elsewhere in the capture session.

An isolated build explicitly requested a 16,666,667 ns frame duration whenever the cinematic exposure controller supplied manual ISO and shutter to Camera2. The camera echoed 16,666,666 ns. All 17 long intervals in the resulting 64.92 s file again aligned with 33.345 ms sensor intervals, within 1.03 ms across the clip. The run started warmer than the first diagnostic, at 38.0 °C skin and 38.9 °C battery. The two counts alone cannot quantify the effect of the change. They do establish that requesting the period did not eliminate the gaps.

Android's camera-service buffer log covered 14 of those 17 gaps. Across that log the three recording-session streams peaked at 6, 8 and 6 handed-out buffers against limits of 16 each. None exhausted its reported HAL buffer allowance. The isolated frame-duration change was rejected.

Thirteen gaps had both preceding frames, a shutter notification and matching buffer returns on all three outputs. Median shutter-notification spacing was 31 ms at those gaps and 17 ms for 2,866 ordinary intervals. The preceding frame’s median time from shutter notification to buffer return was 66–69 ms across the three outputs, compared with 77–78 ms for ordinary intervals. The median difference between reported sensor and readout timestamps was 1.063 ms in both groups. The recorded gap was already present at the shutter, without a corresponding increase in typical buffer-return latency immediately before it.

## Native reference

Samsung Pro Video completed the five-minute run. Its saved video track contained 18,052 frames over 300.66 s, with 16.656 ms p95 presentation spacing, zero intervals above 25 ms and zero repeated presentation timestamps. The file decoded as 10-bit HEVC, BT.2020 HLG at 119.93 Mbit/s with AAC audio. SurfaceFlinger p95 preview spacing measured 16.664 ms early in the recording and 16.665 ms late in the recording. Skin rose from 36.8 to 43.6 °C and battery from 37.2 to 43.6 °C. Android reached moderate thermal status. The test ended on schedule.

## Matched five-minute recording with the Android MP4 writer

The isolated DiveControl build used the direct encoder and Android's platform MP4 writer. This moved MP4 writing out of the Media3 path that accounted for 11.18% inclusive CPU in the earlier profiler sample. The same physical S25 ran the two tests sequentially outside the housing. It started each run at 36.8 °C skin and 37.2 °C battery. Peaks include the twelve-second finalization window.

| Five-minute run | Recorded fps | Video intervals over 25 ms | Preview p95, ms | Peak skin | Peak battery | Thermal stop |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Samsung Pro Video | 60.041 | 0 | 16.665 late | 43.6 °C | 43.6 °C | No |
| DiveControl direct encoder, Android MP4 writer | 59.552 | 128 | 33.330 across the run | 44.8 °C | 44.5 °C | No |

Android MediaExtractor read the entire 2,259,046,860-byte DiveControl output. It contained 17,858 video samples, a 299.87 s track, Main 10 HLG video at 60.00 Mbit/s, and stereo AAC. A USB interruption cut the computer's copy short. FFmpeg independently decoded five keyframes from that prefix. While recording, a sample of the open file contained a media-data box and no movie index. Switching MP4 writers failed both the heat and frame-spacing targets and did not establish equivalent interrupted-recording recovery.

## Preview latching and the analysis stream

An isolated change acquired the incoming preview texture immediately on frame arrival while preserving the existing display clock, shader and recording settings. From 37.9 °C skin and 38.8 °C battery, the 64.88 s track contained 25 long intervals. All 25 aligned with sensor gaps. Its preview p95 was 33.328 ms. Earlier texture acquisition did not restore 60 Hz delivery.

A separate 92 s recording kept the encoder, preview, continuous autofocus, ISO 25, 1/1000 s shutter and 5300 K white balance fixed. The test alternated the analysis stream twice during recording. Camera2 request metadata confirmed an actual change between three and two target surfaces. The following counts exclude 400 ms at either edge of each window and use consecutive sensor frame numbers.

| Elapsed time | Analysis target | Intervals measured | Intervals over 25 ms |
| --- | --- | ---: | ---: |
| 0–18 s | Active | 1,031 | 1 |
| 18–36 s | Inactive | 1,031 | 0 |
| 36–54 s | Active | 1,031 | 2 |
| 54–72 s | Inactive | 1,028 | 3 |
| 72–92 s | Active | 1,142 | 9 |

The full file contained 15 long intervals. The second inactive window still had three 33.345 ms sensor intervals. Warming and elapsed time varied across windows, so the counts cannot establish a causal temperature saving. The analysis stream supports exposure metering, underwater white balance and focus monitoring in the app.

Another trial kept the camera’s analysis target active and converted only the 768 metering points when recording could proceed without a full RGB image. Twenty same-frame comparisons against CameraX’s native conversion matched all 2,304 channel values at those points. The separate full-image path served the other consumers. Both this build and the same-settings reference started at 38.0 °C skin and 38.8 °C battery and recorded six long intervals in 65 s. Process CPU declined from 73.1% to 71.3%. Peak skin and battery each increased by 0.2 °C. This trial did not justify replacing the shared image-analysis path.

## Android runtime compilation

Android reported `verify` and `speed` respectively for the same non-debuggable, same-signed direct-encoder test APK. Each run used the existing Media3 writer, automatic exposure, continuous autofocus and the same 25 selected Pro Video control records. Both started at 38.0 °C skin and 38.8 °C battery. Android extracted every video timestamp and FFmpeg decoded five keyframes spread across each complete file.

| Compilation | Active process CPU, % of one core | Movie gaps over 25 ms in 65 s | Preview p95 | Peak skin | Peak battery |
| --- | ---: | ---: | ---: | ---: | ---: |
| Verify | 73.0% | 10 | 33.329 ms | 42.0 °C | 41.6 °C |
| Speed | 73.1% | 6 | 33.328 ms | 42.2 °C | 41.9 °C |

Compiling the entire APK ahead of time produced essentially identical active CPU and preview timing. This pair provides no evidence of a thermal improvement from forcing the compiler mode.

## Direct camera preview and direct encoder

A separate test sent the preview straight to the Android display surface while the existing Media3 encoder path saved the movie. Android identified the three consumers as SurfaceView, the 640 × 480 analysis reader and the encoder. Peaking and exposure display were off for the measurement. This isolated route skipped the live shader used to turn those aids on mid-recording.

The 65 s run used 68.7% of one core and saved 59.874 fps with seven long intervals. A USB interruption prevented retention of that run’s preview trace. The completed on-device movie index and five distributed keyframes were recovered and decoded.

The five-minute run started at the same 36.8 °C skin and 37.2 °C battery as Samsung. It ended on schedule with zero camera errors. The indexed 299.92 s track averaged 59.533 fps with 134 intervals above 25 ms. Skin reached 44.6 °C and battery 44.4 °C. Samsung reached 43.6 °C on both sensors. Active app CPU averaged 69.1% of one core. Android reported continuous-video autofocus, a fixed 60–60 fps target, ordinary sensor pixel mode, zero-shutter-lag disabled and fast edge, noise-reduction and tonemap processing.

SurfaceFlinger yielded 14,423 preview intervals over 301.21 s, with no host sampler errors. Median spacing was 16.662 ms, p95 was 33.327 ms, and 3,563 intervals exceeded 25 ms. Preview delivery averaged approximately 48 fps from early in the recording through its final minute. Samsung’s early and late preview windows contained one such interval among 4,536 and zero among 5,630, respectively. Direct display reduced the app process’s CPU work. It still missed both the sustained heat and frame-delivery targets.

## Recording clock and exposure metering

The recording clock trial kept exact milliseconds and published the whole seconds displayed on the HUD. Over 65 s, process CPU was 105.0% of one core in the reference and 99.2% in the trial. The files had 26 and 7 long intervals respectively. The preview p95 remained 33.330 ms. The Android app window drew 11.88 and 11.86 frames/s during the sampled periods, with 32 and 44 missed window deadlines respectively. The camera preview uses a separate surface. This single pair falls short of demonstrating smoother HUD rendering or a reproducible thermal improvement.

The five-minute clock trial retained the live assist renderer, automatic exposure and recoverable Media3 writer on the direct encoder path. Both start sensors were 0.1 °C cooler than Samsung’s. The trial completed on schedule, with 145 long video intervals, zero duplicate timestamps and 33.330 ms preview p95. The battery rose 7.1 °C and the skin rose 7.7 °C. Samsung’s increases were 6.4 °C and 6.8 °C respectively. Camera2 reported continuous-video autofocus and passive focus, and all 25 selected control records matched the existing app. The file tagged its 10-bit HLG signal as limited range, whereas the existing app produced full-range HLG. The test established neither equivalent image rendering nor a sustained frame-spacing improvement. The direct encoder and recording clock changes remain experimental.

The cinematic exposure meter samples the same 32 × 24 points on every equal-sized analysis frame. The shared-code change caches their byte offsets for the current dimensions and plane strides. Three tables hold the weighted linear-light channel values. Every frame still supplies its own buffer and limit, and the summation order, clipping threshold, spring controller and shutter selection are preserved.

The S25 alternated the previous and revised meter on a direct 640 × 480 RGBA buffer. Across four timed blocks per implementation, with 1,500 calls per block, median thread CPU fell from 72.45 to 57.46 µs per call. Median elapsed time fell from 72.76 to 57.71 µs. Both outputs matched bit for bit across 45 layout and buffer-limit cases. At 60 analysis frames/s the measured CPU difference amounts to approximately 0.90 ms per second. The whole-device recordings at the top of this report showed no thermal advantage from this change. In the first 180 s the original, revised regular and revised Depth Lab recordings had 27, 31 and 22 long video intervals respectively. Each reached severe thermal status before the requested five minutes.

## Pause, resume and the saved movie

The earlier exporter joined three 3.200 s UHD60 segments into a 9.6333 s video. It reserved at least 33.333 ms after the last presentation timestamp of each segment. The revised exporter uses the encoded track durations, preserves reordered video timestamps, and writes the final sample duration explicitly. Pressing Stop on a resumed recording now writes the final movie directly to the gallery. Pressing Pause still prepares the cumulative review. A review prepared before the latest segment finished can no longer replace the complete movie on save. [Android MediaMuxer](https://developer.android.com/reference/android/media/MediaMuxer)

The S25 joined three copies of each clip. Android extracted every playable compressed sample before and after export. In every row below, the video and audio payload hashes, codec configuration and color fields matched the source. Every presentation timestamp matched the source plus the expected segment offset. The HDR fixture carried full-range BT.2020 HLG in the HEVC stream and the MP4 track. An initial fixture with incomplete color tags was excluded from these HDR results.

| Input | Video samples saved | Audio samples saved | Final video duration |
| --- | ---: | ---: | ---: |
| UHD60 Main 10 HLG, stereo AAC | 576 | 450 | 9.600 s |
| UHD60 Main 10 HLG, silent | 576 | 0 | 9.600 s |
| UHD60 Main 10 HLG, delayed stereo AAC | 576 | 453 | 9.850 s |
| 60 fps AVC with reordered B-frames | 360 | 0 | 6.000 s |

The delayed-audio clip had a 3.325 s overall span. Its first playable audio packet began 103 ms after its video on each repetition. The final audio track ended at 9.975 s. The shorter video track preserved the original audio offset and tail. A repeatable Android instrumentation test checks reordered AVC, AAC priming, encoded sample hashes, presentation timestamps and track duration using a 24 KB test fixture. [Recording regression test](../../app/src/androidTest/kotlin/com/mobiledivecontrol/ui/camera/RecordingJoinInstrumentation.kt)

Two recordings originally saved on the S25 also passed. The 3840 × 2160 high-speed recording retained all 1,560 HEVC samples across three repetitions, including its original variable frame spacing. The 3840 × 1772 dive recording retained all 1,242 AVC samples and 1,938 AAC samples. Video presentation times matched exactly in both outputs. The largest AAC timestamp rounding difference was 9 µs, below one 48 kHz sample period. The tests used private working copies.

For the same three HDR source segments and a 126 MB UHD60 output, median save time across four interleaved measurements per implementation fell from 561.8 to 444.4 ms. Median saving-thread CPU fell from 215.2 to 119.9 ms. The handset also exercised Stop, Stop during review preparation, Stop after review, resumed-segment finalization, and Delete against the candidate recording controller. The resumed case published all 288 test frames. Delete published zero movies.

In a separate thermal test, the S25 completed 12 identical saves per block, starting one every two seconds. Android remained locked with the camera idle during these measurements. Sampling continued for 16 seconds after each block to capture delayed heating.

| Run order | Mean time per save | Mean thread CPU per save | Skin start → peak | Battery start → peak |
| --- | ---: | ---: | ---: | ---: |
| Original | 552 ms | 203 ms | 34.4 → 35.5 °C | 34.2 → 34.8 °C |
| Revised | 512 ms | 138 ms | 34.6 → 35.4 °C | 34.3 → 34.8 °C |
| Revised | 504 ms | 138 ms | 34.5 → 35.2 °C | 34.3 → 34.6 °C |
| Original | 565 ms | 207 ms | 34.4 → 35.4 °C | 34.2 → 34.7 °C |

Skin temperature rose 0.7–0.8 °C in the revised blocks and 1.0–1.1 °C in the original blocks. All four blocks stayed at Android thermal status 0. These measurements describe repeated multisegment saves on this S25.

## UHD60 exposure-metering overhead

The running exposure meter consulted microphone permission when checking whether a qualified UHD route existed. Recording permission still matters when an available route depends on the microphone. The shared code now checks the discovered frame rates before looking up that route and resolves the exposure setting's aliases once per settings catalog.

The S25 executed the production exposure decision with automatic ISO and shutter, UHD60 selected, audio on, and a separately qualified 120 fps route. Each timed block contained 2,000 calls. The first block warmed up the runtime. The table shows the median of the following four blocks.

| Package | Original CPU per call | Revised CPU per call | Microphone permission checks per block |
| --- | ---: | ---: | ---: |
| DiveControl | 30.77 µs | 22.13 µs | 2,000 → 0 |
| DiveControl Depth Lab | 28.57 µs | 21.92 µs | 2,000 → 0 |

Both packages returned the same camera pipeline and exposure decision as their respective originals for 168 requests across 21 catalog mode IDs. Additional checks registered a 60 fps route and removed it while the controller was alive. Each build selected the high-speed route when present and returned to CameraX after removal. This test exercised routing and exposure eligibility. Live lens behavior and preview delivery require the camera.

## Hardware encoder image fidelity

The S25 decoded the same 192 UHD60 test frames directly into its Qualcomm HEVC encoder twice per bitrate, in 60, 120, 120, 60 Mbit/s order. The decoder, encoder, VBR mode, one-second keyframe interval and input timestamps were identical. FFmpeg compared every decoded output frame to the same decoded source. Both bitstreams carried Main 10, full-range BT.2020 HLG and 192 frames with uniform 16.667 ms presentation spacing.

| Requested bitrate | Measured file bitrate | Mean PSNR | SSIM | Unpaced encode and mux time |
| --- | ---: | ---: | ---: | ---: |
| 60 Mbit/s | 74.97 Mbit/s | 43.21 dB | 0.995231 | 1.460–1.465 s |
| 120 Mbit/s | 134.83 Mbit/s | 50.42 dB | 0.998265 | 1.834–1.836 s |

The higher rate retained more detail in this moving test pattern and produced a larger file. These short VBR clips include the initial keyframe. The production recording bitrate was retained pending a sustained camera comparison. The controlled replay excludes the sensor, autofocus, image-analysis stream and live viewfinder.

The S25 hardware encoder produced full-range HLG from this decoder surface. A separate inspection of the archived camera recordings found matching full-range flags in the original app's MP4 track and HEVC sequence header. The direct-camera encoder trials, including the five-minute recording-clock trial, carried matching limited-range flags in both places. Samsung's five-minute native recording also decoded as limited-range HLG. All retained BT.2020 primaries and HLG transfer. A visual comparison of these camera paths must account for the encoded range when measuring scene luminance, contrast and clipping.

The S25 then ran the decoder, encoder and MP4 writer at real time for 64 seconds per trial with USB power connected and the screen locked. Each saved file had 3,840 frames. Android verified each presentation timestamp to within 23 µs of the ideal 60 fps clock and confirmed full-range Main 10 HLG. Temperature sampling included a twelve-second tail after completion. All four runs stayed at thermal status 0.

| Requested bitrate | Measured file bitrate | Skin start → peak | Battery start → peak |
| --- | ---: | ---: | ---: |
| 60 Mbit/s | 75.00 Mbit/s | 34.7 → 36.6 °C | 34.6 → 35.7 °C |
| 120 Mbit/s | 139.08 Mbit/s | 34.8 → 37.0 °C | 34.6 → 36.0 °C |
| 120 Mbit/s | 139.08 Mbit/s | 34.9 → 37.1 °C | 34.8 → 36.1 °C |
| 60 Mbit/s | 75.00 Mbit/s | 34.9 → 36.4 °C | 34.8 → 35.9 °C |

At identical starting temperatures in the last pair, the higher-rate trial peaked 0.7 °C warmer on skin and 0.2 °C warmer on battery. The existing CameraX HDR recorder uses its profile bitrate. The controlled measurements support retaining it while the camera-to-encoder path is evaluated.

Both candidate APKs passed the on-device saved-file and five recording-controller action checks. Core, debug, Depth Lab and release unit tests produced 1,606 executions with zero failures, errors or skips. The Depth Lab saved-file check used a recording-only instrumentation package because the separate Samsung Log diagnostic depends on a debug-only activity. The handset's installed apps were restored after verification, and the November 22 reference APK, camera preferences and optical focus calibration were checked. The new candidates still require an unlocked live-camera run to establish preview timing, sustained camera temperature and autofocus behavior.

## December 1 unlocked S25 comparison

The direct encoder and camera-paced viewfinder reached Samsung's 16.665 ms preview p95 and completed five-minute recordings. Samsung still produced fewer long movie intervals and lower peak temperatures. The full-range regular candidate stopped early from a matched warm start. The shared control-list optimization reduced CPU time in both apps, while all camera graph and codec changes remained isolated to measurement builds.

Samsung and DiveControl recorded the same stationary scene at fixed display brightness, rear wide 1×, UHD60 HDR and microphone audio. The native controls showed HDR on, Log off and centre autofocus. DiveControl used automatic ISO, shutter and white balance with its cinematic exposure meter. Focus peaking, exposure aids and stabilization were off for this comparison. The Samsung control settings were subsequently restored to their original values, including the manual focus dial at 0.00.

| Five-minute attempt | Starting skin / battery °C | Peak skin / battery °C | Saved seconds | Saved intervals >25 ms | Preview p95 ms |
| --- | --- | --- | ---: | ---: | ---: |
| DiveControl, cold start, preceding candidate | 33.2 / 32.3 | 44.1 / 43.6 | 299.73 | 19 | 33.329 |
| Samsung Pro Video | 36.9 / 37.2 | 43.3 / 43.2 | 300.56 | 2 | 16.665 |
| DiveControl, installed original from a matched warm start | 36.8 / 37.2 | 45.0 / 44.7 | 234.50 | 67 | 33.329 |
| DiveControl, revised quick controls and full-range recorder | 36.8 / 37.2 | 44.8 / 44.7 | 178.96 | 52 | 33.330 |
| Depth Lab, revised quick controls | 36.8 / 37.1 | 45.0 / 44.7 | 270.91 | 160 | 33.330 |
| DiveControl, preview submitted on camera frame arrival | 36.8 / 37.2 | 45.0 / 44.6 | 235.06 | 108 | 16.665 |
| DiveControl, frame-arrival preview and direct HDR encoder | 36.8 / 37.1 | 44.3 / 44.1 | 299.92 | 84 | 16.665 |
| Same direct graph, repeated with unchanged encoder input | 36.7 / 37.1 | 45.4 / 44.9 | 299.88 | 171 | 16.665 |
| Direct graph with verified 60 fps HEVC input and real-time priority | 36.8 / 37.2 | 45.2 / 44.7 | 299.90 | 183 | 16.665 |

For the warm Depth Lab run, skin and battery started within 0.1 °C of Samsung. The benchmark ended the run at the 45.0 °C skin cutoff. Samsung recorded 18,039 frames at 119.91 Mbit/s in Main 10 HLG. The cold DiveControl recording contained 17,958 frames at 60.06 Mbit/s in Main 10 HLG. Both had zero duplicate presentation timestamps. The preview figures use presentation times from the viewfinder surface, excluding the first three and final two seconds. The video gap counts cover every indexed frame. A separate laptop decode verified five distributed frames from each recording.

Android reported continuous-video autofocus in both apps. During short recording windows, the median consecutive sensor interval was 16.6554 ms for Samsung and 16.6725 ms for the cold DiveControl run. Samsung's camera ID 56 reported Pro Video shooting mode 35. DiveControl's public camera ID 0 reported shooting mode 1 with physical rear-wide camera 5. The traces expose those settings. Samsung’s internal power allocation remains unmeasured.

The frame-arrival experiment submitted each distinct camera image directly to the existing preview renderer when its exposure aids and peaking were off. This bypassed the additional display-clock callback and the alternate-frame warm-preview schedule. SurfaceFlinger measured 59.55 fresh frames/s and a 16.665 ms p95 interval across the recording. There were 107 preview intervals over 25 ms in that window. The movie retained full-range 3840 × 2160 Main 10 HLG and stereo 48 kHz AAC. The test reached its cutoff 35.85 seconds sooner than the warm Depth Lab run.

The shared camera catalog now reuses the horizontal control list across metering and cursor updates. On this S25, the median CPU time per lookup fell from 102.06 to 1.56 µs in DiveControl and from 74.01 to 1.35 µs in Depth Lab. Median elapsed time fell from 103.73 to 1.57 µs and from 74.48 to 1.35 µs respectively. Each measurement used five timed blocks after warm-up, with 2,500 lookups per block. The complete ordered control descriptions matched the installed originals in 756 cases per package. A regression test exercises the video shutter choices across frame-rate changes. All 1,607 unit-test executions passed across core, debug, Depth Lab and release.

Two 90-second direct-encoder runs examined Samsung's advertised request keys. The reference recorded 17 long movie intervals and peaked at 42.6 / 42.2 °C skin / battery. With Pro Video and frame-rate hints requested where exposed, the second run had 13 intervals and peaked at 42.7 / 42.2 °C. Camera 0 still returned shooting mode 1. This short pair did not establish a change in firmware mode or a reproducible reduction in gaps.

The five-minute combined run used the second configuration with the frame-arrival preview. All 17,905 saved timestamps were distinct. The movie averaged 59.70 fps. Its longest interval was 33.345 ms. The viewfinder presented 59.69 fresh frames/s, with 96 intervals over 25 ms. Samsung had one such viewfinder interval. Both movies had 10-bit HLG and the direct encoder produced limited-range video. Those properties and decoded image samples verify the intended signal format. A stationary auto-exposed scene cannot establish equal highlight and shadow detail across the full-range and limited-range pipelines.

In a 12.7 s sample of the combined run, CameraX worker threads used about 29% of one CPU core, the app main thread 18%, the preview renderer 8%, and the codec loop 5%. The GPU utilization counter read 7% in all twelve samples. On the original app it read 41–42% in the corresponding recording window, and the additional CameraX GL thread alone used about 9% of one core. These are utilization measurements. The handset exposed no independent energy readings for the sensor, image processor or encoder in the recorded evidence. Both applications used the Qualcomm `c2.qti.hevc.encoder`. Android's media metrics showed an explicit 60 fps operating rate and real-time priority for Samsung.

At three minutes of recording, skin / battery temperatures were 44.1 / 43.7 °C on the original app, 43.0 / 42.6 °C on the combined path, and 42.6 / 42.2 °C on Samsung. The original file had 14 long video intervals within those first three minutes. The combined path had 38. The time-matched comparison shows a saving in heat alongside an early movie-cadence regression against the original, even though the combined preview presented more distinct images.

The combined build also changed preview aspect ratio, frame scheduling and requested camera hints. The measured utilization difference covers that complete graph. The separate CameraX GL thread identifies work introduced by the HDR copy. Its individual thermal contribution cannot be isolated from this pair.

The revised full-range regular build finalized its 178.96 s recording before the benchmark requested a stop. The first sample with recording off read 44.8 °C skin, 44.5 °C battery and moderate Android thermal status. The harness continued for another 48 inactive recording samples within the active test phase. The camera process logged successful encoder finalization and publication. The app's thermal policy can stop recording at severe OS status or a ten-second thermal headroom forecast of 1.0. That forecast was not retained for this run, so the exact trigger remains unconfirmed. On the original, Lab and full-range frame-arrival runs, recording was already off when the benchmark sampled the 45 °C cutoff and severe status. The combined direct run remained active until the scheduled stop.

The DiveControl harness applied the HDR preset after launching the activity. The original, revised regular, Lab and combined runs each opened an initial SDR preview and then bound HDR. The revised regular run reported one recovered surface-combination warning on the initial SDR graph. Its HDR graph completed binding in 31 ms and reported zero runtime camera failures. At the first active recording sample the original was at 38.2 / 37.5 °C, revised regular and Lab had also warmed during setup, the combined path was at 36.9 / 37.3 °C, and Samsung was at 36.7 / 37.4 °C. Matched temperatures at the start of the test include this application startup cost.

### Encoder input rate and saved-frame timing

The S25's CameraX `VideoEncoder` log for the direct build showed `frame-rate=30`, UHD Main 10, 60 Mbit/s and a one-second I-frame interval. The camera delivered roughly 60 images/s. This first encoder scheduling trial matched on a 60 fps encoder configuration, so neither proposed scheduling property reached MediaCodec. The repeated direct recording still saved 17,816 frames in 299.88 s and contained 171 gaps over 25 ms. Its preview p95 was 16.665 ms. Skin / battery peaked at 45.4 / 44.9 °C including finalization. The app recorded to the scheduled stop. The 30 ten-second headroom readings ranged from 0.83 to 0.99. The preceding direct run had 84 gaps, demonstrating substantial variation even with closely matched start temperatures.

In the CameraX 1.7.0 sources packaged for this build, `VideoCapture.resolveFrameRate()` falls back to 30 fps when the negotiated regular stream leaves its expected range unspecified. The encoder profile resolver uses the expected range to choose its nominal capture rate, encoding rate and default bitrate. The movie's presentation timestamps are measured from the actual frames delivered. The nominal rate provided to the hardware encoder and the observed saved cadence are independently reported here.

An additional 90-second comparison used the same direct test APK and changed only the existing Exposure Value control from `Auto` to `0.0`. Android confirmed software cinematic exposure with camera AE off for `Auto` and hardware AE on for `0.0`. Both runs had median sensor spacing of 16.6725 ms. Cinematic Auto recorded 13 long intervals and reached 42.7 / 42.2 °C. Hardware AE recorded 17 and reached 43.0 / 42.4 °C. The starts differed by 0.1 °C on battery. The change to hardware AE did not remove the gaps or show a thermal advantage in this comparison.

The next test moved the 60–60 fps request from the video use case to the public CameraX session builder. CameraX rejected the HDR session because its child streams had incompatible dynamic ranges. Both the original graph and its ordinary reduced-graph retry failed. The 18-second probe produced zero recording samples and zero movies. The production graph was restored after the test. All remaining recording comparisons retain the SDR viewfinder and 10-bit HLG encoder.

The final direct test configured the HEVC encoder for nominal 60 fps, a 60 fps operating rate and priority 0. CameraX logged all three values on the UHD HLG input. Android's completed codec record independently reported the same operating rate and priority as Samsung. The existing 60 Mbit/s target, capture timestamps, aspect ratio, cinematic exposure, continuous-video AF and live assist path were retained. MediaExtractor indexed 17,805 unique video samples in 299.90 s, at 60.00 Mbit/s, with 48 kHz stereo AAC. The longest interval was 33.345 ms and 183 exceeded 25 ms. The camera preview averaged 59.40 fresh frames/s with 16.665 ms p95 spacing. Skin / battery reached 43.4 / 43.0 °C at three minutes and 44.5 / 44.6 °C near the end of recording. Skin reached 45.2 °C and severe status in the post-recording samples. GPU utilization was 7–8% in the same 12-second observation window. The verified codec correction did not close either the movie-cadence or thermal gap to Samsung. None of the HDR graph or encoder experiments qualified for installation.

A separate 18-second capture confirmed the nominal-rate mismatch on the ordinary full-range regular build as well. Its HEVC configuration explicitly reported 30 fps, 3840 × 2160, Main 10 and 60 Mbit/s. The saved full-range file contained 1,075 uniquely timestamped frames over 17.94 s at 59.92 fps. This short probe checked the encoder configuration and saved content only.

### Final focus and installation checks

The S25 recorded four stationary rear-wide UHD60 clips per revised APK, in the sequence continuous autofocus, far dial endpoint, macro endpoint, continuous autofocus. The dedicated lens test used SDR. The separate HDR runs also reported continuous-video autofocus. Camera2 returned AF mode 3 before and after manual control and mode 0 at both manual positions. Both apps measured 1.103 D at dial 1.000 and 16.971 D at dial 0.000. Three saved images were decoded from each of the eight clips. This verifies the retained calibrated dial range and return to continuous autofocus. Moving-subject focus-pull appearance was outside the stationary test.

After validation, the S25 was returned to the original regular and Depth Lab APKs. Their installed SHA-256 digests matched the backups, and the November 22 reference APK digest remained `b83d69b206a6d412eb5ac2b186e5813dfbb77bec29705d3a118aef42188a3a6c`. Each app's camera preferences and optical calibration were verified. The phone's original automatic brightness, brightness setting of 117, 30-second display timeout and USB stay-awake setting were restored. The new results, encoder inputs, camera state and artifact hashes are in the [numeric evidence](S25_UHD60_SENSOR_TIMING_EVIDENCE.json).

## Locating the missing exposure intervals

A second trace followed each camera request through Android's camera service, its entry into Samsung's camera provider, and the return from the driver's request-submission call. Frame numbers linked these events to the sensor timestamps. Using the previous exposure time plus the measured ordinary 16.6725 ms period gives the expected time of the next exposure.

| UHD60 recording path | Ordinary intervals in the trace | Doubled intervals | How early the driver had accepted the affected request |
| --- | ---: | ---: | ---: |
| Direct encoder, physical rear-wide stream | 3,285 | 6 | 35.1–52.6 ms |
| Full-range CameraX renderer, logical rear-wide stream | 3,284 | 7 | 39.5–45.2 ms |

For all six direct-path gaps, the driver had also accepted one or two subsequent requests before the expected exposure. Each gap was 33.345 ms. A camera-only control then reproduced 9 gaps in 2,089 intervals with a single 3840 × 2160 HDR output. The test used a fixed 1 ms exposure, drained each frame immediately, and ran without a viewfinder, codec or movie writer. Android reported normal thermal status. A repeat produced 10 gaps in 2,091 intervals. Rearranging the public session's frame-rate and stream-use hints also left occasional doubled sensor intervals. This narrows the fault to camera delivery downstream of request submission. The available timestamps cannot distinguish missed sensor exposures from frames discarded inside the image-processing pipeline. [Per-frame and camera-only evidence](S25_UHD60_FRAME_ORIGIN_EVIDENCE.json)

Another camera-only series used the same repeating preview and recording targets in every run. The two control windows each had three doubled intervals. Registering an additional still-image surface produced five, applying a centered 16:9 sensor crop produced six, and submitting four identical requests as a repeating burst produced three. Each window covered 24 seconds after startup. The camera provider reported third-party video tuning with sensor mode 11. The public camera reported no recommended stream map for recording or 10-bit output. A separate full-range DiveControl capture requested the public video-record stream use case. Android reported stream use case zero on the actual HDR output and the saved clip still had five long intervals in 30 seconds.

## Checking full-range HDR pixels

Enabling the S25 hardware encoder's color-conversion option and requesting full range still produced a limited-range live UHD60 recording. Known limited-range P010 test bars passed through that encoder with identical decoded values with the switch on and off. The camera's advertised solid-color test mode produced black for several distinct requested colors, so it could establish only the black point on this firmware.

A separate UHD probe wrote known YUV values directly into the encoder's linear 10-bit P010 buffers. The decoded luma ramp went from 0 to 1023 across eight steps. Both chroma ramps reached their endpoints and neutral chroma was 512. The HEVC headers reported full range, BT.2020 primaries and HLG. The default GPU-renderable allocation failed at the encoder input queue. The accepted linear allocation used Android's infrequent CPU-read usage flag without mapping pixels on the CPU. [Decoded pixel values and bitstream headers](S25_UHD60_FRAME_ORIGIN_EVIDENCE.json)

The live recorder shader was also tested with known 10-bit images fed through an Android SurfaceTexture. For limited-range input it expanded luma codes 64–940 and chroma codes 64–960. For full-range input it passed the samples through. In both cases the saved UHD HEVC chart reached 0 and 1023. The intermediate bars were within one code of the ideal rounded eight-step ramp. Android reported full range for both encoder outputs. These chart tests check the conversion and 10-bit precision. They do not measure the phone camera's optical dynamic range.

Inspecting the saved live frames exposed an upside-down image in the first prototype. The correction inverts the destination's vertical coordinate while preserving CameraX's source crop and rotation transform. The repeated tests placed the luma ramp in the top half and the chroma ramps in the bottom half for both input ranges, matching the original test image. Simply selecting the native 10-bit YUV EGL window configuration failed to produce an encoded movie with either the default window colorspace or an explicit HLG window colorspace.

The new recorder still samples each camera image once to expand the range and apply the output transform. It renders straight into the 10-bit YUV allocation that the encoder consumes. This removes the intermediate UHD RGB image. In the regular app the GPU busy counter fell from 41–45% over a 12-second reference window to 31–32% over a 12-second candidate window. The windows began 13 and 105 seconds into recording, respectively. The reference saved 16.24 long movie intervals per minute and the candidate saved 16.21. The phone's Qualcomm HEVC decoder successfully decoded five sampled intra pictures per recording from the full-range reference, the initial live prototype and both corrected builds. Android's metadata thumbnail API returned no bitmap on the reference and experimental paths. [Camera-only reproducer, shader test and experimental patch](S25_UHD60_FRAME_ORIGIN_PROBES.zip)

## Full-range recorder qualification on the S25

All captures used the rear 1× camera, Pro Video, 3840 × 2160, 60 fps, HDR, automatic exposure and focus, stereo audio and display brightness 192/255. The first set measured the existing full-range recording path in both current-source apps and native Samsung. The battery subsequently settled at a warmer idle temperature while USB was connected. The second set measured both corrected builds and repeated Samsung from that starting range. Each peak is the maximum actually sampled. Both Samsung runs included six post-recording samples. All four DiveControl runs reached the test cutoff and their logs end in the active sampling phase. Compare temperatures at equal elapsed times. The guard column records whether the five-minute test reached its thermal cutoff. Video gaps are counts over the complete saved file. Preview figures come from the viewfinder's displayed frames. [Experiment inventory and next comparison](S25_UHD60_EXPERIMENT_REVIEW.md)

| Build | Skin / battery start °C | Saved seconds | Movie gaps >25 ms | Preview p95 ms | Peak skin / battery °C | Thermal cutoff |
| --- | --- | ---: | ---: | ---: | --- | --- |
| Samsung, first reference | 36.7 / 37.2 | 300.69 | 0 | 16.665 | 44.4 / 44.5 | No |
| DiveControl, current-source reference | 36.8 / 37.2 | 229.09 | 62 | 33.330 | 45.0 / 44.8 | Yes |
| Depth Lab, current-source reference | 36.8 / 37.2 | 219.07 | 64 | 33.330 | 45.0 / 44.8 | Yes |
| DiveControl, corrected YUV recorder | 37.5 / 38.0 | 159.12 | 43 | 16.665 | 45.3 / 44.8 | Yes |
| Depth Lab, corrected YUV recorder | 37.4 / 38.0 | 168.97 | 46 | 16.665 | 45.0 / 44.8 | Yes |
| Samsung, warm repeat | 37.4 / 38.0 | 223.78 | 5 | 16.665 | 45.2 / 45.2 | Yes |

In Depth Lab the comparable 12-second GPU windows began 15.2 and 15.4 seconds into recording. The reference read 41–44% busy and the corrected build read 30–32%. The new regular and Lab viewfinders still had 47 and 48 presentation gaps above 25 ms. Lower GPU utilization and a smoother viewfinder did not eliminate the upstream movie gaps or prevent the thermal cutoffs. The phone did not expose separate energy measurements for the camera sensor, image processor, memory and video encoder.

The 25 Pro Video settings, options and support states matched the reference in both corrected builds. The two saved movies retained Main 10 HEVC, full range in the track and sequence header, BT.2020 HLG, 60 Mbit/s and 48 kHz stereo AAC. The S25 performed the sequence continuous-video AF, far dial endpoint, macro endpoint, continuous-video AF while recording four additional full-range HDR clips in each build. The two manual endpoints read 1.103 and 16.971 diopters. The lens returned to continuous-video AF in both. All 981 frames in those eight short clips decoded on the laptop. These stationary checks cover the mode handoff and macro range. They do not establish moving-subject pull quality. Core, regular, Depth Lab and release tests recorded 1,607 executions with zero failures. [Frame timings, thermal samples, focus readbacks and pixel checks](S25_UHD60_FRAME_ORIGIN_EVIDENCE.json)

At the same two-minute recording mark in the warm set, skin / battery measured 44.0 / 43.7 °C for DiveControl, 44.0 / 43.6 °C for Depth Lab and 43.4 / 43.3 °C for Samsung. All three started between 37.4 and 37.5 °C skin and at 38.0 °C battery. Samsung saved its native limited-range HLG at roughly twice DiveControl’s full-range recording bitrate. Each test kept the app’s own encoder quality settings.

The Samsung warm repeat saved 13427 video frames at 119.92 Mbit/s and showed 2 displayed intervals over 25 ms in the sampled preview window. After the comparisons, the handset verified the original DiveControl, Depth Lab and November 22 package hashes, both camera preference files, both optical calibration files, the original Samsung Pro Video preset and the original Android display settings. The experimental renderer remains isolated from the installed apps.
