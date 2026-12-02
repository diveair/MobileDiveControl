# Galaxy S25 UHD60 thermal follow-up

Samsung remained cooler on this S25. The two installed Pro Video controls warmed the skin by 5.0–5.1 °C and the battery by 3.8–3.9 °C. Samsung warmed them by 4.5 °C and 3.4 °C. The live shader experiment produced no consistent thermal improvement. The experiments that reduced battery warming also slowed delivery of recorded or returning preview frames. The regular and Depth Lab APKs on the phone match their pre-test SHA-256 digests. The original display settings were restored.

Rear wide lens at 1×, stationary scene, 3840 × 2160 at the selected 60 fps with audio. Brightness was fixed at 192/255. Each live run recorded for 90 seconds after preview preparation. Skin and battery columns give the initial reading and maximum including the post-record tail. The S25 sensors report in 0.1 °C steps.

| Test | Skin °C | Battery °C | Process CPU, % of one core | Preview p95 ms | Saved fps |
|---|---:|---:|---:|---:|---:|
| Pro Video control A1 | 37.9 → 42.9 | 38.6 → 42.4 | 92.8 | 33.33 | 59.85 |
| Pro Video, peaking disabled for diagnosis | 38.0 → 43.0 | 38.8 → 42.5 | 93.8 | 33.33 | 59.88 |
| Pro Video GPU experiment B1 | 38.0 → 43.2 | 38.9 → 42.5 | 92.1 | 33.33 | 59.85 |
| Pro Video GPU experiment B2 | 38.0 → 43.1 | 38.8 → 42.8 | 91.4 | 33.33 | 59.84 |
| Pro Video control A2 | 38.0 → 43.1 | 38.8 → 42.7 | 91.6 | 33.33 | 59.86 |
| Video control | 38.0 → 43.3 | 38.8 → 42.8 | 87.2 | 33.33 | 59.85 |
| Video direct TextureView experiment | 38.0 → 43.3 | 38.9 → 42.9 | 98.9 | 33.57 | 59.65 |
| Video direct hardware surface | 38.0 → 43.3 | 38.9 → 42.5 | 85.4 | 16.67 | 59.43 |
| Paused full-screen review control | 38.0 → 43.0 | 38.9 → 42.6 | 77.5 | — | 59.67 |
| Paused full-screen review experiment | 38.0 → 42.8 | 38.9 → 42.5 | 76.2 | — | 59.91 |
| Paused review with immediate camera-buffer wake, eight returns | 38.0 → 42.6 | 38.8 → 42.2 | 74.2 | — | 59.82 |
| Installed build, eight returns | 38.0 → 43.0 | 38.8 → 42.8 | 77.2 | — | 59.67 |
| Samsung Pro Video | 38.0 → 42.5 | 38.9 → 42.3 | — | 16.67 | 59.32 |

Samsung’s 90-second capture saved 3840 × 2160 hvc1 video. Its display presented 59.22 frames/s. DiveControl’s comparable Pro Video controls used hardware AVC with AAC audio. Skin and battery sensors measure the whole phone. These runs do not isolate power consumed by the sensor, ISP, encoder or display individually.


The shader runs reversed the order of two exact edge tests, allowing flat pixels to skip eight fine-scale texture reads. Both APKs matched all 32 peaking and exposure chart hashes. In the A–B–B–A sequence the average skin rise was 5.05 °C for the installed code and 5.15 °C for the experiment. Average battery rise was 3.85 °C and 3.80 °C respectively. The differences do not establish a heat reduction.

The ordinary Video experiments passed the camera image directly to a TextureView or a dedicated hardware surface when the mode offered no shader controls. SurfaceFlinger presentation intervals measure the dedicated surfaces. Camera-image update callbacks measure the direct TextureView. These are adjacent parts of the display path. The control display trace has one 12.36-second gap between timestamp batches, while the independent in-app counter advanced in every active sample and counted 2,698 frames in 89.9 seconds. The table reports the interval percentile.

In the installed Pro Video control, Android reported a 1440 × 1080 preview stream and a separate 3840 × 2160 encoder stream. Disabling peaking for one diagnostic capture left the skin rise at 5.0 °C. The tested peaking optimization preserved the effect but produced no repeatable whole-phone heat benefit.

The settings snapshots matched in each of the six experiment/control pairs. They cover selected values and available options for 25 controls in Pro Video and 16 in ordinary Video. All twelve DiveControl runs saved 3840 × 2160 AVC with AAC, completed without a camera error or thermal stop and had zero duplicate frame timestamps. Frame spacing in saved footage still differed by rendering path.

## Paused recording review

Paused full-screen review control produced 1688 camera preview frames beneath the opaque player over 56.2 seconds. During the middle playback window, process CPU was 69.4% of one core, skin temperature changed +1.4 °C, and battery temperature changed +1.6 °C. The renderer reported its next new camera frame 21 ms after the command to close review. The playback texture advanced and had a green-channel range of 246 out of 255.

Paused full-screen review experiment produced 0 camera preview frames beneath the opaque player over 56.2 seconds. During the middle playback window, process CPU was 66.0% of one core, skin temperature changed +1.2 °C, and battery temperature changed +1.4 °C. The renderer reported its next new camera frame 135 ms after the command to close review. The playback texture advanced and had a green-channel range of 249 out of 255.

Paused review with immediate camera-buffer wake, eight returns produced 0 camera preview frames beneath the opaque player over 56.2 seconds. During the middle playback window, process CPU was 68.6% of one core, skin temperature changed +1.2 °C, and battery temperature changed +1.5 °C. The renderer reported its next new camera frame 141 ms after the command to close review. The playback texture advanced and had a green-channel range of 255 out of 255.

Installed build, eight returns produced 1689 camera preview frames beneath the opaque player over 56.3 seconds. During the middle playback window, process CPU was 71.0% of one core, skin temperature changed +1.4 °C, and battery temperature changed +1.5 °C. The renderer reported its next new camera frame 21 ms after the command to close review. The playback texture advanced and had a green-channel range of 252 out of 255.

In ordinary Video, the direct camera SurfaceView delivered 59.25 displayed fps at a 16.67 ms p95 interval. The compositor reported CLIENT for that rotated surface. Skin temperature peaked at 43.3 °C in both runs. The encoded movie had 49 intervals above 25 ms, compared with 12 in the control. The direct TextureView also increased p99 preview spacing and app CPU usage.

Installed build, eight returns returned fresh frames in [21, 16, 2, 17, 27, 25, 25, 2] ms in order. Reported camera-image ages at the second UI refresh for the seven shorter cycles were [122, 140, 124, 128, 123, 118, 107] ms.

Paused review with immediate camera-buffer wake, eight returns returned fresh frames in [141, 130, 107, 116, 97, 104, 112, 112] ms in order. Reported camera-image ages at the second UI refresh for the seven shorter cycles were [1017, 1040, 1024, 1041, 106, 1041, 1033] ms.

After eight review-close commands, median time to a fresh camera frame was 19 ms in the installed build and 112 ms with the immediate-wake experiment. At the second UI refresh, six of seven short experimental returns still had a camera image over one second old. The installed build had a recent camera image in every return (107–140 ms old).

The external display sampler changed its selected layer while the first optimized viewfinder was covered, so it could not provide a single continuous layer trace for that trial. The hidden-frame counts, return timing, temperatures, decoded playback and resumed clip measurements came from the independent on-device recorder fixture.

## Focus

The legacy and current focus policies produced the same decisions for 200,000 inputs. Reanalysis of the archived rear 1× hardware focus traces counted direction reversals after the first continuous-AF result, using a 0.25-diopter threshold to exclude small fluctuations. One run per physical starting plane supports a comparison of those pulls. It cannot establish a general tracking rate for moving subjects.

| Mode and starting plane | Legacy direction reversals | Current direction reversals | Legacy last 4 s spread, D | Current last 4 s spread, D |
|---|---:|---:|---:|---:|
| Photo from 8 D | 0 | 1 | 0.000 | 0.000 |
| Photo from 2 D | 1 | 0 | 0.000 | 0.000 |
| Pro from 8 D | 3 | 1 | 0.000 | 0.098 |
| Pro from 2 D | 2 | 0 | 7.396 | 0.000 |

The installed focus score calculation already reduced measured YUV processing from 115.3 to 53.7 µs per sample and RGBA processing from 290.8 to 143.5 µs. Its measured contribution during a held focus plane is small relative to the whole recording workload. The November 22 near endpoint on the rear wide lens remains 16.971 diopters.

[Prior lens measurements and test definitions](S25_AUTOFOCUS_COMPARISON.md) · [Previous Samsung comparison](S25_UHD60_PREVIEW.md) · [Thermal samples, saved-file measurements and display timings](S25_UHD60_HEAT_FOLLOWUP_EVIDENCE.zip)
