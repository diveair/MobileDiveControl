package com.mobiledivecontrol.core

import java.time.Duration
import com.mobiledivecontrol.core.HousingSealTransitions.Banner

class ControlReducer(
    private val safetyStateMachine: SafetyStateMachine = SafetyStateMachine(),
    /** Injectable for tests; the AF rail gate needs wall-clock gaps between inputs. */
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class ManualFocusPreparation(
        val state: AppState,
        val effects: List<PlatformEffect> = emptyList(),
    )

    fun applyRouteDecision(state: AppState, decision: RouteDecision, repeatCount: Int = 0): Reduction {
        var currentState = state
        val effects = mutableListOf<PlatformEffect>()
        val notes = mutableListOf<String>()

        if (decision.modeOverride != null && decision.modeOverride != currentState.mode) {
            currentState = currentState.copy(mode = decision.modeOverride)
        }

        if (decision.note != null) {
            currentState = currentState.copy(lastWarning = decision.note)
            notes += decision.note
        }
        if (decision.clearWarning) currentState = currentState.copy(lastWarning = null)

        for (command in decision.commands) {
            val reduction = reduce(currentState, command, repeatCount)
            currentState = reduction.state
            effects += reduction.effects
            notes += reduction.notes
        }

        return Reduction(
            state = currentState,
            effects = effects,
            notes = notes,
        )
    }

    fun reduce(state: AppState, command: ControlCommand, repeatCount: Int = 0): Reduction = when (command) {
        is CameraCommand -> reduceCamera(state, command, repeatCount)
        is PhoneControlCommand -> reducePhoneControl(state, command)
        is SafetyCommand -> reduceSafety(state, command)
        is HousingCommand -> reduceHousing(state, command)
        is SystemCommand -> reduceSystem(state, command)
        is DiagnosticsCommand -> reduceDiagnostics(state, command)
        is DiveSettingsCommand -> reduceDiveSettings(state, command)
        is GalleryCommand -> reduceGalleryGrid(state, command)
    }

    private fun AppState.enterHousingStandby(): AppState = copy(
        mode = AppMode.CameraLive,
        camera = camera.copy(focusedZone = CameraUiZone.LiveView, settingsEditing = false),
        housingStandby = true,
        shutOffPrompt = if (housing.connected) ShutOffPrompt.AwaitingPress else null,
    )

    fun updateBleState(
        state: AppState,
        newState: BleConnectionState,
        reconnectAttempt: Int = 0,
        reconnectDelay: Duration? = null,
        atMonotonicMs: Long = pressureMonotonicMs(),
    ): Reduction {
        val connected = newState == BleConnectionState.Ready || newState == BleConnectionState.Degraded
        val inputEnabled = newState == BleConnectionState.Ready || newState == BleConnectionState.Degraded

        val staysAsleep = state.housingStandby && !(newState == BleConnectionState.Ready &&
            (!state.housing.connected || state.safety.vacuumReleaseDisconnectObserved))
        var nextState = state.copy(
            bleConnectionState = newState,
            housingStandby = staysAsleep,
            shutOffPrompt = if (staysAsleep && connected) state.shutOffPrompt else null,
            housing = state.housing.copy(
                connected = connected,
                connectedAtMs = if (connected) state.housing.connectedAtMs ?: atMonotonicMs else null,
                inputEnabled = inputEnabled,
            ),
        )

        val effects = mutableListOf<PlatformEffect>()
        val notes = mutableListOf<String>()

        if (state.housing.connected && !connected) {
            nextState = nextState.copy(safety = safetyAfterTelemetryGap(state))
        }

        if (state.safety.vacuumReleasedPrompt) {
            if (state.housing.connected && !connected) {
                nextState = nextState.copy(safety = nextState.safety.copy(vacuumReleaseDisconnectObserved = true, coverOpen = null,
                    vacuumReleaseChoice = VacuumReleaseChoice.ShutDown))
            } else if (newState == BleConnectionState.Ready && (state.safety.vacuumReleaseDisconnectObserved ||
                    (state.housingStandby && !nextState.housingStandby))) {
                nextState = nextState.copy(safety = nextState.safety.copy(
                    vacuumReleasedPrompt = false, vacuumReleaseDisconnectObserved = false,
                    sealMonitor = nextState.safety.sealMonitor.copy(confirmedRelease = false),
                    vacuumReleaseChoice = VacuumReleaseChoice.ShutDown,
                    checkDismissed = false, sealState = SealState.Unknown))
            }
        }

        when (newState) {
            BleConnectionState.Reconnecting -> {
                val note = "HOUSING DISCONNECTED"
                nextState = nextState.copy(lastWarning = note)
                notes += note
                if (reconnectDelay != null) {
                    effects += PlatformEffect.ScheduleReconnect(
                        attempt = reconnectAttempt,
                        delay = reconnectDelay,
                    )
                }
            }
            BleConnectionState.Failed -> {
                val note = "Housing connection failed."
                nextState = nextState.copy(lastWarning = note)
                notes += note
            }
            BleConnectionState.Ready -> {
                nextState = nextState.copy(lastWarning = null)
            }
            else -> Unit
        }

        return Reduction(
            state = nextState,
            effects = effects,
            notes = notes,
        )
    }

    /** A surface hold must be matched to fresh pressure before its earned confidence can resume. */
    internal fun safetyAfterTelemetryGap(state: AppState): SafetyState {
        val seal = state.safety
        if ((!state.diveProfile.atSurface && !state.diveProfile.surfaceConfirmedBeforeLoss &&
                seal.sealMonitor.location != HousingSealTransitions.Location.Surface) ||
            seal.sealState !in setOf(SealState.Passed, SealState.LeakMonitoring)) return seal
        return seal.copy(sealState = SealState.Unknown, coverOpen = null,
            verifiedVacuumKpa = seal.barometricPressureKpa.takeIf { seal.sealConfidence >= SealConfidence.Provisional },
            verifiedVacuumConfidence = seal.sealConfidence,
            verifiedVacuumStartedAtEpochMs = seal.leakMonitoringStartedAtEpochMs,
            verifiedVacuumRecordedAtEpochMs = state.barometricPressureTelemetry?.receivedAtEpochMs ?: nowMs(),
            baselinePressureKpa = null, stabilizationSamples = emptyList(),
            pendingOutlierKpa = null, pendingAdoptionKpa = null,
            leakMonitoringStartedAtEpochMs = null, leakMonitoringElapsedMs = 0,
            capCloseReminder = false, adoptedHold = false, warning = null)
    }

    fun updatePermission(state: AppState, permission: PermissionKind, granted: Boolean): Reduction {
        val wasGranted = when (permission) {
            PermissionKind.Bluetooth -> state.permissions.bluetooth
            PermissionKind.Camera -> state.permissions.camera
            PermissionKind.Microphone -> state.permissions.microphone
            PermissionKind.Overlay -> state.permissions.overlay
            PermissionKind.Accessibility -> state.permissions.accessibility
            PermissionKind.ForegroundService -> state.permissions.foregroundService
            PermissionKind.Notifications -> state.permissions.notifications
        }
        var nextState = state.copy(
            permissions = state.permissions.with(permission, granted),
        )

        val effects = mutableListOf<PlatformEffect>()
        val notes = mutableListOf<String>()

        when (permission) {
            PermissionKind.Accessibility -> {
                // During a clean install Compose observes the native permission state before the
                // accessibility service has bound. That initial false is still onboarding, not a
                // revocation, and must not replace the default camera screen with Diagnostics.
                if (wasGranted && !granted) {
                    val note = "Accessibility Permission: Disabled"
                    nextState = nextState.copy(
                        mode = fallbackMode(nextState),
                        lastWarning = note,
                    )
                    notes += note
                    effects += PlatformEffect.EmitAlert(AlertPriority.High, note)
                }
            }
            PermissionKind.Overlay -> {
                if (!granted && nextState.mode == AppMode.PhoneCursor) {
                    val note = "Overlay Permission: Disabled"
                    nextState = if (nextState.permissions.accessibility && nextState.phoneControl.smartTargetAvailable) {
                        nextState.copy(
                            mode = AppMode.PhoneTarget,
                            lastWarning = "$note. Smart Target fallback enabled.",
                        )
                    } else {
                        nextState.copy(
                            mode = fallbackMode(nextState),
                            lastWarning = note,
                        )
                    }
                    notes += nextState.lastWarning.orEmpty()
                    effects += PlatformEffect.EmitAlert(AlertPriority.High, note)
                }
            }
            PermissionKind.Camera -> {
                // A first-run permission request reports false before the user has answered. That
                // is not a revocation and must not strand a fresh install on Diagnostics. Only a
                // genuine true -> false transition leaves the camera for the safe state screen.
                if (wasGranted && !granted && nextState.mode in setOf(AppMode.CameraLive, AppMode.CameraAdjust)) {
                    val note = "Camera Permission: Disabled"
                    nextState = nextState.copy(
                        mode = AppMode.Diagnostics,
                        lastWarning = note,
                    )
                    notes += note
                    effects += PlatformEffect.EmitAlert(AlertPriority.High, note)
                }
            }
            else -> Unit
        }

        return Reduction(
            state = nextState,
            effects = effects,
            notes = notes,
        )
    }

    fun updateBatteryLevel(state: AppState, level: Int): Reduction {
        return Reduction(
            state = state.copy(
                housing = state.housing.copy(batteryPercent = level),
            ),
        )
    }

    /**
     * Phone battery, clamped to 0..100.
     *
     * Null in [AppState.phoneBatteryPercent] means "not read yet" and must render as unknown;
     * clamping here keeps an out-of-range platform reading from ever looking like a flat
     * battery, which is the one reading a diver would act on.
     */
    fun primeVerifiedVacuum(
        state: AppState,
        kpa: Double,
        confidence: SealConfidence,
        startedAtEpochMs: Long?,
        recordedAtEpochMs: Long?,
    ): Reduction {
        val memory = state.safety.sealMonitor
        val saved = memory.snapshot
        val matchesVerifiedHold = saved != null && saved.observation.vacuum == HousingSealTransitions.Vacuum.Stable &&
            confidence >= SealConfidence.ManufacturerMinimum &&
            kotlin.math.abs(saved.ambientKpa - saved.magnitudeKpa - kpa) <= SealMonitoring.limits.rebootMatchToleranceKpa
        return Reduction(
            state = state.copy(
                safety = state.safety.copy(
                    verifiedVacuumKpa = kpa,
                    sealMonitor = if (matchesVerifiedHold) memory.copy(snapshot = saved?.copy(verifiedHold = true)) else memory,
                    verifiedVacuumConfidence = confidence,
                    verifiedVacuumStartedAtEpochMs = startedAtEpochMs,
                    verifiedVacuumRecordedAtEpochMs = recordedAtEpochMs,
                ),
            ),
        )
    }

    fun updatePhoneBattery(state: AppState, percent: Int): Reduction {
        return Reduction(
            state = state.copy(phoneBatteryPercent = percent.coerceIn(0, 100)),
        )
    }

    /**
     * Merges the live AE/AWB readings into state. Platform telemetry on the same footing as
     * [updatePhoneBattery]: it never changes a mode, never emits an effect, and arrives outside
     * the housing-input critical path. The HUD prints these beside the automatic modes the way
     * the native chips do. Ring controls deliberately traverse their literal neighbours instead
     * of jumping to these readings when they leave Auto.
     */
    fun updateMeteredExposure(state: AppState, metered: MeteredExposure): Reduction {
        return Reduction(
            state = state.copy(camera = state.camera.copy(meteredExposure = metered)),
        )
    }

    fun updateDeviceInfo(state: AppState, update: DeviceInfoUpdate): Reduction {
        val nextHousing = when (update) {
            is DeviceInfoUpdate.ManufacturerName -> state.housing.copy(manufacturerName = update.value)
            is DeviceInfoUpdate.ModelNumber -> state.housing.copy(modelNumber = update.value)
            is DeviceInfoUpdate.SerialNumber -> state.housing.copy(serialNumber = update.value)
            is DeviceInfoUpdate.FirmwareRevision -> state.housing.copy(firmwareVersion = update.value)
            is DeviceInfoUpdate.HardwareRevision -> state.housing.copy(hardwareVersion = update.value)
            is DeviceInfoUpdate.SoftwareRevision -> state.housing.copy(softwareVersion = update.value)
        }

        return Reduction(
            state = state.copy(housing = nextHousing),
        )
    }

    fun updateSensor(state: AppState, sensorUpdate: SensorUpdate): Reduction = when (sensorUpdate) {
        is SensorUpdate.CoverState -> mergeSafetyResult(
            state = state,
            result = safetyStateMachine.apply(
                state = state.safety,
                signal = SafetySignal.CoverStateChanged(sensorUpdate.open),
            ),
        )
        is SensorUpdate.BarometricPressure -> mergeSafetyResult(
            state = state,
            result = safetyStateMachine.apply(
                state = state.safety,
                signal = SafetySignal.BarometricPressureSample(sensorUpdate.kpa, nowMs()),
            ),
        )
        is SensorUpdate.WaterPressure -> Reduction(
            state = state.copy(
                safety = state.safety.copy(waterPressureKpa = sensorUpdate.kpa),
            ),
        )
        is SensorUpdate.WaterTemperature -> Reduction(
            state = state.copy(
                safety = state.safety.copy(waterTemperatureC = sensorUpdate.celsius),
            ),
        )
    }

    private fun reduceCamera(state: AppState, command: CameraCommand, repeatCount: Int = 0): Reduction = when (command) {
        // The housing shutter is never a silent no-op (legacy 0c03f39). Before the first probe the
        // controller queues the shot until the camera is ready; with no probed size it lets the
        // capture path choose one and reports any failure through its own error path.
        CameraCommand.CapturePhoto -> when {
            state.camera.panoramaReviewAvailable -> Reduction(state = state)
            !state.permissions.camera -> warning(state, "Camera Permission: Disabled")
            else -> Reduction(
                state = state.copy(camera = state.camera.copy(captureCounter = state.camera.captureCounter + 1)),
                effects = listOf(PlatformEffect.ExecuteCamera(command)),
            )
        }
        CameraCommand.PanoramaReviewReady -> Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    panoramaReviewAvailable = true,
                    panoramaReviewInputArmed = false,
                    panoramaReviewAction = PanoramaReviewAction.Save,
                    focusedZone = CameraUiZone.LiveView,
                    showMoreSettings = false,
                    settingsEditing = false,
                ),
            ),
        )
        CameraCommand.ArmPanoramaReviewInput -> {
            if (!state.camera.panoramaReviewAvailable) Reduction(state = state)
            else Reduction(state = state.copy(camera = state.camera.copy(panoramaReviewInputArmed = true)))
        }
        CameraCommand.SavePanorama,
        CameraCommand.DeletePanorama -> {
            if (!state.camera.panoramaReviewAvailable || !state.camera.panoramaReviewInputArmed) {
                Reduction(state = state)
            } else {
                Reduction(
                    state = state.copy(
                        camera = state.camera.copy(
                            panoramaReviewAvailable = false,
                            panoramaReviewInputArmed = false,
                            panoramaReviewAction = PanoramaReviewAction.Save,
                            captureCounter = if (command == CameraCommand.SavePanorama) {
                                state.camera.captureCounter + 1
                            } else {
                                state.camera.captureCounter
                            },
                        ),
                    ),
                    effects = listOf(PlatformEffect.ExecuteCamera(command)),
                )
            }
        }
        // The router only sends Toggle/Start when nothing is recording, so both mean "begin".
        CameraCommand.ToggleVideoRecording,
        CameraCommand.StartVideoRecording -> when {
            !state.permissions.camera -> warning(state, "Camera Permission: Disabled")
            state.camera.capabilities?.enforceResolutionList == true &&
                CameraCatalog.settingsFor(state.camera).none { it.id.endsWith(".resolution") } -> Reduction(state = state)
            CameraCatalog.s24CaptureRates(state.camera.activeMode, state.camera.capabilities)?.isEmpty() == true ->
                warning(state, "${state.camera.activeMode.label} is unavailable on this lens. Select another lens.")
            recordingAudioRequired(state.camera) && !state.permissions.microphone ->
                warning(state, "Microphone Permission: Disabled")
            else -> Reduction(
                state = state.copy(
                    camera = state.camera.copy(
                        recording = true,
                        recordingPaused = false,
                        recordingPausedAction = RecordingPausedAction.Resume,
                        recordingPreviewVisible = false,
                        recordingLocationFocused = false,
                        recordingLocationChooserVisible = false,
                        recordingSaveConfirmationVisible = false,
                    ),
                ),
                effects = listOf(PlatformEffect.ExecuteCamera(CameraCommand.StartVideoRecording)),
            )
        }
        CameraCommand.PauseVideoRecording -> Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    recordingPaused = true,
                    // The chooser always opens on RESUME: the least destructive answer remains
                    // the default while CameraX finalises a valid reviewable segment.
                    recordingPausedAction = RecordingPausedAction.Resume,
                    recordingPreviewVisible = false,
                    recordingLocationFocused = false,
                    recordingLocationChooserVisible = false,
                    recordingSaveConfirmationVisible = false,
                ),
            ),
            effects = listOf(PlatformEffect.ExecuteCamera(command)),
        )
        CameraCommand.ResumeVideoRecording -> Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    recordingPaused = false,
                    recordingPausedAction = RecordingPausedAction.Resume,
                    recordingPreviewVisible = false,
                    recordingLocationFocused = false,
                    recordingLocationChooserVisible = false,
                    recordingSaveConfirmationVisible = false,
                ),
            ),
            effects = listOf(PlatformEffect.ExecuteCamera(command)),
        )
        CameraCommand.PreviewVideoRecording -> {
            if (!state.camera.recording || !state.camera.recordingPaused) {
                Reduction(state = state)
            } else {
                Reduction(
                    state = state.copy(
                        camera = state.camera.copy(
                            recordingPreviewVisible = !state.camera.recordingPreviewVisible,
                            recordingLocationFocused = false,
                            recordingLocationChooserVisible = false,
                            recordingSaveConfirmationVisible = false,
                        ),
                    ),
                )
            }
        }
        CameraCommand.StopVideoRecording -> Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    recording = false,
                    recordingPaused = false,
                    recordingPausedAction = RecordingPausedAction.Resume,
                    recordingPreviewVisible = false,
                    recordingLocationFocused = false,
                    recordingLocationChooserVisible = false,
                    recordingSaveConfirmationVisible = false,
                    // Bumped so the gallery thumbnail refreshes with the finished video.
                    captureCounter = state.camera.captureCounter + 1,
                ),
            ),
            effects = listOf(PlatformEffect.ExecuteCamera(command)),
        )
        CameraCommand.DeleteVideoRecording -> Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    recording = false,
                    recordingPaused = false,
                    recordingPausedAction = RecordingPausedAction.Resume,
                    recordingPreviewVisible = false,
                    recordingLocationFocused = false,
                    recordingLocationChooserVisible = false,
                    recordingSaveConfirmationVisible = false,
                    // Force the gallery shortcut to discard any thumbnail of the deleted clip.
                    captureCounter = state.camera.captureCounter + 1,
                ),
            ),
            effects = listOf(PlatformEffect.ExecuteCamera(command)),
        )
        CameraCommand.OpenRecordingSaveLocationChooser -> {
            if (!state.camera.recording || !state.camera.recordingPaused) {
                Reduction(state = state)
            } else {
                val selectedIndex = recordingSaveLocationIndex(
                    state.camera.recordingSaveLocations,
                    state.camera.recordingSaveLocation,
                ).coerceAtLeast(0)
                Reduction(
                    state = state.copy(
                        camera = state.camera.copy(
                            recordingLocationFocused = true,
                            recordingLocationChooserVisible = true,
                            recordingSaveConfirmationVisible = false,
                            recordingSaveConfirmationAction = RecordingSaveConfirmationAction.Confirm,
                            recordingSaveLocationIndex = selectedIndex,
                            recordingPreviewVisible = false,
                        ),
                    ),
                    effects = listOf(PlatformEffect.LoadRecordingSaveLocations),
                )
            }
        }
        is CameraCommand.LoadRecordingSaveLocations -> {
            val locations = command.locations
                .distinctBy { it.relativePath.trimEnd('/').lowercase() }
                .ifEmpty { listOf(RecordingSaveLocation.Default) }
            val selectedIndex = recordingSaveLocationIndex(
                locations,
                state.camera.recordingSaveLocation,
            ).coerceAtLeast(0)
            Reduction(
                state = state.copy(
                    camera = state.camera.copy(
                        recordingSaveLocations = locations,
                        // Refresh cover/count metadata while retaining the selected path.
                        recordingSaveLocation = locations[selectedIndex],
                        recordingSaveLocationIndex = selectedIndex,
                    ),
                ),
            )
        }
        is CameraCommand.HighlightRecordingSaveLocation -> {
            if (
                !state.camera.recordingLocationChooserVisible ||
                state.camera.recordingSaveConfirmationVisible ||
                command.index !in state.camera.recordingSaveLocations.indices
            ) {
                Reduction(state = state)
            } else {
                Reduction(
                    state = state.copy(
                        camera = state.camera.copy(recordingSaveLocationIndex = command.index),
                    ),
                )
            }
        }
        is CameraCommand.OpenRecordingSaveLocationConfirmation -> {
            if (
                !state.camera.recordingLocationChooserVisible ||
                command.index !in state.camera.recordingSaveLocations.indices
            ) {
                Reduction(state = state)
            } else {
                Reduction(
                    state = state.copy(
                        camera = state.camera.copy(
                            recordingSaveLocationIndex = command.index,
                            recordingSaveConfirmationVisible = true,
                            recordingSaveConfirmationAction = RecordingSaveConfirmationAction.Confirm,
                        ),
                    ),
                )
            }
        }
        is CameraCommand.SelectRecordingSaveLocation -> {
            val location = state.camera.recordingSaveLocations.getOrNull(command.index)
            if (location == null) {
                Reduction(state = state)
            } else {
                Reduction(
                    state = state.copy(
                        camera = state.camera.copy(
                            recordingSaveLocation = location,
                            recordingSaveLocationIndex = command.index,
                            recordingLocationChooserVisible = false,
                            recordingSaveConfirmationVisible = false,
                            recordingLocationFocused = state.camera.recording && state.camera.recordingPaused,
                        ),
                    ),
                )
            }
        }
        CameraCommand.NavigateUp -> navigateCameraUp(state, repeatCount)
        CameraCommand.NavigateDown -> navigateCameraDown(state, repeatCount)
        CameraCommand.NavigateLeft -> navigateCameraLeft(state, repeatCount)
        CameraCommand.NavigateRight -> navigateCameraRight(state, repeatCount)
        CameraCommand.Confirm -> if (repeatCount > 0 && state.camera.focusedZone == CameraUiZone.ModeRail &&
            state.camera.railLevel == CameraRailLevel.Primary &&
            (state.camera.highlightedPrimaryIndex == CameraCatalog.IDLE_DIM_RAIL_INDEX ||
                state.camera.highlightedPrimaryIndex == CameraCatalog.SCREEN_BRIGHTNESS_RAIL_INDEX)
        ) Reduction(state) else confirmCameraSelection(state)
        CameraCommand.Back -> backOutCameraUi(state)
        CameraCommand.OpenModeRail -> Reduction(
            state = state.copy(
                camera = modeRailForCurrentMode(
                    state = state,
                    returnZone = if (state.camera.focusedZone == CameraUiZone.SettingsPanel) {
                        CameraUiZone.SettingsPanel
                    } else {
                        CameraUiZone.LiveView
                    },
                ),
            ),
        )
        is CameraCommand.ActivateModeRailEntry -> activateModeRailEntry(state, command.index)
        CameraCommand.ToggleOptionsMenu -> toggleOptionsMenu(state)
        CameraCommand.VerifyUhdRates -> if (state.camera.recording || state.camera.capabilities?.pendingUhdRates.isNullOrEmpty())
            Reduction(state = state) else Reduction(state = state, effects = listOf(PlatformEffect.ExecuteCamera(command)))
        is CameraCommand.SelectOptionsItem -> selectOptionsItem(state, command.index)
        is CameraCommand.AdjustOptionsItem -> {
            val selected = selectOptionsItem(state, command.index)
            if (selected.effects.isNotEmpty()) selected else adjustSelectedOptionsSetting(selected.state, command.step)
        }
        CameraCommand.ZoomIn -> handleWheel(state, +1)
        CameraCommand.ZoomOut -> handleWheel(state, -1)
        is CameraCommand.SetZoom -> {
            val zoom = command.value.coerceIn(minimumZoom(state.camera), state.camera.capabilities?.zoomMaxRatio ?: 8.0)
            Reduction(
                state = state.copy(
                    camera = state.camera.copy(zoomFactor = zoom),
                ),
                effects = listOf(PlatformEffect.ExecuteCamera(CameraCommand.SetZoom(zoom))),
            )
        }
        is CameraCommand.SetIso,
        is CameraCommand.SetShutterSpeedNs,
        is CameraCommand.SetManualFocus,
        is CameraCommand.SetWhiteBalanceKelvin,
        is CameraCommand.SetExposureCompensation,
        is CameraCommand.SwitchLens,
        is CameraCommand.SetFlashMode,
        is CameraCommand.SetPhotoResolution,
        is CameraCommand.SetCaptureFormat,
        is CameraCommand.SetHdrLogMode,
        is CameraCommand.SetFilter,
        CameraCommand.ToggleGrid,
        CameraCommand.ToggleFocusPeaking,
        CameraCommand.RestartCamera -> emitCameraEffect(state, command)
        CameraCommand.OpenGallery -> openCameraGallery(state)
        is CameraCommand.ReportRuntimeFailure -> warning(state, command.message)
        is CameraCommand.NudgeSetting -> {
            val spec = CameraCatalog.settingsFor(state.camera)
                .firstOrNull { it.id == command.settingId }
            if (spec?.status == CameraFeatureStatus.Unavailable) {
                val reason = spec.note?.takeIf(String::isNotBlank) ?: "No working camera pipeline is available."
                warning(state, "${spec.label} is unavailable — $reason")
            } else if (spec == null || CameraCatalog.evMeterLocked(state.camera, spec)) {
                // Missing spec, or the native EV meter rule: with both ISO and shutter manual
                // the compensation index does nothing, so the detent is refused, not absorbed.
                Reduction(state = state)
            } else {
                val currentValue = CameraCatalog.currentValue(state.camera, spec)
                val nextValue = if (CameraCatalog.isCircularSlider(spec)) {
                    advanceOption(currentValue, spec.options, command.step, wrap = true)
                } else {
                    seededManualValue(state.camera, spec, currentValue, command.step)
                        ?: run {
                            val currentIndex = spec.options.indexOf(currentValue).coerceAtLeast(0)
                            // Focus's AF remains a deliberate mode barrier. Circular exposure
                            // controls take the branch above and intentionally have no rail.
                            val minIndex = if (spec.id.endsWith(".manual_focus") && currentIndex > 0) 1 else 0
                            val nextIndex = (currentIndex + command.step).coerceIn(minIndex, spec.options.lastIndex)
                            spec.options[nextIndex]
                        }
                }
                if (nextValue == currentValue) {
                    Reduction(state = state)
                } else {
                    val effect = cameraEffectForSetting(spec.id, nextValue)
                    Reduction(
                        state = state.copy(camera = applySettingValue(state.camera, spec.id, nextValue)),
                        effects = effect?.let { listOf(PlatformEffect.ExecuteCamera(it)) } ?: emptyList(),
                    )
                }
            }
        }
        is CameraCommand.UpdateCameraCapabilities -> {
            // Capabilities SHRINK the ladders, so values that were legal against the full native
            // tables must be re-spelled onto the clipped ones the moment the ranges arrive —
            // otherwise the strip keeps showing a rung the write path clamps away, and the next
            // detent resolves the unfound value from index 0.
            val withCaps = state.camera.copy(capabilities = command.capabilities)
            val caps = command.capabilities
            val videoMode = withCaps.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion)
            val selectedLens = if (videoMode && caps.galaxyS24VideoModes && caps.videoCaptureLens != null) {
                CameraCatalog.settingsFor(withCaps).firstOrNull { it.id.endsWith(".lens") }?.let { CameraCatalog.currentValue(withCaps, it) }
            } else null
            when {
                selectedLens != null && caps.videoCaptureLens != selectedLens -> Reduction(state = state)
                withCaps.activeMode == CameraModeId.SlowMotion && selectedLens != null && selectedLens != "1x" &&
                    "1x" in withCaps.detectedLenses && CameraCatalog.s24CaptureRates(withCaps.activeMode, caps)?.isEmpty() == true -> {
                    // The prior default was ultrawide. Resolve a lens without either slow-motion rate
                    // before snapping its saved size and cadence against the main camera's capabilities.
                    val camera = withCaps.copy(settingValues = withCaps.settingValues + ("slow_motion.lens" to "1x"), zoomFactor = 1.0)
                    Reduction(state = state.copy(camera = camera))
                }
                else -> Reduction(state = state.copy(camera = CameraCatalog.resnapToClippedLadders(withCaps)))
            }
        }
        is CameraCommand.UpdateDetectedLenses -> {
            val nextCamera = state.camera.copy(detectedLenses = command.lenses)
            Reduction(state = state.copy(camera = nextCamera))
        }
    }

    private fun openCameraGallery(state: AppState): Reduction = Reduction(
        state = state.copy(
            mode = AppMode.Gallery,
            gallery = state.gallery.copy(
                viewMode = GalleryViewMode.Browser,
                items = emptyList(),
                selectedIndex = 0,
                currentFolder = null,
                currentFolderName = null,
                previewExifLines = emptyList(),
                detailsVisible = false,
                videoPlaying = false,
                browserBackFocused = false,
                browserAction = null,
                operationMessage = null,
            ),
        ),
        effects = listOf(PlatformEffect.LoadGalleryItems),
    )

    private fun reducePhoneControl(state: AppState, command: PhoneControlCommand): Reduction {
        if (!state.permissions.canUsePhoneControl()) {
            return warning(state, "Accessibility Permission: Disabled")
        }

        return when (command) {
            PhoneControlCommand.IncreaseCursorSpeed -> Reduction(
                state = state.copy(
                    phoneControl = state.phoneControl.copy(
                        cursorSpeedProfile = nextCursorSpeed(state.phoneControl.cursorSpeedProfile),
                    ),
                ),
            )
            PhoneControlCommand.DecreaseCursorSpeed -> Reduction(
                state = state.copy(
                    phoneControl = state.phoneControl.copy(
                        cursorSpeedProfile = previousCursorSpeed(state.phoneControl.cursorSpeedProfile),
                    ),
                ),
            )
            PhoneControlCommand.SwitchCursorMode -> {
                if (state.mode == AppMode.PhoneCursor && state.phoneControl.smartTargetAvailable) {
                    Reduction(
                        state = state.copy(
                            mode = AppMode.PhoneTarget,
                            phoneControl = state.phoneControl.copy(smartTargetEnabled = true),
                        ),
                    )
                } else {
                    Reduction(
                        state = state.copy(
                            mode = AppMode.PhoneCursor,
                            phoneControl = state.phoneControl.copy(smartTargetEnabled = false),
                        ),
                    )
                }
            }
            is PhoneControlCommand.MoveTarget -> Reduction(
                state = state,
                effects = listOf(PlatformEffect.ExecutePhoneControl(command)),
            )
            PhoneControlCommand.MoveCursorUp,
            PhoneControlCommand.MoveCursorDown,
            PhoneControlCommand.MoveCursorLeft,
            PhoneControlCommand.MoveCursorRight,
            PhoneControlCommand.Click,
            PhoneControlCommand.LongClick,
            PhoneControlCommand.ScrollUp,
            PhoneControlCommand.ScrollDown,
            PhoneControlCommand.Back,
            PhoneControlCommand.Home,
            PhoneControlCommand.Recents,
            PhoneControlCommand.NextTarget,
            PhoneControlCommand.PreviousTarget,
                -> {
                    if (state.mode == AppMode.PhoneCursor && !state.permissions.canUseOverlayCursor()) {
                        warning(state, "Overlay Permission: Disabled")
                    } else {
                        Reduction(
                            state = state,
                            effects = listOf(PlatformEffect.ExecutePhoneControl(command)),
                        )
                    }
                }
        }
    }

    /**
     * Housing commands pass straight through to the transport — with one exception.
     *
     * Starting the pump is the only command here that can damage hardware, and it is only
     * safe as part of the workflow that confirmed the cover is open and armed a timeout.
     * [SafetyStateMachine] emits its motor-on effect directly into [Reduction.effects] and
     * never travels this path, so refusing it here costs the workflow nothing and leaves no
     * dispatchable command that can start the motor.
     */
    private fun reduceHousing(state: AppState, command: HousingCommand): Reduction {
        if (command is HousingCommand.SetVacuumMotor && command.enabled) {
            return warning(state, "Vacuum motor starts only from the seal-check workflow.")
        }
        return Reduction(
            state = state,
            effects = listOf(PlatformEffect.ExecuteHousing(command)),
        )
    }

    internal fun startFromVisibleDown(state: AppState, now: Long, useMetric: Boolean): Reduction {
        val s = state.safety
        val m = s.sealMonitor
        val verify = m.inspected && m.verification == Verification.Inspection
        val normal = m.verification == Verification.Idle && m.incidents.isEmpty()
        if (m.banner != Banner.B03 || (!verify && !normal) || !SealMonitoring.guard(state, now) || s.coverOpen != true ||
            !depthReadsZero(pressureDepthMeters(s.waterPressureKpa), useMetric)) return Reduction(state)
        return mergeSafetyResult(state, safetyStateMachine.apply(s.copy(vacuumReleasedPrompt = false,
            sealMonitor = m.copy(verification = if (verify) Verification.Testing else Verification.Idle, holdSinceMs = null, confirmedRelease = false,
                acknowledged = m.acknowledged - Banner.NoSuction - Banner.NotBuilding)),
            SafetySignal.StartVacuumCheckRequested))
    }

    private fun reduceSafety(state: AppState, command: SafetyCommand): Reduction = when (command) {
        is SafetyCommand.SelectReleaseAnswer -> {
            val m = state.safety.sealMonitor
            if (m.banner != Banner.ConfirmRelease) Reduction(state) else Reduction(state.copy(
                safety = state.safety.copy(sealMonitor = m.copy(releaseAnswerYes = command.yes))))
        }
        SafetyCommand.ConfirmReleaseAnswer -> {
            val s = state.safety
            val m = s.sealMonitor
            if (!state.housing.connected || m.banner != Banner.ConfirmRelease || !m.releaseQuestion) Reduction(state)
            else {
                val yes = m.releaseAnswerYes
                Reduction(state.copy(safety = s.copy(vacuumReleasedPrompt = yes, vacuumReleaseDisconnectObserved = false,
                    vacuumReleaseChoice = VacuumReleaseChoice.ShutDown, checkDismissed = false,
                    restartFailAgoMinutes = if (yes) null else s.restartFailAgoMinutes,
                    sealMonitor = m.copy(releaseQuestion = false, releaseAnswerYes = false, confirmedRelease = yes,
                        lostWhileOfflineMinutes = if (yes) null else m.lostWhileOfflineMinutes,
                        incidents = if (yes) m.incidents else m.incidents + SealIncident.SurfaceLeak,
                        verification = if (yes) Verification.Idle else Verification.Inspection,
                        inspected = false, transition = if (yes) Banner.B00 else Banner.B05))))
            }
        }
        is SafetyCommand.SelectVacuumReleaseChoice -> Reduction(if (state.safety.vacuumReleasedPrompt)
            state.copy(safety = state.safety.copy(vacuumReleaseChoice = command.choice)) else state)
        SafetyCommand.ConfirmVacuumReleaseChoice -> when {
            !state.housing.connected || state.safety.sealMonitor.banner != Banner.Release -> Reduction(state)
            state.safety.vacuumReleaseChoice == VacuumReleaseChoice.ShutDown ->
                Reduction(if (state.camera.recording || state.camera.panoramaReviewAvailable) state else state.enterHousingStandby())
            else -> mergeSafetyResult(state, safetyStateMachine.apply(state.safety, SafetySignal.ConfirmVacuumReleaseChoiceRequested))
        }
        SafetyCommand.StartVacuumCheck -> Reduction(state) // Only a freshly routed physical DOWN can start.
        SafetyCommand.OpenVacuumSetup -> {
            val s = state.safety
            val m = s.sealMonitor
            val inspect = m.incidents.isNotEmpty() || m.verification in setOf(Verification.Failed, Verification.Interrupted)
            Reduction(state.copy(safety = s.copy(checkDismissed = false, vacuumReleasedPrompt = false, warning = null,
                sealMonitor = m.copy(verification = if (inspect) Verification.Inspection else Verification.Idle,
                    acknowledged = (m.acknowledged + m.banner) - Banner.B17 - Banner.B19, inspected = false))))
        }
        SafetyCommand.ConfirmInspection -> {
            val s = state.safety
            val m = s.sealMonitor
            if (m.banner != Banner.B15 || m.verification != Verification.Inspection ||
                m.location != HousingSealTransitions.Location.Surface) Reduction(state)
            else Reduction(state.copy(safety = s.copy(checkDismissed = false,
                sealMonitor = m.copy(inspected = true, acknowledged = m.acknowledged - Banner.B03))))
        }
        SafetyCommand.AcknowledgeSealBanner -> {
            val s = state.safety
            Reduction(state.copy(safety = s.copy(sealMonitor = s.sealMonitor.copy(
                acknowledged = s.sealMonitor.acknowledged + s.sealMonitor.banner))))
        }
        SafetyCommand.CancelVacuumCheck -> mergeSafetyResult(
            state = state,
            result = safetyStateMachine.apply(
                state = state.safety,
                signal = SafetySignal.CancelVacuumCheckRequested,
            ),
        )
        SafetyCommand.DismissSealCheck -> {
            val dismissed = mergeSafetyResult(state, safetyStateMachine.apply(state.safety, SafetySignal.DismissSealCheckRequested))
            val camera = state.camera
            if (state.safety.sealMonitor.banner == Banner.B03 &&
                (state.mode == AppMode.CameraLive || state.mode == AppMode.CameraAdjust) &&
                !camera.recordingPaused && !camera.panoramaReviewAvailable) {
                val centered = camera.copy(focusedZone = CameraUiZone.SettingsPanel,
                    settingsCursor = CameraCatalog.settingsBarItems(camera).indexOf(BottomBarItem.ModesButton),
                    showMoreSettings = false, settingsEditing = false, sliderEditTarget = SliderEditTarget.Value)
                dismissed.copy(state = dismissed.state.copy(camera = centered))
            } else dismissed
        }
        SafetyCommand.SkipToResult -> mergeSafetyResult(
            state = state,
            result = safetyStateMachine.apply(
                state = state.safety,
                signal = if (state.safety.sealMonitor.verification == Verification.Testing)
                    SafetySignal.CancelVacuumCheckRequested else SafetySignal.SkipToResultRequested,
            ),
        )
        SafetyCommand.ResetSealState -> mergeSafetyResult(
            state = state,
            result = safetyStateMachine.apply(
                state = state.safety,
                signal = SafetySignal.ResetSealStateRequested,
            ),
        )
        SafetyCommand.OpenSolenoid -> Reduction(
            state = state,
            effects = listOf(PlatformEffect.ExecuteHousing(HousingCommand.SetSolenoidValve(open = true))),
        )
        SafetyCommand.CloseSolenoid -> Reduction(
            state = state,
            effects = listOf(PlatformEffect.ExecuteHousing(HousingCommand.SetSolenoidValve(open = false))),
        )
        // Deliberately NOT a passthrough. A motor-on effect may only originate inside
        // SafetyStateMachine, which is the only place that has confirmed the cover is open,
        // armed a timeout, and owns the stop condition. A raw start here would run the pump
        // against a sealed shell with nothing to turn it off.
        SafetyCommand.StartVacuumMotor -> warning(
            state,
            "Vacuum motor starts only from the seal-check workflow.",
        )
        SafetyCommand.StopVacuumMotor -> Reduction(
            state = state,
            effects = listOf(PlatformEffect.ExecuteHousing(HousingCommand.SetVacuumMotor(enabled = false))),
        )
        SafetyCommand.AcknowledgeWarning -> Reduction(
            state = state.copy(
                safety = state.safety.copy(warning = null),
                lastWarning = null,
            ),
        )
    }

    private fun reduceSystem(state: AppState, command: SystemCommand): Reduction = when (command) {
        SystemCommand.SwitchToCameraMode -> {
            if (!state.permissions.camera) {
                warning(state, "Camera Permission: Disabled")
            } else {
                Reduction(state = state.copy(mode = AppMode.CameraLive, lastWarning = null))
            }
        }
        SystemCommand.SwitchToTransparentPhoneMode -> {
            if (!state.permissions.canUsePhoneControl()) {
                warning(state, "Accessibility Permission: Disabled")
            } else if (state.permissions.canUseOverlayCursor()) {
                Reduction(state = state.copy(mode = AppMode.PhoneCursor, lastWarning = null))
            } else if (state.phoneControl.smartTargetAvailable) {
                Reduction(
                    state = state.copy(
                        mode = AppMode.PhoneTarget,
                        lastWarning = "Overlay Permission: Disabled. Smart Target fallback enabled.",
                    ),
                )
            } else {
                warning(state, "Transparent Phone Mode unavailable.")
            }
        }
        SystemCommand.SwitchToSafetyMode -> {
            val next = state.copy(mode = AppMode.Safety)
            val m = next.safety.sealMonitor
            if (m.banner == Banner.B00 && m.location == HousingSealTransitions.Location.Surface &&
                m.verification == Verification.Idle) reduceSafety(next, SafetyCommand.OpenVacuumSetup)
            else Reduction(next)
        }
        SystemCommand.SwitchToDiagnosticsMode -> Reduction(
            state = state.copy(
                mode = AppMode.Diagnostics,
                diagnosticsAction = DiagnosticsAction.BackToCamera,
            ),
        )
        SystemCommand.ExportDiagnostics -> Reduction(
            state = state,
            effects = listOf(PlatformEffect.ExportDiagnostics),
        )
        SystemCommand.LockControls -> Reduction(state = state.copy(controlsLocked = true))
        SystemCommand.UnlockControls -> Reduction(state = state.copy(controlsLocked = false))
    }

    private fun reduceDiagnostics(state: AppState, command: DiagnosticsCommand): Reduction = when (command) {
        DiagnosticsCommand.NavigatePrevious -> Reduction(
            state = state.copy(diagnosticsAction = previousDiagnosticsAction(state.diagnosticsAction)),
        )
        DiagnosticsCommand.NavigateNext -> Reduction(
            state = state.copy(diagnosticsAction = nextDiagnosticsAction(state.diagnosticsAction)),
        )
        DiagnosticsCommand.Confirm -> activateDiagnosticsAction(state, state.diagnosticsAction)
        DiagnosticsCommand.Back -> reduceSystem(state, SystemCommand.SwitchToCameraMode)
        is DiagnosticsCommand.Activate -> activateDiagnosticsAction(
            state.copy(diagnosticsAction = command.action),
            command.action,
        )
    }

    private fun previousDiagnosticsAction(action: DiagnosticsAction): DiagnosticsAction = when (action) {
        DiagnosticsAction.BackToCamera -> DiagnosticsAction.Export
        DiagnosticsAction.Logging -> DiagnosticsAction.BackToCamera
        DiagnosticsAction.Export -> DiagnosticsAction.Logging
    }

    private fun nextDiagnosticsAction(action: DiagnosticsAction): DiagnosticsAction = when (action) {
        DiagnosticsAction.BackToCamera -> DiagnosticsAction.Logging
        DiagnosticsAction.Logging -> DiagnosticsAction.Export
        DiagnosticsAction.Export -> DiagnosticsAction.BackToCamera
    }

    private fun activateDiagnosticsAction(state: AppState, action: DiagnosticsAction): Reduction = when (action) {
        DiagnosticsAction.BackToCamera -> reduceSystem(state, SystemCommand.SwitchToCameraMode)
        DiagnosticsAction.Logging -> {
            val camera = state.camera
            val values = if (CameraCatalog.loggingEnabled(camera)) camera.settingValues + (CameraCatalog.LOGGING_KEY to "Off")
                else camera.settingValues - CameraCatalog.LOGGING_KEY
            Reduction(state.copy(camera = camera.copy(settingValues = values), diagnosticsAction = DiagnosticsAction.Logging))
        }
        DiagnosticsAction.Export -> reduceSystem(state, SystemCommand.ExportDiagnostics)
    }

    /**
     * The physical wheel. What it adjusts follows the diver's attention:
     *  - inside an open setting menu it edits whichever card UP/DOWN selected, same as
     *    LEFT/RIGHT — value, sensitivity, focus assist, focus curve;
     *  - with a setting tile selected in the bottom bar it edits that tile's value;
     *  - everywhere else — live view, the mode rail, the mode token — it drives the setting
     *    the diver assigned in the Slider tile (Focus by default; Zoom is the one assignment
     *    with no spec behind it and keeps the classic ratio behaviour).
     */
    /**
     * The wheel is never a "held button", whatever the normaliser says.
     *
     * [ButtonEventNormalizer] marks any event arriving inside its repeat window as a repeat, and
     * a fast spin trips that on nearly every detent — so the faster the diver turned, the more of
     * their input was routed to the hold branch, which mints a fixed run-time top-up and hands it
     * to the drain UNPACED. That dumped its distance at the frame ceiling and then idled: a pause
     * that no amount of pacing margin could reach, because the pacing code never ran.
     *
     * A wheel detent is a discrete displacement no matter how quickly the next one follows, so it
     * always takes the fresh-press path and its gearing. D-pad callers keep their real repeat
     * count, because a held button genuinely is a hold.
     */
    private fun handleWheel(state: AppState, step: Int): Reduction {
        val repeatCount = 0
        val camera = state.camera
        if (camera.panoramaReviewAvailable || camera.recording && camera.recordingPaused) {
            return Reduction(state = state)
        }
        if (camera.focusedZone == CameraUiZone.SettingsPanel && camera.settingsEditing) {
            // Inverted inside an open menu, by field report: the edit cards lay their value
            // rails out so that wheel-up should travel the same way as LEFT, not RIGHT. The
            // diver's own Wheel Direction preference stacks on top when the focus VALUE is
            // what the wheel is driving.
            val selected = camera.selectedSetting
            val menuStep = if (selected != null && camera.sliderEditTarget == SliderEditTarget.Value) {
                focusAwareStep(camera, selected, -step)
            } else {
                -step
            }
            return adjustSelectedSetting(state, menuStep, repeatCount)
        }
        if (camera.focusedZone == CameraUiZone.SettingsPanel && camera.showMoreSettings) {
            return adjustSelectedOptionsSetting(state, step)
        }
        if (camera.focusedZone == CameraUiZone.SettingsPanel) {
            val selected = camera.selectedSetting
            if (selected != null && !selected.id.endsWith(CameraCatalog.SLIDER_ASSIGNMENT_SUFFIX)) {
                return adjustSetting(state, selected, focusAwareStep(camera, selected, step), repeatCount)
            }
        }
        val assigned = CameraCatalog.assignedSliderSpec(camera)
        if (assigned != null) {
            return adjustSetting(state, assigned, focusAwareStep(camera, assigned, step), repeatCount)
        }
        // SetZoom keeps the value inside the camera's range.
        return reduceCamera(state, CameraCommand.SetZoom(camera.zoomFactor + step * 0.1))
    }

    /** Both housing axes traverse the three completed-panorama actions as one circular rail. */
    private fun panoramaReviewNavigation(state: AppState, step: Int): Reduction? {
        val camera = state.camera
        if (!camera.panoramaReviewAvailable) return null
        if (step == 0) return Reduction(state = state)
        val actions = PanoramaReviewAction.entries
        val current = actions.indexOf(camera.panoramaReviewAction).coerceAtLeast(0)
        return Reduction(
            state = state.copy(
                camera = camera.copy(
                    panoramaReviewAction = actions[
                        ((current + step) % actions.size + actions.size) % actions.size
                    ],
                ),
            ),
        )
    }

    /** Housing navigation for the paused action rail and its save-location control. */
    private fun pausedChooserNavigation(
        state: AppState,
        horizontalStep: Int = 0,
        verticalStep: Int = 0,
    ): Reduction? {
        val camera = state.camera
        if (!camera.recording || !camera.recordingPaused) return null
        if (camera.recordingLocationChooserVisible) {
            if (camera.recordingSaveConfirmationVisible) {
                if (horizontalStep == 0) return Reduction(state = state)
                val actions = RecordingSaveConfirmationAction.entries
                val current = actions.indexOf(camera.recordingSaveConfirmationAction).coerceAtLeast(0)
                return Reduction(
                    state = state.copy(
                        camera = camera.copy(
                            recordingSaveConfirmationAction = actions[
                                ((current + horizontalStep) % actions.size + actions.size) % actions.size
                            ],
                        ),
                    ),
                )
            }
            if (verticalStep == 0 && horizontalStep == 0) return Reduction(state = state)
            val count = camera.recordingSaveLocations.size
            // The destination chooser is a one-dimensional album rail. Both housing axes move
            // one album so the highlighted card and the navigation model cannot diverge.
            val step = if (horizontalStep != 0) horizontalStep else verticalStep
            val next = if (count > 0) {
                ((camera.recordingSaveLocationIndex + step) % count + count) % count
            } else {
                0
            }
            return Reduction(
                state = state.copy(camera = camera.copy(recordingSaveLocationIndex = next)),
            )
        }
        if (verticalStep < 0) {
            return Reduction(
                state = state.copy(camera = camera.copy(recordingLocationFocused = true)),
            )
        }
        if (verticalStep > 0) {
            return Reduction(
                state = state.copy(camera = camera.copy(recordingLocationFocused = false)),
            )
        }
        if (camera.recordingLocationFocused || horizontalStep == 0) return Reduction(state = state)
        val actions = RecordingPausedAction.entries
        val current = actions.indexOf(camera.recordingPausedAction).coerceAtLeast(0)
        return Reduction(
            state = state.copy(
                camera = camera.copy(
                    recordingPausedAction = actions[
                        ((current + horizontalStep) % actions.size + actions.size) % actions.size
                    ],
                ),
            ),
        )
    }

    private fun navigateCameraUp(state: AppState, repeatCount: Int = 0): Reduction {
        panoramaReviewNavigation(state, -1)?.let { return it }
        pausedChooserNavigation(state, verticalStep = -1)?.let { return it }
        val camera = state.camera
        return when (camera.focusedZone) {
            CameraUiZone.LiveView -> cycleModeFromSettingsBar(state, -1)
            CameraUiZone.ModeRail -> {
                val nextCamera = if (camera.railLevel == CameraRailLevel.Primary) {
                    camera.copy(highlightedPrimaryIndex = CameraCatalog.movePrimaryRail(camera.highlightedPrimaryIndex, -1, state.diveProfile.stopActive, state.vacuumMenuAvailable))
                } else {
                    camera.copy(highlightedSecondaryIndex = (camera.highlightedSecondaryIndex - 1).coerceAtLeast(0))
                }
                Reduction(state = state.copy(camera = nextCamera))
            }
            CameraUiZone.SettingsPanel -> {
                if (camera.showMoreSettings) {
                    moveOptionsCursor(state, -1)
                } else if (camera.settingsEditing) {
                    moveSliderEditTarget(state, -1)
                } else {
                    when (selectedBottomBarItem(camera)) {
                        is BottomBarItem.ModesButton -> cycleModeFromSettingsBar(state, -1)
                        is BottomBarItem.Setting -> adjustSelectedSetting(state, +1, repeatCount)
                        else -> Reduction(state = state)
                    }
                }
            }
        }
    }

    private fun navigateCameraDown(state: AppState, repeatCount: Int = 0): Reduction {
        panoramaReviewNavigation(state, +1)?.let { return it }
        pausedChooserNavigation(state, verticalStep = +1)?.let { return it }
        val camera = state.camera
        return when (camera.focusedZone) {
            CameraUiZone.LiveView -> cycleModeFromSettingsBar(state, +1)
            CameraUiZone.ModeRail -> {
                val nextCamera = if (camera.railLevel == CameraRailLevel.Primary) {
                    camera.copy(highlightedPrimaryIndex = CameraCatalog.movePrimaryRail(camera.highlightedPrimaryIndex, 1, state.diveProfile.stopActive, state.vacuumMenuAvailable))
                } else {
                    camera.copy(highlightedSecondaryIndex = (camera.highlightedSecondaryIndex + 1).coerceAtMost(CameraCatalog.secondaryModes.lastIndex))
                }
                Reduction(state = state.copy(camera = nextCamera))
            }
            CameraUiZone.SettingsPanel -> {
                if (camera.showMoreSettings) {
                    moveOptionsCursor(state, +1)
                } else if (camera.settingsEditing) {
                    moveSliderEditTarget(state, +1)
                } else {
                    when (selectedBottomBarItem(camera)) {
                        is BottomBarItem.ModesButton -> cycleModeFromSettingsBar(state, +1)
                        is BottomBarItem.Setting -> adjustSelectedSetting(state, -1, repeatCount)
                        else -> Reduction(state = state)
                    }
                }
            }
        }
    }

    private fun navigateCameraLeft(state: AppState, repeatCount: Int = 0): Reduction {
        panoramaReviewNavigation(state, -1)?.let { return it }
        pausedChooserNavigation(state, horizontalStep = -1)?.let { return it }
        val camera = state.camera
        return when (camera.focusedZone) {
            CameraUiZone.LiveView -> Reduction(state = state)
            CameraUiZone.ModeRail -> {
                if (camera.railLevel == CameraRailLevel.Secondary) {
                    Reduction(
                        state = state.copy(
                            camera = camera.copy(
                                railLevel = CameraRailLevel.Primary,
                                highlightedPrimaryIndex = CameraCatalog.primaryRailEntries.lastIndex,
                            ),
                        ),
                    )
                } else {
                    Reduction(state = state.copy(camera = exitModeRail(camera)))
                }
            }
            CameraUiZone.SettingsPanel -> {
                if (camera.showMoreSettings) {
                    adjustSelectedOptionsSetting(state, -1, repeatCount)
                } else if (camera.settingsEditing) {
                    adjustSelectedSetting(state, -1, repeatCount)
                } else {
                    moveSettingsCursor(state, -1)
                }
            }
        }
    }

    private fun navigateCameraRight(state: AppState, repeatCount: Int = 0): Reduction {
        panoramaReviewNavigation(state, +1)?.let { return it }
        pausedChooserNavigation(state, horizontalStep = +1)?.let { return it }
        val camera = state.camera
        return when (camera.focusedZone) {
            CameraUiZone.LiveView -> openSettingsPanel(state, camera.activeMode)
            CameraUiZone.ModeRail -> enterFromModeRail(state)
            CameraUiZone.SettingsPanel -> {
                if (camera.showMoreSettings) {
                    adjustSelectedOptionsSetting(state, +1, repeatCount)
                } else if (camera.settingsEditing) {
                    adjustSelectedSetting(state, +1, repeatCount)
                } else {
                    moveSettingsCursor(state, +1)
                }
            }
        }
    }

    private fun confirmCameraSelection(state: AppState): Reduction {
        if (state.camera.panoramaReviewAvailable) {
            if (!state.camera.panoramaReviewInputArmed) return Reduction(state = state)
            val command = when (state.camera.panoramaReviewAction) {
                PanoramaReviewAction.Save -> CameraCommand.SavePanorama
                PanoramaReviewAction.Delete -> CameraCommand.DeletePanorama
            }
            return reduceCamera(state, command)
        }
        // OK mirrors the shutter while the paused chooser is up: confirm the selected action.
        if (state.camera.recording && state.camera.recordingPaused) {
            if (state.camera.recordingLocationChooserVisible) {
                return if (!state.camera.recordingSaveConfirmationVisible) {
                    reduceCamera(
                        state,
                        CameraCommand.OpenRecordingSaveLocationConfirmation(
                            state.camera.recordingSaveLocationIndex,
                        ),
                    )
                } else {
                    when (state.camera.recordingSaveConfirmationAction) {
                        RecordingSaveConfirmationAction.Back -> reduceCamera(state, CameraCommand.Back)
                        RecordingSaveConfirmationAction.Confirm -> reduceCamera(
                            state,
                            CameraCommand.SelectRecordingSaveLocation(
                                state.camera.recordingSaveLocationIndex,
                            ),
                        )
                    }
                }
            }
            if (state.camera.recordingLocationFocused) {
                return reduceCamera(state, CameraCommand.OpenRecordingSaveLocationChooser)
            }
            val command = when (state.camera.recordingPausedAction) {
                RecordingPausedAction.Resume -> CameraCommand.ResumeVideoRecording
                RecordingPausedAction.Preview -> CameraCommand.PreviewVideoRecording
                RecordingPausedAction.Stop -> CameraCommand.StopVideoRecording
                RecordingPausedAction.Delete -> CameraCommand.DeleteVideoRecording
            }
            return reduceCamera(state, command)
        }
        val camera = state.camera
        return when (camera.focusedZone) {
            CameraUiZone.LiveView -> openSettingsPanel(state, camera.activeMode)
            CameraUiZone.ModeRail -> confirmModeSelection(state)
            CameraUiZone.SettingsPanel -> {
                if (camera.showMoreSettings) {
                    // Options is an editor, just like the Focus OK-menu: OK commits the
                    // current state and returns to the unchanged horizontal settings rail.
                    if (CameraCatalog.selectedOptionsSetting(camera)?.id == "verify_uhd")
                        reduceCamera(state, CameraCommand.VerifyUhdRates) else toggleOptionsMenu(state)
                } else if (camera.settingsEditing) {
                    confirmSettingEdit(state)
                } else {
                    activateHighlightedItem(state)
                }
            }
        }
    }

    private fun backOutCameraUi(state: AppState): Reduction {
        if (state.camera.panoramaReviewAvailable) {
            // Never discard an unsaved panorama through an incidental housing Back press.
            return Reduction(state = state)
        }
        // Back closes a clip preview first. From the chooser itself it keeps the session by
        // starting a continuation clip, which is still the least destructive answer.
        if (state.camera.recording && state.camera.recordingPaused) {
            if (state.camera.recordingLocationChooserVisible) {
                return Reduction(
                    state = state.copy(
                        camera = state.camera.copy(
                            recordingLocationChooserVisible = false,
                            recordingSaveConfirmationVisible = false,
                            recordingLocationFocused = true,
                        ),
                    ),
                )
            }
            if (state.camera.recordingPreviewVisible) {
                return Reduction(
                    state = state.copy(
                        camera = state.camera.copy(recordingPreviewVisible = false),
                    ),
                )
            }
            if (state.camera.recordingLocationFocused) {
                return Reduction(
                    state = state.copy(camera = state.camera.copy(recordingLocationFocused = false)),
                )
            }
            return reduceCamera(state, CameraCommand.ResumeVideoRecording)
        }
        val camera = state.camera
        return when {
            camera.focusedZone == CameraUiZone.SettingsPanel && camera.showMoreSettings -> Reduction(
                state = state.copy(camera = camera.copy(showMoreSettings = false)),
            )
            camera.focusedZone == CameraUiZone.SettingsPanel && camera.settingsEditing -> {
                if (camera.sliderEditTarget != SliderEditTarget.Value) {
                    Reduction(
                        state = state.copy(
                            camera = camera.copy(
                                sliderEditTarget = SliderEditTarget.Value,
                            ),
                        ),
                    )
                } else {
                    Reduction(
                        state = state.copy(
                            camera = camera.copy(
                                settingsEditing = false,
                                sliderEditTarget = SliderEditTarget.Value,
                            ),
                        ),
                    )
                }
            }
            camera.focusedZone == CameraUiZone.SettingsPanel -> Reduction(
                state = state.copy(camera = modeRailForCurrentMode(state)),
            )
            camera.focusedZone == CameraUiZone.ModeRail && camera.railLevel == CameraRailLevel.Secondary -> Reduction(
                state = state.copy(
                    camera = camera.copy(
                        railLevel = CameraRailLevel.Primary,
                        highlightedPrimaryIndex = CameraCatalog.primaryRailEntries.lastIndex,
                    ),
                ),
            )
            camera.focusedZone == CameraUiZone.ModeRail -> Reduction(
                state = state.copy(camera = exitModeRail(camera)),
            )
            else -> Reduction(state = state)
        }
    }

    private fun modeRailForCurrentMode(
        state: AppState,
        returnZone: CameraUiZone = CameraUiZone.LiveView,
    ): CameraState {
        val camera = state.camera
        return camera.copy(
            focusedZone = CameraUiZone.ModeRail,
            modeRailReturnZone = returnZone,
            railLevel = CameraRailLevel.Primary,
            highlightedPrimaryIndex = if (state.vacuumMenuAvailable) CameraCatalog.VACUUM_RAIL_INDEX else 0,
            highlightedSecondaryIndex = CameraCatalog.secondaryIndexForMode(camera.activeMode),
            settingsEditing = false,
            sliderEditTarget = SliderEditTarget.Value,
        )
    }

    private fun openSettingsPanel(state: AppState, mode: CameraModeId): Reduction {
        val activated = activateModeInternal(state, mode, openSettings = true, returnToLiveView = false)
        return activated ?: Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    focusedZone = CameraUiZone.SettingsPanel,
                    modeRailReturnZone = CameraUiZone.SettingsPanel,
                    settingsCursor = CameraCatalog.defaultSettingsCursor(
                        mode = state.camera.activeMode,
                        variant = state.camera.deviceVariant,
                        showMore = state.camera.showMoreSettings,
                    ),
                    settingsEditing = false,
                    sliderEditTarget = SliderEditTarget.Value,
                ),
            ),
        )
    }

    private fun confirmModeSelection(state: AppState): Reduction {
        val camera = state.camera
        return when (camera.railLevel) {
            CameraRailLevel.Primary -> activatePrimaryRailEntry(state)
            CameraRailLevel.Secondary -> activateMode(
                state,
                camera.secondaryHighlightedMode,
                returnToLiveView = false,
                openSettings = true,
            )
        }
    }

    private fun enterFromModeRail(state: AppState): Reduction {
        val camera = state.camera
        return when (camera.railLevel) {
            CameraRailLevel.Primary -> activatePrimaryRailEntry(state)
            CameraRailLevel.Secondary -> activateMode(
                state,
                camera.secondaryHighlightedMode,
                returnToLiveView = false,
                openSettings = true,
            )
        }
    }

    private fun activatePrimaryRailEntry(state: AppState): Reduction {
        val camera = state.camera
        val entry = camera.primaryHighlightedEntry
        if (entry.action == CameraRailAction.ScreenBrightness) {
            val values = camera.settingValues + (CameraCatalog.SCREEN_BRIGHTNESS_KEY to CameraCatalog.nextScreenBrightness(camera))
            return Reduction(state.copy(camera = camera.copy(settingValues = values)))
        }
        if (entry.action == CameraRailAction.IdleScreenDim) {
            val values = if (camera.idleScreenDimEnabled) camera.settingValues - CameraCatalog.IDLE_DIM_KEY
                else camera.settingValues + (CameraCatalog.IDLE_DIM_KEY to "1 min")
            return Reduction(state.copy(camera = camera.copy(settingValues = values)))
        }
        if (entry.action == CameraRailAction.ShutOff) {
            if (camera.recording || camera.panoramaReviewAvailable) return Reduction(state)
            val s = state.safety
            val checking = s.sealMonitor.verification == Verification.Testing ||
                s.sealState == SealState.Vacuuming || s.sealState == SealState.MotorStopping ||
                s.sealState == SealState.WaitingForCoverClosed || (!s.adoptedHold && s.leakMonitoringStartedAtEpochMs != null &&
                    s.sealConfidence < SealConfidence.ManufacturerMinimum)
            val stopped = if (checking) reduce(state, SafetyCommand.CancelVacuumCheck) else Reduction(state)
            val safety = stopped.state.safety
            val nextSafety = if (checking) safety.copy(sealMonitor = safety.sealMonitor.copy(
                verification = Verification.Interrupted, inspected = false, holdSinceMs = null,
                incidents = safety.sealMonitor.incidents + SealIncident.IncompleteCheck)) else safety
            return stopped.copy(state = stopped.state.copy(camera = exitModeRail(camera), safety = nextSafety).enterHousingStandby())
        }
        if (entry.action == CameraRailAction.EstablishVacuum) {
            if (!state.vacuumMenuAvailable) return Reduction(state)
            return Reduction(state.copy(camera = exitModeRail(camera), safety = state.safety.copy(checkDismissed = false)))
        }
        if (entry.action == CameraRailAction.SafetyStop) {
            if (state.diveProfile.continuationPending) return Reduction(state)
            if (!state.diveProfile.stopActive) return Reduction(state.copy(camera = camera.copy(highlightedPrimaryIndex = 0)))
            return Reduction(state.copy(camera = exitModeRail(camera), diveProfile = state.diveProfile.copy(
                stopPresentation = DiveStopPresentation.Expanded)))
        }
        if (entry.opensSecondaryRail) {
            return Reduction(
                state = state.copy(
                    camera = camera.copy(
                        railLevel = CameraRailLevel.Secondary,
                        highlightedSecondaryIndex = CameraCatalog.secondaryIndexForMode(camera.activeMode),
                    ),
                ),
            )
        }
        if (entry.action == CameraRailAction.TrackHeading) {
            if (camera.recording) {
                val warning = "Stop recording before setting a tracked heading."
                return Reduction(
                    state = state.copy(lastWarning = warning),
                    notes = listOf(warning),
                )
            }
            return Reduction(
                state = state.copy(
                    // Track Heading is an action, not a destination. Return through the rail's
                    // recorded entry path so opening it from the camera navbar restores navbar
                    // focus, while opening it directly from LiveView still returns to LiveView.
                    camera = exitModeRail(camera),
                    lastWarning = null,
                ),
                effects = listOf(PlatformEffect.TrackCurrentHeading),
            )
        }
        if (entry.action == CameraRailAction.Diagnostics || entry.action == CameraRailAction.DiveSettings) {
            if (camera.recording) {
                val warning = "Stop recording before opening ${entry.label}."
                return Reduction(
                    state = state.copy(lastWarning = warning),
                    notes = listOf(warning),
                )
            }
            return Reduction(
                state = state.copy(
                    mode = if (entry.action == CameraRailAction.DiveSettings) AppMode.DiveSettings else AppMode.Diagnostics,
                    camera = exitModeRail(camera),
                    diagnosticsAction = DiagnosticsAction.BackToCamera,
                    lastWarning = null,
                ),
            )
        }
        return activateMode(
            state,
            requireNotNull(entry.mode) { "Primary rail entry ${entry.key} has no mode or action" },
            returnToLiveView = false,
            openSettings = true,
        )
    }

    private fun activateModeRailEntry(state: AppState, index: Int): Reduction {
        val visibleVacuum = index == CameraCatalog.VACUUM_RAIL_INDEX && state.vacuumMenuAvailable &&
            state.camera.focusedZone == CameraUiZone.ModeRail && state.camera.railLevel == CameraRailLevel.Primary
        val visibleShutOff = index == CameraCatalog.SHUT_OFF_RAIL_INDEX &&
            state.camera.focusedZone == CameraUiZone.ModeRail && state.camera.railLevel == CameraRailLevel.Primary
        val visibleIdleDim = (index == CameraCatalog.IDLE_DIM_RAIL_INDEX || index == CameraCatalog.SCREEN_BRIGHTNESS_RAIL_INDEX) &&
            state.camera.focusedZone == CameraUiZone.ModeRail && state.camera.railLevel == CameraRailLevel.Primary
        if (index !in CameraCatalog.primaryRailEntries.indices && !visibleVacuum && !visibleShutOff && !visibleIdleDim &&
            !(index == CameraCatalog.SAFETY_STOP_RAIL_INDEX && state.diveProfile.stopActive)) return Reduction(state = state)
        val selectedState = state.copy(
            camera = state.camera.copy(
                focusedZone = CameraUiZone.ModeRail,
                railLevel = CameraRailLevel.Primary,
                highlightedPrimaryIndex = index,
                settingsEditing = false,
                sliderEditTarget = SliderEditTarget.Value,
            ),
        )
        return activatePrimaryRailEntry(selectedState)
    }

    private fun activateMode(
        state: AppState,
        mode: CameraModeId,
        returnToLiveView: Boolean,
        openSettings: Boolean,
    ): Reduction {
        val blocked = activateModeInternal(state, mode, openSettings, returnToLiveView)
        return blocked ?: Reduction(state = state)
    }

    private fun activateModeInternal(
        state: AppState,
        mode: CameraModeId,
        openSettings: Boolean,
        returnToLiveView: Boolean,
    ): Reduction? {
        if (state.camera.recording && state.camera.activeMode != mode) {
            val note = "Stop recording before changing mode."
            return Reduction(
                state = state.copy(lastWarning = note),
                notes = listOf(note),
            )
        }

        val nextZone = when {
            openSettings -> CameraUiZone.SettingsPanel
            returnToLiveView -> CameraUiZone.LiveView
            else -> CameraUiZone.ModeRail
        }
        if (state.camera.activeMode == mode && state.camera.focusedZone == nextZone) {
            return null
        }
        val nextRailLevel = if (CameraCatalog.secondaryModes.contains(mode)) CameraRailLevel.Secondary else CameraRailLevel.Primary
        val nextCamera = state.camera.copy(
            activeMode = mode,
            focusedZone = nextZone,
            modeRailReturnZone = if (nextZone == CameraUiZone.SettingsPanel) CameraUiZone.SettingsPanel else CameraUiZone.LiveView,
            railLevel = nextRailLevel,
            highlightedPrimaryIndex = CameraCatalog.primaryIndexForMode(mode),
            highlightedSecondaryIndex = CameraCatalog.secondaryIndexForMode(mode),
            settingsCursor = CameraCatalog.defaultSettingsCursor(mode, state.camera.deviceVariant),
            settingsEditing = false,
            sliderEditTarget = SliderEditTarget.Value,
            showMoreSettings = false,
        )
        // The camera opens a mode's lens at that lens's own ratio and keeps the zoom in use only
        // when the lens is unchanged (it counts a mode without a lens choice as the main lens);
        // the wheel's value follows the same rule.
        val lens = CameraCatalog.selectedLens(nextCamera)
        val kept = lens == null || lens == (CameraCatalog.selectedLens(state.camera) ?: "1x")
        // A kept zoom rises to the lens's own ratio where the mode opens at 100 fps or more.
        val floor = if (kept && CameraCatalog.recordsHighSpeed(nextCamera)) CameraCatalog.minimumZoom(nextCamera) else 0.0
        val opened = if (!kept) nextCamera.copy(zoomFactor = CameraCatalog.lensZoomFactor(lens))
            else if (nextCamera.zoomFactor < floor) nextCamera.copy(zoomFactor = floor) else nextCamera
        return Reduction(state = state.copy(camera = opened, lastWarning = null))
    }

    private fun moveSettingsCursor(state: AppState, delta: Int): Reduction {
        val items = CameraCatalog.settingsBarItems(state.camera)
        val totalItems = items.size
        if (totalItems <= 1) {
            return Reduction(state = state)
        }

        val nextIndex = (state.camera.settingsCursor + delta + totalItems) % totalItems
        return Reduction(
            state = state.copy(
            camera = state.camera.copy(
                    settingsCursor = nextIndex,
                    settingsEditing = false,
                    sliderEditTarget = SliderEditTarget.Value,
                ),
            ),
        )
    }

    private fun beginSettingEdit(state: AppState): Reduction {
        return if (state.camera.selectedSetting == null) {
            Reduction(state = state)
        } else {
            Reduction(
                state = state.copy(
                    camera = state.camera.copy(
                        settingsEditing = true,
                        sliderEditTarget = SliderEditTarget.Value,
                    ),
                ),
            )
        }
    }

    private fun confirmSettingEdit(state: AppState): Reduction {
        return Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    settingsEditing = false,
                    sliderEditTarget = SliderEditTarget.Value,
                ),
            ),
        )
    }

    private fun activateHighlightedItem(state: AppState): Reduction {
        val items = CameraCatalog.settingsBarItems(state.camera)
        val item = items.getOrNull(state.camera.settingsCursor) ?: return Reduction(state = state)
        return when (item) {
            is BottomBarItem.ModesButton -> {
                val nextCamera = modeRailForCurrentMode(state, returnZone = CameraUiZone.SettingsPanel)
                Reduction(state = state.copy(camera = nextCamera))
            }
            is BottomBarItem.LensShortcut -> {
                val lensVal = item.value
                val effect = CameraCommand.SwitchLens(lensVal)
                val settingId = when (state.camera.activeMode) {
                    CameraModeId.Photo -> "photo.lens"
                    CameraModeId.Pro -> "pro.lens"
                    CameraModeId.ExpertRaw -> "expert.lens"
                    CameraModeId.Video -> "video.lens"
                    CameraModeId.ProVideo -> "pro_video.lens"
                    else -> "${state.camera.activeMode.label.lowercase()}.lens"
                }
                val nextCamera = applySettingValue(state.camera, settingId, lensVal)
                Reduction(
                    state = state.copy(camera = nextCamera),
                    effects = listOf(PlatformEffect.ExecuteCamera(effect))
                )
            }
            is BottomBarItem.GalleryShortcut -> openCameraGallery(state)
            is BottomBarItem.MoreSettings -> {
                toggleOptionsMenu(state)
            }
            is BottomBarItem.Setting -> {
                val preparation = if (item.spec.id.endsWith(".manual_focus")) {
                    prepareStateForManualFocus(state)
                } else {
                    ManualFocusPreparation(state)
                }
                Reduction(
                    state = preparation.state.copy(
                        camera = preparation.state.camera.copy(
                            settingsEditing = true,
                            sliderEditTarget = SliderEditTarget.Value
                        )
                    ),
                    effects = preparation.effects,
                )
            }
        }
    }

    private fun selectedBottomBarItem(camera: CameraState): BottomBarItem? {
        val items = CameraCatalog.settingsBarItems(camera)
        if (items.isEmpty()) {
            return null
        }
        return items.getOrNull(camera.settingsCursor.coerceIn(0, items.lastIndex))
    }

    private fun toggleOptionsMenu(state: AppState): Reduction {
        val opening = !state.camera.showMoreSettings
        val optionCount = CameraCatalog.optionsMenuSettings(state.camera).size
        val nextCursor = if (optionCount == 0) 0 else {
            state.camera.optionsMenuCursor.coerceIn(0, optionCount - 1)
        }
        val optionsTileIndex = CameraCatalog.settingsBarItems(state.camera)
            .indexOfFirst { it is BottomBarItem.MoreSettings }
        return Reduction(
            state = state.copy(
                camera = state.camera.copy(
                    showMoreSettings = opening,
                    optionsMenuCursor = nextCursor,
                    // Touch and housing entry converge here. Focus editing leaves Focus selected;
                    // Options likewise owns and returns to its original far-left tile.
                    settingsCursor = if (opening && optionsTileIndex >= 0) {
                        optionsTileIndex
                    } else {
                        state.camera.settingsCursor
                    },
                    settingsEditing = false,
                    sliderEditTarget = SliderEditTarget.Value,
                ),
            ),
            effects = if (opening && state.camera.activeMode in setOf(CameraModeId.Pro, CameraModeId.ProVideo)) {
                listOf(PlatformEffect.LoadRecordingSaveLocations)
            } else {
                emptyList()
            },
        )
    }

    private fun selectOptionsItem(state: AppState, index: Int): Reduction {
        if (!state.camera.showMoreSettings) return Reduction(state = state)
        if (CameraCatalog.optionsMenuSettings(state.camera).getOrNull(index)?.id == "verify_uhd")
            return reduceCamera(state, CameraCommand.VerifyUhdRates)
        val lastIndex = CameraCatalog.optionsMenuSettings(state.camera).lastIndex
        if (lastIndex < 0) return Reduction(state = state)
        return Reduction(
            state = state.copy(
                camera = state.camera.copy(optionsMenuCursor = index.coerceIn(0, lastIndex)),
            ),
        )
    }

    private fun moveOptionsCursor(state: AppState, delta: Int): Reduction {
        val settings = CameraCatalog.optionsMenuSettings(state.camera)
        if (settings.size <= 1) return Reduction(state = state)
        val current = state.camera.optionsMenuCursor.coerceIn(0, settings.lastIndex)
        val next = if (state.camera.activeMode in setOf(CameraModeId.Pro, CameraModeId.ProVideo)) {
            // The housing has no touch shortcut underwater. Circular Pro options make the
            // first and last controls one detent apart and the Compose list follows the wrapped
            // cursor so the opposite end becomes visible immediately.
            ((current + delta) % settings.size + settings.size) % settings.size
        } else {
            (current + delta).coerceIn(0, settings.lastIndex)
        }
        return Reduction(
            state = state.copy(camera = state.camera.copy(optionsMenuCursor = next)),
        )
    }

    private fun adjustSelectedOptionsSetting(
        state: AppState,
        step: Int,
        repeatCount: Int = 0,
    ): Reduction {
        val spec = CameraCatalog.selectedOptionsSetting(state.camera) ?: return Reduction(state = state)
        if (spec.id.endsWith(".save_location")) {
            val locations = state.camera.recordingSaveLocations
            if (locations.isEmpty()) return Reduction(state = state)
            val current = recordingSaveLocationIndex(locations, state.camera.recordingSaveLocation)
                .takeIf { it >= 0 }
                ?: state.camera.recordingSaveLocationIndex.coerceIn(0, locations.lastIndex)
            val next = ((current + step) % locations.size + locations.size) % locations.size
            return Reduction(
                state = state.copy(
                    camera = state.camera.copy(
                        recordingSaveLocation = locations[next],
                        recordingSaveLocationIndex = next,
                    ),
                ),
            )
        }
        return adjustSetting(state, spec, step, repeatCount)
    }

    private fun recordingSaveLocationIndex(
        locations: List<RecordingSaveLocation>,
        selected: RecordingSaveLocation,
    ): Int {
        val selectedPath = selected.relativePath.trimEnd('/')
        return locations.indexOfFirst {
            it.relativePath.trimEnd('/').equals(selectedPath, ignoreCase = true)
        }
    }

    private fun cycleModeFromSettingsBar(state: AppState, step: Int): Reduction {
        val modes = CameraCatalog.centerModeCycle
        val currentIndex = modes.indexOf(state.camera.activeMode).coerceAtLeast(0)
        val size = modes.size
        val nextIndex = (currentIndex + step + size) % size
        val nextMode = modes[nextIndex]
        return activateMode(state, nextMode, returnToLiveView = false, openSettings = true)
    }

    private fun moveSliderEditTarget(state: AppState, delta: Int): Reduction {
        val camera = state.camera
        val spec = camera.selectedSetting ?: return Reduction(state = state)
        val targets = editTargetsFor(camera, spec)
        if (targets.size <= 1) {
            return Reduction(state = state)
        }

        val currentIndex = targets.indexOf(camera.sliderEditTarget).coerceAtLeast(0)
        val nextIndex = (currentIndex + delta).coerceIn(0, targets.lastIndex)
        return Reduction(
            state = state.copy(
                camera = camera.copy(
                    sliderEditTarget = targets[nextIndex],
                ),
            ),
        )
    }

    private fun exitModeRail(camera: CameraState): CameraState {
        return if (camera.modeRailReturnZone == CameraUiZone.SettingsPanel) {
            camera.copy(
                focusedZone = CameraUiZone.SettingsPanel,
                settingsCursor = CameraCatalog.defaultSettingsCursor(
                    mode = camera.activeMode,
                    variant = camera.deviceVariant,
                    showMore = camera.showMoreSettings,
                ),
                settingsEditing = false,
                sliderEditTarget = SliderEditTarget.Value,
            )
        } else {
            camera.copy(
                focusedZone = CameraUiZone.LiveView,
                settingsEditing = false,
                sliderEditTarget = SliderEditTarget.Value,
            )
        }
    }

    private fun adjustSelectedSetting(state: AppState, step: Int, repeatCount: Int = 0): Reduction {
        val spec = state.camera.selectedSetting ?: return Reduction(state = state)
        return adjustSetting(state, spec, step, repeatCount)
    }

    /** [adjustSelectedSetting] with the spec chosen by the caller — the wheel resolves its own. */
    private fun adjustSetting(state: AppState, chip: CameraSettingSpec, step: Int, repeatCount: Int = 0): Reduction {
        val reduction = stepSetting(state, chip, step, repeatCount)
        val note = state.lastWarning ?: return reduction
        // A note that a setting is unavailable described the pipeline this frame rate or size change left.
        val left = reduction.state.lastWarning === note && UNAVAILABLE_NOTE in note &&
            (chip.id.endsWith(".frame_rate") || chip.id.endsWith(".resolution")) &&
            reduction.state.camera.settingValues[chip.id] != state.camera.settingValues[chip.id]
        return if (left) reduction.copy(state = reduction.state.copy(lastWarning = null)) else reduction
    }

    private fun stepSetting(state: AppState, chip: CameraSettingSpec, step: Int, repeatCount: Int): Reduction {
        // A bar chip carries its mode's own entry; at a high-speed rate the catalog's entry decides,
        // and white balance steps through the values that session offers.
        val entry = if (chip.status == CameraFeatureStatus.Unavailable) chip else highSpeedEntry(state.camera, chip)
        if (entry != null && entry.status == CameraFeatureStatus.Unavailable) return unavailable(state, entry)
        val spec = if (entry != null && chip.id.endsWith(".white_balance")) entry else chip
        if (state.camera.recording && spec.id.endsWith(".frame_rate")) {
            val warning = "Stop recording before changing frame rate."
            return Reduction(
                state = state.copy(lastWarning = warning),
                notes = listOf(warning),
            )
        }
        // The encoder target is fixed for the whole take, pauses included.
        if ((state.camera.recording || state.camera.recordingPaused) && spec.id.endsWith(".video_bitrate")) {
            val warning = "Stop recording before changing video bitrate."
            return Reduction(
                state = state.copy(lastWarning = warning),
                notes = listOf(warning),
            )
        }
        val adjustingFocusValue = spec.id.endsWith(".manual_focus") &&
            (!state.camera.settingsEditing || state.camera.sliderEditTarget == SliderEditTarget.Value)
        if (adjustingFocusValue && proFocusNeedsMainLens(state.camera) && state.camera.recording) {
            return warning(state, "Stop recording before switching to 1x for focus control.")
        }
        val manualFocusPreparation = if (adjustingFocusValue) {
            prepareStateForManualFocus(state, adjustingValue = true)
        } else {
            ManualFocusPreparation(state)
        }
        val preparedState = manualFocusPreparation.state
        val preparedCamera = preparedState.camera
        val editTarget = preparedCamera.sliderEditTarget
        val adjustingSensitivity = preparedCamera.settingsEditing &&
                spec.kind == CameraSettingKind.Slider &&
                spec.supportsSensitivity &&
                editTarget == SliderEditTarget.Sensitivity
        val adjustingFocusAssist = preparedCamera.settingsEditing &&
                spec.id.endsWith(".manual_focus") &&
                editTarget == SliderEditTarget.FocusAssist
        val adjustingFocusCurve = preparedCamera.settingsEditing &&
                spec.id.endsWith(".manual_focus") &&
                editTarget == SliderEditTarget.FocusCurve
        val adjustingFocusDirection = preparedCamera.settingsEditing &&
                spec.id.endsWith(".manual_focus") &&
                editTarget == SliderEditTarget.FocusDirection
        val adjustingRampIn = preparedCamera.settingsEditing &&
                spec.id.endsWith(".manual_focus") &&
                editTarget == SliderEditTarget.FocusRampIn
        val adjustingRampOut = preparedCamera.settingsEditing &&
                spec.id.endsWith(".manual_focus") &&
                editTarget == SliderEditTarget.FocusRampOut

        return if (adjustingSensitivity) {
            if (repeatCount > 0 && repeatCount % 4 != 0) {
                return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
            }
            val current = preparedCamera.sliderSensitivities[spec.id] ?: SliderSensitivity.DEFAULT
            val next = if (spec.id.endsWith(".iso")) {
                val levels = CameraCatalog.isoSensitivityLevels
                val index = levels.indexOf(current.level).takeIf { it >= 0 } ?: levels.lastIndex
                SliderSensitivity.of(levels[(index + step).mod(levels.size)])
            } else cycleSensitivity(current, step)
            Reduction(
                state = preparedState.copy(
                    camera = preparedCamera.copy(
                        sliderSensitivities = preparedCamera.sliderSensitivities + (spec.id to next),
                    ),
                ),
                effects = manualFocusPreparation.effects,
            )
        } else if (adjustingFocusAssist) {
            if (!supportsManualFocusForSelectedLens(preparedCamera, spec)) {
                return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
            }
            val assistSpec = focusAssistSpec(preparedCamera, spec)
                ?: return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
            withheldChip(preparedCamera, assistSpec)?.let { return unavailable(state, it) }
            val currentValue = preparedCamera.settingValues[assistSpec.id] ?: assistSpec.defaultValue
            val nextValue = advanceOption(
                currentValue = currentValue,
                options = assistSpec.options,
                step = step,
                wrap = true,
            )
            Reduction(
                state = preparedState.copy(
                    camera = applySettingValue(preparedCamera, assistSpec.id, nextValue),
                ),
                effects = manualFocusPreparation.effects,
            )
        } else if (adjustingFocusCurve) {
            if (!supportsManualFocusForSelectedLens(preparedCamera, spec)) {
                return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
            }
            val curveSpec = focusCurveSpec(preparedCamera, spec)
                ?: return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
            val currentValue = preparedCamera.settingValues[curveSpec.id] ?: curveSpec.defaultValue
            val nextValue = advanceOption(
                currentValue = currentValue,
                options = curveSpec.options,
                step = step,
                wrap = true,
            )
            Reduction(
                state = preparedState.copy(
                    camera = applySettingValue(preparedCamera, curveSpec.id, nextValue),
                ),
                effects = manualFocusPreparation.effects,
            )
        } else if (adjustingRampIn || adjustingRampOut) {
            val rampSpec = CameraCatalog.focusRampSpec(spec.id, inward = adjustingRampIn)
            val currentValue = preparedCamera.settingValues[rampSpec.id] ?: rampSpec.defaultValue
            val nextValue = advanceOption(
                currentValue = currentValue,
                options = rampSpec.options,
                step = step,
                wrap = false,
            )
            Reduction(
                state = preparedState.copy(
                    camera = applySettingValue(preparedCamera, rampSpec.id, nextValue),
                ),
                effects = manualFocusPreparation.effects,
            )
        } else if (adjustingFocusDirection) {
            val dirSpec = CameraCatalog.focusDirectionSpec(spec.id)
            val currentValue = preparedCamera.settingValues[dirSpec.id] ?: dirSpec.defaultValue
            val nextValue = advanceOption(
                currentValue = currentValue,
                options = dirSpec.options,
                step = step,
                wrap = true,
            )
            Reduction(
                state = preparedState.copy(
                    camera = applySettingValue(preparedCamera, dirSpec.id, nextValue),
                ),
                effects = manualFocusPreparation.effects,
            )
        } else {
            val isFocusSetting = spec.id.endsWith(".manual_focus")
            val currentSensitivity = preparedCamera.sliderSensitivities[spec.id] ?: SliderSensitivity.DEFAULT

            if (spec.id.endsWith(".iso") && CameraCatalog.isoIncrement(currentSensitivity) != null) {
                val next = advanceOption(CameraCatalog.currentValue(preparedCamera, spec), spec.options, step, wrap = true)
                val nextCamera = applySettingValue(preparedCamera, spec.id, next)
                return Reduction(state = preparedState.copy(camera = nextCamera), effects =
                    cameraEffectForSetting(spec.id, next)?.let { listOf(PlatformEffect.ExecuteCamera(it)) }.orEmpty())
            }
            if (isFocusSetting) {
                if (!supportsManualFocusForSelectedLens(preparedCamera, spec)) {
                    return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
                }
                // Persisted values can outlive a capability/catalog change (Hyperlapse used to
                // save the synthetic value "Fixed" for the ultra-wide lens).  Start from the
                // catalog's canonical value so the first housing detent enters the real Pro
                // focus ladder instead of displaying a settable rail that silently ignores it.
                val currentValue = CameraCatalog.currentValue(preparedCamera, spec)
                val currentIndex = spec.options.indexOf(currentValue).coerceAtLeast(0)
                val now = nowMs()
                // CLAMPED. lastFocusInputAtMs starts at 0 while the clock is epoch millis, so an
                // untouched dial reports a gap of ~1.8e12 ms and every pacing figure derived from
                // it becomes nonsense — the first ramp slept for roughly two YEARS, never woke,
                // and left its job permanently active so every later detent merged into it and
                // moved a single rung. A rest of even 30 s was enough to reap a whole turn.
                // Anything slower than one detent a second is a fresh press, not a turn in
                // progress, so treating it as the slowest real cadence loses nothing.
                val rawGapMs = now - preparedCamera.lastFocusInputAtMs
                val gapMs = rawGapMs.coerceIn(1L, MAX_WHEEL_GAP_MS)
                val usable = spec.options.size - 1 // the numeric scale, AF excluded
                val motor = sliderMotorFor(usable, currentSensitivity, gapMs, held = repeatCount > 0)
                // A CONTINUOUS blend from a geared turn down to a single-rung click, never a
                // cliff. The gearing table fixes a detent at ~50 rungs at sensitivity 100 — that
                // is what "a quarter turn sweeps the range" means arithmetically — so a turn can
                // never place a value precisely. A hard click/turn boundary was worse: 1799 ms
                // bought ~50 rungs and 1801 ms bought 1, and the middle ground where a diver
                // actually sets focus did not exist at all.
                //
                // Geometric rather than linear, so the midpoint is the geometric mean: the
                // progression reads 1, 7, 50 instead of 1, 25, 50, putting the fine range where
                // the hand naturally slows. A real turn sits at or under TURN_GAP_MS and keeps
                // full gearing, so the sensitivity table and the fast pull are untouched.
                val turnBlend = ((FINE_CLICK_GAP_MS - rawGapMs).toDouble() /
                    (FINE_CLICK_GAP_MS - TURN_GAP_MS).toDouble()).coerceIn(0.0, 1.0)
                val credit = kotlin.math.max(
                    1.0,
                    kotlin.math.round(
                        Math.pow(motor.creditTicks.coerceAtLeast(1).toDouble(), turnBlend),
                    ),
                ).toInt()

                // A HELD button deposits run-time, not an immediate jump: the motor walks the
                // value tick by tick at this sensitivity's full rate for as long as repeats
                // keep arriving, and the platform discards leftovers when they stop.
                if (repeatCount > 0) {
                    val stamped = preparedCamera.copy(lastFocusInputAtMs = now)
                    return Reduction(
                        state = preparedState.copy(camera = stamped),
                        effects = manualFocusPreparation.effects + listOf(
                            PlatformEffect.RampSetting(
                                settingId = spec.id,
                                steps = motor.creditTicks,
                                step = step,
                                intervalMs = motor.intervalMs,
                                maxTicksPerInterval = motor.maxTicksPerInterval,
                            ),
                        ),
                    )
                }

                // Fresh press: the state moves exactly ONE tick now — 0.01, 0.02, 0.03, every
                // step really visited — and the rest of this detent's worth plays out through
                // the motor at the sensitivity's rate.
                val raw = currentIndex + step
                // TWO conditions, because divers were crossing into AF by accident. Autofocus
                // is a MODE CHANGE, not the next value along, so arriving at a rail must never
                // be enough — and neither is pausing there, which happens naturally mid-turn.
                // The wheel has to STOP at the rail for [FOCUS_AF_PAUSE_MS], and then keep
                // pushing outward for [AF_BREAKTHROUGH_PRESSES] further detents. A pause is
                // ambiguous; a pause followed by sustained pushing against a rail that is
                // visibly not moving can only be someone asking for autofocus.
                //
                // Measured on the RAW gap, not the pacing-clamped one: gapMs is capped at
                // MAX_WHEEL_GAP_MS so a stale timestamp cannot poison the drain rate, and
                // against that cap this test could never see a pause longer than the cap.
                val restedAtRail = rawGapMs >= FOCUS_AF_PAUSE_MS
                val pushingPastRail = raw == 0 || raw > spec.options.lastIndex
                // Counting is FORGIVING; only crossing is strict. Requiring the pause to land on
                // the very first press was brittle: one stray wheel event as the hand comes to
                // rest re-stamps lastFocusInputAtMs, so a real pause got measured from the stray
                // event and nothing ever armed — the barrier then could not be passed at all.
                // Presses against a rail therefore always accumulate, and a qualifying pause at
                // ANY point in the run arms it.
                val railPresses = when {
                    // Focus moved normally: the run is over and the count means nothing.
                    !pushingPastRail -> 0
                    restedAtRail -> kotlin.math.max(preparedCamera.focusRailPresses, 0) + 1
                    preparedCamera.focusRailPresses > 0 -> preparedCamera.focusRailPresses + 1
                    // Pushing at a rail with no pause yet: parks, and waits to be armed.
                    else -> 0
                }
                val breakIntoAf = railPresses >= AF_BREAKTHROUGH_PRESSES
                // AF DWELL. The housing auto-repeats at roughly 15 Hz, and wheel events are
                // deliberately treated as fresh presses (repeatCount is forced to 0 so gearing
                // applies at speed). One physical input is therefore several events: the first
                // crossed into AF and the next, ~67 ms later, walked straight back out to the
                // opposite rail — the reported "one input, 0.000 to AF to 1.000". Leaving AF
                // requires an input genuinely separated from the one that arrived, so the same
                // gesture cannot pass through. It also stops the repeat stream from racing the
                // rail detection, which made crossings land or miss unpredictably.
                val mayLeaveAf = rawGapMs >= AF_EXIT_GUARD_MS
                val nextIndex = when {
                    // Still inside the dwell: hold AF, whatever the wheel says.
                    currentIndex == 0 && !mayLeaveAf -> 0
                    // From AF a press enters the scale at whichever end it points to.
                    currentIndex == 0 && step < 0 -> spec.options.lastIndex
                    currentIndex == 0 -> 1
                    // At 0.000 pressing outward: into AF only once BOTH conditions are met.
                    raw == 0 -> if (breakIntoAf) 0 else 1
                    // At 1.000 pressing outward: the same barrier on the infinity side.
                    raw > spec.options.lastIndex ->
                        if (breakIntoAf) 0 else spec.options.lastIndex
                    else -> raw
                }
                // `currentIndex > 0` keeps the AF exit exact. Leaving AF lands deliberately on a
                // rail (see the branch at currentIndex == 0 above); banking this click's ticks on
                // top of that landing would carry the lens straight back off it — at sensitivity
                // 100 the 51-tick credit would finish at 0.750 instead of 1.000.
                val rampEffects = if (credit > 1 &&
                    nextIndex != currentIndex && nextIndex > 0 && currentIndex > 0
                ) {
                    // Velocity-matched pacing: this click's ticks are spread across the diver's
                    // own clicking cadence, so slow turning is one continuous creep instead of
                    // a full-rate lurch after every detent. The stop window stretches with the
                    // cadence too — a slow clicker is still "turning" between clicks — while a
                    // fast spin keeps the tight stop-on-stop feel.
                    // Rate first, then a (ticks, interval) pair that actually delivers it.
                    val rate = credit * 1000.0 / (gapMs.coerceAtLeast(1L) * UNDER_RUN)
                    val (spread, paced) = pacing(rate, motor)
                    val span = kotlin.math.round(
                        gapMs.coerceAtLeast(1L) * UNDER_RUN,
                    ).toLong().coerceAtLeast(FOCUS_RAMP_TICK_MS)
                    listOf(
                        PlatformEffect.RampSetting(
                            settingId = spec.id,
                            steps = credit - 1,
                            step = step,
                            intervalMs = paced,
                            maxTicksPerInterval = spread,
                            // Generous upper bound so a deliberately SLOW turn is not reaped mid-move: at
                            // the old 750 ms ceiling, anything slower than roughly one detent a
                            // second had its remaining distance discarded, which is what made
                            // slow turning feel impossible rather than merely slow.
                            stopTimeoutMs = (gapMs * 3 / 2).coerceIn(250L, 2_500L),
                            spanMs = span,
                        ),
                    )
                } else {
                    emptyList()
                }
                val nextValue = spec.options[nextIndex]
                // Stamp only when focus actually MOVED. Every ramp tick re-enters this reducer,
                // so stamping unconditionally let the app's own drain reset the pause clock while
                // parked at a rail — a real, deliberate pause could never accumulate and the
                // crossing never triggered. Time since the last MOVEMENT is also the honest
                // reading of "stopped at the rail for a while".
                val previousValue = preparedCamera.settingValues[spec.id]
                val focusMoved = nextValue != previousValue
                val nextCamera = applySettingValue(preparedCamera, spec.id, nextValue)
                    .copy(
                        lastFocusInputAtMs =
                            if (focusMoved) now else preparedCamera.lastFocusInputAtMs,
                        // Crossing consumes the run, so returning demands the whole deliberate
                        // act again rather than one more nudge.
                        focusRailPresses = if (breakIntoAf) 0 else railPresses,
                    )
                val effect = cameraEffectForSetting(spec.id, nextValue)
                Reduction(
                    state = preparedState.copy(camera = nextCamera),
                    effects = manualFocusPreparation.effects +
                        (effect?.let { listOf(PlatformEffect.ExecuteCamera(it)) } ?: emptyList()) +
                        rampEffects,
                )
            } else if (spec.kind == CameraSettingKind.Slider) {
                // ISO, shutter, white balance and exposure ride the same MACHINERY as focus —
                // the debt-and-span drain, the under-run, the click-to-turn blend — but not the
                // same gearing: they take [SliderLaw.Discrete], where one detent is one value.
                // See [sliderMotorFor] for why the two laws have to differ.
                if (CameraCatalog.evMeterLocked(preparedCamera, spec)) {
                    // Native EV meter rule: both ISO and shutter manual means the compensation
                    // index does nothing, so the wheel is refused rather than silently absorbed.
                    return Reduction(state = preparedState, effects = manualFocusPreparation.effects)
                }
                val now = nowMs()
                // CLAMPED. lastFocusInputAtMs starts at 0 while the clock is epoch millis, so an
                // untouched dial reports a gap of ~1.8e12 ms and every pacing figure derived from
                // it becomes nonsense — the first ramp slept for roughly two YEARS, never woke,
                // and left its job permanently active so every later detent merged into it and
                // moved a single rung. A rest of even 30 s was enough to reap a whole turn.
                // Anything slower than one detent a second is a fresh press, not a turn in
                // progress, so treating it as the slowest real cadence loses nothing.
                val rawGapMs = now - preparedCamera.lastFocusInputAtMs
                val gapMs = rawGapMs.coerceIn(1L, MAX_WHEEL_GAP_MS)
                val motor = sliderMotorFor(
                    spec.options.size,
                    currentSensitivity,
                    gapMs,
                    held = repeatCount > 0,
                    law = SliderLaw.Discrete,
                )
                // Same continuous click-to-turn blend as the focus branch above.
                val turnBlend = ((FINE_CLICK_GAP_MS - rawGapMs).toDouble() /
                    (FINE_CLICK_GAP_MS - TURN_GAP_MS).toDouble()).coerceIn(0.0, 1.0)
                val credit = kotlin.math.max(
                    1.0,
                    kotlin.math.round(
                        Math.pow(motor.creditTicks.coerceAtLeast(1).toDouble(), turnBlend),
                    ),
                ).toInt()
                if (repeatCount > 0) {
                    val stamped = preparedCamera.copy(lastFocusInputAtMs = now)
                    return Reduction(
                        state = preparedState.copy(camera = stamped),
                        effects = manualFocusPreparation.effects + listOf(
                            PlatformEffect.RampSetting(
                                settingId = spec.id,
                                steps = motor.creditTicks,
                                step = step,
                                intervalMs = motor.intervalMs,
                                maxTicksPerInterval = motor.maxTicksPerInterval,
                            ),
                        ),
                    )
                }
                val sliderCurrentValue = preparedCamera.settingValues[spec.id] ?: spec.defaultValue
                // ISO, shutter, WB and EV are literal rings. Their option order defines the
                // edge transitions, including WB's two automatic modes, and a wheel turn is
                // allowed to traverse that order without pause gates or an auto-to-meter jump.
                val circular = CameraCatalog.isCircularSlider(spec)
                val seededValue = if (circular) {
                    null
                } else {
                    seededManualValue(preparedCamera, spec, sliderCurrentValue, step)
                }
                val nextValue = seededValue
                    ?: advanceOption(
                        currentValue = sliderCurrentValue,
                        options = spec.options,
                        step = step,
                        wrap = circular,
                    )
                // A seeded detent's whole meaning is "land where the meter is" — geared extra
                // rungs on top would overshoot the very value the diver converted to keep.
                val rampEffects = if (seededValue == null && credit > 1) {
                    // Rate first, then a (ticks, interval) pair that actually delivers it.
                    val rate = credit * 1000.0 / (gapMs.coerceAtLeast(1L) * UNDER_RUN)
                    val (spread, paced) = pacing(rate, motor)
                    val span = kotlin.math.round(
                        gapMs.coerceAtLeast(1L) * UNDER_RUN,
                    ).toLong().coerceAtLeast(FOCUS_RAMP_TICK_MS)
                    listOf(
                        PlatformEffect.RampSetting(
                            settingId = spec.id,
                            steps = credit - 1,
                            step = step,
                            intervalMs = paced,
                            maxTicksPerInterval = spread,
                            // Generous upper bound so a deliberately SLOW turn is not reaped mid-move: at
                            // the old 750 ms ceiling, anything slower than roughly one detent a
                            // second had its remaining distance discarded, which is what made
                            // slow turning feel impossible rather than merely slow.
                            stopTimeoutMs = (gapMs * 3 / 2).coerceIn(250L, 2_500L),
                            spanMs = span,
                        ),
                    )
                } else {
                    emptyList()
                }
                val nextCamera = applySettingValue(preparedCamera, spec.id, nextValue)
                    .copy(lastFocusInputAtMs = now)
                val effect = cameraEffectForSetting(spec.id, nextValue)
                Reduction(
                    state = preparedState.copy(camera = nextCamera),
                    effects = manualFocusPreparation.effects +
                        (effect?.let { listOf(PlatformEffect.ExecuteCamera(it)) } ?: emptyList()) +
                        rampEffects,
                )
            } else {
                val shouldWrap = spec.kind != CameraSettingKind.Slider
                val nextValue = advanceOption(
                    currentValue = CameraCatalog.currentValue(preparedCamera, spec),
                    options = spec.options,
                    step = step,
                    wrap = shouldWrap,
                )
                val nextCamera = applySettingValue(preparedCamera, spec.id, nextValue)
                val effect = cameraEffectForSetting(spec.id, nextValue)
                Reduction(
                    state = preparedState.copy(camera = nextCamera),
                    effects = manualFocusPreparation.effects +
                        (effect?.let { listOf(PlatformEffect.ExecuteCamera(it)) } ?: emptyList()),
                )
            }
        }
    }

    private fun minimumZoom(camera: CameraState): Double = CameraCatalog.minimumZoom(camera)

    private fun proFocusNeedsMainLens(camera: CameraState): Boolean = when (camera.activeMode) {
        CameraModeId.ExpertRaw -> camera.settingValues["expert.lens"] == "0.6x"
        CameraModeId.Pro -> camera.settingValues["pro.lens"] == "0.6x"
        CameraModeId.ProVideo -> camera.settingValues["pro_video.lens"] == "0.6x"
        CameraModeId.SlowMotion -> camera.settingValues["slow_motion.lens"] == "0.6x"
        else -> false
    }

    private fun prepareStateForManualFocus(
        state: AppState,
        adjustingValue: Boolean = false,
    ): ManualFocusPreparation {
        if (!adjustingValue || !proFocusNeedsMainLens(state.camera)) return ManualFocusPreparation(state)
        val lensId = when (state.camera.activeMode) {
            CameraModeId.ExpertRaw -> "expert.lens"
            CameraModeId.Pro -> "pro.lens"
            CameraModeId.SlowMotion -> "slow_motion.lens"
            else -> "pro_video.lens"
        }
        val camera = applySettingValue(state.camera, lensId, "1x").copy(
            // The current capability belongs to 0.6x, not the main camera being opened.
            // Allow this first detent; the runtime probes and applies focus on the new lens.
            capabilities = state.camera.capabilities?.copy(manualFocusSupported = null),
        )
        return ManualFocusPreparation(
            state.copy(camera = camera),
            listOf(PlatformEffect.ExecuteCamera(CameraCommand.SwitchLens("1x"))),
        )
    }

    private fun applySettingValue(camera: CameraState, settingId: String, value: String): CameraState {
        val prefix = settingId.substringBeforeLast('.', "")
        val frameRateId = "$prefix.frame_rate"
        val currentRate = camera.settingValues[frameRateId]
        val currentFps = CameraCatalog.captureFrameRateFps(currentRate)
        // Only the frame-rate control leaves a high-speed rate: what such a session cannot carry is refused.
        if (currentFps != null && currentFps >= HIGH_SPEED_FPS_MIN && withheldAtHighSpeed(camera, settingId, value)) return camera
        var updatedValues = camera.settingValues + (settingId to value)
        if (settingId.endsWith(".lens") && value == "front") {
            updatedValues = updatedValues + ("$prefix.log" to "Off") +
                ("$prefix.super_steady" to "Off")
            if (updatedValues["$prefix.resolution"] == "8K") updatedValues = updatedValues + ("$prefix.resolution" to "FHD")
            // Preserve cadence until the new lens reports its actual compatible rates.
        }

        if (settingId == "video.super_steady" && value == "On") {
            updatedValues = updatedValues + ("video.resolution" to "FHD") + ("video.frame_rate" to "30fps") +
                ("video.lens" to "0.6x") + ("video.log" to "Off") + ("video.hdr" to "Off")
        }
        if (updatedValues["video.super_steady"] == "On" && when (settingId) {
                "video.lens" -> value != "0.6x"
                "video.resolution" -> value != "FHD" && value != "QHD"
                "video.frame_rate" -> value != "30fps" && (value != "60fps" ||
                    "QHD" !in camera.capabilities?.availableVideoResolutions.orEmpty() ||
                    60 !in camera.capabilities?.videoFrameRatesByResolution?.get(updatedValues["video.resolution"]).orEmpty())
                else -> false
            }) updatedValues = updatedValues + ("video.super_steady" to "Off")
        val expertLabCaptureActivated = when (settingId) {
            "expert.virtual_aperture" -> value != "F16.0"
            "expert.nd_filter" -> value != "Off"
            "expert.astrophotography" -> value != "Off"
            "expert.astro_portrait" -> value == "On"
            "expert.multi_exposure" -> value == "On"
            else -> false
        }
        if (expertLabCaptureActivated) {
            // Samsung exposes special photo options only at 12 MP. Keep that real stream limit
            // and ensure there is a JPEG companion for the computational result while retaining
            // a sensor DNG from the same sequence.
            updatedValues = updatedValues +
                ("expert.megapixels" to "12MP") +
                ("expert.save_format" to "RAW + JPEG")
        }
        when {
            settingId == "expert.nd_filter" && value != "Off" -> {
                updatedValues = updatedValues +
                    ("expert.astrophotography" to "Off") +
                    ("expert.astro_portrait" to "Off") +
                    ("expert.multi_exposure" to "Off")
            }
            settingId == "expert.astrophotography" && value != "Off" -> {
                updatedValues = updatedValues +
                    ("expert.nd_filter" to "Off") +
                    ("expert.multi_exposure" to "Off")
            }
            settingId == "expert.astro_portrait" && value == "On" -> {
                updatedValues = updatedValues +
                    ("expert.astrophotography" to
                        (updatedValues["expert.astrophotography"]?.takeUnless { it == "Off" } ?: "4 min")) +
                    ("expert.nd_filter" to "Off") +
                    ("expert.multi_exposure" to "Off")
            }
            settingId == "expert.multi_exposure" && value == "On" -> {
                updatedValues = updatedValues +
                    ("expert.nd_filter" to "Off") +
                    ("expert.astrophotography" to "Off") +
                    ("expert.astro_portrait" to "Off")
            }
            settingId == "expert.ocean_capture_interval" && value != "Off" -> {
                updatedValues = updatedValues + ("expert.ocean_mode" to "On")
            }
            settingId == "pro.virtual_aperture" && value != "F16.0" -> {
                updatedValues = updatedValues + ("pro.megapixels" to "12MP")
            }
        }
        var selectedFps = updatedValues[frameRateId].let { rate ->
            if (rate === currentRate) currentFps else CameraCatalog.captureFrameRateFps(rate)
        }
        if (settingId.endsWith(".resolution")) {
            val compatibleRates = (CameraCatalog.s24CaptureRates(camera.activeMode, camera.capabilities)
                ?: camera.capabilities?.videoFrameRatesByResolution)?.get(value)
                .orEmpty()
                .let { if (settingId == "video.resolution" && value == "QHD") it.filter { rate -> rate == 30 || rate == 60 } else it }
                .sorted()
            if (selectedFps != null && compatibleRates.isNotEmpty() && selectedFps !in compatibleRates) {
                // Preserve the user's temporal intent where possible: take the highest rate no
                // faster than the current selection, otherwise the slowest real rate available.
                val compatibleFps = compatibleRates.lastOrNull { it <= selectedFps!! }
                    ?: compatibleRates.first()
                selectedFps = compatibleFps
                val compatibleValue = "${compatibleFps}fps"
                updatedValues = updatedValues + ("$prefix.frame_rate" to compatibleValue)
            }
        }
        val highSpeedSelected = selectedFps != null && selectedFps >= HIGH_SPEED_FPS_MIN
        if ((settingId.endsWith(".frame_rate") || settingId.endsWith(".resolution")) && highSpeedSelected) {
            // Android constrained-high-speed sessions cannot carry CameraEffect or stabilization
            // use cases, and their camera may force AE/AWB/AF automation. Persist the state the
            // session can really honour; leaving other labels visible here would be a dead-control
            // lie. Manual exposure, focus and white balance stay where the phone honours them.
            updatedValues = updatedValues +
                ("$prefix.log" to "Off") +
                ("$prefix.hdr" to "Off") +
                ("$prefix.video_stabilization" to "Off") +
                ("$prefix.super_steady" to "Off") +
                ("$prefix.focus_peaking" to "Off") +
                ("$prefix.exposure_display" to "Off")
            // Direct UHD carries none of them at any rate, and no such session has the analysis
            // frames Auto Underwater steers by.
            val manual = camera.capabilities?.highSpeedManualControls == true && CameraCatalog.highSpeedWithheld(
                camera.copy(settingValues = updatedValues), "$prefix.white_balance") == null
            if (!manual) updatedValues = updatedValues +
                ("$prefix.iso" to "Auto") +
                ("$prefix.shutter_speed" to "Auto") +
                ("$prefix.manual_focus" to "AF") +
                ("$prefix.white_balance" to CameraCatalog.WB_AUTO_CONTINUOUS)
            else if (updatedValues["$prefix.white_balance"] == CameraCatalog.WB_AUTO_UNDERWATER) updatedValues = updatedValues +
                ("$prefix.white_balance" to CameraCatalog.WB_AUTO_CONTINUOUS)
        } else if (settingId.endsWith(".log") && value == "On") {
            updatedValues = updatedValues +
                (prefix + ".hdr" to "Off") +
                (prefix + ".video_stabilization" to "Off") +
                (prefix + ".super_steady" to "Off")
        } else if (settingId.endsWith(".hdr") && value == "On") {
            updatedValues = updatedValues + (prefix + ".log" to "Off")
        } else if (
            (settingId.endsWith(".video_stabilization") && value != "Off") ||
            (settingId.endsWith(".super_steady") && value == "On")
        ) {
            updatedValues = updatedValues + (prefix + ".log" to "Off")
        }
        val nativeLogRates = camera.capabilities?.nativeLogFrameRates ?: setOf(30)
        if (settingId == "$prefix.frame_rate" && selectedFps !in nativeLogRates && updatedValues["$prefix.log"] == "On") {
            updatedValues = updatedValues + ("$prefix.log" to "Off")
        }
        if (settingId == "$prefix.log" && value == "On" && prefix in setOf("video", "pro_video")) {
            // Keep a capture rate native LOG is qualified for on this phone; otherwise 30 fps.
            val logFps = selectedFps?.takeIf { it in nativeLogRates && it < HIGH_SPEED_FPS_MIN } ?: 30
            updatedValues = updatedValues + ("$prefix.frame_rate" to "${logFps}fps")
        }
        if (prefix in setOf("video", "pro_video", "slow_motion") &&
            (settingId == "$prefix.frame_rate" || updatedValues["$prefix.frame_rate"] != camera.settingValues["$prefix.frame_rate"])) {
            // A new capture rate restores the mode's own playback default: Match capture in
            // Video and Pro Video, Slow Motion's 30 fps.
            updatedValues = updatedValues + ("$prefix.playback_fps" to
                (CameraCatalog.defaultSettingValues["$prefix.playback_fps"] ?: CameraCatalog.MATCH_CAPTURE))
        }
        if (prefix == "video" && updatedValues["video.resolution"] == "QHD" && updatedValues["video.super_steady"] != "On") {
            updatedValues = updatedValues + ("video.resolution" to "FHD")
        }
        val next = if (settingId == "photo.zoom_level" || settingId == "video.zoom") {
            camera.copy(
                zoomFactor = parseZoom(value) ?: camera.zoomFactor,
                settingValues = updatedValues,
            )
        } else if (settingId == "video.super_steady" && value == "On") {
            camera.copy(settingValues = updatedValues, zoomFactor = 0.6)
        } else if (settingId.endsWith(".lens")) {
            camera.copy(settingValues = updatedValues, zoomFactor = parseZoom(value) ?: 1.0)
        } else {
            camera.copy(settingValues = updatedValues)
        }
        return if (settingId.endsWith(".frame_rate") || settingId.endsWith(".resolution")) {
            val demoted = demoteShutterToFramePeriod(next, frameRateId)
            // A session of 100 fps or more opens at its lens's own ratio or above: the zoom follows it there.
            val floor = if (highSpeedSelected) minimumZoom(demoted) else 0.0
            if (demoted.zoomFactor < floor) demoted.copy(zoomFactor = floor) else demoted
        } else {
            next
        }
    }

    /**
     * True for a value that would take [settingId] off automatic while the catalog withholds the
     * setting. Call with a rate of 100 fps or more selected: only the frame-rate control leaves
     * such a rate, so the setting keeps its value instead.
     */
    private fun withheldAtHighSpeed(camera: CameraState, settingId: String, value: String): Boolean {
        val leavesAutomatic = when {
            settingId.endsWith(".log") || settingId.endsWith(".hdr") || settingId.endsWith(".super_steady") ||
                settingId.endsWith(".focus_peaking") -> value == "On"
            settingId.endsWith(".video_stabilization") || settingId.endsWith(".exposure_display") -> value != "Off"
            settingId.endsWith(".iso") || settingId.endsWith(".shutter_speed") -> value != "Auto"
            settingId.endsWith(".manual_focus") -> value != "AF"
            settingId.endsWith(".filters") -> value != "Off"
            settingId.endsWith(".white_balance") -> value != CameraCatalog.WB_AUTO_CONTINUOUS && value != "Auto"
            else -> false
        }
        if (!leavesAutomatic) return false
        val entry = CameraCatalog.highSpeedEntry(camera, settingId) ?: return false
        // Where white balance stays settable, the session still has no frames for Auto Underwater.
        return entry.status == CameraFeatureStatus.Unavailable ||
            (value == CameraCatalog.WB_AUTO_UNDERWATER && value !in entry.options)
    }

    /**
     * The catalog's entry for a bar chip that a rate of 100 fps or more withholds, else null. A
     * chip carries its mode's own entry, so the catalog's is looked up, and only at such a rate.
     */
    private fun withheldChip(camera: CameraState, spec: CameraSettingSpec): CameraSettingSpec? =
        highSpeedEntry(camera, spec)?.takeIf { it.status == CameraFeatureStatus.Unavailable }

    /** The catalog's entry for a bar chip a rate of 100 fps or more can change, else null; only at such a rate. */
    private fun highSpeedEntry(camera: CameraState, spec: CameraSettingSpec): CameraSettingSpec? =
        CameraCatalog.highSpeedEntry(camera, spec.id)?.takeIf { HIGH_SPEED_WITHHELD.any(spec.id::endsWith) }

    private fun unavailable(state: AppState, withheld: CameraSettingSpec): Reduction {
        val reason = withheld.note?.takeIf(String::isNotBlank) ?: "No working camera pipeline is available."
        return warning(state, "${withheld.label}$UNAVAILABLE_NOTE$reason")
    }

    /**
     * The native demotion rule (ProVideoPresenter.onStartPreviewCompleted): raising the frame
     * rate past a manual shutter demotes the shutter to the slowest rung the new frame period
     * admits — 1/30 at 30 fps becomes 1/60 at 60 fps — rather than leaving a value the dial can
     * no longer show. Without it the stored value falls off the clipped ladder, the HUD keeps
     * printing it, and the next detent resolves from index 0, which is Auto.
     */
    private fun demoteShutterToFramePeriod(camera: CameraState, frameRateSettingId: String): CameraState {
        val shutterId = frameRateSettingId.substringBeforeLast('.') + ".shutter_speed"
        val current = camera.settingValues[shutterId] ?: return camera
        val ns = CameraCatalog.shutterOptionNanos(current) ?: return camera
        val capNs = CameraCatalog.videoShutterCapNs(camera) ?: return camera
        if (ns <= capNs) return camera
        val admitted = CameraCatalog.shutterLadder.filter { rung ->
            CameraCatalog.shutterOptionNanos(rung)?.let { it <= capNs } == true
        }
        val demoted = CameraCatalog.nearestShutterOption(capNs, admitted) ?: return camera
        return camera.copy(settingValues = camera.settingValues + (shutterId to demoted))
    }

    /**
     * Meter-seeded auto-to-manual handoff for any future non-circular Auto slider. ISO, shutter,
     * WB and EV bypass this helper because their physical wheel contract is an exact ring.
     */
    private fun seededManualValue(
        camera: CameraState,
        spec: CameraSettingSpec,
        currentValue: String,
        step: Int,
    ): String? {
        if (currentValue != "Auto" || step == 0) return null
        return CameraCatalog.meteredSeedValue(camera, spec)
    }

    private fun advanceOption(currentValue: String, options: List<String>, step: Int, wrap: Boolean = false): String {
        if (options.isEmpty()) {
            return currentValue
        }
        val currentIndex = options.indexOf(currentValue).takeIf { it >= 0 } ?: 0
        val nextIndex = if (wrap) {
            ((currentIndex + step) % options.size + options.size) % options.size
        } else {
            (currentIndex + step).coerceIn(0, options.lastIndex)
        }
        return options[nextIndex]
    }

    internal companion object {
        const val HIGH_SPEED_FPS_MIN = 100
        /** Joins a setting's name to the reason it cannot be changed. */
        private const val UNAVAILABLE_NOTE = " is unavailable — "
        /** The settings a rate of 100 fps or more may withhold. */
        private val HIGH_SPEED_WITHHELD = listOf(".log", ".hdr", ".super_steady", ".focus_peaking",
            ".video_stabilization", ".exposure_display", ".iso", ".shutter_speed", ".manual_focus", ".white_balance", ".filters")
        const val ALBUM_GRID_COLUMNS = GALLERY_ALBUM_COLUMNS
        const val MEDIA_GRID_COLUMNS = GALLERY_MEDIA_COLUMNS
        const val MAX_RENAME_LENGTH = 96

        /** Fastest ramp cadence: one frame. Slower ladders stretch the interval instead. */
        const val FOCUS_RAMP_TICK_MS = 16L

        /**
         * Ceiling on ticks drained per frame — 8 per 16 ms is 500 core dispatches a second.
         *
         * That is exactly the peak the 101-rung ladder already reached, so doubling focus to 201
         * rungs costs nothing per second; it also halves the app's true peak, since the 162-rung
         * exposure ladder was running at 1000/s. Safe against truncating the tail of a spin only
         * because [ButtonEventNormalizer]'s repeat-continuation window floors the gap between
         * wheel events; shortening that window invalidates this cap.
         */
        const val MAX_TICKS_PER_FRAME = 20

        /**
         * How much longer than the observed wheel cadence a detent's distance is spread over.
         *
         * Pure margin against an irregular wheel: at 1.0 the drain runs dry the moment an event
         * arrives late, which is the stall. The cost is a tail — after the hand stops, the
         * remaining quarter-detent keeps arriving for about a quarter of a wheel period.
         */
        const val UNDER_RUN = 1.15

        /**
         * Longest inter-detent gap treated as a continuous turn. Beyond this the diver has
         * stopped and started again, so the next detent is paced as a fresh press rather than
         * from a stale timestamp.
         */
        const val MAX_WHEEL_GAP_MS = 1_000L

        /**
         * Silence after which the next detent counts as a deliberate single increment rather
         * than part of a turn.
         *
         * This has to clear the SLOWEST continuous turn, not a typical one. At 900 ms it did
         * not: a deliberately slow turn has gaps that long, so every one of its detents was
         * read as an isolated click, dropped to a single rung, and the turn stopped being
         * smooth. The distinction being drawn is isolated-click versus sequence, and a
         * sequence keeps arriving — so the bar belongs above any cadence a turning hand
         * produces, leaving only a real pause on the other side of it.
         */
        const val FINE_CLICK_GAP_MS = 1_800L

        /**
         * At or below this cadence the wheel is unambiguously being TURNED, so full gearing
         * applies and the sensitivity table holds exactly. Above it, gearing tapers toward a
         * single rung as the hand slows, which is the range that makes a value placeable.
         */
        const val TURN_GAP_MS = 500L

        /**
         * Floor on the gap between deliveries. Below a frame the display cannot show it anyway,
         * but going finer than 16 ms lets a fast turn arrive as several small steps across the
         * frame instead of one visible lurch, at no extra dispatch cost.
         */
        const val MIN_INTERVAL_MS = FOCUS_RAMP_TICK_MS

        /** How long the wheel must rest at a rail before further travel may enter AF. */
        const val FOCUS_AF_PAUSE_MS = 700L

        /**
         * Detents pushed against a rail, AFTER the pause, before AF is entered.
         *
         * ONE. A count above one compounds the ways a deliberate attempt can fail — a press
         * landing fractionally early, or a stray auto-repeat re-stamping the timestamp, resets
         * the run and the diver has to start over, which read as the barrier simply ignoring
         * them. The pause carries the whole burden of proving intent, and overshoot is
         * prevented separately by AF cancelling any in-flight ramp rather than by making the
         * crossing itself hard to reach. If accidental crossings return, lengthen
         * [FOCUS_AF_PAUSE_MS] rather than raising this: a longer stop is still one clear
         * gesture, whereas more presses is a sequence that can be broken.
         */
        const val AF_BREAKTHROUGH_PRESSES = 1

        /**
         * Quiet required before AF may be LEFT. Longer than the housing's auto-repeat interval
         * (~67 ms at 15 Hz) so a single held gesture cannot cross in and straight back out,
         * short enough that a genuine second input is never refused.
         */
        const val AF_EXIT_GUARD_MS = 350L

        /**
         * Wheel events the housing delivers in a fast quarter turn — the calibration anchor
         * for "quarter turn = full sweep at sensitivity 100". EMPIRICAL, not assumed: two
         * field measurements triangulate it (42 ticks at 21/event pre-dedup-fix => 2 events
         * of which half were dropped; 48 ticks at ~12/event post-fix => 4 events). The
         * housing firmware paces wheel notifications, so this is events, not physical clicks.
         */
        const val QUARTER_TURN_DETENTS = 4.0

        /**
         * Most rungs a single detent may move a VALUE ladder — ISO, shutter, white balance,
         * exposure — at sensitivity 100 and full spin. Focus is not governed by this.
         *
         * Four, sized to the NATIVE ladders these settings now carry. The native scales are
         * short and coarse by design — ISO has fifteen third-stop rungs, the Pro Video shutter
         * nineteen, white balance seventy-eight — so a native rung is already a big, visible
         * move and skipping many of them per detent would make the dial unusable. Four keeps the
         * fastest gesture worth about a stop on ISO and two on shutter while a slow click stays
         * exactly one rung; a fast spin still crosses the whole ISO dial in four detents and
         * white balance in twenty.
         *
         * Ladder-independent (a stride in RUNGS, not ladder/4) for the same reason as before:
         * tying stride to length is what once made a finer scale harder to use. Peak load is now
         * 4 x 12 detents/s = 48 dispatches a second — a third of the previous 144.
         */
        const val VALUE_MAX_DETENT_RUNGS = 4.0

        /**
         * How fast a HELD direction button walks a value ladder, in rungs per second, at the
         * bottom and the top of the sensitivity dial.
         *
         * Three a second is a readable tick the diver can stop on deliberately; sixteen crosses
         * white balance's 78 native rungs in about 5 s and the fifteen-rung ISO dial in under a
         * second — sized to the native ladders, where every rung is a real photographic step and
         * overshooting one costs a third of a stop. Ladder-independent for the reason in
         * [VALUE_MAX_DETENT_RUNGS].
         */
        const val VALUE_HELD_MIN_RUNGS_PER_SECOND = 3.0
        const val VALUE_HELD_MAX_RUNGS_PER_SECOND = 16.0

        /** A held button tops the motor up with this much run-time per repeat event. */
        const val HOLD_TOPUP_MS = 120L

        /** Wheel rate at or below which a detent is worth its minimum (fine focus). */
        const val VELOCITY_SLOW_DPS = 2.5

        /** Wheel rate at which a detent carries its full sensitivity-scaled worth. */
        const val VELOCITY_FAST_DPS = 12.0
    }

    private data class SliderMotor(
        val creditTicks: Int,
        val intervalMs: Long,
        val maxTicksPerInterval: Int,
    )

    /**
     * How many ticks a frame may spend so a detent's credit lasts until the next detent.
     *
     * The housing paces wheel notifications at only two or three a second. Draining a detent's
     * credit at the motor's top rate spent it in ~160 ms and then stood still for the remaining
     * ~300 ms, which reads as lurch-pause-lurch rather than a turn — the faster the sensitivity,
     * the bigger the lurch, because the credit grows while the wheel's cadence does not.
     * Consumption is therefore matched to production: spread the credit evenly over the gap the
     * wheel is actually delivering, and the lens moves continuously for as long as the diver
     * keeps turning. Capped by the motor's own ceiling so a genuinely fast spin still runs flat
     * out, and floored at one so it always makes progress.
     */
    /**
     * The pace a detent's distance should be delivered at, in rungs per second.
     *
     * UNDER-RUN: finishing exactly when the next detent is due leaves the pipe empty the moment
     * the wheel is slightly irregular, and the lens stalls — measured at 15-49% of every turn
     * spent stationary. Spreading over a longer window keeps distance owed when the next detent
     * lands. Self-stabilising: each gap injects R and drains R/UNDER_RUN, so the debt settles at
     * UNDER_RUN x R and the delivered rate at exactly R/gap — the gearing itself, unchanged.
     */
    private fun drainRatePerSecond(motor: SliderMotor, gapMs: Long): Double =
        motor.creditTicks.toDouble() * 1000.0 / (gapMs * UNDER_RUN)

    /**
     * Split a rate into (ticks per interval, interval) WITHOUT rounding the rate away.
     *
     * A frame can only carry a whole number of ticks, and the previous code took
     * `ceil(rate x frame)` — so a wanted 1.2 ticks/frame became 2, delivering 67% too fast,
     * emptying the pipe early and recreating the exact stall the under-run was added to prevent.
     * Raising the under-run could not help, because ceil ate the increase every time.
     *
     * The rate is what matters, so round the COUNT up and then stretch the INTERVAL to match:
     * 75 rungs/s becomes 2 ticks per 27 ms (74/s) rather than 2 per 16 ms (125/s).
     */
    private fun pacing(ratePerSecond: Double, motor: SliderMotor): Pair<Int, Long> {
        if (ratePerSecond <= 0.0) return 1 to FOCUS_RAMP_TICK_MS
        // Smoothest delivery for a given rate is the SMALLEST batch that fits: one rung as often
        // as needed, rather than eight rungs every 16 ms with a wait between. Same rungs per
        // second and the same dispatch cost, but the lens moves in 0.005 steps instead of 0.04
        // ones. Only widen the batch when the interval would fall below the floor.
        var ticks = 1
        var interval = kotlin.math.round(1000.0 / ratePerSecond).toLong()
        while (interval < MIN_INTERVAL_MS && ticks < motor.maxTicksPerInterval) {
            ticks++
            interval = kotlin.math.round(ticks * 1000.0 / ratePerSecond).toLong()
        }
        return ticks to interval.coerceAtLeast(MIN_INTERVAL_MS)
    }

    /**
     * The one motor behind every slider-kind setting. Three inputs, per the field spec:
     *
     *  - **Wheel velocity**: a slow, deliberate click is always worth exactly one tick —
     *    precision survives every sensitivity — and a click's worth grows with spin speed.
     *  - **Sensitivity**: scales both a click's worth (quadratically, so below 100 the wheel
     *    is more granular and the far end costs more turns) and the playback rate (the full
     *    ladder plays in ~450 ms at 100, stretching toward ~2.4 s at the bottom).
     *  - **The ladder itself**: everything is proportional to the setting's own option count,
     *    so a quarter turn at sensitivity 100 sweeps ISO's nine rungs and focus's two hundred
     *    and one alike, end to end.
     *
     * Held buttons don't deposit distance per event; they top the motor up with enough ticks
     * to run continuously until the next repeat arrives — smooth motion at the sensitivity's
     * full rate, stopping when the button does.
     */
    /**
     * Which gearing law a slider obeys. Focus and the value ladders want opposite things.
     *
     * [Continuous] is focus: a pull through a physical range, where the diver's target is a
     * PLANE and the rungs are only how finely it is sampled. Sweeping the whole scale in a
     * quarter turn is the right feel, and its arithmetic is signed off — nothing here may
     * change it.
     *
     * [Discrete] is ISO, shutter, white balance and exposure: ladders whose rungs are NAMED
     * values the diver means to land on. "ISO 400" is a destination, not a position along a
     * pull, so a detent that moves twenty-two rungs makes the setting unusable however smooth
     * it feels.
     */
    private enum class SliderLaw { Continuous, Discrete }

    private fun sliderMotorFor(
        usableTicks: Int,
        sensitivity: SliderSensitivity,
        gapMs: Long,
        held: Boolean,
        law: SliderLaw = SliderLaw.Continuous,
    ): SliderMotor {
        val perTickMs = when (law) {
            // Re-centred by field calibration: the full-sweep-per-quarter-turn feel lives at the
            // MIDPOINT (50), with real headroom above it — 100 plays the ladder in ~220 ms.
            //
            // Double, not integer, division. Truncating here made the pace depend on ladder
            // length: once focus doubled to 201 rungs, level 1 played its sweep in 1608 ms
            // instead of the nominal 2400 ms, because 2400/201 floored to 11 rather than 11.94.
            SliderLaw.Continuous -> {
                val sweepMs = (2400L - (sensitivity.level - 1) * 40L).coerceAtLeast(220L)
                (sweepMs.toDouble() / usableTicks.coerceAtLeast(1)).coerceAtLeast(0.001)
            }
            // A RATE, not a sweep — the same reason the detent stride is a rung count.
            //
            // Pacing a value ladder by "play the whole thing in N ms" has the ladder-length
            // pathology in its other form: a held button would walk white balance's 113 rungs
            // and exposure's 41 in the same 220 ms at full sensitivity, so the finer scale would
            // scroll nearly three times faster and be that much harder to stop on. Fixing the
            // rungs PER SECOND instead makes a held button feel identical on every value ladder
            // and makes a longer ladder simply take longer to cross, which is what a diver
            // expects.
            SliderLaw.Discrete -> {
                val sensNorm = (sensitivity.level - 1) / 99.0
                val rungsPerSecond = VALUE_HELD_MIN_RUNGS_PER_SECOND +
                    (VALUE_HELD_MAX_RUNGS_PER_SECOND - VALUE_HELD_MIN_RUNGS_PER_SECOND) *
                    (sensNorm * sensNorm)
                (1000.0 / rungsPerSecond).coerceAtLeast(0.001)
            }
        }
        val intervalMs: Long
        val maxTicks: Int
        if (perTickMs >= FOCUS_RAMP_TICK_MS) {
            intervalMs = perTickMs.toLong()
            maxTicks = 1
        } else {
            maxTicks = kotlin.math.ceil(FOCUS_RAMP_TICK_MS / perTickMs).toInt()
                .coerceIn(1, MAX_TICKS_PER_FRAME)
            // Stretch the interval so the ladder still plays in sweepMs. Where the burst is
            // capped the 16 ms floor takes over and the sweep runs a little longer than
            // nominal — that is the deliberate trade for holding the dispatch rate down.
            intervalMs = kotlin.math.max(
                FOCUS_RAMP_TICK_MS,
                kotlin.math.round(maxTicks * perTickMs).toLong(),
            )
        }
        val credit = if (held) {
            (((HOLD_TOPUP_MS + intervalMs - 1) / intervalMs).toInt() * maxTicks).coerceAtLeast(1)
        } else {
            // Turn RATE, as a smooth ramp rather than a staircase — this is the wheel's
            // analogue of the native slider, where a faster drag traverses more of the
            // ruler for the same gesture. Linear, not exponential: the diver must still be
            // able to land on a value with gloves on.
            val detentsPerSecond = if (gapMs <= 0L) VELOCITY_FAST_DPS else 1000.0 / gapMs
            val velocity = ((detentsPerSecond - VELOCITY_SLOW_DPS) /
                (VELOCITY_FAST_DPS - VELOCITY_SLOW_DPS)).coerceIn(0.0, 1.0)
            val perDetent = when (law) {
                SliderLaw.Continuous -> {
                    // Above the midpoint the velocity gate progressively stands down, and at 100
                    // it stands down COMPLETELY: a quarter turn spends the whole ladder however
                    // slowly the diver turns. Previously this floor topped out at 0.35, so an
                    // unhurried quarter turn carried only ~58% of nominal worth and stalled
                    // around the middle of the scale — the diver chose raw sensitivity, and gets
                    // it. The one-tick precision guarantee remains absolute at and below 50,
                    // where the floor is still zero.
                    //
                    // This stand-down is exactly what a VALUE ladder must not have, which is why
                    // it lives in this branch and not above the `when`: it is the reason the
                    // wheel could reach only four of white balance's seventy-eight kelvin rungs.
                    val sensFloor = ((sensitivity.level - 50).coerceAtLeast(0) / 50.0)
                        .let { it * it }
                    val effectiveVelocity = maxOf(velocity, sensFloor)
                    // Sensitivity 100 spends the WHOLE ladder in one quarter turn, and not a step
                    // more: perDetent = ladder / quarter-turn detents. Below that it falls away
                    // quadratically, so mid-scale is a full turn end to end and the low end is a
                    // fine-focus vernier — while the one-step-per-detent floor guarantees every
                    // 0.01 remains reachable at any sensitivity.
                    val sensFactor = (sensitivity.level / 100.0).let { it * it }
                    usableTicks / QUARTER_TURN_DETENTS * sensFactor * effectiveVelocity
                }
                // ONE DETENT IS ONE VALUE, and everything else is added on top of that.
                //
                // Two changes from the focus law, and both are needed:
                //
                // The BASE is 1 instead of 0, and the ceiling is a fixed number of rungs
                // instead of ladder/quarter-turn. Tying the stride to the ladder's LENGTH is
                // what made these settings unusable: the same wheel gesture moved 3 rungs when
                // white balance had 10 and 20 once it had 78, so making a scale finer made it
                // harder to use — exactly backwards. A stride measured in rungs means a longer
                // ladder buys resolution and costs nothing else.
                //
                // The velocity gate is NOT stood down at high sensitivity. Focus lets
                // sensitivity 100 sweep the range however slowly the hand moves, and that is
                // precisely what stops a value landing: at 100 the stride was pinned to its
                // maximum at every speed, so white balance could only ever reach four of its
                // kelvin rungs and ISO skipped twenty-one values at a time. Here speed is the
                // only accelerator, so a slow, deliberate click is exactly one rung at EVERY
                // sensitivity — the precision guarantee is absolute rather than conditional —
                // and sensitivity sets how much a fast spin is worth on top.
                //
                // [VALUE_MAX_DETENT_RUNGS] is 4, sized to the native third-stop/half-stop
                // ladders: about a stop per detent at full sensitivity and full speed.
                SliderLaw.Discrete -> {
                    val sensNorm = (sensitivity.level - 1) / 99.0
                    1.0 + (VALUE_MAX_DETENT_RUNGS - 1) * (sensNorm * sensNorm) * velocity
                }
            }
            // Round UP, so the quarter-turn guarantee is exact rather than one step short of
            // the rail (a ladder rarely divides evenly by the quarter-turn detent count).
            kotlin.math.ceil(kotlin.math.max(1.0, perDetent)).toInt()
        }
        return SliderMotor(credit, intervalMs, maxTicks)
    }

    /** The wheel's step over a focus scale, honouring the per-mode Wheel Direction choice. */
    private fun focusAwareStep(camera: CameraState, spec: CameraSettingSpec, base: Int): Int =
        if (spec.id.endsWith(".manual_focus") && CameraCatalog.focusWheelReversed(camera)) -base else base

    private fun cycleSensitivity(current: SliderSensitivity, step: Int): SliderSensitivity {
        return SliderSensitivity.of(current.level + step)
    }

    private fun editTargetsFor(camera: CameraState, spec: CameraSettingSpec): List<SliderEditTarget> {
        val targets = mutableListOf(SliderEditTarget.Value)
        if (spec.supportsSensitivity) {
            targets += SliderEditTarget.Sensitivity
        }
        if (focusAssistSpec(camera, spec) != null) {
            targets += SliderEditTarget.FocusAssist
        }
        if (focusCurveSpec(camera, spec) != null) {
            targets += SliderEditTarget.FocusCurve
        }
        if (spec.id.endsWith(".manual_focus")) {
            targets += SliderEditTarget.FocusDirection
            targets += SliderEditTarget.FocusRampIn
            targets += SliderEditTarget.FocusRampOut
        }
        return targets
    }

    private fun focusAssistSpec(camera: CameraState, focusSpec: CameraSettingSpec): CameraSettingSpec? {
        val assistSettingId = CameraCatalog.focusAssistSettingId(focusSpec.id) ?: return null
        return CameraCatalog.settingsFor(camera.activeMode, camera.deviceVariant)
            .firstOrNull { it.id == assistSettingId }
    }

    private fun focusCurveSpec(camera: CameraState, focusSpec: CameraSettingSpec): CameraSettingSpec? {
        val curveSettingId = CameraCatalog.focusCurveSettingId(focusSpec.id) ?: return null
        return CameraCatalog.settingsFor(camera.activeMode, camera.deviceVariant)
            .firstOrNull { it.id == curveSettingId }
    }

    private fun supportsManualFocusForSelectedLens(
        camera: CameraState,
        @Suppress("UNUSED_PARAMETER") focusSpec: CameraSettingSpec,
    ): Boolean {
        // Determine the current lens from state
        val lensSettingId = when (camera.activeMode) {
            CameraModeId.Photo -> "photo.lens"
            CameraModeId.Pro -> "pro.lens"
            CameraModeId.ExpertRaw -> "expert.lens"
            CameraModeId.ProVideo -> "pro_video.lens"
            CameraModeId.PortraitVideo -> "portrait_video.lens"
            CameraModeId.Hyperlapse -> "hyperlapse.lens"
            CameraModeId.SlowMotion -> "slow_motion.lens"
            else -> return true
        }
        val currentLens = camera.settingValues[lensSettingId] ?: "Auto"
        // The S24 0.6x ultra-wide reports LENS_INFO_MINIMUM_FOCUS_DISTANCE = 0.0 and has no
        // focus actuator. Keep the stored focus value for the next focus-capable lens, but do not
        // present housing detents as successful optical changes on fixed-focus hardware.
        if (currentLens == "0.6x" || currentLens == "fixed") return false
        return camera.capabilities?.manualFocusSupported != false
    }



    private fun cameraEffectForSetting(settingId: String, value: String): CameraCommand? = when (settingId) {
        "photo.flash",
        "portrait.flash",
        "expert.flash",
        "pro.flash",
        "night.flash",
        "burst.flash",
        "video.flash",
        "pro_video.flash",
        "hyperlapse.flash",
        "portrait_video.flash",
        "slow_motion.flash" -> CameraCommand.SetFlashMode(value)
        "photo.lens",
        "portrait.lens",
        "food.lens",
        "pro.lens",
        "expert.lens",
        "video.lens",
        "pro_video.lens",
        "night.lens",
        "panorama.lens",
        "burst.lens",
        "single_take.lens",
        "hyperlapse.lens",
        "portrait_video.lens",
        "slow_motion.lens",
        "dual_record.lens",
        "night_video.lens" -> CameraCommand.SwitchLens(value)
        "photo.zoom_level",
        "video.zoom" -> parseZoom(value)?.let { CameraCommand.SetZoom(it) }
        "photo.megapixels",
        "expert.megapixels",
        "night.megapixels",
        "burst.megapixels",
        "single_take.megapixels",
        "video.megapixels" -> CameraCommand.SetPhotoResolution(value)
        "photo.save_format",
        "expert.save_format",
        "pro.save_format" -> CameraCommand.SetCaptureFormat(value)
        "pro.iso",
        "expert.iso",
        "pro_video.iso" -> value.toIntOrNull()?.let { CameraCommand.SetIso(it) }
        "pro.shutter_speed",
        "expert.shutter_speed",
        "pro_video.shutter_speed" -> parseShutterSpeedNs(value)?.let { CameraCommand.SetShutterSpeedNs(it) }
        "pro.white_balance",
        "expert.white_balance",
        "pro_video.white_balance" -> value.removeSuffix("K").toIntOrNull()?.let { CameraCommand.SetWhiteBalanceKelvin(it) }
        // Manual focus reaches the lens through STATE, never through an effect — the runtime
        // controller has no SetManualFocus branch, so this only ever fell through `else -> Unit`.
        // Emitting it still made outcome.effects non-empty on every one of up to 1250 rungs a
        // second, and that alone opened the whole effects pipeline in the ViewModel, including a
        // Dispatchers.IO coroutine per rung — measured costlier than the reducer dispatch it
        // accompanied, and it kept a second core out of idle for the length of a spin.
        "photo.manual_focus",
        "pro.manual_focus",
        "expert.manual_focus",
        "pro_video.manual_focus",
        "portrait_video.manual_focus",
        "hyperlapse.manual_focus" -> null
        "photo.exposure_compensation",
        "portrait.exposure",
        "food.exposure",
        "panorama.exposure",
        "hyperlapse.exposure",
        "pro.exposure_value",
        "expert.exposure_value",
        "video.exposure",
        "night.exposure",
        "portrait_video.exposure",
        "slow_motion.exposure",
        "macro.exposure",
        "pro_video.exposure_value" -> parseExposureCompensation(value)?.let { CameraCommand.SetExposureCompensation(it) }
        "photo.focus_peaking",
        "expert.focus_peaking",
        "pro.focus_peaking",
        "pro_video.focus_peaking",
        "portrait_video.focus_peaking",
        "hyperlapse.focus_peaking" -> CameraCommand.ToggleFocusPeaking
        "photo.focus_curve",
        "expert.focus_curve",
        "pro.focus_curve",
        "pro_video.focus_curve",
        "portrait_video.focus_curve",
        "hyperlapse.focus_curve" -> null // Focus curve is handled locally in the app, no camera command needed
        "photo.hdr_log",
        "panorama.hdr_log" -> CameraCommand.SetHdrLogMode(value)
        "video.hdr",
        "night_video.hdr",
        "portrait_video.hdr",
        "slow_motion.hdr" -> CameraCommand.SetHdrLogMode(if (value == "On") "HDR" else "Off")
        "night_video.log" -> CameraCommand.SetHdrLogMode(if (value == "On") "LOG" else "Off")
        "photo.filters",
        "pro.filters",
        "video.filters" -> CameraCommand.SetFilter(value)
        else -> null
    }

    private fun parseZoom(value: String): Double? = value.removeSuffix("x").toDoubleOrNull()

    private fun parseManualFocus(value: String): Double? {
        return if (value == "AF") 0.0 else value.toDoubleOrNull()
    }

    private fun parseExposureCompensation(value: String): Double? =
        // "Auto" is the explicit zero-offset entry: auto-exposure with no compensation.
        if (value == "Auto") 0.0 else value.replace("+", "").toDoubleOrNull()

    /**
     * One parser, [CameraCatalog.shutterOptionNanos], shared with capability clipping and with
     * the runtime controller. A private near-copy here disagreed about bare-seconds labels, and a
     * label that clipping accepted but this rejected produced no effect at all — the strip showed
     * a manual shutter while the sensor stayed on auto-exposure.
     */
    private fun parseShutterSpeedNs(value: String): Long? = CameraCatalog.shutterOptionNanos(value)

    /** Only an enabled audio control makes microphone permission a recording prerequisite. */
    private fun recordingAudioRequired(camera: CameraState): Boolean {
        val audio = CameraCatalog.settingsFor(camera)
            .firstOrNull { it.id.endsWith(".audio_recording") }
            ?: return false
        return CameraCatalog.currentValue(camera, audio) == "On"
    }

    private fun emitCameraEffect(state: AppState, command: CameraCommand): Reduction {
        return if (!state.permissions.camera) {
            warning(state, "Camera Permission: Disabled")
        } else {
            Reduction(
                state = state,
                effects = listOf(PlatformEffect.ExecuteCamera(command)),
            )
        }
    }

    private fun mergeSafetyResult(state: AppState, result: SafetyMachineResult): Reduction {
        // When the machine clears its own warning, the banner that warning produced has to go
        // with it — otherwise a resolved seal warning outlives the condition. Warnings from
        // other subsystems (BLE, permissions) are left alone.
        val safetyWarningCleared = state.safety.warning != null && result.state.warning == null
        val carriedWarning = state.lastWarning
            .takeUnless {
                (safetyWarningCleared && it == state.safety.warning) ||
                    isInformationalVacuumRestoreNote(it)
            }

        val nextState = state.copy(
            safety = result.state,
            // SafetyMachineResult.note is diagnostic narration, not a warning. Promoting a
            // successful restart-adoption note into lastWarning rendered it as a full-width
            // amber camera failure banner indefinitely. Only a real SafetyState.warning belongs
            // on that surface; notes remain available in Reduction.notes and diagnostics logs.
            lastWarning = result.state.warning ?: carriedWarning,
        )
        return Reduction(
            state = nextState,
            effects = result.effects,
            notes = listOfNotNull(result.note),
        )
    }

    private fun isInformationalVacuumRestoreNote(message: String?): Boolean =
        message?.startsWith("Verified vacuum held across restart") == true

    private fun reduceGalleryGrid(state: AppState, command: GalleryCommand): Reduction {
        val gallery = state.gallery
        return when (command) {
            GalleryCommand.NavigateUp -> navigateGalleryGrid(state, gallery, rowDelta = -1)
            GalleryCommand.NavigateDown -> navigateGalleryGrid(state, gallery, rowDelta = 1)
            GalleryCommand.NavigateLeft -> navigateGalleryGrid(state, gallery, columnDelta = -1)
            GalleryCommand.NavigateRight -> navigateGalleryGrid(state, gallery, columnDelta = 1)
            GalleryCommand.Confirm -> confirmGallerySelection(state, gallery)
            GalleryCommand.Back -> backFromGallery(state, gallery)
            GalleryCommand.InitiateDelete -> initiateGalleryDelete(state, gallery)
            GalleryCommand.CreateFolder -> beginCreateAlbum(state, gallery)
            GalleryCommand.DeleteFolder -> beginDeleteAlbum(state, gallery)

            is GalleryCommand.ActivateBrowserAction -> {
                if (gallery.viewMode == GalleryViewMode.Browser) {
                    activateBrowserAction(state, gallery, command.action)
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.ActivateAlbumAction -> {
                if (gallery.viewMode == GalleryViewMode.AlbumActions) {
                    activateAlbumAction(
                        state,
                        gallery.copy(albumAction = command.action),
                        command.action,
                    )
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.ActivateMediaAction -> {
                if (gallery.viewMode == GalleryViewMode.MediaActions) {
                    activateMediaAction(
                        state,
                        gallery.copy(mediaAction = command.action),
                        command.action,
                    )
                } else {
                    Reduction(state = state)
                }
            }

            is GalleryCommand.OpenItem -> openGalleryItem(state, gallery, command.index)
            is GalleryCommand.ActivatePreviewAction -> {
                if (gallery.viewMode == GalleryViewMode.Preview) {
                    activatePreviewAction(state, gallery.copy(previewAction = command.action), command.action)
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.SelectOption -> {
                if (gallery.viewMode == GalleryViewMode.Options && command.index in 0..2) {
                    activateGalleryOption(state, gallery.copy(optionIndex = command.index), command.index)
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.SelectMoveTarget -> {
                if (gallery.viewMode == GalleryViewMode.Move && command.index in gallery.moveTargets.indices) {
                    confirmGallerySelection(state, gallery.copy(moveTargetIndex = command.index))
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.SelectConfirmation -> {
                if (
                    gallery.viewMode in setOf(
                        GalleryViewMode.ConfirmDelete,
                        GalleryViewMode.ConfirmFolderDelete,
                        GalleryViewMode.CreateFolder,
                    ) && command.index in 0..1
                ) {
                    confirmGallerySelection(state, gallery.copy(confirmButtonIndex = command.index))
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.SetRenameDraft -> {
                if (gallery.viewMode == GalleryViewMode.Rename) {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(renameDraft = command.value.take(MAX_RENAME_LENGTH)),
                        ),
                    )
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.SetFolderName -> {
                if (gallery.viewMode == GalleryViewMode.CreateFolder) {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(folderName = command.value.take(MAX_RENAME_LENGTH)),
                        ),
                    )
                } else {
                    Reduction(state = state)
                }
            }
            is GalleryCommand.LoadItems -> {
                val wasEmpty = gallery.items.isEmpty()
                val selectedItem = gallery.items.getOrNull(gallery.selectedIndex)
                val matchingIndex = selectedItem?.let { selected ->
                    command.items.indexOfFirst { candidate ->
                        if (selected.contentUri.isNotBlank()) {
                            candidate.contentUri == selected.contentUri
                        } else {
                            candidate.id == selected.id && candidate.isVideo == selected.isVideo
                        }
                    }
                } ?: -1
                val nextIndex = when {
                    gallery.pendingMutation == GalleryMutation.CreateAlbum -> 0
                    gallery.pendingMutation == GalleryMutation.Delete &&
                        gallery.confirmationReturnToPreview -> {
                        // At the same index the following item has shifted into the deleted
                        // item's slot. Deleting the last item wraps explicitly to the first.
                        if (gallery.selectedIndex < command.items.size) gallery.selectedIndex else 0
                    }
                    matchingIndex >= 0 -> matchingIndex
                    else -> gallery.selectedIndex.coerceIn(0, command.items.lastIndex.coerceAtLeast(0))
                }
                val isEmpty = command.items.isEmpty()
                val focusLoadedGrid = !isEmpty && (
                    gallery.pendingMutation == GalleryMutation.CreateAlbum ||
                        (wasEmpty && !gallery.browserBackFocused && gallery.browserAction == null)
                    )
                Reduction(
                    state = state.copy(
                        gallery = gallery.copy(
                            items = command.items,
                            selectedIndex = nextIndex,
                            browserBackFocused = when {
                                isEmpty -> true
                                focusLoadedGrid -> false
                                else -> gallery.browserBackFocused
                            },
                            browserAction = when {
                                isEmpty -> GalleryBrowserAction.Back
                                focusLoadedGrid -> null
                                else -> gallery.browserAction
                            },
                        ),
                    ),
                )
            }
            is GalleryCommand.LoadMoveTargets -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        moveTargets = command.items.filter { it.isFolder && it.path != gallery.currentFolder },
                        moveTargetIndex = 0,
                    ),
                ),
            )
            is GalleryCommand.SetExifLines -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        previewExifLines = command.lines,
                        detailsLineIndex = gallery.detailsLineIndex.coerceIn(
                            0,
                            command.lines.lastIndex.coerceAtLeast(0),
                        ),
                    ),
                ),
            )
            is GalleryCommand.OperationSucceeded -> {
                val deletedPreviewHasNext = gallery.pendingMutation == GalleryMutation.Delete &&
                    gallery.confirmationReturnToPreview && gallery.items.isNotEmpty()
                val returnMode = when (gallery.pendingMutation) {
                    GalleryMutation.Rename -> GalleryViewMode.Preview
                    GalleryMutation.Delete -> if (deletedPreviewHasNext) {
                        GalleryViewMode.Preview
                    } else {
                        GalleryViewMode.Browser
                    }
                    GalleryMutation.Move, GalleryMutation.CreateAlbum -> GalleryViewMode.Browser
                    null -> gallery.viewMode
                }
                Reduction(
                    state = state.copy(
                        gallery = gallery.copy(
                            viewMode = returnMode,
                            pendingMutation = null,
                            operationMessage = command.message,
                            confirmButtonIndex = 1,
                            previewAction = if (deletedPreviewHasNext) {
                                GalleryPreviewAction.Delete
                            } else {
                                gallery.previewAction
                            },
                            previewExifLines = if (deletedPreviewHasNext) emptyList() else gallery.previewExifLines,
                            detailsVisible = if (deletedPreviewHasNext) false else gallery.detailsVisible,
                            videoPlaying = if (deletedPreviewHasNext) false else gallery.videoPlaying,
                            confirmationReturnToPreview = false,
                            confirmationReturnToMediaActions = false,
                            folderDeleteReturnToActions = false,
                            moveTargets = emptyList(),
                            renameDraft = "",
                        ),
                    ),
                )
            }
            is GalleryCommand.OperationFailed -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        pendingMutation = null,
                        operationMessage = command.message,
                    ),
                ),
            )
        }
    }

    private fun navigateGalleryGrid(
        state: AppState,
        gallery: GalleryState,
        rowDelta: Int = 0,
        columnDelta: Int = 0,
    ): Reduction = when (gallery.viewMode) {
        GalleryViewMode.Browser -> {
            val showingAlbums = gallery.currentFolder == null
            val columns = if (showingAlbums) ALBUM_GRID_COLUMNS else MEDIA_GRID_COLUMNS
            val activeAction = gallery.browserAction
                ?: GalleryBrowserAction.Back.takeIf { gallery.browserBackFocused }
            when {
                activeAction != null -> {
                    if (gallery.items.isEmpty()) {
                        val nextAction = if (
                            showingAlbums &&
                            activeAction == GalleryBrowserAction.Back &&
                            columnDelta > 0
                        ) {
                            GalleryBrowserAction.CreateAlbum
                        } else {
                            GalleryBrowserAction.Back
                        }
                        Reduction(
                            state = state.copy(
                                gallery = gallery.copy(
                                    selectedIndex = 0,
                                    browserBackFocused = nextAction == GalleryBrowserAction.Back,
                                    browserAction = nextAction,
                                ),
                            ),
                        )
                    } else if (rowDelta != 0) {
                        val nextIndex = if (rowDelta < 0) {
                            0
                        } else {
                            gallery.items.lastIndex.coerceAtLeast(0)
                        }
                        Reduction(
                            state = state.copy(
                                gallery = gallery.copy(
                                    selectedIndex = nextIndex,
                                    browserBackFocused = false,
                                    browserAction = null,
                                ),
                            ),
                        )
                    } else {
                        when {
                            activeAction == GalleryBrowserAction.Back &&
                                columnDelta < 0 &&
                                gallery.items.isNotEmpty() -> returnToAnchoredGridRow(
                                state = state,
                                gallery = gallery,
                                columns = columns,
                                selectRightEdge = false,
                            )
                            activeAction == GalleryBrowserAction.Back &&
                                columnDelta > 0 &&
                                showingAlbums -> Reduction(
                                state = state.copy(
                                    gallery = gallery.copy(
                                        browserBackFocused = false,
                                        browserAction = GalleryBrowserAction.CreateAlbum,
                                    ),
                                ),
                            )
                            columnDelta > 0 && gallery.items.isNotEmpty() -> returnToAnchoredGridRow(
                                state = state,
                                gallery = gallery,
                                columns = columns,
                                selectRightEdge = true,
                            )
                            else -> {
                                val actions = galleryBrowserActions(showingAlbums)
                                val currentIndex = actions.indexOf(activeAction).coerceAtLeast(0)
                                val nextAction = actions[(currentIndex + columnDelta).coerceIn(0, actions.lastIndex)]
                                Reduction(
                                    state = state.copy(
                                        gallery = gallery.copy(
                                            browserBackFocused = nextAction == GalleryBrowserAction.Back,
                                            browserAction = nextAction,
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
                navigationLeavesGalleryGrid(
                    current = gallery.selectedIndex,
                    count = gallery.items.size,
                    columns = columns,
                    rowDelta = rowDelta,
                    columnDelta = columnDelta,
                ) -> {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                browserBackFocused = true,
                                browserAction = GalleryBrowserAction.Back,
                            ),
                        ),
                    )
                }
                else -> {
                    val next = moveGalleryGridSelection(
                        current = gallery.selectedIndex,
                        count = gallery.items.size,
                        columns = columns,
                        rowDelta = rowDelta,
                        columnDelta = columnDelta,
                    )
                    Reduction(state = state.copy(gallery = gallery.copy(selectedIndex = next)))
                }
            }
        }
        GalleryViewMode.AlbumActions -> {
            val actions = GalleryAlbumAction.entries
            val delta = if (columnDelta != 0) columnDelta else rowDelta
            val currentIndex = actions.indexOf(gallery.albumAction).coerceAtLeast(0)
            val nextAction = actions[(currentIndex + delta).coerceIn(0, actions.lastIndex)]
            Reduction(state = state.copy(gallery = gallery.copy(albumAction = nextAction)))
        }
        GalleryViewMode.MediaActions -> {
            val actions = GalleryMediaAction.entries
            val delta = if (columnDelta != 0) columnDelta else rowDelta
            val currentIndex = actions.indexOf(gallery.mediaAction).coerceAtLeast(0)
            val nextAction = actions[(currentIndex + delta).coerceIn(0, actions.lastIndex)]
            Reduction(state = state.copy(gallery = gallery.copy(mediaAction = nextAction)))
        }
        GalleryViewMode.Preview -> {
            if (gallery.detailsVisible && rowDelta != 0) {
                val nextLine = (gallery.detailsLineIndex + rowDelta).coerceIn(
                    0,
                    gallery.previewExifLines.lastIndex.coerceAtLeast(0),
                )
                Reduction(
                    state = state.copy(
                        gallery = gallery.copy(detailsLineIndex = nextLine),
                    ),
                )
            } else {
                val nextAction = if (columnDelta != 0) {
                    shiftPreviewAction(gallery, columnDelta)
                } else {
                    gallery.previewAction
                }
                Reduction(state = state.copy(gallery = gallery.copy(previewAction = nextAction)))
            }
        }
        GalleryViewMode.Options -> {
            val delta = if (rowDelta != 0) rowDelta else columnDelta
            Reduction(
                state = state.copy(
                    gallery = gallery.copy(optionIndex = (gallery.optionIndex + delta).coerceIn(0, 2)),
                ),
            )
        }
        GalleryViewMode.Move -> {
            val next = moveGalleryGridSelection(
                current = gallery.moveTargetIndex,
                count = gallery.moveTargets.size,
                columns = ALBUM_GRID_COLUMNS,
                rowDelta = rowDelta,
                columnDelta = columnDelta,
            )
            Reduction(state = state.copy(gallery = gallery.copy(moveTargetIndex = next)))
        }
        GalleryViewMode.ConfirmDelete,
        GalleryViewMode.ConfirmFolderDelete,
        GalleryViewMode.CreateFolder,
        -> Reduction(
            state = state.copy(
                gallery = gallery.copy(confirmButtonIndex = if (gallery.confirmButtonIndex == 0) 1 else 0),
            ),
        )
        GalleryViewMode.Rename -> Reduction(state = state)
    }

    private fun returnToAnchoredGridRow(
        state: AppState,
        gallery: GalleryState,
        columns: Int,
        selectRightEdge: Boolean,
    ): Reduction {
        val safeIndex = gallery.selectedIndex.coerceIn(0, gallery.items.lastIndex)
        val rowStart = (safeIndex / columns) * columns
        val rowEnd = minOf(rowStart + columns - 1, gallery.items.lastIndex)
        return Reduction(
            state = state.copy(
                gallery = gallery.copy(
                    selectedIndex = if (selectRightEdge) rowEnd else rowStart,
                    browserBackFocused = false,
                    browserAction = null,
                ),
            ),
        )
    }

    private fun confirmGallerySelection(state: AppState, gallery: GalleryState): Reduction {
        return when (gallery.viewMode) {
            GalleryViewMode.Browser -> {
                val action = gallery.browserAction
                    ?: GalleryBrowserAction.Back.takeIf { gallery.browserBackFocused }
                if (action != null) {
                    activateBrowserAction(state, gallery, action)
                } else {
                    openGalleryItem(state, gallery, gallery.selectedIndex)
                }
            }
            GalleryViewMode.AlbumActions -> activateAlbumAction(
                state,
                gallery,
                gallery.albumAction,
            )
            GalleryViewMode.MediaActions -> activateMediaAction(
                state,
                gallery,
                gallery.mediaAction,
            )
            GalleryViewMode.Preview -> activatePreviewAction(state, gallery, gallery.previewAction)
            GalleryViewMode.Options -> activateGalleryOption(state, gallery, gallery.optionIndex)
            GalleryViewMode.Move -> {
                if (gallery.pendingMutation != null) return Reduction(state = state)
                val item = gallery.items.getOrNull(gallery.selectedIndex) ?: return Reduction(state = state)
                val target = gallery.moveTargets.getOrNull(gallery.moveTargetIndex) ?: return Reduction(state = state)
                Reduction(
                    state = state.copy(
                        gallery = gallery.copy(
                            pendingMutation = GalleryMutation.Move,
                            operationMessage = "Moving ${item.name}…",
                        ),
                    ),
                    effects = listOf(PlatformEffect.MoveGalleryItem(item, target)),
                )
            }
            GalleryViewMode.Rename -> {
                if (gallery.pendingMutation != null) return Reduction(state = state)
                val item = gallery.items.getOrNull(gallery.selectedIndex) ?: return Reduction(state = state)
                val newName = gallery.renameDraft.trim()
                if (newName.isBlank() || newName == item.name) {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                viewMode = GalleryViewMode.Preview,
                                renameDraft = "",
                                operationMessage = null,
                            ),
                        ),
                    )
                } else {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                pendingMutation = GalleryMutation.Rename,
                                operationMessage = "Renaming ${item.name}…",
                            ),
                        ),
                        effects = listOf(PlatformEffect.RenameGalleryItem(item, newName)),
                    )
                }
            }
            GalleryViewMode.ConfirmDelete -> {
                if (gallery.confirmButtonIndex != 0) {
                    val returnMode = when {
                        gallery.confirmationReturnToPreview -> GalleryViewMode.Preview
                        gallery.confirmationReturnToMediaActions -> GalleryViewMode.MediaActions
                        else -> GalleryViewMode.Browser
                    }
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                viewMode = returnMode,
                                confirmButtonIndex = 1,
                                confirmationReturnToPreview = false,
                                confirmationReturnToMediaActions = false,
                            ),
                        ),
                    )
                } else {
                    if (gallery.pendingMutation != null) return Reduction(state = state)
                    val item = gallery.items.getOrNull(gallery.selectedIndex) ?: return Reduction(state = state)
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                pendingMutation = GalleryMutation.Delete,
                                operationMessage = "Deleting ${item.name}…",
                            ),
                        ),
                        effects = listOf(PlatformEffect.DeleteGalleryItem(item)),
                    )
                }
            }
            GalleryViewMode.ConfirmFolderDelete -> {
                if (gallery.confirmButtonIndex != 0) {
                    val returnMode = if (gallery.folderDeleteReturnToActions) {
                        GalleryViewMode.AlbumActions
                    } else {
                        GalleryViewMode.Browser
                    }
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                viewMode = returnMode,
                                confirmButtonIndex = 1,
                                folderDeleteReturnToActions = false,
                                operationMessage = null,
                            ),
                        ),
                    )
                } else {
                    if (gallery.pendingMutation != null) return Reduction(state = state)
                    val album = gallery.items.getOrNull(gallery.selectedIndex)
                        ?.takeIf { it.isFolder }
                        ?: return Reduction(state = state)
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                pendingMutation = GalleryMutation.Delete,
                                operationMessage = "Deleting ${album.name} and its ${album.mediaCount} items…",
                            ),
                        ),
                        effects = listOf(PlatformEffect.DeleteGalleryAlbum(album)),
                    )
                }
            }
            GalleryViewMode.CreateFolder -> {
                if (gallery.confirmButtonIndex != 0) {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                viewMode = GalleryViewMode.Browser,
                                folderName = "",
                                confirmButtonIndex = 1,
                                operationMessage = null,
                            ),
                        ),
                    )
                } else {
                    val name = gallery.folderName.trim()
                    if (name.isBlank()) {
                        Reduction(
                            state = state.copy(
                                gallery = gallery.copy(operationMessage = "Enter an album name."),
                            ),
                        )
                    } else {
                        Reduction(
                            state = state.copy(
                                gallery = gallery.copy(
                                    viewMode = GalleryViewMode.Browser,
                                    folderName = "",
                                    confirmButtonIndex = 1,
                                    pendingMutation = GalleryMutation.CreateAlbum,
                                    selectedIndex = 0,
                                    operationMessage = "Creating $name…",
                                ),
                            ),
                            effects = listOf(PlatformEffect.CreateGalleryFolder(name)),
                        )
                    }
                }
            }
        }
    }

    private fun backFromGallery(state: AppState, gallery: GalleryState): Reduction =
        when (gallery.viewMode) {
            GalleryViewMode.AlbumActions -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.Browser,
                        albumAction = GalleryAlbumAction.Preview,
                        browserBackFocused = true,
                        browserAction = GalleryBrowserAction.Back,
                        operationMessage = null,
                    ),
                ),
            )
            GalleryViewMode.MediaActions -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.Browser,
                        mediaAction = GalleryMediaAction.Preview,
                        browserBackFocused = true,
                        browserAction = GalleryBrowserAction.Back,
                        operationMessage = null,
                    ),
                ),
            )
            GalleryViewMode.Preview -> {
                if (gallery.detailsVisible) {
                    Reduction(state = state.copy(gallery = gallery.copy(detailsVisible = false)))
                } else {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                viewMode = GalleryViewMode.Browser,
                                previewExifLines = emptyList(),
                                detailsVisible = false,
                                detailsLineIndex = 0,
                                videoPlaying = false,
                                browserBackFocused = true,
                                browserAction = GalleryBrowserAction.Back,
                            ),
                        ),
                    )
                }
            }
            GalleryViewMode.Options, GalleryViewMode.Move, GalleryViewMode.Rename -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.Preview,
                        moveTargets = emptyList(),
                        renameDraft = "",
                        pendingMutation = null,
                        previewAction = GalleryPreviewAction.Back,
                        browserBackFocused = false,
                        browserAction = null,
                        operationMessage = null,
                    ),
                ),
            )
            GalleryViewMode.ConfirmDelete -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = when {
                            gallery.confirmationReturnToPreview -> GalleryViewMode.Preview
                            gallery.confirmationReturnToMediaActions -> GalleryViewMode.MediaActions
                            else -> GalleryViewMode.Browser
                        },
                        previewAction = if (gallery.confirmationReturnToPreview) {
                            GalleryPreviewAction.Back
                        } else {
                            gallery.previewAction
                        },
                        mediaAction = if (gallery.confirmationReturnToMediaActions) {
                            GalleryMediaAction.Back
                        } else {
                            gallery.mediaAction
                        },
                        browserBackFocused = !gallery.confirmationReturnToPreview &&
                            !gallery.confirmationReturnToMediaActions,
                        browserAction = GalleryBrowserAction.Back.takeIf {
                            !gallery.confirmationReturnToPreview && !gallery.confirmationReturnToMediaActions
                        },
                        confirmationReturnToPreview = false,
                        confirmationReturnToMediaActions = false,
                        pendingMutation = null,
                        operationMessage = null,
                    ),
                ),
            )
            GalleryViewMode.ConfirmFolderDelete -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = if (gallery.folderDeleteReturnToActions) {
                            GalleryViewMode.AlbumActions
                        } else {
                            GalleryViewMode.Browser
                        },
                        albumAction = if (gallery.folderDeleteReturnToActions) {
                            GalleryAlbumAction.Back
                        } else {
                            gallery.albumAction
                        },
                        browserBackFocused = !gallery.folderDeleteReturnToActions,
                        browserAction = GalleryBrowserAction.Back.takeIf {
                            !gallery.folderDeleteReturnToActions
                        },
                        folderDeleteReturnToActions = false,
                        confirmButtonIndex = 1,
                        operationMessage = null,
                    ),
                ),
            )
            GalleryViewMode.CreateFolder -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.Browser,
                        folderName = "",
                        confirmButtonIndex = 1,
                        browserBackFocused = true,
                        browserAction = GalleryBrowserAction.Back,
                        operationMessage = null,
                    ),
                ),
            )
            GalleryViewMode.Browser -> {
                if (gallery.currentFolder != null) {
                    Reduction(
                        state = state.copy(
                            gallery = gallery.copy(
                                currentFolder = null,
                                currentFolderName = null,
                                selectedIndex = 0,
                                items = emptyList(),
                                browserBackFocused = true,
                                browserAction = GalleryBrowserAction.Back,
                                operationMessage = null,
                            ),
                        ),
                        effects = listOf(PlatformEffect.LoadGalleryItems),
                    )
                } else {
                    Reduction(state = state.copy(mode = AppMode.CameraLive))
                }
            }
        }

    private fun activateBrowserAction(
        state: AppState,
        gallery: GalleryState,
        action: GalleryBrowserAction,
    ): Reduction = when (action) {
        GalleryBrowserAction.Back -> backFromGallery(state, gallery)
        GalleryBrowserAction.CreateAlbum -> beginCreateAlbum(state, gallery)
    }

    private fun activateAlbumAction(
        state: AppState,
        gallery: GalleryState,
        action: GalleryAlbumAction,
    ): Reduction = when (action) {
        GalleryAlbumAction.Preview -> previewGalleryAlbum(state, gallery)
        GalleryAlbumAction.Delete -> beginDeleteAlbum(state, gallery)
        GalleryAlbumAction.Back -> backFromGallery(state, gallery)
    }

    private fun activateMediaAction(
        state: AppState,
        gallery: GalleryState,
        action: GalleryMediaAction,
    ): Reduction = when (action) {
        GalleryMediaAction.Back -> backFromGallery(state, gallery)
        GalleryMediaAction.Preview -> previewGalleryMedia(state, gallery)
        GalleryMediaAction.Delete -> initiateGalleryDelete(state, gallery)
    }

    private fun beginDeleteAlbum(state: AppState, gallery: GalleryState): Reduction {
        if (
            gallery.viewMode !in setOf(GalleryViewMode.Browser, GalleryViewMode.AlbumActions) ||
            gallery.currentFolder != null
        ) {
            return Reduction(state = state)
        }
        gallery.items.getOrNull(gallery.selectedIndex)
            ?.takeIf { it.isFolder }
            ?: return Reduction(state = state)
        return Reduction(
            state = state.copy(
                gallery = gallery.copy(
                    viewMode = GalleryViewMode.ConfirmFolderDelete,
                    browserBackFocused = false,
                    browserAction = null,
                    confirmButtonIndex = 1,
                    folderDeleteReturnToActions = gallery.viewMode == GalleryViewMode.AlbumActions,
                    operationMessage = null,
                ),
            ),
        )
    }

    private fun beginCreateAlbum(state: AppState, gallery: GalleryState): Reduction {
        if (gallery.viewMode != GalleryViewMode.Browser || gallery.currentFolder != null) {
            return Reduction(state = state)
        }
        val sequence = gallery.items.count { it.name.startsWith("Dive Album") } + 1
        return Reduction(
            state = state.copy(
                gallery = gallery.copy(
                    viewMode = GalleryViewMode.CreateFolder,
                    browserBackFocused = false,
                    browserAction = null,
                    folderName = "Dive Album $sequence",
                    confirmButtonIndex = 1,
                    operationMessage = null,
                ),
            ),
        )
    }

    private fun initiateGalleryDelete(state: AppState, gallery: GalleryState): Reduction {
        if (
            gallery.viewMode !in setOf(
                GalleryViewMode.Browser,
                GalleryViewMode.MediaActions,
                GalleryViewMode.Preview,
            )
        ) {
            return Reduction(state = state)
        }
        val item = gallery.items.getOrNull(gallery.selectedIndex)
        if (item == null || item.isFolder) return Reduction(state = state)
        return Reduction(
            state = state.copy(
                gallery = gallery.copy(
                    viewMode = GalleryViewMode.ConfirmDelete,
                    browserBackFocused = false,
                    browserAction = null,
                    confirmButtonIndex = 1,
                    confirmationReturnToPreview = gallery.viewMode == GalleryViewMode.Preview,
                    confirmationReturnToMediaActions = gallery.viewMode == GalleryViewMode.MediaActions,
                    operationMessage = null,
                ),
            ),
        )
    }

    private fun openGalleryItem(state: AppState, gallery: GalleryState, index: Int): Reduction {
        if (gallery.viewMode != GalleryViewMode.Browser) return Reduction(state = state)
        val item = gallery.items.getOrNull(index) ?: return Reduction(state = state)
        return if (item.isFolder) {
            Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.AlbumActions,
                        selectedIndex = index,
                        albumAction = GalleryAlbumAction.Preview,
                        browserBackFocused = false,
                        browserAction = null,
                        operationMessage = null,
                    ),
                ),
            )
        } else {
            Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.MediaActions,
                        selectedIndex = index,
                        mediaAction = GalleryMediaAction.Preview,
                        browserBackFocused = false,
                        browserAction = null,
                        operationMessage = null,
                    ),
                ),
            )
        }
    }

    private fun previewGalleryMedia(state: AppState, gallery: GalleryState): Reduction {
        if (gallery.viewMode != GalleryViewMode.MediaActions || gallery.currentFolder == null) {
            return Reduction(state = state)
        }
        val item = gallery.items.getOrNull(gallery.selectedIndex)
            ?.takeUnless { it.isFolder }
            ?: return Reduction(state = state)
        return Reduction(
            state = state.copy(
                gallery = gallery.copy(
                    viewMode = GalleryViewMode.Preview,
                    mediaAction = GalleryMediaAction.Preview,
                    previewAction = if (item.isVideo) {
                        GalleryPreviewAction.PlayPause
                    } else {
                        GalleryPreviewAction.Next
                    },
                    previewExifLines = emptyList(),
                    detailsVisible = false,
                    detailsLineIndex = 0,
                    videoPlaying = false,
                    browserBackFocused = false,
                    browserAction = null,
                    operationMessage = null,
                ),
            ),
        )
    }

    private fun previewGalleryAlbum(state: AppState, gallery: GalleryState): Reduction {
        if (gallery.viewMode != GalleryViewMode.AlbumActions || gallery.currentFolder != null) {
            return Reduction(state = state)
        }
        val album = gallery.items.getOrNull(gallery.selectedIndex)
            ?.takeIf { it.isFolder }
            ?: return Reduction(state = state)
        return Reduction(
            state = state.copy(
                gallery = gallery.copy(
                    viewMode = GalleryViewMode.Browser,
                    currentFolder = album.path,
                    currentFolderName = album.name,
                    selectedIndex = 0,
                    items = emptyList(),
                    albumAction = GalleryAlbumAction.Preview,
                    browserBackFocused = false,
                    browserAction = null,
                    operationMessage = null,
                ),
            ),
            effects = listOf(PlatformEffect.LoadGalleryItems),
        )
    }

    private fun activatePreviewAction(
        state: AppState,
        gallery: GalleryState,
        action: GalleryPreviewAction,
    ): Reduction {
        if (gallery.pendingMutation != null) return Reduction(state = state)
        val selectedGallery = gallery.copy(previewAction = action, operationMessage = null)
        if (action == GalleryPreviewAction.Back) {
            // An explicit Back action always leaves preview, even when Details is open. The
            // physical Back/Zoom-Out command still closes Details first for its legacy behavior.
            return backFromGallery(state, selectedGallery.copy(detailsVisible = false))
        }
        val item = gallery.items.getOrNull(gallery.selectedIndex) ?: return Reduction(state = state)
        return when (action) {
            GalleryPreviewAction.Back -> error("Handled above")
            GalleryPreviewAction.Delete -> Reduction(
                state = state.copy(
                    gallery = selectedGallery.copy(
                        viewMode = GalleryViewMode.ConfirmDelete,
                        confirmButtonIndex = 1,
                        confirmationReturnToPreview = true,
                    ),
                ),
            )
            GalleryPreviewAction.Options -> Reduction(
                state = state.copy(gallery = selectedGallery.copy(viewMode = GalleryViewMode.Options, optionIndex = 0)),
            )
            GalleryPreviewAction.Previous, GalleryPreviewAction.Next -> {
                val delta = if (action == GalleryPreviewAction.Previous) -1 else 1
                val itemCount = gallery.items.size
                val nextIndex = ((gallery.selectedIndex + delta) % itemCount + itemCount) % itemCount
                Reduction(
                    state = state.copy(
                        gallery = selectedGallery.copy(
                            selectedIndex = nextIndex,
                            previewExifLines = emptyList(),
                            detailsVisible = false,
                            detailsLineIndex = 0,
                            videoPlaying = false,
                        ),
                    ),
                )
            }
            GalleryPreviewAction.PlayPause -> Reduction(
                state = state.copy(
                    gallery = selectedGallery.copy(
                        videoPlaying = if (item.isVideo) !gallery.videoPlaying else false,
                    ),
                ),
            )
            GalleryPreviewAction.Details -> {
                val show = !gallery.detailsVisible
                Reduction(
                    state = state.copy(
                        gallery = selectedGallery.copy(
                            detailsVisible = show,
                            detailsLineIndex = if (show) 0 else gallery.detailsLineIndex,
                        ),
                    ),
                    effects = if (show && gallery.previewExifLines.isEmpty()) {
                        listOf(PlatformEffect.LoadExifData(item))
                    } else {
                        emptyList()
                    },
                )
            }
        }
    }

    private fun activateGalleryOption(state: AppState, gallery: GalleryState, index: Int): Reduction {
        val item = gallery.items.getOrNull(gallery.selectedIndex) ?: return Reduction(state = state)
        return when (index) {
            0 -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.Move,
                        optionIndex = 0,
                        moveTargets = emptyList(),
                        moveTargetIndex = 0,
                        operationMessage = null,
                    ),
                ),
                effects = listOf(PlatformEffect.LoadGalleryMoveTargets),
            )
            1 -> Reduction(
                state = state.copy(
                    gallery = gallery.copy(
                        viewMode = GalleryViewMode.Rename,
                        optionIndex = 1,
                        renameDraft = item.name,
                        operationMessage = null,
                    ),
                ),
            )
            else -> Reduction(
                state = state.copy(gallery = gallery.copy(viewMode = GalleryViewMode.Preview, optionIndex = 0)),
            )
        }
    }

    private fun moveGalleryGridSelection(
        current: Int,
        count: Int,
        columns: Int,
        rowDelta: Int = 0,
        columnDelta: Int = 0,
    ): Int {
        if (count <= 0) return 0
        val safeCurrent = current.coerceIn(0, count - 1)
        val row = safeCurrent / columns
        val column = safeCurrent % columns
        val targetRow = (row + rowDelta).coerceIn(0, (count - 1) / columns)
        val targetRowLastColumn = minOf(columns - 1, count - 1 - targetRow * columns)
        val targetColumn = (column + columnDelta).coerceIn(0, targetRowLastColumn)
        return targetRow * columns + targetColumn
    }

    private fun navigationLeavesGalleryGrid(
        current: Int,
        count: Int,
        columns: Int,
        rowDelta: Int,
        columnDelta: Int,
    ): Boolean {
        if (rowDelta == 0 && columnDelta == 0) return false
        if (count <= 0) return true
        val safeCurrent = current.coerceIn(0, count - 1)
        return when {
            rowDelta < 0 -> safeCurrent < columns
            rowDelta > 0 -> safeCurrent + columns >= count
            columnDelta < 0 -> safeCurrent % columns == 0
            columnDelta > 0 -> safeCurrent % columns == columns - 1 || safeCurrent == count - 1
            else -> false
        }
    }

    private fun shiftPreviewAction(gallery: GalleryState, delta: Int): GalleryPreviewAction {
        val isVideo = gallery.items.getOrNull(gallery.selectedIndex)?.isVideo == true
        val actions = galleryPreviewRailActions(isVideo)
        val currentIndex = actions.indexOf(gallery.previewAction)
        val safeIndex = if (currentIndex >= 0) currentIndex else actions.indexOf(GalleryPreviewAction.Next)
        return actions[(safeIndex + delta).coerceIn(0, actions.lastIndex)]
    }

    private fun warning(state: AppState, message: String): Reduction {
        return Reduction(
            state = state.copy(lastWarning = message),
            effects = listOf(PlatformEffect.EmitAlert(AlertPriority.High, message)),
            notes = listOf(message),
        )
    }

    private fun fallbackMode(state: AppState): AppMode {
        return if (state.permissions.camera) {
            AppMode.CameraLive
        } else {
            AppMode.Diagnostics
        }
    }

    private fun nextCursorSpeed(current: CursorSpeedProfile): CursorSpeedProfile = when (current) {
        CursorSpeedProfile.Precision -> CursorSpeedProfile.Normal
        CursorSpeedProfile.Normal -> CursorSpeedProfile.Fast
        CursorSpeedProfile.Fast -> CursorSpeedProfile.Fast
        CursorSpeedProfile.SmartTarget -> CursorSpeedProfile.SmartTarget
    }

    private fun previousCursorSpeed(current: CursorSpeedProfile): CursorSpeedProfile = when (current) {
        CursorSpeedProfile.Precision -> CursorSpeedProfile.Precision
        CursorSpeedProfile.Normal -> CursorSpeedProfile.Precision
        CursorSpeedProfile.Fast -> CursorSpeedProfile.Normal
        CursorSpeedProfile.SmartTarget -> CursorSpeedProfile.SmartTarget
    }
}
