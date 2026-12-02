# Galaxy S25 preview from launch to display

The largest measured difference starts before recording. With rear Pro Video set to UHD60 and matched brightness, DiveControl received 59.2 preview buffers per second. Its encoder surface received zero buffers. The archived 90-second viewfinder runs recorded a skin temperature rise of 3.1 °C in DiveControl and 2.0 °C in Samsung Camera, and battery rises of 1.6 °C and 0.8 °C respectively. These are measurements of the earlier S25 builds. [Matched S25 traces and conditions](S25_SHUTTER_AND_BATTERY_FOLLOWUP.md)

| Stage | DiveControl | Samsung Camera 17.0.00.43 on the same S25 |
|---|---|---|
| Launch and show the camera | `MainActivity.onCreate` sets Compose content. `DiveControlScreen` selects `CameraShellScreen`, which hosts `StateDrivenCameraPreview`. | Manifest entry `com.sec.android.app.camera.Camera` has `onCreate`, `onStart` and `onResume` in the installed APK. |
| Open the lens | `CameraRuntimeController.attach` and `bindCamera` select a CameraX camera and use cases. Android reported logical camera 0 in the idle UHD60 trace. | `CamDeviceManager.b` calls `CameraManager.openCamera`. Android reported logical camera 56 during the matched Samsung run. |
| Create the session | `ProcessCameraProvider.bindToLifecycle` binds preview and the selected capture use cases. The observed graph had a 1440 × 1080 preview and a separate 3840 × 2160 recording surface. The initial combination with analysis was rejected and the reduced graph succeeded. | `CamDeviceImpl.X` calls `CameraDevice.createCaptureSession`. The system dump omitted its surface list. |
| Start repeating requests | CameraX starts the repeating request. The normal UHD60 path requests the chosen frame rate while the viewfinder is open. Focus, exposure and white balance continue to receive capture results. | App callers invoke `MakerInterface.startPreviewRepeating`. `PhotoMakerBase` and `VideoMakerBase` call the camera device abstraction. `CamDeviceImpl.y0`, identified by its preview log string, calls `CameraCaptureSession.setRepeatingBurst`. |
| Present preview frames | On the effected graph, the input surface callback calls `FocusPeakingSurfaceProcessor.draw`. It latches the camera buffer, applies the live transform, focus and exposure assists, and submits to the PreviewView output. In the archived trace the warm-preview gate latched each buffer and skipped draws less than 63 ms apart. The current display path targets 30 fps when warm. | The available trace identifies the camera process and device. It contains no final per-frame display timestamps, private shader timings or ISP power measurements. |

The recorded warm DiveControl presentation windows had a median of 14.88 fps. A steady 60 fps source passed through the 63 ms gate naturally presents roughly every fourth frame. That explains the visible loss of smoothness on this path. It also explains how a hot phone can have a choppy viewfinder while the camera keeps producing buffers at nearly 60 fps. The matched trace does not reveal Samsung's idle frame rate.

## Changes and measured effects

| Change | Measurement | Coverage |
|---|---|---|
| Reuse the sampler, pixel step and vertex attribute setup across draws in the single-output GL path | Six GL calls moved from each draw to input setup. Desktop WebGL submission for 2,000 equivalent draws went from 1.95 ms to 1.00 ms. | 96 software-rendered comparisons across frame sizes, rotations, peaking and exposure assists matched across 1,179,648 RGBA bytes. The Android GPU and display still need a new trace. |
| Resolve default camera settings without a repeated scan of the options | Median desktop JVM CPU time per lookup fell from 31.35 ns to 18.81 ns with the same checksum across 178 control reads. | Timing used three alternating batches per binary. The Windows CPU clock quantizes these results. This isolates lookup cost. |
| Reuse the lens's advertised JPEG sizes and applied aspect | A video-only bind skips still-size selection. Photo state updates with the same aspect and layout skip another crop request. | Tests cover Galaxy crop rounding, exact and missing sizes, invalid ratios, and changing source dimensions. |

The desktop measurements above isolate repeated application work. Later S25 measurements cover the updated viewfinder, saved UHD60 footage and autofocus. [On-device preview and heat results](S25_AUTOFOCUS_COMPARISON.md)

The archived temperature data in this report precede those tests. They cannot establish how many degrees it saves, moving-subject AF performance, or that DiveControl now runs cooler than Samsung. Changing sensor cadence while idle would require measuring the first captured frames and AF tracking during the transition to the requested recording rate.

The Samsung call sites were inspected in the four DEX files from the handset's camera APK, SHA-256 `9da9c81f1149fef8aa12000e3e2d8b38e1fb7d3a022edf7f0fceb040868c2d03`. The table identifies direct bytecode calls and runtime observations separately. [Existing S25 measurements](S25_SAMSUNG_CAMERA_COMPARISON.md) · [Feature regression checklist](../FEATURE_REGRESSION_CHECKLIST.md)
