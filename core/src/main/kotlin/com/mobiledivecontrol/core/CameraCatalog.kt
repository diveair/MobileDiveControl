package com.mobiledivecontrol.core

import java.util.Locale

data class CameraRailEntry(
    val key: String,
    val label: String,
    val mode: CameraModeId? = null,
    val opensSecondaryRail: Boolean = false,
    val action: CameraRailAction? = null,
)

enum class CameraRailAction {
    IdleScreenDim,
    ScreenBrightness,
    TrackHeading,
    EstablishVacuum,
    ShutOff,
    SafetyStop,
    DiveSettings,
    Diagnostics,
}

data class CameraSettingSpec(
    val id: String,
    val label: String,
    val group: String,
    val kind: CameraSettingKind,
    val options: List<String>,
    val defaultValue: String,
    val status: CameraFeatureStatus = CameraFeatureStatus.Confirmed,
    val note: String? = null,
    val supportsSensitivity: Boolean = false,
)

data class CameraModeProfile(
    val mode: CameraModeId,
    val modeName: String,
    val captureType: CameraCaptureType,
    val availableLenses: List<String>,
    val availableResolutions: List<String>,
    val availableFrameRates: List<String> = emptyList(),
    val availableFormatOptions: List<String> = emptyList(),
    val availableExposureControls: List<String> = emptyList(),
    val availableAudioControls: List<String> = emptyList(),
    val availableAssistTools: List<String> = emptyList(),
    val unavailableSettings: List<String> = emptyList(),
    val settings: List<CameraSettingSpec>,
    val status: CameraFeatureStatus = CameraFeatureStatus.Confirmed,
)

object CameraCatalog {
    val isoSensitivityLevels = listOf(1, 2, 3, 5, 10, 100)
    fun isoIncrement(sensitivity: SliderSensitivity): Int? = sensitivity.level.takeIf { it in isoSensitivityLevels && it != 100 }
    fun isoSensitivityLabel(sensitivity: SliderSensitivity): String = isoIncrement(sensitivity)?.let { "Step $it" } ?: "Regular scale"
    private val isoStepCache = linkedMapOf<List<Int>, List<Int>>()
    private fun isoSteps(minimum: Int, maximum: Int, increment: Int, offset: Int): List<Int> = synchronized(isoStepCache) {
        val key = listOf(minimum, maximum, increment, offset)
        isoStepCache[key] ?: ((minimum + offset..maximum step increment).toList() + listOf(minimum, maximum))
            .distinct().sorted().also {
                if (isoStepCache.size >= 64) isoStepCache.clear()
                isoStepCache[key] = it
            }
    }
    const val EV_AUTO = "Auto"

    /**
     * Whether pointing at something sets the compass target. Off unless the diver arms it: the
     * recognizer costs about 0.2 W on the S25 and accepted points in scenes with no hand in them.
     */
    const val POINTING_GESTURE_KEY = "compass.pointing_gesture"
    private val pointingGestureSetting by lazy { toggle(POINTING_GESTURE_KEY, "Pointing gesture", "Assist", "Off") }
    fun pointingGestureArmed(camera: CameraState): Boolean = camera.settingValues[POINTING_GESTURE_KEY] == "On"
    // Stable reserved index: inserting the temporary action must not renumber capture modes.
    const val SAFETY_STOP_RAIL_INDEX = -1
    const val VACUUM_RAIL_INDEX = -2
    const val SHUT_OFF_RAIL_INDEX = -3
    const val IDLE_DIM_RAIL_INDEX = -4
    const val IDLE_DIM_KEY = "display.idle_dim"
    const val SCREEN_BRIGHTNESS_RAIL_INDEX = -5

    /** Routine log lines are written unless the diver switched them off in Diagnostics. */
    const val LOGGING_KEY = "diagnostics.logging"
    fun loggingEnabled(camera: CameraState): Boolean = camera.settingValues[LOGGING_KEY] != "Off"

    const val SCREEN_BRIGHTNESS_KEY = "display.brightness"

    /** "System" leaves the phone's own brightness (and adaptive brightness) in charge. */
    val screenBrightnessOptions = listOf("System", "100%", "80%", "60%", "40%", "20%")
    fun screenBrightnessValue(camera: CameraState): String =
        camera.settingValues[SCREEN_BRIGHTNESS_KEY]?.takeIf { it in screenBrightnessOptions } ?: screenBrightnessOptions.first()
    fun nextScreenBrightness(camera: CameraState): String =
        screenBrightnessOptions[(screenBrightnessOptions.indexOf(screenBrightnessValue(camera)) + 1) % screenBrightnessOptions.size]

    /** The window brightness to ask for, 0.2 to 1.0, or null to follow the phone. */
    fun screenBrightnessFraction(camera: CameraState): Float? =
        screenBrightnessValue(camera).removeSuffix("%").toIntOrNull()?.let { it.coerceIn(20, 100) / 100f }
    private val screenBrightnessEntry = CameraRailEntry("screen_brightness", "Screen brightness", action = CameraRailAction.ScreenBrightness)
    private val idleDimEntry = CameraRailEntry("idle_dim", "Idle screen dim", action = CameraRailAction.IdleScreenDim)
    private val safetyStopEntry = CameraRailEntry("safety_stop", "Safety Stop", action = CameraRailAction.SafetyStop)
    private val vacuumEntry = CameraRailEntry("establish_vacuum", "ESTABLISH VACUUM", action = CameraRailAction.EstablishVacuum)
    private val shutOffEntry = CameraRailEntry("shut_off", "Shut Off", action = CameraRailAction.ShutOff)

    fun primaryRailWithStop(active: Boolean, vacuumAvailable: Boolean = false): List<IndexedValue<CameraRailEntry>> = buildList {
        if (vacuumAvailable) add(IndexedValue(VACUUM_RAIL_INDEX, vacuumEntry))
        add(IndexedValue(SHUT_OFF_RAIL_INDEX, shutOffEntry))
        primaryRailEntries.forEachIndexed { index, entry ->
            if (entry.action == CameraRailAction.Diagnostics) {
                add(IndexedValue(SCREEN_BRIGHTNESS_RAIL_INDEX, screenBrightnessEntry))
                add(IndexedValue(IDLE_DIM_RAIL_INDEX, idleDimEntry))
            }
            add(IndexedValue(index, entry))
            if (index == 0 && active) add(IndexedValue(SAFETY_STOP_RAIL_INDEX, safetyStopEntry))
        }
    }

    fun movePrimaryRail(index: Int, delta: Int, stopActive: Boolean, vacuumAvailable: Boolean = false): Int {
        val visible = primaryRailWithStop(stopActive, vacuumAvailable)
        val position = visible.indexOfFirst { it.index == index }.coerceAtLeast(0)
        return visible[Math.floorMod(position + delta, visible.size)].index
    }
    /**
     * White-balance modes live on the Kelvin ring itself so the housing wheel can reach them
     * from either end without a separate menu. The names are persisted values: keep them stable
     * and use these constants everywhere instead of open-coded strings.
     */
    const val WB_AUTO_CONTINUOUS = "Auto Continuous"
    const val WB_AUTO_UNDERWATER = "Auto Underwater"
    const val WB_AUTO_SHUTTER = "Auto Shutter"

    val primaryRailEntries: List<CameraRailEntry> = listOf(
        // An overlay action, not a capture mode: it never tears down or rebinds CameraX.
        CameraRailEntry("track_heading", "Track Heading", action = CameraRailAction.TrackHeading),
        // Capture modes stay in their own cycle; screen actions are outside that cycle.
        CameraRailEntry("pro_video", "Pro Video", CameraModeId.ProVideo),
        CameraRailEntry("slow_motion", "Slow Motion", CameraModeId.SlowMotion),
        CameraRailEntry("hyperlapse", "Hyperlapse", CameraModeId.Hyperlapse),
        CameraRailEntry("video", "Video", CameraModeId.Video),
        CameraRailEntry("portrait_video", "Portrait Video", CameraModeId.PortraitVideo),
        CameraRailEntry("photo", "Photo", CameraModeId.Photo),
        CameraRailEntry("portrait", "Portrait", CameraModeId.Portrait),
        CameraRailEntry("food", "Food", CameraModeId.Food),
        CameraRailEntry("night", "Night", CameraModeId.Night),
        CameraRailEntry("expert_raw", "Expert RAW", CameraModeId.ExpertRaw),
        CameraRailEntry("pro", "Pro", CameraModeId.Pro),
        CameraRailEntry("panorama", "Panorama", CameraModeId.Panorama),
        // A state screen rather than a capture profile. Keeping it as an action avoids inventing
        // a camera mode with fake lenses/settings while still placing it last in the Modes menu.
        CameraRailEntry("diagnostics", "Diagnostics", action = CameraRailAction.Diagnostics),
        // Dive Settings and Diagnostics keep their existing stable indices.
        CameraRailEntry("dive_settings", "Dive Settings", action = CameraRailAction.DiveSettings),
    )

    /** Circular order used by Up/Down while the centred Mode control is selected. */
    val centerModeCycle: List<CameraModeId> = listOf(
        CameraModeId.ProVideo,
        CameraModeId.SlowMotion,
        CameraModeId.Hyperlapse,
        CameraModeId.Video,
        CameraModeId.PortraitVideo,
        CameraModeId.Photo,
        CameraModeId.Portrait,
        CameraModeId.Food,
        CameraModeId.Night,
        CameraModeId.ExpertRaw,
        CameraModeId.Pro,
        CameraModeId.Panorama,
    )

    val secondaryModes: List<CameraModeId> = emptyList()

    private val defaultProfile = GalaxyDeviceVariant.S26Ultra

    private val allModeSettings: List<CameraSettingSpec> by lazy {
        CameraModeId.entries.flatMap { mode ->
            profile(mode, defaultProfile).settings
        }
    }

    val defaultSettingValues: Map<String, String> by lazy {
        allModeSettings.associate { it.id to it.defaultValue }
    }

    /** Settings used only when no camera session has ever been saved on this installation. */
    val freshInstallSettingValues: Map<String, String> by lazy {
        defaultSettingValues.mapValues { (settingId, value) ->
            // Each mode owns a distinct prefixed lens key. They all begin at the widest physical
            // rear camera, then diverge independently as the user changes and persists them.
            when {
                settingId.endsWith(".lens") -> "0.6x"
                settingId.endsWith(".aspect_ratio") -> "Full"
                else -> value
            }
        }
    }

    val defaultSliderSensitivities: Map<String, SliderSensitivity> by lazy {
        allModeSettings
            .filter { it.supportsSensitivity }
            .associate { it.id to SliderSensitivity.DEFAULT }
    }
    val defaultFocusCurveModes: Map<String, FocusCurveMode> by lazy {
        allModeSettings
            .filter { it.id.endsWith(".manual_focus") }
            .associate { it.id to FocusCurveMode.SquareRoot }
    }

    /**
     * Built profiles, keyed by everything they depend on.
     *
     * [profile] is a pure function of (mode, variant) returning immutable data — every consumer
     * reads it or derives a new value with `copy()`, none mutate it — so a shared instance is
     * indistinguishable from a freshly built one. Bounded by the key space itself — every
     * [CameraModeId] (including the hidden legacy modes routed to `hiddenLegacyProfile`) times
     * every [GalaxyDeviceVariant] — so there is nothing to evict. Concurrent because the reducer
     * reaches this from the housing-BLE executor while the UI reaches it from the main thread.
     */
    private val profileCache =
        java.util.concurrent.ConcurrentHashMap<Pair<CameraModeId, GalaxyDeviceVariant>, CameraModeProfile>()

    fun profile(mode: CameraModeId, variant: GalaxyDeviceVariant): CameraModeProfile =
        profileCache.getOrPut(mode to variant) { buildProfile(mode, variant) }

    private fun buildProfile(mode: CameraModeId, variant: GalaxyDeviceVariant): CameraModeProfile = when (mode) {
        CameraModeId.Photo -> photoProfile(variant)
        CameraModeId.Portrait -> portraitProfile(variant)
        CameraModeId.ExpertRaw -> expertRawProfile(variant)
        CameraModeId.Pro -> proProfile(variant)
        CameraModeId.Food -> foodProfile(variant)
        CameraModeId.Panorama -> panoramaProfile(variant)
        CameraModeId.Night -> nightProfile(variant)
        CameraModeId.Burst -> burstProfile(variant)
        CameraModeId.SingleTake -> singleTakeProfile(variant)
        CameraModeId.Hyperlapse -> hyperlapseProfile(variant)
        CameraModeId.Video -> videoProfile(variant)
        CameraModeId.ProVideo -> proVideoProfile(variant)
        CameraModeId.PortraitVideo -> portraitVideoProfile(variant)
        CameraModeId.SlowMotion -> slowMotionProfile(variant)
        CameraModeId.DualRecording -> dualRecordProfile(variant)
        CameraModeId.NightVideo -> nightVideoProfile(variant)
        CameraModeId.SuperSlowMotion,
        CameraModeId.DirectorsView,
        CameraModeId.Macro,
        CameraModeId.BixbyVision,
        CameraModeId.ArZone -> hiddenLegacyProfile(mode, variant)
    }

    fun settingsFor(mode: CameraModeId, variant: GalaxyDeviceVariant): List<CameraSettingSpec> {
        return profile(mode, variant).settings
    }

    private val s24VideoCaptureRates = mapOf(
        "HD 720p" to listOf(30),
        "FHD" to listOf(24, 30, 60, 120),
        "UHD 4K" to listOf(24, 30, 60, 100, 120),
        "8K" to listOf(24, 30),
    )
    private val s24SlowMotionCaptureRates = mapOf(
        "FHD" to listOf(120, 240),
        "UHD 4K" to listOf(60, 100, 120),
    )

    /** Intersect the S24 shooting mode with this lens's camera and encoder capabilities. */
    internal fun s24CaptureRates(mode: CameraModeId, caps: CameraCapabilities?): Map<String, List<Int>>? {
        if (caps?.galaxyS24VideoModes != true) return null
        val modeRates = when (mode) {
            CameraModeId.Video, CameraModeId.ProVideo -> s24VideoCaptureRates
            CameraModeId.SlowMotion -> s24SlowMotionCaptureRates
            else -> return null
        }
        return buildMap {
            for ((size, requested) in modeRates) {
                val available = caps.videoFrameRatesByResolution[size].orEmpty()
                val rates = requested.filter { it in available }
                if (rates.isNotEmpty()) put(size, rates)
            }
            if (mode == CameraModeId.Video && caps.superSteadySupported == true && "QHD" in caps.availableVideoResolutions) {
                val rates = caps.videoFrameRatesByResolution["QHD"].orEmpty().filter { it == 30 || it == 60 }
                if (rates.isNotEmpty()) put("QHD", rates)
            }
        }
    }

    private data class SettingsKey(
        val mode: CameraModeId,
        val variant: GalaxyDeviceVariant,
        val lenses: List<String>,
        val capabilities: CameraCapabilities?,
        val videoShutterCapNs: Long? = null,
        val selectedResolution: String? = null,
        val superSteady: Boolean = false,
    )

    /**
     * Derived setting lists, keyed by every input that shapes them.
     *
     * All four key components are immutable value types with structural equality, and the result
     * is rebuilt from them alone, so a cache hit is byte-identical to a rebuild. The size guard
     * is a safety valve only: the real key space is a handful of entries (modes actually visited
     * x one lens set x one capability probe per bind), and clearing merely costs a rebuild.
     */
    private val settingsCache = java.util.concurrent.ConcurrentHashMap<SettingsKey, List<CameraSettingSpec>>()

    private fun cachedSettings(key: SettingsKey, build: () -> List<CameraSettingSpec>): List<CameraSettingSpec> {
        if (settingsCache.size > 256) settingsCache.clear()
        return settingsCache.getOrPut(key, build)
    }

    /**
     * Returns settings with lens options overridden by dynamically detected lenses
     * from the device hardware. Used by the UI to show only available lenses.
     */
    fun settingsFor(
        mode: CameraModeId,
        variant: GalaxyDeviceVariant,
        detectedLenses: List<String>,
    ): List<CameraSettingSpec> = cachedSettings(SettingsKey(mode, variant, detectedLenses, null)) {
        val baseSettings = settingsFor(mode, variant)
        if (detectedLenses.isEmpty()) {
            baseSettings
        } else {
            baseSettings.map { spec ->
                if (spec.id.endsWith(".lens")) {
                    // Hardware discovery is authoritative. A mode profile must not hide a
                    // camera merely because an earlier product assumption copied Samsung's UI
                    // subset. If the device exposes a rear physical lens or a front camera, the
                    // mode offers it; an actual session/configuration rejection is the only
                    // valid reason to withhold it.
                    val options = detectedLenses.distinct()
                    val default = spec.defaultValue.takeIf { it in options } ?: options.first()
                    spec.copy(options = options, defaultValue = default)
                } else {
                    spec
                }
            }
        }
    }

    /**
     * [settingsFor] additionally clipped to what the probed hardware can honour. The rule is the
     * product's own: never render a dead control. Options outside a probed range are dropped;
     * a control the hardware cannot drive at all disappears. With no probe (simulator, tests,
     * pre-bind frames) the static catalog stands unchanged.
     */
    fun settingsFor(
        mode: CameraModeId,
        variant: GalaxyDeviceVariant,
        detectedLenses: List<String>,
        capabilities: CameraCapabilities?,
        videoShutterCapNs: Long? = null,
        selectedResolution: String? = null,
        superSteady: Boolean = false,
    ): List<CameraSettingSpec> {
        val base = settingsFor(mode, variant, detectedLenses)
        if (capabilities == null && videoShutterCapNs == null) return base
        // This is the reducer's per-tick call. Uncached it re-filtered every ladder on every
        // focus nudge, each option running a parse.
        return cachedSettings(
            SettingsKey(
                mode,
                variant,
                detectedLenses,
                capabilities,
                videoShutterCapNs,
                selectedResolution,
                superSteady,
            ),
        ) {
            val modeRates = s24CaptureRates(mode, capabilities)
            val sizeSetting = base.firstOrNull { it.id.endsWith(".resolution") }
            val selectedSize = if (modeRates == null || selectedResolution in modeRates) selectedResolution
                else sizeSetting?.defaultValue?.takeIf { it in modeRates } ?: modeRates.keys.firstOrNull()
            val qhdRates = if (superSteady && mode == CameraModeId.Video && capabilities?.superSteadySupported == true &&
                "QHD" in capabilities.availableVideoResolutions)
                capabilities.videoFrameRatesByResolution["QHD"].orEmpty().filter { it == 30 || it == 60 }
            else emptyList()
            base.mapNotNull { spec ->
                if (capabilities?.enforceResolutionList == true && (
                    (spec.id.endsWith(".megapixels") && capabilities.availablePhotoResolutions.isEmpty()) ||
                    (spec.id == "hyperlapse.resolution" && capabilities.timeLapseResolutions.isEmpty()) ||
                    (spec.id.endsWith(".resolution") && spec.id != "hyperlapse.resolution" && capabilities.availableVideoResolutions.isEmpty())
                )) null
                else if (qhdRates.isNotEmpty() && spec.id == "video.resolution") {
                    val otherSizes = if (modeRates == null) spec.options.filter { it in capabilities!!.availableVideoResolutions }
                        else spec.options.filter { it in modeRates }
                    val options = otherSizes + "QHD"
                    spec.copy(options = options, defaultValue = spec.defaultValue.takeIf { it in options } ?: options.first())
                } else if (qhdRates.isNotEmpty() && selectedResolution == "QHD" && spec.id == "video.frame_rate") {
                    val options = qhdRates.distinct().sorted().map { "${it}fps" }
                    spec.copy(options = options, defaultValue = options.first())
                } else if (modeRates != null && (spec === sizeSetting || spec.id in captureRateIds)) {
                    val options = if (spec === sizeSetting) spec.options.filter { it in modeRates }
                        else modeRates[selectedSize].orEmpty().map { "${it}fps" }
                    if (options.isEmpty()) null else spec.copy(options = options,
                        defaultValue = spec.defaultValue.takeIf { it in options }
                            ?: if (spec.id == "slow_motion.frame_rate") options.maxBy { captureFrameRateFps(it) ?: 0 }
                            else options.first())
                } else {
                    applyCapabilities(spec, capabilities, videoShutterCapNs, selectedResolution)
                }
            }
        }
    }

    /**
     * The slowest shutter this camera state may honestly offer: one frame period in a video
     * mode, nothing anywhere else. This is exactly the native rule — ProUtil.getMaxVideoShutterSpeed
     * caps the video dial at the longest table entry not exceeding the recording frame period
     * (1/30 at 24-30 fps, 1/50 at 50, 1/60 at 60, 1/125 at 100/120), which filtering the ladder by
     * `ns <= period` reproduces for every rate — and the native app also demotes an over-cap
     * stored setting and pins SENSOR_FRAME_DURATION at write time, both mirrored in the runtime
     * controller. Without this clamp, choosing 1/8 while recording at 30 fps stretched the frame
     * duration and dragged the recording toward 8 fps.
     */
    fun videoShutterCapNs(camera: CameraState): Long? {
        if (profile(camera.activeMode, camera.deviceVariant).captureType != CameraCaptureType.Video) return null
        val frameRateId = modeKeys(camera.activeMode).frameRate
        val fps = captureFrameRateFps(
            camera.settingValues[frameRateId] ?: defaultSettingValues[frameRateId],
        ) ?: return null
        if (fps <= 0) return null
        // ROUNDED, not truncated: the native rule admits the table entry that IS one frame
        // period (1/60 at 60 fps), and 1/60 spells 16666667 ns while truncating division gives
        // 16666666 — a one-nanosecond error that would evict the native cap rung itself.
        return Math.round(1_000_000_000.0 / fps)
    }

    /** Capture column from either a legacy `30fps` value or a paired Pro Video label. */
    fun captureFrameRateFps(value: String?): Int? = value
        ?.substringBefore('/')
        ?.trim()
        ?.removeSuffix("fps")
        ?.trim()
        ?.toIntOrNull()

    /** Playback column; legacy unpaired entries play at their capture rate. */
    fun playbackFrameRateFps(value: String?): Double? {
        if (value == null) return null
        val playback = value.substringAfter('/', missingDelimiterValue = value)
            .substringBefore("fps")
            .trim()
            .toDoubleOrNull()
        return playback ?: captureFrameRateFps(value)?.toDouble()
    }

    /** Canonical paired Pro Video value used for defaults, migration, and reducer fallbacks. */
    fun proVideoFrameRateOption(captureFps: Int, playbackFps: Double = captureFps.toDouble()): String =
        "${captureFps}fps/${frameRateLabel(playbackFps)}fps playback"

    private val UNREAD = Any()

    /** [highSpeed]: the resolver opened a session of 100 fps or more for this snapshot. */
    private class ResolvedSettings(val camera: CameraState, val settings: List<CameraSettingSpec>, val highSpeed: Boolean) {
        // The horizontal controls depend on this same lens, capability and settings snapshot.
        // Live exposure readouts and cursor changes update chip values without rebuilding the row.
        val barItems by lazy { buildSettingsBar(camera) }
        // The zoom reads the lens on every step, so its entry is searched for once per snapshot,
        // on first use. An unsynchronised race only repeats the search.
        private var lensSpecOrUnread: Any? = UNREAD
        val lensSpec: CameraSettingSpec?
            get() {
                var spec = lensSpecOrUnread
                if (spec === UNREAD) {
                    spec = settings.firstOrNull { it.id.endsWith(".lens") }
                    lensSpecOrUnread = spec
                }
                return spec as CameraSettingSpec?
            }
        private val isoId = settings.firstOrNull { it.id.endsWith(".iso") }?.id
        // Include the graph's own keys as well as the controls: some legacy mode prefixes differ.
        // ISO first: it is the value that differs between the snapshots a wheel turn leaves behind.
        private val choiceIds: Array<String> = buildSet {
            isoId?.let(::add)
            val keys = modeKeys(camera.activeMode)
            add(keys.lens)
            add(keys.resolution)
            add(keys.frameRate)
            if (camera.activeMode == CameraModeId.Video) add("video.super_steady")
            for (spec in settings) {
                if (spec.id.endsWith(".resolution") || spec.id.endsWith(".frame_rate") ||
                    spec.id.endsWith(".log") || spec.id == isoId) add(spec.id)
            }
        }.toTypedArray()
        // This snapshot's values for them, read once, and the last other map found to hold the same
        // ones: one press reads the catalog several times with one new map. A race only repeats the comparison.
        private val choiceValues = Array(choiceIds.size) { camera.settingValues[choiceIds[it]] }
        @Volatile private var sameChoices: Map<String, String>? = null

        private fun sameChoices(values: Map<String, String>): Boolean {
            if (values === camera.settingValues || values === sameChoices) return true
            for (i in choiceIds.indices) if (choiceValues[i] != values[choiceIds[i]]) return false
            sameChoices = values
            return true
        }

        // The selected lens, read once where its key is one of [choiceIds]: every snapshot this
        // entry answers for then holds the same value. A race only repeats the read.
        private var lensOrUnread: Any? = UNREAD

        /** The lens [next] selects; [next] is a snapshot this entry [matches]. */
        fun lens(next: CameraState): String? {
            val cached = lensOrUnread
            if (cached !== UNREAD) return cached as String?
            val spec = lensSpec
            val value = spec?.let { currentValue(next, it) }
            if (spec == null || spec.id in choiceIds) lensOrUnread = value
            return value
        }

        fun matches(next: CameraState) = camera.activeMode == next.activeMode &&
            camera.deviceVariant == next.deviceVariant && camera.capabilities === next.capabilities &&
            camera.detectedLenses === next.detectedLenses && sameChoices(next.settingValues) &&
            (camera.sliderSensitivities === next.sliderSensitivities || isoId == null ||
                camera.sliderSensitivities[isoId] == next.sliderSensitivities[isoId])
    }

    // Immutable snapshots keep reads lock-free. Concurrent misses may evict an entry early.
    @Volatile private var recentResolvedSettings = emptyList<ResolvedSettings>()

    /** The same hardware and selection produce the same control limits for the reducer, HUD and camera. */
    fun settingsFor(camera: CameraState): List<CameraSettingSpec> = resolvedSettings(camera).settings

    private fun resolvedSettings(camera: CameraState): ResolvedSettings {
        val recent = recentResolvedSettings
        for (entry in recent) if (entry.matches(camera)) return entry
        val (settings, highSpeed) = resolveSettings(camera)
        val entry = ResolvedSettings(camera, settings, highSpeed)
        recentResolvedSettings = listOf(entry) + recent.take(7)
        return entry
    }

    /** The settings for [camera], and whether they belong to a session of 100 fps or more. */
    private fun resolveSettings(camera: CameraState): Pair<List<CameraSettingSpec>, Boolean> {
        val settings = settingsFor(
            camera.activeMode,
            camera.deviceVariant,
            camera.detectedLenses,
            camera.capabilities,
            videoShutterCapNs(camera),
            selectedResolution(camera),
            camera.activeMode == CameraModeId.Video && camera.settingValues["video.super_steady"] == "On",
        )
        val steppedSettings = settings.map { spec ->
            if (!spec.id.endsWith(".iso")) spec else {
                val minimum = camera.capabilities?.isoMin ?: 25
                val maximum = camera.capabilities?.isoMax ?: 3200
                val current = camera.settingValues[spec.id]?.toIntOrNull()?.takeIf { it in minimum..maximum }
                val increment = isoIncrement(camera.sliderSensitivities[spec.id] ?: SliderSensitivity.DEFAULT)
                val numeric = if (increment == null) {
                    (spec.options.mapNotNull(String::toIntOrNull) + listOfNotNull(minimum, maximum, current)).distinct().sorted()
                } else {
                    val offset = current?.let { (it - minimum) % increment } ?: 0
                    isoSteps(minimum, maximum, increment, offset)
                }
                spec.copy(options = listOf("Auto") + numeric.map(Int::toString))
            }
        }
        val lens = camera.settingValues[modeKeys(camera.activeMode).lens]
        val lensCompatible = if (lens == "front" && camera.activeMode.captureType == CameraCaptureType.Video) {
            steppedSettings.map { spec ->
                val options = when {
                    spec.id.endsWith(".log") -> listOf("Off")
                    spec.id.endsWith(".resolution") -> spec.options.filter { it != "8K" }
                    else -> spec.options
                }.ifEmpty { listOf(spec.defaultValue) }
                if (options == spec.options) spec else spec.copy(options = options,
                    defaultValue = spec.defaultValue.takeIf { it in options } ?: options.first())
            }
        } else steppedSettings
        fun value(suffix: String): String? = lensCompatible.firstOrNull { it.id.endsWith(suffix) }?.let { spec ->
            camera.settingValues[spec.id]?.takeIf { it in spec.options } ?: spec.defaultValue
        }
        val fpsValue = captureFrameRateFps(value(".frame_rate"))
        val directUhd = value(".resolution") == "UHD 4K" && fpsValue in camera.capabilities?.verifiedDirectUhdRates.orEmpty() &&
            camera.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion) &&
            // Native LOG owns its session at every rate it records (UHD 60 on qualifying phones).
            !(value(".log") == "On" && camera.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo))
        val pipeline = if (directUhd) CameraPipeline.HighSpeed else
            selectPipeline(camera.activeMode, value(".resolution"), fpsValue, value(".log") == "On",
                camera.capabilities?.galaxyS24VideoModes == true, lens)
        val pipelineCaps = if (directUhd) PipelineCaps(manualExposure = false, manualWhiteBalance = false,
            cropAspect = false, hdr = false, focusPeaking = false)
            else pipelineCaps(pipeline, fpsValue, camera.capabilities?.highSpeedManualControls == true)
        val highSpeed = isHighSpeedSession(pipeline, fpsValue)
        // Native LOG and the S24's dedicated UHD routes (3x UHD60, Samsung UHD slow motion) record
        // at their vendor-fixed bit rates; an explicit target there is not offered.
        val fixedBitrateRoute = pipeline == CameraPipeline.NativeLog || pipeline == CameraPipeline.RegularUhd ||
            (directUhd && camera.activeMode == CameraModeId.SlowMotion && camera.capabilities?.galaxyS24VideoModes == true)
        val compatible = lensCompatible.map { spec ->
            val forced = when {
                !pipelineCaps.manualExposure && (spec.id.endsWith(".iso") || spec.id.endsWith(".shutter_speed")) -> "Auto"
                !pipelineCaps.manualWhiteBalance && spec.id.endsWith(".white_balance") -> WB_AUTO_CONTINUOUS
                // Manual white balance at 100 fps and up is the Kelvin dial alone.
                (!pipelineCaps.manualWhiteBalance || highSpeed) && spec.id.endsWith(".filters") -> "Off"
                !pipelineCaps.manualWhiteBalance && spec.id.endsWith(".manual_focus") -> "AF"
                !pipelineCaps.focusPeaking && spec.id.endsWith(".focus_peaking") -> "Off"
                // Withheld, not exchanged for a slower rate: only the frame-rate control leaves a high-speed rate.
                highSpeed && (spec.id.endsWith(".exposure_display") || spec.id.endsWith(".log") ||
                    spec.id.endsWith(".video_stabilization") || spec.id.endsWith(".super_steady")) -> "Off"
                lens == "0.6x" && spec.id.endsWith(".video_stabilization") -> "Off"
                !pipelineCaps.cropAspect && spec.id.endsWith(".aspect_ratio") -> "16:9"
                !pipelineCaps.hdr && spec.id.endsWith(".hdr") -> "Off"
                pipeline == CameraPipeline.EightK && spec.id.endsWith(".video_format") -> "HEVC"
                fixedBitrateRoute && spec.id.endsWith(".video_bitrate") -> VIDEO_BITRATE_AUTO
                spec.id == "video.super_steady" && spec.status == CameraFeatureStatus.Unavailable -> "Off"
                else -> null
            }
            if (forced != null && forced in spec.options) spec.copy(options = listOf(forced), defaultValue = forced,
                status = CameraFeatureStatus.Unavailable, note = "This recording pipeline requires $forced.")
            // Auto Underwater steers by analysis frames, which a session of 100 fps or more does not have.
            else if (highSpeed && spec.id.endsWith(".white_balance") && WB_AUTO_UNDERWATER in spec.options)
                spec.copy(options = spec.options - WB_AUTO_UNDERWATER)
            else if (spec.id.endsWith(".video_bitrate")) withinEncoderBitrateRange(spec, camera.capabilities?.videoBitrateRangeBps)
            else spec
        }
        if (camera.activeMode == CameraModeId.PortraitVideo) return compatible.map { spec ->
            if (spec.id == "portrait_video.hdr") spec.copy(options = listOf("Off"), defaultValue = "Off",
                status = CameraFeatureStatus.Unavailable, note = "Portrait effects require an SDR stream.") else spec
        } to highSpeed
        if (camera.activeMode != CameraModeId.SlowMotion) return compatible to highSpeed
        // The rate the recorder uses: a saved rate this lens does not offer resolves as currentValue does.
        val fps = fpsValue ?: captureFrameRateFps(camera.settingValues["slow_motion.frame_rate"]
            ?: defaultSettingValues["slow_motion.frame_rate"]) ?: 240
        return compatible.map { spec ->
            if (spec.id == "slow_motion.focus_mode" && camera.capabilities?.manualFocusSupported == false) {
                spec.copy(options = listOf("Fixed focus"), defaultValue = "Fixed focus",
                    note = "This lens has fixed focus.")
            } else if (spec.id == "slow_motion.focus_mode" && slowMotionSourceFps(fps) >= 120) {
                // Camera2 replaces AF_AUTO with CONTINUOUS_VIDEO in constrained sessions; 100 fps
                // records a constrained 120 fps source.
                spec.copy(options = listOf("Continuous AF"), defaultValue = "Continuous AF",
                    note = "100/120/240 fps capture uses continuous autofocus required by the camera.")
            } else if (spec.id == "slow_motion.playback_fps") {
                // A take is never written faster than it was captured (effectivePlaybackFps), so only
                // Match capture and rates at or below the capture rate are offered.
                val options = spec.options.filter { it == MATCH_CAPTURE || selectedPlaybackFps(it, fps) <= fps }
                spec.copy(options = options, defaultValue = spec.defaultValue.takeIf { it in options } ?: MATCH_CAPTURE)
            } else if (spec.id == "slow_motion.audio_recording" && slowMotionSourceFps(fps) != fps && "Off" in spec.options) {
                // Save keeps 48/100 fps as a video-only selection of real frames, as in the legacy app.
                spec.copy(options = listOf("Off"), defaultValue = "Off", status = CameraFeatureStatus.Unavailable,
                    note = "This recording pipeline requires Off.")
            } else spec
        } to highSpeed
    }

    private fun applyCapabilities(
        spec: CameraSettingSpec,
        caps: CameraCapabilities?,
        videoShutterCapNs: Long? = null,
        selectedResolution: String? = null,
    ): CameraSettingSpec? {
        fun clip(options: List<String> = spec.options, keep: (String) -> Boolean): CameraSettingSpec? {
            val kept = options.filter(keep)
            if (kept.isEmpty()) return null
            val default = if (spec.defaultValue in kept) spec.defaultValue
                else if (spec.id == "slow_motion.frame_rate") kept.maxBy { captureFrameRateFps(it) ?: 0 }
                else kept.first()
            return spec.copy(options = kept, defaultValue = default)
        }
        return when {
            spec.id == "video.super_steady" -> if (caps?.superSteadySupported == true) spec.copy(
                status = CameraFeatureStatus.Confirmed, note = if ("QHD" in caps.availableVideoResolutions)
                    "Uses the rear ultrawide camera. Available sizes and frame rates depend on the lens."
                else "Samsung stabilization; requires rear FHD at 30 fps.",
            ) else spec
            spec.id.endsWith(".flash") && caps?.torchSupported == false -> clip { it == "Off" }
            // Keep these focus tiles reachable on fixed-focus lenses. Hyperlapse stays Fixed;
            // a Pro focus-value adjustment explicitly switches from 0.6x to the main lens.
            spec.id in setOf(
                "pro.manual_focus",
                "expert.manual_focus",
                "pro_video.manual_focus",
                "hyperlapse.manual_focus",
                "hyperlapse.focus_peaking",
                "hyperlapse.focus_curve",
                "slow_motion.manual_focus",
                "slow_motion.focus_peaking",
                "slow_motion.focus_curve",
            ) -> spec
            spec.id.endsWith(".manual_focus") ->
                if (caps?.manualFocusSupported == false) null else spec
            spec.id.endsWith(".megapixels") && !caps?.availablePhotoResolutions.isNullOrEmpty() ->
                spec.copy(options = caps!!.availablePhotoResolutions,
                    defaultValue = spec.defaultValue.takeIf { it in caps.availablePhotoResolutions }
                        ?: caps.availablePhotoResolutions.last())
            spec.id.endsWith(".iso") && caps?.isoMin != null && caps.isoMax != null ->
                clip { option ->
                    val value = option.filter { it.isDigit() }.toIntOrNull()
                    value == null || value in caps.isoMin..caps.isoMax
                }
            spec.id.endsWith(".shutter_speed") && (
                (caps?.exposureMinNs != null && caps.exposureMaxNs != null) || videoShutterCapNs != null
                ) ->
                clip { option ->
                    val ns = shutterOptionNanos(option) ?: return@clip true
                    val floor = caps?.exposureMinNs ?: Long.MIN_VALUE
                    val ceiling = minOf(
                        caps?.exposureMaxNs ?: Long.MAX_VALUE,
                        videoShutterCapNs ?: Long.MAX_VALUE,
                    )
                    ns in floor..ceiling
                }
            (spec.id.endsWith(".exposure_value") || spec.id.endsWith(".exposure_compensation") ||
                spec.id == "slow_motion.exposure") &&
                caps?.evMin != null && caps.evMax != null ->
                clip { option ->
                    val ev = option.replace("+", "").toDoubleOrNull()
                    ev == null || ev in caps.evMin..caps.evMax
                }
            spec.id in captureRateIds && !caps?.videoFrameRatesByResolution.isNullOrEmpty() -> {
                val probed = caps!!.videoFrameRatesByResolution[selectedResolution].orEmpty().filter { it > 0 }
                // Slow Motion also offers 48/100 wherever their 60/120 source is probed. A UHD
                // source recorded only through a qualified direct profile cannot feed them.
                val frameSelected = if (spec.id != "slow_motion.frame_rate") emptySet() else
                    slowMotionFrameSelectedSources.filterValues { source -> source in probed &&
                        !(selectedResolution == "UHD 4K" && source in caps.verifiedDirectUhdRates) }.keys
                val options = (probed + frameSelected).distinct().sorted().map { "${it}fps" }
                if (options.isEmpty()) null else spec.copy(options = options,
                    defaultValue = spec.defaultValue.takeIf { it in options }
                        ?: if (spec.id == "slow_motion.frame_rate") options.last() else options.first())
            }
            spec.id.endsWith(".frame_rate") && !caps?.availableVideoFrameRates.isNullOrEmpty() -> {
                // The FPS menu belongs to the selected size on the selected lens.
                val rates = caps?.videoFrameRatesByResolution
                        ?.get(selectedResolution)
                        ?.takeIf { it.isNotEmpty() }
                        ?: caps!!.availableVideoFrameRates
                clip { option ->
                    val fps = captureFrameRateFps(option)
                    fps in rates
                }
            }
            spec.id == "hyperlapse.resolution" ->
                // Hyperlapse is recorded by Camera2TimeLapseRecorder, not CameraX Recorder.
                // CameraX's quality probe can report only one quality for a physical lens even
                // though that lens exposes both 1920x1080 and 3840x2160 MediaRecorder streams.
                // Keep the two native Hyperlapse sizes owned by the direct-recorder profile.
                if (caps?.enforceResolutionList == true) clip { it in caps.timeLapseResolutions } else spec
            spec.id == "slow_motion.resolution" &&
                !caps?.availableVideoResolutions.isNullOrEmpty() -> {
                // Include only sizes with an executable cadence in this recorder.
                clip { option ->
                    if (option !in caps!!.availableVideoResolutions) return@clip false
                    val rates = caps.videoFrameRatesByResolution[option].orEmpty()
                    caps.videoFrameRatesByResolution.isEmpty() || rates.any { it > 0 }
                }
            }
            spec.id.endsWith(".resolution") && !caps?.availableVideoResolutions.isNullOrEmpty() ->
                // Keep every resolution exposed for the selected camera. If the current FPS is
                // incompatible, the reducer moves it to the closest supported rate as the user
                // selects this resolution; hiding valid resolutions made the menu look incomplete.
                clip { option -> option in caps!!.availableVideoResolutions }
            spec.id.endsWith(".video_stabilization") && caps?.videoStabilizationSupported == false -> null
            spec.id.endsWith(".save_format") -> clip { option ->
                when (option) {
                    "RAW" -> caps?.rawCaptureSupported != false
                    "RAW + JPEG" -> caps?.rawCaptureSupported != false && caps?.rawJpegCaptureSupported != false
                    "Ultra HDR JPEG" -> caps?.ultraHdrJpegSupported != false
                    "PNG", "HEIF" -> caps?.encodedPhotoFormats?.contains(option) != false
                    else -> true
                }
            }
            // No .white_balance branch by design: kelvin WB is applied app-side through
            // COLOR_CORRECTION_GAINS, not through a CameraCharacteristics range, the ladder's
            // 2300..10000 bounds already match colorGainsForKelvin's own clamp, and the native
            // app applies no per-lens or per-mode clipping to kelvin either.
            else -> spec
        }
    }

    /**
     * The one shutter-label parser. "1/8000" → 125000 ns, "2\"" / "2s" / bare "2" → 2 s in ns;
     * null for "Auto", for unparseable words and for anything non-positive.
     *
     * Public because it must be the ONLY one. There used to be three near-copies — this, the
     * reducer's effect mapper and the runtime controller's capture-request builder — and they
     * disagreed about bare seconds, so a label this parser accepted could pass capability
     * clipping, reach the strip, and then produce neither an effect nor a capture-request change:
     * auto-exposure silently left on while the HUD read a manual shutter. That is precisely the
     * "never imply certainty where none exists" failure, so the parsers are now one function.
     */
    fun shutterOptionNanos(option: String): Long? {
        val text = option.trim().removeSuffix("\"").removeSuffix("s").trim()
        if (text.isEmpty()) return null
        val seconds = if (text.contains('/')) {
            val pieces = text.split('/')
            if (pieces.size != 2) return null
            val numerator = pieces[0].trim().toDoubleOrNull() ?: return null
            val denominator = pieces[1].trim().toDoubleOrNull() ?: return null
            if (denominator == 0.0) return null
            numerator / denominator
        } else {
            text.toDoubleOrNull() ?: return null
        }
        if (!seconds.isFinite() || seconds <= 0.0) return null
        return Math.round(seconds * 1_000_000_000.0)
    }

    // --- the wheel's assignment -----------------------------------------------------------

    const val SLIDER_ASSIGNMENT_SUFFIX = ".slider_assignment"
    const val SLIDER_TARGET_ZOOM = "Zoom"

    /** Assignment label → the setting-id suffixes it drives, in lookup order. */
    private val sliderTargetSuffixes: Map<String, List<String>> = mapOf(
        "Focus" to listOf(".manual_focus"),
        "ISO" to listOf(".iso"),
        "Shutter" to listOf(".shutter_speed"),
        "Exposure" to listOf(".exposure_value", ".exposure_compensation"),
        "White balance" to listOf(".white_balance"),
    )

    /**
     * The Slider tile: a per-mode pseudo-setting that never reaches the camera. Its choice list
     * is only what this mode actually offers (plus Zoom, which needs no spec), and its value
     * rides in [CameraState.settingValues] so it persists like everything else.
     */
    fun sliderAssignmentSpec(mode: CameraModeId, settings: List<CameraSettingSpec>): CameraSettingSpec {
        val options = buildList {
            sliderTargetSuffixes.forEach { (label, suffixes) ->
                if (settings.any { spec -> suffixes.any { spec.id.endsWith(it) } }) add(label)
            }
            add(SLIDER_TARGET_ZOOM)
        }
        val ordered = when {
            mode == CameraModeId.Panorama -> listOf(SLIDER_TARGET_ZOOM) + (options - SLIDER_TARGET_ZOOM)
            "Focus" in options -> listOf("Focus") + (options - "Focus")
            else -> options
        }
        return CameraSettingSpec(
            id = modeKey(mode) + SLIDER_ASSIGNMENT_SUFFIX,
            label = "Slider",
            group = "Control",
            kind = CameraSettingKind.Choice,
            options = ordered,
            defaultValue = ordered.first(),
        )
    }

    /** The spec the wheel currently drives, or null when the assignment is Zoom. */
    fun assignedSliderSpec(camera: CameraState): CameraSettingSpec? {
        val settings = settingsFor(camera)
        val assignSpec = sliderAssignmentSpec(camera.activeMode, settings)
        val choice = camera.settingValues[assignSpec.id] ?: assignSpec.defaultValue
        val suffixes = sliderTargetSuffixes[choice] ?: return null
        return settings.firstOrNull { spec -> suffixes.any { spec.id.endsWith(it) } }
    }

    /** Synthesized per-mode Choice that flips the wheel's travel over the focus scale. */
    fun focusDirectionSpec(focusSettingId: String): CameraSettingSpec = CameraSettingSpec(
        id = focusSettingId.removeSuffix(".manual_focus") + ".focus_direction",
        label = "Wheel Direction",
        group = "Focus",
        kind = CameraSettingKind.Choice,
        options = listOf("Normal", "Reversed"),
        defaultValue = "Normal",
    )

    /**
     * How fast a focus PULL travels, 1 (slowest) to 100 (fastest), per direction.
     *
     * A pull is what runs when focus jumps rather than steps: leaving autofocus, restoring a
     * session, or any move larger than a detent. The two directions are separately settable
     * because they are not symmetrical in practice — racking outward to infinity and racking
     * inward to a close subject want different pacing to read well on screen.
     */
    fun focusRampSpec(focusSettingId: String, inward: Boolean): CameraSettingSpec = CameraSettingSpec(
        id = focusSettingId.removeSuffix(".manual_focus") +
            if (inward) ".focus_ramp_in" else ".focus_ramp_out",
        label = if (inward) "Inward Focus Ramp" else "Outward Focus Ramp",
        group = "Focus",
        kind = CameraSettingKind.Slider,
        options = (1..100).map { it.toString() },
        defaultValue = FOCUS_RAMP_DEFAULT,
    )

    /** Ramp rate 1..100 for the active mode's focus, per direction. */
    fun focusRampLevel(camera: CameraState, focusSettingId: String, inward: Boolean): Int {
        val spec = focusRampSpec(focusSettingId, inward)
        return (camera.settingValues[spec.id] ?: spec.defaultValue).toIntOrNull()?.coerceIn(1, 100)
            ?: FOCUS_RAMP_DEFAULT.toInt()
    }

    const val FOCUS_RAMP_DEFAULT = "60"

    /** Whether the diver flipped the focus wheel for the active mode. */
    fun focusWheelReversed(camera: CameraState): Boolean {
        val focus = settingsFor(camera)
            .firstOrNull { it.id.endsWith(".manual_focus") } ?: return false
        val spec = focusDirectionSpec(focus.id)
        return (camera.settingValues[spec.id] ?: spec.defaultValue) == "Reversed"
    }

    private fun modeKey(mode: CameraModeId): String =
        primaryRailEntries.firstOrNull { it.mode == mode }?.key ?: mode.name.lowercase()

    /** A mode's own setting keys. Every resolve reads them, so each mode's are built once. */
    private class ModeKeys(prefix: String) {
        val lens = "$prefix.lens"
        val resolution = "$prefix.resolution"
        val frameRate = "$prefix.frame_rate"
    }

    private object ModeKeyCache {
        // A race only builds one mode's keys twice.
        val keys = arrayOfNulls<ModeKeys>(enumValues<CameraModeId>().size)
    }

    private fun modeKeys(mode: CameraModeId): ModeKeys =
        ModeKeyCache.keys[mode.ordinal] ?: ModeKeys(modeKey(mode)).also { ModeKeyCache.keys[mode.ordinal] = it }

    fun primaryIndexForMode(mode: CameraModeId): Int {
        val direct = primaryRailEntries.indexOfFirst { it.mode == mode }
        return if (direct >= 0) direct else 0
    }

    fun secondaryIndexForMode(mode: CameraModeId): Int {
        return if (secondaryModes.isEmpty()) 0 else secondaryModes.indexOf(mode).coerceAtLeast(0)
    }

    fun highlightedPrimaryEntry(camera: CameraState): CameraRailEntry {
        if (camera.highlightedPrimaryIndex == IDLE_DIM_RAIL_INDEX) return idleDimEntry
        if (camera.highlightedPrimaryIndex == SCREEN_BRIGHTNESS_RAIL_INDEX) return screenBrightnessEntry
        if (camera.highlightedPrimaryIndex == SHUT_OFF_RAIL_INDEX) return shutOffEntry
        if (camera.highlightedPrimaryIndex == VACUUM_RAIL_INDEX) return vacuumEntry
        if (camera.highlightedPrimaryIndex == SAFETY_STOP_RAIL_INDEX) return safetyStopEntry
        return primaryRailEntries[camera.highlightedPrimaryIndex.coerceIn(0, primaryRailEntries.lastIndex)]
    }

    fun highlightedSecondaryMode(camera: CameraState): CameraModeId {
        return if (secondaryModes.isEmpty()) {
            camera.activeMode
        } else {
            secondaryModes[camera.highlightedSecondaryIndex.coerceIn(0, secondaryModes.lastIndex)]
        }
    }

    fun selectedSetting(camera: CameraState): CameraSettingSpec? {
        val items = settingsBarItems(camera)
        if (items.isEmpty()) {
            return null
        }
        val cursor = camera.settingsCursor.coerceIn(0, items.lastIndex)
        val item = items.getOrNull(cursor)
        return if (item is BottomBarItem.Setting) item.spec else null
    }

    fun defaultSettingsCursor(
        mode: CameraModeId,
        variant: GalaxyDeviceVariant,
        showMore: Boolean = false,
    ): Int {
        val items = settingsBarItems(mode, variant, showMore)
        val modesIndex = items.indexOfFirst { it is BottomBarItem.ModesButton }
        return modesIndex.coerceAtLeast(0)
    }

    /** The lens the camera opens for this state, as the camera runtime resolves it; null where the mode has none. */
    fun selectedLens(camera: CameraState): String? =
        resolvedSettings(camera).lens(camera)

    /**
     * The zoom ratio the camera opens [lens] at: the lens's own ratio (0.6 for the 0.6x lens),
     * 1.0 for the front camera and for a mode without a lens choice.
     */
    fun lensZoomFactor(lens: String?): Double = when (lens) {
        null, "1x", "front" -> 1.0
        "0.6x" -> 0.6
        else -> lens.removeSuffix("x").toDoubleOrNull() ?: 1.0
    }

    /**
     * The lowest zoom ratio the selected lens and rate allow. A session of 100 fps or more stays
     * on its lens, so zoom stops at that lens's own ratio, or at the camera's highest ratio where
     * that is lower; otherwise the 0.6x lens, where the phone has one, is the widest view.
     */
    fun minimumZoom(camera: CameraState): Double {
        val resolved = resolvedSettings(camera)
        val lens = resolved.lens(camera)
        if (resolved.highSpeed) return lensZoomFactor(lens).coerceAtMost(camera.capabilities?.zoomMaxRatio ?: 8.0)
        return if (lens != "front" && "0.6x" in camera.detectedLenses) 0.6 else 1.0
    }

    /** True where [camera] opens a session of 100 fps or more. */
    fun recordsHighSpeed(camera: CameraState): Boolean = resolvedSettings(camera).highSpeed

    /** The entry a session of 100 fps or more gives [settingId], else null. */
    fun highSpeedEntry(camera: CameraState, settingId: String): CameraSettingSpec? {
        val resolved = resolvedSettings(camera)
        if (!resolved.highSpeed) return null
        return resolved.settings.firstOrNull { it.id == settingId }
    }

    /** The entry for [settingId] where a session of 100 fps or more withholds it, else null. */
    fun highSpeedWithheld(camera: CameraState, settingId: String): CameraSettingSpec? =
        highSpeedEntry(camera, settingId)?.takeIf { it.status == CameraFeatureStatus.Unavailable }

    fun launchCameraState(
        activeMode: CameraModeId,
        deviceVariant: GalaxyDeviceVariant = GalaxyDeviceVariant.S26Ultra,
        settingValues: Map<String, String> = defaultSettingValues,
        sliderSensitivities: Map<String, SliderSensitivity> = defaultSliderSensitivities,
        focusCurveModes: Map<String, FocusCurveMode> = defaultFocusCurveModes,
        showMoreSettings: Boolean = false,
        detectedLenses: List<String> = emptyList(),
    ): CameraState {
        // The camera opens on the saved lens at that lens's own ratio, so the zoom starts there too.
        return launchState(activeMode, deviceVariant, settingValues, sliderSensitivities, focusCurveModes,
            showMoreSettings, detectedLenses).let { state ->
            val zoom = lensZoomFactor(selectedLens(state))
            if (zoom == state.zoomFactor) state else state.copy(zoomFactor = zoom)
        }
    }

    private fun launchState(
        activeMode: CameraModeId,
        deviceVariant: GalaxyDeviceVariant,
        settingValues: Map<String, String>,
        sliderSensitivities: Map<String, SliderSensitivity>,
        focusCurveModes: Map<String, FocusCurveMode>,
        showMoreSettings: Boolean,
        detectedLenses: List<String>,
    ): CameraState {
        return CameraState(
            activeMode = activeMode,
            focusedZone = CameraUiZone.SettingsPanel,
            modeRailReturnZone = CameraUiZone.SettingsPanel,
            railLevel = if (secondaryModes.contains(activeMode)) CameraRailLevel.Secondary else CameraRailLevel.Primary,
            highlightedPrimaryIndex = primaryIndexForMode(activeMode),
            highlightedSecondaryIndex = secondaryIndexForMode(activeMode),
            settingsCursor = defaultSettingsCursor(activeMode, deviceVariant, showMoreSettings),
            settingsEditing = false,
            sliderEditTarget = SliderEditTarget.Value,
            settingValues = settingValues,
            sliderSensitivities = sliderSensitivities,
            focusCurveModes = focusCurveModes,
            detectedLenses = detectedLenses,
            deviceVariant = deviceVariant,
            showMoreSettings = showMoreSettings,
        )
    }

    /**
     * The persistent horizontal bar template, identical whether Options is open or closed:
     *
     *   [Options] · Lens · Exposure · Shutter · ISO · [MODE] · Focus · WB · Slider · Gallery
     *
     * Panorama keeps its complete capture surface visible around the mode token:
     *
     *   Sound · HDR/LOG · Lens · [PANORAMA] · EV · Zoom · Guides · Gallery
     *
     * Hyperlapse and the native-style compact modes keep their capture controls on the
     * housing-navigable rail. Modes whose complete top-level catalog fits do not retain a
     * redundant Options tile; Video keeps it for its secondary processing choices, and the
     * other recording modes (Slow Motion, Hyperlapse, Portrait Video) for their file options
     * such as Video bitrate.
     *
     *   Options · Flash · Guides · Day/Night · Lens · Duration · EV · [HYPERLAPSE] · Focus · Speed · Resolution · Format · Gallery
     *
     * [optionsMenuSettings] is derived from the actual bar setting IDs. Opening the vertical
     * Options panel therefore never reflows this bar, moves its cursor, or duplicates controls
     * the diver is operating by muscle memory.
     */
    fun settingsBarItems(
        mode: CameraModeId,
        variant: GalaxyDeviceVariant,
        showMore: Boolean,
        detectedLenses: List<String> = emptyList(),
        capabilities: CameraCapabilities? = null,
        videoShutterCapNs: Long? = null,
        selectedResolution: String? = null,
        superSteady: Boolean = false,
    ): List<BottomBarItem> {
        val allSettings = settingsFor(mode, variant, detectedLenses, capabilities, videoShutterCapNs, selectedResolution, superSteady)

        fun find(vararg suffixes: String): CameraSettingSpec? =
            allSettings.firstOrNull { spec -> suffixes.any { spec.id.endsWith(it) } }

        val lens = find(".lens") ?: synthesizedLensSpec(mode, variant, detectedLenses)
        val flash = find(".flash")
        val resolution = find(".resolution")
        val ev = find(".exposure_value", ".exposure_compensation", ".exposure")
        val shutter = find(".shutter_speed")
        val iso = find(".iso")
        val focus = find(".manual_focus")
        val focusMode = find(".focus_mode")
        val wb = find(".white_balance")
        val guides = find(".guides", ".grid")
        val hdr = find(".hdr")
        val log = find(".log")
        val frameRate = find(".frame_rate")
        val videoFormat = find(".video_format")
        val stabilization = find(".video_stabilization")
        val audioRecording = find(".audio_recording")
        val aspectRatio = find(".aspect_ratio")
        val timer = find(".timer")
        val filters = find(".filters")
        val megapixels = find(".megapixels")
        val saveFormat = find(".save_format")
        val motionPhoto = find(".motion_photo")
        val captureTime = find(".capture_time")
        val colorTemperature = find(".color_temperature")
        val radialBlur = find(".radial_blur")
        val backgroundEffect = find(".background_effect")
        val effectStrength = find(".effect_strength")
        val beauty = find(".beauty")
        val lighting = find(".lighting")
        val panoramaDynamicRange = if (mode == CameraModeId.Panorama) find(".hdr_log") else null
        val panoramaGuides = if (mode == CameraModeId.Panorama) guides else null
        val panoramaShutterSound = if (mode == CameraModeId.Panorama) find(".shutter_sound") else null
        val proGuides = if (mode == CameraModeId.Pro) guides else null
        val hyperlapseRecordingTime = if (mode == CameraModeId.Hyperlapse) find(".recording_time") else null
        val hyperlapseDayNight = if (mode == CameraModeId.Hyperlapse) find(".day_night") else null
        val hyperlapseGuides = if (mode == CameraModeId.Hyperlapse) guides else null
        val hyperlapseVideoFormat = if (mode == CameraModeId.Hyperlapse) videoFormat else null
        // Slow Motion FPS and Hyperlapse frame interval are the cadence controls a diver must be
        // able to reach without opening the long Options list. Both use the same housing Up/Down
        // editor path as every other quick control.
        val priorityFrameRate = when (mode) {
            CameraModeId.SlowMotion -> find(".frame_rate")
            CameraModeId.Hyperlapse -> find(".speed")
            else -> null
        }

        val spine = listOfNotNull(
            lens,
            ev,
            shutter,
            iso,
            priorityFrameRate,
            focus,
            wb,
            panoramaDynamicRange,
            panoramaGuides,
            panoramaShutterSound,
            proGuides,
            hyperlapseRecordingTime,
            hyperlapseDayNight,
            hyperlapseGuides,
        )
        val extras = allSettings.filter { it !in spine }
        val slider = sliderAssignmentSpec(mode, allSettings)

        if (mode == CameraModeId.Panorama) {
            return buildList {
                panoramaShutterSound?.let { add(BottomBarItem.Setting(it)) }
                panoramaDynamicRange?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                // Panorama has no manual focus/ISO/shutter target, so this assignment is Zoom.
                add(BottomBarItem.Setting(slider))
                wb?.let { add(BottomBarItem.Setting(it)) }
                panoramaGuides?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.Hyperlapse) {
            return buildList {
                add(BottomBarItem.MoreSettings)
                flash?.let { add(BottomBarItem.Setting(it)) }
                hyperlapseGuides?.let { add(BottomBarItem.Setting(it)) }
                hyperlapseDayNight?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                hyperlapseRecordingTime?.let { add(BottomBarItem.Setting(it)) }
                // Balance the rail around its fixed mode token so every control remains
                // visible at the right edge on the S24's landscape viewport.
                ev?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                // Match Pro: Focus is the first control immediately to the right of the mode.
                focus?.let { add(BottomBarItem.Setting(it)) }
                priorityFrameRate?.let { add(BottomBarItem.Setting(it)) }
                resolution?.let { add(BottomBarItem.Setting(it)) }
                hyperlapseVideoFormat?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.SlowMotion) {
            return buildList {
                add(BottomBarItem.MoreSettings)
                flash?.let { add(BottomBarItem.Setting(it)) }
                guides?.let { add(BottomBarItem.Setting(it)) }
                hdr?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                resolution?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                focus?.let { add(BottomBarItem.Setting(it)) }
                wb?.let { add(BottomBarItem.Setting(it)) }
                frameRate?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.PortraitVideo) {
            return buildList {
                add(BottomBarItem.MoreSettings)
                flash?.let { add(BottomBarItem.Setting(it)) }
                guides?.let { add(BottomBarItem.Setting(it)) }
                hdr?.let { add(BottomBarItem.Setting(it)) }
                resolution?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                focus?.let { add(BottomBarItem.Setting(it)) }
                backgroundEffect?.let { add(BottomBarItem.Setting(it)) }
                effectStrength?.let { add(BottomBarItem.Setting(it)) }
                audioRecording?.let { add(BottomBarItem.Setting(it)) }
                frameRate?.let { add(BottomBarItem.Setting(it)) }
                aspectRatio?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.Night) {
            return buildList {
                timer?.let { add(BottomBarItem.Setting(it)) }
                guides?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                captureTime?.let { add(BottomBarItem.Setting(it)) }
                aspectRatio?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.Food) {
            return buildList {
                guides?.let { add(BottomBarItem.Setting(it)) }
                radialBlur?.let { add(BottomBarItem.Setting(it)) }
                colorTemperature?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                aspectRatio?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.Portrait) {
            return buildList {
                flash?.let { add(BottomBarItem.Setting(it)) }
                guides?.let { add(BottomBarItem.Setting(it)) }
                timer?.let { add(BottomBarItem.Setting(it)) }
                beauty?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                backgroundEffect?.let { add(BottomBarItem.Setting(it)) }
                effectStrength?.let { add(BottomBarItem.Setting(it)) }
                lighting?.let { add(BottomBarItem.Setting(it)) }
                aspectRatio?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.Photo) {
            return buildList {
                flash?.let { add(BottomBarItem.Setting(it)) }
                guides?.let { add(BottomBarItem.Setting(it)) }
                timer?.let { add(BottomBarItem.Setting(it)) }
                motionPhoto?.let { add(BottomBarItem.Setting(it)) }
                saveFormat?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                focus?.let { add(BottomBarItem.Setting(it)) }
                megapixels?.let { add(BottomBarItem.Setting(it)) }
                aspectRatio?.let { add(BottomBarItem.Setting(it)) }
                filters?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        if (mode == CameraModeId.Video) {
            return buildList {
                // Auto FPS, Super Steady, aspect ratio and filters remain in Options. Everything
                // needed to define and monitor the recording itself stays on the housing rail.
                add(BottomBarItem.MoreSettings)
                flash?.let { add(BottomBarItem.Setting(it)) }
                guides?.let { add(BottomBarItem.Setting(it)) }
                hdr?.let { add(BottomBarItem.Setting(it)) }
                log?.let { add(BottomBarItem.Setting(it)) }
                lens?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.ModesButton)
                ev?.let { add(BottomBarItem.Setting(it)) }
                frameRate?.let { add(BottomBarItem.Setting(it)) }
                resolution?.let { add(BottomBarItem.Setting(it)) }
                videoFormat?.let { add(BottomBarItem.Setting(it)) }
                stabilization?.let { add(BottomBarItem.Setting(it)) }
                audioRecording?.let { add(BottomBarItem.Setting(it)) }
                add(BottomBarItem.GalleryShortcut)
            }
        }

        return buildList {
            if (extras.isNotEmpty()) {
                add(BottomBarItem.MoreSettings)
            }
            listOfNotNull(lens, ev, shutter, iso, priorityFrameRate)
                .forEach { add(BottomBarItem.Setting(it)) }
            add(BottomBarItem.ModesButton)
            listOfNotNull(focus, wb)
                .forEach { add(BottomBarItem.Setting(it)) }
            add(BottomBarItem.Setting(slider))
            proGuides?.let { add(BottomBarItem.Setting(it)) }
            add(BottomBarItem.GalleryShortcut)
        }
    }

    /** The bar exactly as the reducer must see it: same lenses, same capabilities, same video clamp as the UI. */
    fun settingsBarItems(camera: CameraState): List<BottomBarItem> = resolvedSettings(camera).barItems

    private fun buildSettingsBar(camera: CameraState): List<BottomBarItem> = settingsBarItems(
        mode = camera.activeMode,
        variant = camera.deviceVariant,
        showMore = camera.showMoreSettings,
        detectedLenses = camera.detectedLenses,
        capabilities = camera.capabilities,
        videoShutterCapNs = videoShutterCapNs(camera),
        selectedResolution = selectedResolution(camera),
        superSteady = camera.activeMode == CameraModeId.Video && camera.settingValues["video.super_steady"] == "On",
    )

    private fun selectedResolution(camera: CameraState): String? {
        val id = modeKeys(camera.activeMode).resolution
        return camera.settingValues[id] ?: defaultSettingValues[id]
    }

    /**
     * Settings owned by the vertical Options panel. The six manual controls already present on
     * the horizontal bar are excluded by identity, not by group name, so FPS, resolution, audio,
     * assist tools and metadata remain available even when they are capture-critical controls.
     */
    fun optionsMenuSettings(camera: CameraState): List<CameraSettingSpec> {
        val allSettings = settingsFor(camera)
        val horizontalIds = settingsBarItems(camera)
            .filterIsInstance<BottomBarItem.Setting>()
            .mapTo(mutableSetOf()) { it.spec.id }
        // Focus Assist and Focus Curve are edited inside the expanded Focus card and therefore
        // remain fully reachable without consuming two duplicate quick-bar or Options entries.
        if (horizontalIds.any { it.endsWith(".manual_focus") }) {
            allSettings
                .filter { it.id.endsWith(".focus_peaking") || it.id.endsWith(".focus_curve") }
                .mapTo(horizontalIds) { it.id }
        }
        val modeExtras = allSettings.filterNot {
            it.id in horizontalIds || (it.id.endsWith(".aspect_ratio") && it.options == listOf("Full"))
        } + if (camera.activeMode in setOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion) &&
            camera.capabilities?.pendingUhdRates?.isNotEmpty() == true) {
            listOf(CameraSettingSpec("verify_uhd", "Test UHD capture rates", "Video", CameraSettingKind.Choice,
                listOf("Open"), "Open"))
        } else emptyList()
        // One switch for every mode: arming it in one mode's Options arms it in all of them. A mode
        // with no Options panel does not grow one for it.
        val extras = if (modeExtras.isEmpty()) modeExtras else modeExtras + pointingGestureSetting
        // Slow Motion's Options tile exists only to reach Video bitrate. Its other extras (Playback FPS,
        // Audio recording, Focus mode, the UHD rate test) were never reachable from the housing in
        // Slow Motion and keep their resolved values.
        if (camera.activeMode == CameraModeId.SlowMotion) return extras.filter { it.id.endsWith(".video_bitrate") }
        if (camera.activeMode !in setOf(CameraModeId.Pro, CameraModeId.ProVideo)) return extras

        val locations = camera.recordingSaveLocations.ifEmpty { listOf(RecordingSaveLocation.Default) }
        val saveLocation = CameraSettingSpec(
            id = modeKey(camera.activeMode) + ".save_location",
            label = "Save location",
            group = "File",
            kind = CameraSettingKind.Choice,
            options = locations.map { it.name },
            defaultValue = camera.recordingSaveLocation.name,
            note = "MediaStore album; available albums are loaded when Options opens.",
        )
        if (camera.activeMode == CameraModeId.ProVideo) {
            // This is also the housing's Up/Down traversal order: the reducer and Compose panel
            // both consume this exact list. Keep the capture-defining choices first, followed by
            // the complete metadata block. Unlisted legacy controls remain reachable afterward.
            val settingsById = (extras + saveLocation).associateBy { it.id }
            val priorityIds = listOf(
                "pro_video.hdr",
                "pro_video.log",
                "pro_video.resolution",
                "pro_video.frame_rate",
                "pro_video.playback_fps",
                "pro_video.video_bitrate",
                "pro_video.guides",
                "pro_video.aspect_ratio",
                "pro_video.metering",
                "pro_video.video_stabilization",
                "pro_video.exposure_display",
                "pro_video.audio_recording",
                "pro_video.save_location",
                "pro_video.metadata_depth",
                "pro_video.metadata_temperature",
                "pro_video.metadata_heading",
                "pro_video.metadata_pressure",
                "pro_video.metadata_exposure",
            )
            val prioritized = priorityIds.mapNotNull(settingsById::get)
            return prioritized + (extras + saveLocation).filterNot { it.id in priorityIds }
        }

        val fileInsert = extras.indexOfFirst {
            it.id.endsWith(".save_format") || it.id.endsWith(".aspect_ratio")
        }.let { if (it < 0) 0 else it + 1 }
        return extras.toMutableList().apply { add(fileInsert.coerceIn(0, size), saveLocation) }
    }

    fun selectedOptionsSetting(camera: CameraState): CameraSettingSpec? {
        val settings = optionsMenuSettings(camera)
        return settings.getOrNull(camera.optionsMenuCursor.coerceIn(0, settings.lastIndex))
    }

    /**
     * Modes whose profile carries no `.lens` choice still get the Lens tile — built from the
     * probed lenses, or the variant's stock list. One tile, one mechanism, every mode.
     */
    private fun synthesizedLensSpec(
        mode: CameraModeId,
        variant: GalaxyDeviceVariant,
        detectedLenses: List<String>,
    ): CameraSettingSpec? {
        val options = (detectedLenses.ifEmpty { photoLenses(variant) })
        if (options.isEmpty()) return null
        return CameraSettingSpec(
            id = modeKey(mode) + ".lens",
            label = "Lens",
            group = "Optics",
            kind = CameraSettingKind.Choice,
            options = options,
            defaultValue = options.first(),
        )
    }

    fun currentValue(camera: CameraState, spec: CameraSettingSpec): String {
        if (spec.id.endsWith(".save_location")) return camera.recordingSaveLocation.name
        // Old builds persisted selections for catalog-only Samsung features. Never feed one of
        // those stale values back into the HUD or runtime after the control is classified as
        // unavailable; the supported baseline is the only truthful current value.
        if (spec.status == CameraFeatureStatus.Unavailable) return spec.defaultValue
        val value = camera.settingValues[spec.id] ?: spec.defaultValue
        return if (
            spec.id == "hyperlapse.manual_focus" &&
            camera.settingValues["hyperlapse.lens"] == "0.6x"
        ) {
            "Fixed"
        } else if (spec.id.endsWith(".grid") || spec.id.endsWith(".guides")) {
            canonicalGuideValue(value)
        } else if (spec.id == "pro_video.frame_rate" && '/' in value) {
            captureFrameRateFps(value)
                ?.let { captureFps -> "${captureFps}fps" }
                ?.takeIf { it in spec.options }
                ?: spec.defaultValue
        } else if (value == spec.defaultValue) {
            value
        } else if (spec.id.endsWith(".manual_focus") &&
            value.toDoubleOrNull()?.let { it.isFinite() && it in 0.0..1.0 } == true
        ) {
            // Focus pulls can fall between the UI's detents.
            value
        } else {
            value.takeIf { it in spec.options }
                ?: if (spec.id.endsWith(".video_bitrate")) nearestVideoBitrateOption(value, spec.options, spec.defaultValue)
                else spec.defaultValue
        }
    }

    /** Keeps guide selections made by older builds valid after the guide names were clarified. */
    fun canonicalGuideValue(value: String): String = when (value) {
        "3x3", "3×3 Grid" -> "Rule of Thirds"
        "Golden Ratio" -> "Phi Grid"
        "Fibonacci Left" -> "Fibonacci Spiral Left"
        "Fibonacci Right" -> "Fibonacci Spiral Right"
        "Lines & Patterns" -> "Lines and Patterns"
        else -> value
    }

    fun isWhiteBalanceAuto(value: String?): Boolean =
        value == WB_AUTO_CONTINUOUS || value == WB_AUTO_UNDERWATER ||
            value == WB_AUTO_SHUTTER || value == "Auto"

    /** Modes in which the phone HAL, rather than DiveControl's AU estimator, owns AWB. */
    fun isWhiteBalanceOemAuto(value: String?): Boolean =
        value == WB_AUTO_CONTINUOUS || value == WB_AUTO_SHUTTER || value == "Auto"

    fun isWhiteBalanceAutoUnderwater(value: String?): Boolean = value == WB_AUTO_UNDERWATER

    fun isWhiteBalanceAutoShutter(value: String?): Boolean = value == WB_AUTO_SHUTTER

    /** Every exposure control follows its ordered ring, including EV's Auto position. */
    fun isCircularSlider(spec: CameraSettingSpec): Boolean {
        if (spec.kind != CameraSettingKind.Slider) return false
        return spec.id.endsWith(".iso") ||
            spec.id.endsWith(".shutter_speed") ||
            spec.id.endsWith(".white_balance") || spec.id.endsWith(".exposure") ||
            spec.id.endsWith(".exposure_value") || spec.id.endsWith(".exposure_compensation")
    }

    /**
     * When the EV dial has no authority and flips into a read-only meter.
     *
     * The native rule (ProBasePresenter.updateEvState) locks EV only when BOTH ISO and shutter
     * are manual, because with one axis manual Samsung keeps AE metering the other through the
     * vendor aeExtraMode priority channel — and EV still steers that metering. That channel is
     * closed to third parties, so OUR lone-manual-axis implementation turns AE fully off and
     * freezes the other axis; the compensation index then does nothing the moment EITHER axis is
     * manual. The lock therefore follows what this app's sensor actually honours, not the native
     * UI's wider window — a dial that turns while the sensor ignores it is exactly the false
     * certainty CLAUDE.md forbids. This is also precisely the write-side gate: the controller
     * writes EV only while neither axis is manual (`!aeOff`), and the two rules must agree.
     */
    fun evMeterLocked(camera: CameraState, spec: CameraSettingSpec): Boolean {
        if (!spec.id.endsWith(".exposure_value") && !spec.id.endsWith(".exposure_compensation") &&
            !spec.id.endsWith(".exposure")) return false
        val prefix = spec.id.substringBeforeLast('.')
        val iso = camera.settingValues["$prefix.iso"]
        val shutter = camera.settingValues["$prefix.shutter_speed"]
        return (iso != null && iso != "Auto") || (shutter != null && shutter != "Auto")
    }

    /**
     * Re-spells the four exposure scales' CURRENT values onto the capability-clipped ladders.
     * Run when the hardware ranges arrive (UpdateCameraCapabilities).
     *
     * Persistence snaps against the FULL native tables because it cannot know this device, so a
     * stored value can be a real native rung the probed window then removes — "0.5\"" on a
     * sensor whose live-preview ceiling is 0.15 s. Left alone, the strip keeps showing a value
     * the write path clamps away, and the reducer resolves the unfound value from index 0 on the
     * next detent. The snap is nearest-by-value in each scale's own metric (log-space for the
     * two multiplicative scales), never lands on "Auto", and passes through anything already on
     * its clipped ladder — so it is idempotent and a no-op on the simulator.
     */
    fun resnapToClippedLadders(camera: CameraState): CameraState {
        var values = camera.settingValues
        // Slow Motion probes the active capture camera (including front-camera rate limits).
        // Those limits must never rewrite saved choices belonging to another mode.
        val modes = listOf(camera.activeMode)
        modes.forEach { mode ->
            val clippedSettings = settingsFor(camera.copy(activeMode = mode))
            clippedSettings
                .filter { spec -> spec.kind == CameraSettingKind.Slider }
                .forEach specLoop@{ spec ->
                    val magnitude: (String) -> Double? = when {
                        spec.id.endsWith(".iso") ->
                            { option -> option.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { kotlin.math.ln(it) } }
                        spec.id.endsWith(".shutter_speed") ->
                            { option -> shutterOptionNanos(option)?.takeIf { it > 0L }?.let { kotlin.math.ln(it.toDouble()) } }
                        spec.id.endsWith(".white_balance") ->
                            { option -> option.removeSuffix("K").toDoubleOrNull() }
                        spec.id.endsWith(".exposure_value") || spec.id.endsWith(".exposure_compensation") ||
                            spec.id == "slow_motion.exposure" ->
                            { option -> option.replace("+", "").toDoubleOrNull() }
                        else -> return@specLoop
                    }
                    val stored = values[spec.id] ?: return@specLoop
                    if (stored in spec.options) return@specLoop
                    if (spec.id.endsWith(".white_balance") && stored == "Auto") {
                        values = values + (spec.id to WB_AUTO_CONTINUOUS)
                        return@specLoop
                    }
                    val target = magnitude(stored) ?: return@specLoop
                    val nearest = spec.options
                        .mapNotNull { option -> magnitude(option)?.let { option to it } }
                        .minByOrNull { (_, value) -> kotlin.math.abs(value - target) }
                        ?.first ?: return@specLoop
                    values = values + (spec.id to nearest)
                }
            clippedSettings
                .filter { spec -> spec.kind != CameraSettingKind.Slider }
                .forEach choiceLoop@{ spec ->
                    // Read-time resolution (currentValue) handles a bitrate the route or encoder
                    // does not offer, and the Slow Motion playback and audio choices a capture rate
                    // does not offer; the stored choice survives for the next route or rate that does.
                    if (spec.id.endsWith(".video_bitrate") || spec.id == "slow_motion.playback_fps" ||
                        spec.id == "slow_motion.audio_recording") return@choiceLoop
                    var stored = values[spec.id] ?: return@choiceLoop
                    if (spec.id == "pro_video.frame_rate" && '/' in stored) {
                        stored = captureFrameRateFps(stored)
                            ?.let { captureFps -> "${captureFps}fps" }
                            ?: stored
                        values = values + (spec.id to stored)
                    }
                    if (stored !in spec.options) {
                        val targetFps = captureFrameRateFps(stored)
                        val replacement = if (spec.id.endsWith(".frame_rate") && targetFps != null) {
                            val targetPlayback = playbackFrameRateFps(stored) ?: targetFps.toDouble()
                            spec.options.minByOrNull { option ->
                                kotlin.math.abs((captureFrameRateFps(option) ?: targetFps) - targetFps) * 1000.0 +
                                    kotlin.math.abs((playbackFrameRateFps(option) ?: targetPlayback) - targetPlayback)
                            }
                        } else null
                        values = values + (spec.id to (replacement ?: spec.defaultValue))
                    }
                }
        }
        if (values === camera.settingValues) return camera
        val prefix = modeKey(camera.activeMode)
        // Capability discovery can normalize a stored rate after the user has already
        // chosen playback. Only a user change to capture settings resets playback.
        val updated = camera.copy(settingValues = values)
        return if (values["$prefix.resolution"] != camera.settingValues["$prefix.resolution"]) resnapToClippedLadders(updated) else updated
    }

    /**
     * The native auto-to-manual handoff (ProSliderContainerPresenter.onScrollStart): the first
     * movement out of Auto lands on the rung nearest what auto-exposure / auto-white-balance is
     * metering RIGHT NOW, not on the first rung of the dial. Distances are linear in the native
     * app's own metric (findNearestIso, findNearestShutterSpeed, kelvin/100 rounding) and the
     * candidates are the mode's CLIPPED options, so the seed can never name an unreachable rung.
     * Null when there is no metered seed — no telemetry yet, or a setting that has no Auto
     * conversion — and the caller steps the ladder normally instead.
     */
    fun meteredSeedValue(camera: CameraState, spec: CameraSettingSpec): String? {
        val metered = camera.meteredExposure
        return when {
            spec.id.endsWith(".iso") -> metered.iso?.let { iso ->
                spec.options.mapNotNull { option -> option.toIntOrNull()?.let { option to it } }
                    .minByOrNull { (_, value) -> kotlin.math.abs(value - iso) }?.first
            }
            spec.id.endsWith(".shutter_speed") -> metered.shutterNs?.let { ns ->
                nearestShutterOption(ns, spec.options)
            }
            spec.id.endsWith(".white_balance") -> metered.wbKelvin?.let { kelvin ->
                nearestWhiteBalanceOption(kelvin, spec.options)
            }
            else -> null
        }
    }

    fun focusAssistSettingId(focusSettingId: String): String? = when (focusSettingId) {
        "photo.manual_focus" -> "photo.focus_peaking"
        "expert.manual_focus" -> "expert.focus_peaking"
        "pro.manual_focus" -> "pro.focus_peaking"
        "pro_video.manual_focus" -> "pro_video.focus_peaking"
        "portrait_video.manual_focus" -> "portrait_video.focus_peaking"
        "hyperlapse.manual_focus" -> "hyperlapse.focus_peaking"
        "slow_motion.manual_focus" -> "slow_motion.focus_peaking"
        else -> null
    }

    fun focusCurveSettingId(focusSettingId: String): String? = when (focusSettingId) {
        "photo.manual_focus" -> "photo.focus_curve"
        "expert.manual_focus" -> "expert.focus_curve"
        "pro.manual_focus" -> "pro.focus_curve"
        "pro_video.manual_focus" -> "pro_video.focus_curve"
        "portrait_video.manual_focus" -> "portrait_video.focus_curve"
        "hyperlapse.manual_focus" -> "hyperlapse.focus_curve"
        "slow_motion.manual_focus" -> "slow_motion.focus_curve"
        else -> null
    }

    /**
     * Returns the effective lens list for a given camera state.
     * Uses dynamically detected lenses when available, otherwise falls back to
     * variant-based defaults. This ensures the app works on any phone model.
     */
    fun effectiveLenses(camera: CameraState): List<String> {
        return if (camera.detectedLenses.isNotEmpty()) {
            camera.detectedLenses
        } else {
            photoLenses(camera.deviceVariant)
        }
    }

    private fun choice(
        id: String,
        label: String,
        group: String,
        options: List<String>,
        defaultValue: String,
        status: CameraFeatureStatus = CameraFeatureStatus.Confirmed,
        note: String? = null,
    ): CameraSettingSpec {
        return CameraSettingSpec(
            id = id,
            label = label,
            group = group,
            kind = CameraSettingKind.Choice,
            options = options,
            defaultValue = defaultValue,
            status = status,
            note = note,
        )
    }

    private fun toggle(
        id: String,
        label: String,
        group: String,
        defaultValue: String = "Off",
        status: CameraFeatureStatus = CameraFeatureStatus.Confirmed,
        note: String? = null,
    ): CameraSettingSpec {
        return CameraSettingSpec(
            id = id,
            label = label,
            group = group,
            kind = CameraSettingKind.Toggle,
            options = listOf("Off", "On"),
            defaultValue = defaultValue,
            status = status,
            note = note,
        )
    }

    private fun slider(
        id: String,
        label: String,
        group: String,
        options: List<String>,
        defaultValue: String,
        status: CameraFeatureStatus = CameraFeatureStatus.Confirmed,
        note: String? = null,
        supportsSensitivity: Boolean = true,
    ): CameraSettingSpec {
        return CameraSettingSpec(
            id = id,
            label = label,
            group = group,
            kind = CameraSettingKind.Slider,
            options = options,
            defaultValue = defaultValue,
            status = status,
            note = note,
            supportsSensitivity = supportsSensitivity,
        )
    }

    private fun photoProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val megapixels = photoMegapixels(variant)
        return CameraModeProfile(
            mode = CameraModeId.Photo,
            modeName = CameraModeId.Photo.label,
            captureType = CameraCaptureType.Photo,
            availableLenses = lenses,
            availableResolutions = megapixels,
            availableFormatOptions = listOf("JPEG", "HEIF"),
            availableExposureControls = listOf("Flash", "Lens", "Exposure Value"),
            availableAssistTools = listOf("Motion photo", "Timer", "Filters", "Grid"),
            settings = listOf(
                choice("photo.flash", "Flash", "Core", listOf("Auto", "Off", "On"), "Auto"),
                choice("photo.megapixels", "Photo MP", "Core", megapixels, megapixels.first()),
                choice(
                    "photo.save_format",
                    "Photo format",
                    "File",
                    listOf("JPEG", "PNG", "HEIF", "RAW", "RAW + JPEG"),
                    "JPEG",
                ),
                choice("photo.aspect_ratio", "Aspect ratio", "Core", photoAspectRatios(), "4:3"),
                choice("photo.timer", "Timer", "Core", timerOptions(), "Off"),
                toggle(
                    "photo.motion_photo",
                    "Motion photo",
                    "Core",
                    status = CameraFeatureStatus.Unavailable,
                    note = "Motion Photo packaging needs the Samsung vendor capture pipeline.",
                ),
                choice("photo.lens", "Lens", "Core", lenses, "Auto"),
                // DiveControl housing enhancement: Samsung keeps these in Pro, but retaining
                // them here preserves the underwater focus workflow without hiding any native
                // Photo control added above.
                slider("photo.manual_focus", "Focus", "DiveControl", focusOptions, "AF"),
                toggle("photo.focus_peaking", "Focus Assist", "DiveControl"),
                choice("photo.focus_curve", "Focus Curve", "DiveControl", focusCurveOptions(), "SquareRoot"),
                slider("photo.exposure_compensation", "EV", "Core", evQuickOptions, "0.0"),
                choice("photo.filters", "Filters", "Core", underwaterFilterOptions, "Off"),
                choice("photo.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
            ),
        )
    }

    private fun portraitProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
        mode = CameraModeId.Portrait,
        modeName = CameraModeId.Portrait.label,
        captureType = CameraCaptureType.Photo,
        availableLenses = lenses,
        availableResolutions = listOf("Auto"),
        availableExposureControls = listOf("Flash", "Lens", "Exposure Value"),
        availableAssistTools = listOf("Timer", "Beauty", "Lighting", "Background effects", "Grid"),
        settings = listOf(
            choice("portrait.flash", "Flash", "Core", listOf("Off", "On"), "Off"),
            choice("portrait.lens", "Lens", "Core", lenses, "1x"),
            choice("portrait.timer", "Timer", "Core", timerOptions(), "Off"),
            choice("portrait.aspect_ratio", "Aspect ratio", "Core", photoAspectRatios(), "4:3"),
            slider("portrait.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
            choice(
                "portrait.background_effect",
                "Background effect",
                "Portrait",
                listOf("Blur", "Studio", "High-key mono", "Low-key mono", "Backdrop", "Color point"),
                "Blur",
                CameraFeatureStatus.Confirmed,
                "Applies the selected look around a detected person in the preview and photo.",
            ),
            slider(
                "portrait.effect_strength",
                "Effect strength",
                "Portrait",
                (0..7).map(Int::toString),
                "5",
                CameraFeatureStatus.Confirmed,
                "Adjusts the portrait effect from the original photo at 0 to full strength at 7.",
                supportsSensitivity = false,
            ),
            choice(
                "portrait.beauty",
                "Skin smoothness",
                "Portrait",
                listOf("Off") + (1..8).map(Int::toString),
                "Off",
                CameraFeatureStatus.Unavailable,
                "Samsung face-retouch processing is vendor-only.",
            ),
            slider(
                "portrait.lighting",
                "Lighting",
                "Portrait",
                (0..7).map(Int::toString),
                "4",
                CameraFeatureStatus.Unavailable,
                "The native eight-step lighting control is catalogued; rendering is vendor-only.",
                supportsSensitivity = false,
            ),
            choice("portrait.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
        ),
        )
    }

    private fun foodProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
        mode = CameraModeId.Food,
        modeName = CameraModeId.Food.label,
        captureType = CameraCaptureType.Photo,
        availableLenses = lenses,
        availableResolutions = listOf("Auto"),
        availableExposureControls = listOf("Colour temperature", "Exposure Value"),
        availableAssistTools = listOf("Blur effect", "Grid"),
        settings = listOf(
            choice("food.lens", "Lens", "Core", lenses, "1x"),
            slider(
                "food.color_temperature",
                "Colour temperature",
                "Food",
                (-4..4).map { if (it > 0) "+$it" else it.toString() },
                "0",
                CameraFeatureStatus.Confirmed,
                "Mapped onto DiveControl's calibrated 3200K-6800K white-balance renderer.",
                supportsSensitivity = false,
            ),
                toggle(
                    "food.radial_blur",
                    "Blur effect",
                    "Food",
                    "Off",
                CameraFeatureStatus.Unavailable,
                "The movable food focus area is a Samsung computational effect.",
            ),
            slider("food.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
            choice("food.aspect_ratio", "Aspect ratio", "Core", photoAspectRatios(), "4:3"),
            choice("food.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
        ),
        )
    }

    private fun expertRawProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val megapixels = photoMegapixels(variant)
        return CameraModeProfile(
            mode = CameraModeId.ExpertRaw,
            modeName = CameraModeId.ExpertRaw.label,
            captureType = CameraCaptureType.Photo,
            availableLenses = lenses,
            availableResolutions = megapixels,
            availableFormatOptions = listOf("RAW", "JPEG", "RAW + JPEG"),
            availableExposureControls = listOf("White balance", "ISO", "Focus", "Shutter", "Exposure value"),
            availableAssistTools = listOf(
                "Exposure monitor", "Virtual aperture", "ND filter", "Astrophotography",
                "Astro Portrait", "Multi Exposures", "Ocean Mode", "Guidelines", "Grid", "HDR",
            ),
            settings = listOf(
                choice("expert.flash", "Flash", "Core", listOf("Auto", "Off", "On"), "Off"),
                choice("expert.megapixels", "Photo MP", "Core", megapixels, megapixels.first()),
                choice("expert.aspect_ratio", "Aspect ratio", "Core", photoAspectRatios(), "4:3",
                    note = "Sets JPEG framing. Sensor DNG files retain their native dimensions."),
                choice("expert.save_format", "RAW / JPEG", "Core", listOf("RAW", "JPEG", "RAW + JPEG", "PNG", "HEIF"), "RAW + JPEG"),
                choice("expert.lens", "Lens", "Core", lenses, "Auto"),
                slider("expert.white_balance", "White balance", "Manual", whiteBalanceOptions, WB_AUTO_CONTINUOUS),
                slider("expert.iso", "ISO", "Manual", isoOptions, "Auto"),
                slider("expert.manual_focus", "Focus", "Manual", focusOptions, "AF"),
                toggle("expert.focus_peaking", "Focus Assist", "Assist"),
                choice("expert.focus_curve", "Focus Curve", "Assist", focusCurveOptions(), "SquareRoot"),
                slider("expert.shutter_speed", "Shutter", "Manual", shutterOptions, "Auto"),
                slider("expert.exposure_value", "Exposure Value", "Manual", evProOptions, "0.0"),
                toggle("expert.exposure_monitor", "Exposure monitor", "Assist"),
                choice("expert.guidelines", "Guidelines", "Assist", listOf("Off", "On"), "On"),
                choice("expert.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
                choice("expert.hdr", "HDR", "Assist", listOf("Off", "On"), "On"),
                slider(
                    "expert.virtual_aperture",
                    "Virtual aperture",
                    "Expert RAW Labs",
                    virtualApertureOptions,
                    "F16.0",
                    CameraFeatureStatus.Confirmed,
                    "Applies a graduated computational depth-of-field effect to the JPEG companion; the sensor DNG remains untouched.",
                    supportsSensitivity = false,
                ),
                choice(
                    "expert.nd_filter",
                    "ND filter",
                    "Expert RAW Labs",
                    listOf("Off", "2 stops", "4 stops", "6 stops", "8 stops", "10 stops"),
                    "Off",
                    CameraFeatureStatus.Confirmed,
                    "Accumulates and averages a stop-scaled frame sequence to create real motion smoothing without a colour cast.",
                ),
                choice(
                    "expert.astrophotography",
                    "Astrophotography",
                    "Expert RAW Labs",
                    listOf("Off", "4 min", "7 min", "10 min"),
                    "Off",
                    CameraFeatureStatus.Confirmed,
                    "Captures and averages registered samples across the selected real duration for lower noise and stronger star detail.",
                ),
                toggle(
                    "expert.astro_portrait",
                    "Astro Portrait",
                    "Expert RAW Labs",
                    status = CameraFeatureStatus.Confirmed,
                    note = "Captures a flash-lit subject frame and combines it with a long stacked sky sequence.",
                ),
                toggle(
                    "expert.multi_exposure",
                    "Multi Exposures",
                    "Expert RAW Labs",
                    status = CameraFeatureStatus.Confirmed,
                    note = "Combines two to nine real captures using Add, Average, Bright, or Dark pixel blending.",
                ),
                choice(
                    "expert.multi_exposure_shutter",
                    "Multi Exposure shutter",
                    "Expert RAW Labs",
                    listOf("Continuous", "Manual"),
                    "Manual",
                    CameraFeatureStatus.Confirmed,
                    "Continuous captures the sequence automatically; Manual advances one exposure per shutter press.",
                ),
                choice(
                    "expert.multi_exposure_overlay",
                    "Multi Exposure overlay",
                    "Expert RAW Labs",
                    listOf("Add", "Average", "Bright", "Dark"),
                    "Average",
                    CameraFeatureStatus.Confirmed,
                    "Selects the pixel compositor used for the completed multi-exposure image.",
                ),
                slider(
                    "expert.multi_exposure_frames",
                    "Multi Exposure frames",
                    "Expert RAW Labs",
                    (2..9).map(Int::toString),
                    "2",
                    CameraFeatureStatus.Confirmed,
                    "Sets the real capture count from two through nine frames.",
                    supportsSensitivity = false,
                ),
                toggle(
                    "expert.ocean_mode",
                    "Ocean Mode",
                    "Expert RAW Labs",
                    status = CameraFeatureStatus.Confirmed,
                    note = "Uses DiveControl's live underwater white-balance estimator; Samsung's lens-distortion correction remains vendor-only.",
                ),
                slider(
                    "expert.aqua_tone",
                    "Aqua tone",
                    "Ocean Mode",
                    (-4..4).map { if (it > 0) "+$it" else it.toString() },
                    "0",
                    CameraFeatureStatus.Confirmed,
                    "Fine-tunes the underwater colour balance while Ocean Mode is on.",
                    supportsSensitivity = false,
                ),
                choice(
                    "expert.ocean_capture_interval",
                    "Capture interval",
                    "Ocean Mode",
                    listOf("Off", "2s", "5s", "10s"),
                    "Off",
                    CameraFeatureStatus.Confirmed,
                    "The first shutter starts repeated Ocean captures at this interval; the next shutter stops the sequence.",
                ),
            ),
        )
    }

    private fun proProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val megapixels = photoMegapixels(variant)
        return CameraModeProfile(
            mode = CameraModeId.Pro,
            modeName = CameraModeId.Pro.label,
            captureType = CameraCaptureType.Photo,
            availableLenses = lenses,
            availableResolutions = megapixels,
            availableFormatOptions = listOf("JPEG", "PNG", "HEIF", "RAW", "RAW + JPEG"),
            availableExposureControls = listOf("White balance", "ISO", "Focus", "Shutter", "Exposure value"),
            availableAssistTools = listOf("Zebra", "False colour", "Guides", "HDR"),
            settings = listOf(
                slider("pro.white_balance", "White balance", "Manual", whiteBalanceOptions, WB_AUTO_CONTINUOUS),
                slider("pro.iso", "ISO", "Manual", isoOptions, "Auto"),
                slider("pro.manual_focus", "Focus", "Manual", focusOptions, "AF"),
                toggle("pro.focus_peaking", "Focus Assist", "Assist"),
                choice("pro.focus_curve", "Focus Curve", "Assist", focusCurveOptions(), "SquareRoot"),
                slider("pro.shutter_speed", "Shutter", "Manual", shutterOptions, "Auto"),
                slider("pro.exposure_value", "Exposure Value", "Manual", evProOptions, "0.0"),
                choice("pro.megapixels", "Photo resolution", "File", megapixels, megapixels.first()),
                choice(
                    "pro.save_format",
                    "Photo format",
                    "File",
                    listOf("JPEG", "PNG", "HEIF", "RAW", "RAW + JPEG"),
                    "JPEG",
                    CameraFeatureStatus.Confirmed,
                    "RAW + JPEG writes a sensor DNG and full-quality JPEG from one exposure when the active lens reports CameraX RAW_JPEG support.",
                ),
                choice(
                    "pro.aspect_ratio",
                    "Aspect ratio",
                    "File",
                    photoAspectRatios(),
                    "4:3",
                ),
                choice("pro.timer", "Timer", "Core", timerOptions(), "Off"),
                choice("pro.flash", "Flash", "Core", listOf("Auto", "Off", "On"), "Off"),
                choice("pro.lens", "Lens", "Core", lenses, "Auto"),
                choice("pro.metering", "Metering", "Exposure", meteringOptions(), "Matrix"),
                toggle("pro.histogram", "Histogram", "Assist", "On"),
                choice("pro.filters", "Filters", "Core", underwaterFilterOptions, "Off"),
                choice("pro.guides", "Guides", "Assist", guideOptions(), "Rule of Thirds"),
                choice("pro.exposure_display", "Exposure display", "Assist", exposureDisplayOptions(), "Off"),
                choice("pro.hdr", "HDR photo", "Dynamic range", listOf("Off", "On"), "On"),
                slider(
                    "pro.virtual_aperture",
                    "Virtual aperture",
                    "Creative",
                    virtualApertureOptions,
                    "F16.0",
                    CameraFeatureStatus.Confirmed,
                    "Applies computational depth of field to the JPEG output; the physical lens and paired DNG remain unchanged.",
                    supportsSensitivity = false,
                ),
                *metadataSettings("pro").toTypedArray(),
            ),
        )
    }

    private fun panoramaProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
        mode = CameraModeId.Panorama,
        modeName = CameraModeId.Panorama.label,
        captureType = CameraCaptureType.Photo,
        availableLenses = lenses,
        availableResolutions = listOf("Auto"),
        availableExposureControls = listOf("Exposure value"),
        availableAssistTools = listOf("Guides", "HDR / LOG"),
        settings = listOf(
            choice("panorama.lens", "Lens", "Core", lenses, "1x"),
            choice("panorama.aspect_ratio", "Aspect ratio", "Core", listOf("Full"), "Full",
                note = "The viewfinder fills the screen. The sweep determines the stitched image width."),
            slider("panorama.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
            slider("panorama.white_balance", "White balance", "Manual", whiteBalanceOptions, WB_AUTO_CONTINUOUS),
            choice(
                "panorama.hdr_log",
                "HDR / LOG",
                "Dynamic range",
                listOf("Off", "HDR", "LOG"),
                "HDR",
            ),
            choice("panorama.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
            toggle(
                "panorama.shutter_sound",
                "Shutter sound",
                "Capture",
                defaultValue = "Off",
                note = "Optional audible cue when Panorama capture starts and stops.",
            ),
        ),
        )
    }

    private fun nightProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
            mode = CameraModeId.Night,
            modeName = CameraModeId.Night.label,
            captureType = CameraCaptureType.Photo,
            availableLenses = lenses,
            availableResolutions = listOf("Auto"),
            availableExposureControls = listOf("Exposure value"),
            availableAssistTools = listOf("Grid"),
            settings = listOf(
                choice("night.lens", "Lens", "Core", lenses, "1x"),
                slider("night.exposure", "Exposure Value", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
                choice("night.timer", "Timer", "Core", timerOptions(), "Off"),
                choice("night.aspect_ratio", "Aspect ratio", "Core", photoAspectRatios(), "4:3"),
                choice(
                    "night.capture_time",
                    "Capture time",
                    "Night",
                    listOf("Auto", "Max"),
                    "Auto",
                    CameraFeatureStatus.Unavailable,
                    "Samsung's multi-frame Night exposure is vendor-only.",
                ),
                choice("night.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
            ),
        )
    }

    private fun burstProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val megapixels = photoMegapixels(variant)
        return CameraModeProfile(
            mode = CameraModeId.Burst,
            modeName = CameraModeId.Burst.label,
            captureType = CameraCaptureType.Photo,
            availableLenses = lenses,
            availableResolutions = megapixels,
            availableFormatOptions = listOf("JPEG", "RAW"),
            settings = listOf(
                choice("burst.flash", "Flash", "Core", listOf("Off", "On"), "Off"),
                choice("burst.megapixels", "Photo MP", "Core", megapixels, megapixels.first()),
                choice("burst.lens", "Lens", "Core", lenses, "1x"),
                choice("burst.capture_length", "Burst length", "Core", listOf("Short", "Medium", "Long"), "Medium"),
            ),
        )
    }

    private fun singleTakeProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
            mode = CameraModeId.SingleTake,
            modeName = CameraModeId.SingleTake.label,
            captureType = CameraCaptureType.Hybrid,
            availableLenses = lenses,
            availableResolutions = photoMegapixels(variant),
            availableFrameRates = listOf("Auto"),
            availableFormatOptions = listOf("JPEG", "MP4"),
            settings = listOf(
                choice("single_take.duration", "Duration", "Core", listOf("5s", "10s", "15s"), "10s"),
                choice("single_take.megapixels", "Photo MP", "Core", photoMegapixels(variant), photoMegapixels(variant).first()),
                choice("single_take.lens", "Lens", "Core", lenses, "1x"),
            ),
        )
    }

    private fun hyperlapseProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
            mode = CameraModeId.Hyperlapse,
            modeName = CameraModeId.Hyperlapse.label,
            captureType = CameraCaptureType.Video,
            availableLenses = lenses,
            availableResolutions = listOf("FHD", "UHD 4K"),
            availableFrameRates = listOf("Night 45x", "Night 15x", "Auto", "5x", "10x", "15x", "30x", "60x"),
            availableFormatOptions = listOf("H.264", "HEVC / H.265"),
            availableExposureControls = listOf("Exposure value", "Focus"),
            availableAssistTools = listOf("Day / Night", "Focus Assist", "Grid"),
            settings = listOf(
                choice("hyperlapse.flash", "Flash / Torch", "Core", listOf("Off", "Torch"), "Off"),
                choice("hyperlapse.resolution", "Video size", "Core", listOf("FHD", "UHD 4K"), "FHD"),
                choice("hyperlapse.aspect_ratio", "Aspect ratio", "Core", listOf("Full"), "Full",
                    note = "The viewfinder fills the screen. The recorder uses the selected video size."),
                choice("hyperlapse.lens", "Lens", "Core", lenses, "1x"),
                slider("hyperlapse.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
                choice(
                    "hyperlapse.video_format",
                    "Video format",
                    "File",
                    listOf("H.264", "HEVC / H.265"),
                    "HEVC / H.265",
                    CameraFeatureStatus.Confirmed,
                    "HEVC and H.265 are two names for the same codec; this selects Android's HEVC encoder.",
                ),
                videoBitrateSetting("hyperlapse"),
                choice(
                    "hyperlapse.recording_time",
                    "Recording time",
                    "Core",
                    listOf("∞", "10m", "30m", "60m", "120m", "180m", "300m"),
                    "∞",
                ),
                choice(
                    "hyperlapse.speed",
                    "Speed",
                    "Core",
                    listOf("Night 45x", "Night 15x", "Auto", "5x", "10x", "15x", "30x", "60x"),
                    "Auto",
                    CameraFeatureStatus.Confirmed,
                    "Samsung dial order; each multiplier maps to a real 30/speed capture rate and 30 fps playback.",
                ),
                choice(
                    "hyperlapse.day_night",
                    "Day / Night",
                    "Core",
                    listOf("Day", "Night"),
                    "Day",
                    CameraFeatureStatus.Confirmed,
                    "Night accumulates camera frames on the GPU for reduced noise and light trails.",
                ),
                slider("hyperlapse.manual_focus", "Focus", "Manual", focusOptions, "AF"),
                toggle("hyperlapse.focus_peaking", "Focus Assist", "Assist"),
                choice("hyperlapse.focus_curve", "Focus Curve", "Assist", focusCurveOptions(), "SquareRoot"),
                choice("hyperlapse.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
            ),
        )
    }

    private fun videoProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val resolutions = listOf("8K", "UHD 4K", "FHD", "HD 720p", "SD 480p")
        val frameRates = videoFrameRates(variant)
        return CameraModeProfile(
            mode = CameraModeId.Video,
            modeName = CameraModeId.Video.label,
            captureType = CameraCaptureType.Video,
            availableLenses = lenses,
            availableResolutions = resolutions,
            availableFrameRates = frameRates,
            availableFormatOptions = listOf("H.264", "HEVC", "HDR", "Log"),
            availableAudioControls = listOf("Audio recording"),
            availableAssistTools = listOf("Auto FPS", "Video stabilization", "Super Steady", "Filters", "Grid"),
            settings = listOf(
                choice(
                    "video.resolution",
                    "Video size",
                    "Core",
                    resolutions,
                    "UHD 4K",
                    CameraFeatureStatus.Confirmed,
                    "Every entry is capability-gated; 8K uses the verified Camera2 + HEVC path.",
                ),
                choice("video.frame_rate", "Capture FPS", "Core", frameRates, "30fps"),
                playbackSetting("video"),
                videoBitrateSetting("video"),
                choice("video.aspect_ratio", "Aspect ratio", "Core", videoAspectRatios(), "16:9"),
                choice("video.lens", "Lens", "Core", lenses, "1x"),
                choice("video.flash", "Flash / Torch", "Core", listOf("Off", "Torch"), "Off"),
                slider("video.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
                choice("video.auto_fps", "Auto FPS", "Video", listOf("Off", "30fps", "30/60fps"), "Off"),
                choice("video.video_format", "Video format", "File", listOf("H.264", "HEVC"), "H.264"),
                choice("video.video_stabilization", "Video stabilization", "Stabilization", listOf("Off", "Standard"), "Standard"),
                toggle(
                    "video.super_steady",
                    "Super Steady",
                    "Stabilization",
                    "Off",
                    CameraFeatureStatus.Unavailable,
                    "Available when the camera exposes Samsung's Super Steady controls.",
                ),
                choice("video.hdr", "HDR", "Dynamic range", listOf("Off", "On"), "Off"),
                choice("video.log", "Log", "Dynamic range", listOf("Off", "On"), "Off"),
                toggle("video.audio_recording", "Audio recording", "Audio", "On"),
                choice("video.filters", "Filters", "Core", underwaterFilterOptions, "Off"),
                choice("video.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
            ),
        )
    }

    private fun proVideoProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val frameRates = videoFrameRates(variant)
        return CameraModeProfile(
            mode = CameraModeId.ProVideo,
            modeName = CameraModeId.ProVideo.label,
            captureType = CameraCaptureType.Video,
            availableLenses = lenses,
            availableResolutions = videoResolutionOptions,
            availableFrameRates = frameRates,
            availableFormatOptions = listOf("Standard", "HDR", "Samsung LOG (experimental)"),
            availableExposureControls = listOf(
                "White balance", "ISO", "Focus", "Shutter", "Exposure value",
                "Frame rate / playback",
            ),
            availableAudioControls = listOf("Microphone audio"),
            availableAssistTools = listOf("Zebra", "False colour", "Guides", "HDR", "Samsung LOG (experimental)"),
            settings = listOf(
                slider("pro_video.white_balance", "White balance", "Manual", whiteBalanceOptions, WB_AUTO_CONTINUOUS),
                slider("pro_video.iso", "ISO", "Manual", isoOptions, "Auto"),
                slider("pro_video.manual_focus", "Focus", "Manual", focusOptions, "AF"),
                toggle("pro_video.focus_peaking", "Focus Assist", "Assist"),
                choice("pro_video.focus_curve", "Focus Curve", "Assist", focusCurveOptions(), "SquareRoot"),
                slider("pro_video.shutter_speed", "Shutter", "Manual", shutterOptions, "Auto"),
                slider("pro_video.exposure_value", "Exposure Value", "Manual", evProOptions, "0.0"),
                choice("pro_video.resolution", "Resolution", "File", videoResolutionOptions, "UHD 4K"),
                choice(
                    "pro_video.frame_rate",
                    "Capture FPS",
                    "File",
                    frameRates,
                    "30fps",
                ),
                playbackSetting("pro_video"),
                videoBitrateSetting("pro_video"),
                choice(
                    "pro_video.aspect_ratio",
                    "Aspect ratio",
                    "File",
                    listOf("16:9", "4:3", "Full"),
                    "16:9",
                ),
                choice("pro_video.flash", "Flash / Torch", "Core", listOf("Off", "Torch"), "Off"),
                choice("pro_video.lens", "Lens", "Core", lenses, "Auto"),
                choice("pro_video.metering", "Metering", "Exposure", meteringOptions(), "Matrix"),
                choice("pro_video.guides", "Guides", "Assist", guideOptions(), "Rule of Thirds"),
                choice("pro_video.exposure_display", "Exposure display", "Assist", exposureDisplayOptions(), "Off"),
                // Both default OFF: wide-dynamic-range capture is a deliberate grading workflow.
                choice("pro_video.hdr", "HDR video", "Dynamic range", listOf("Off", "On"), "Off"),
                choice("pro_video.log", "Samsung LOG (experimental)", "Dynamic range", listOf("Off", "On"), "Off"),
                choice("pro_video.video_stabilization", "Video stabilization", "Stabilization", listOf("Off", "Standard"), "Off"),
                toggle("pro_video.audio_recording", "Microphone audio", "Audio", "On"),
                *metadataSettings("pro_video").toTypedArray(),
            ),
        )
    }

    private fun portraitVideoProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
        mode = CameraModeId.PortraitVideo,
        modeName = CameraModeId.PortraitVideo.label,
        captureType = CameraCaptureType.Video,
        availableLenses = lenses,
        availableResolutions = listOf("FHD", "UHD 4K"),
        availableFrameRates = listOf("30fps"),
        availableAudioControls = listOf("Audio recording"),
        availableExposureControls = listOf("Exposure value", "Focus"),
        availableAssistTools = listOf("Portrait Video Effects", "Focus Assist", "HDR", "Grid"),
        settings = listOf(
            choice("portrait_video.lens", "Lens", "Core", lenses, "1x"),
            choice("portrait_video.aspect_ratio", "Aspect ratio", "Core", videoAspectRatios(), "16:9"),
            choice("portrait_video.resolution", "Video size", "Core", listOf("FHD", "UHD 4K"), "FHD"),
            choice("portrait_video.frame_rate", "Frame rate", "Core", listOf("30fps"), "30fps"),
            videoBitrateSetting("portrait_video"),
            choice("portrait_video.flash", "Flash / Torch", "Core", listOf("Off", "Torch"), "Off"),
            slider("portrait_video.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
                choice(
                    "portrait_video.background_effect",
                "Portrait Video Effects",
                "Portrait",
                listOf("Blur", "Big circle", "Colour point", "Glitch"),
                "Blur",
                    CameraFeatureStatus.Confirmed,
                "On-device person segmentation and recorded GPU effects.",
            ),
                slider(
                    "portrait_video.effect_strength",
                "Effect strength",
                "Portrait",
                (0..7).map(Int::toString),
                "4",
                    CameraFeatureStatus.Unavailable,
                "The native eight-step control is catalogued; rendering is vendor-only.",
                supportsSensitivity = false,
            ),
            slider("portrait_video.manual_focus", "Focus", "Manual", focusOptions, "AF"),
            toggle("portrait_video.focus_peaking", "Focus Assist", "Assist"),
            choice("portrait_video.focus_curve", "Focus Curve", "Assist", focusCurveOptions(), "SquareRoot"),
            choice("portrait_video.hdr", "HDR", "Dynamic range", listOf("Off", "On"), "Off"),
            toggle("portrait_video.audio_recording", "Audio recording", "Audio", "On"),
            choice("portrait_video.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
        ),
        )
    }

    private fun slowMotionProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
        mode = CameraModeId.SlowMotion,
        modeName = CameraModeId.SlowMotion.label,
        captureType = CameraCaptureType.Video,
        availableLenses = lenses,
        availableResolutions = listOf("HD 720p", "FHD 1920×824", "FHD", "UHD 4K", "8K"),
        availableFrameRates = listOf("24fps", "30fps", "48fps", "60fps", "100fps", "120fps", "240fps"),
        availableExposureControls = listOf("Exposure value", "Focus"),
        availableAssistTools = listOf("HDR", "Grid"),
        settings = listOf(
            choice("slow_motion.resolution", "Video size", "Core", listOf("HD 720p", "FHD 1920×824", "FHD", "UHD 4K", "8K"), "FHD"),
            choice("slow_motion.aspect_ratio", "Aspect ratio", "Core", listOf("Full"), "Full",
                note = "The viewfinder fills the screen. The recorder uses the selected video size."),
            choice(
                "slow_motion.frame_rate",
                "Capture FPS",
                "Core",
                listOf("24fps", "30fps", "48fps", "60fps", "100fps", "120fps", "240fps"),
                "60fps",
            ),
            playbackSetting("slow_motion", SLOW_MOTION_PLAYBACK_DEFAULT),
            videoBitrateSetting("slow_motion"),
            toggle("slow_motion.audio_recording", "Audio recording", "Audio", "Off"),
            choice("slow_motion.lens", "Lens", "Core", lenses, "1x"),
            choice("slow_motion.flash", "Flash / Torch", "Core", listOf("Off", "Torch"), "Off"),
            slider("slow_motion.exposure", "EV", "Core", evQuickOptions, "0.0", supportsSensitivity = false),
            slider("slow_motion.manual_focus", "Focus", "Manual", focusOptions, "AF"),
            toggle("slow_motion.focus_peaking", "Focus Assist", "Assist"),
            choice("slow_motion.focus_curve", "Focus Curve", "Assist", focusCurveOptions(), "SquareRoot"),
            slider("slow_motion.white_balance", "White balance", "Manual", whiteBalanceOptions, WB_AUTO_CONTINUOUS),
                choice(
                    "slow_motion.focus_mode",
                "Focus",
                "Manual",
                listOf("Continuous AF", "Single AF"),
                "Continuous AF",
                    CameraFeatureStatus.Confirmed,
                "48/60 fps supports continuous or single autofocus. At 120/240 fps the camera requires continuous autofocus.",
            ),
                choice(
                    "slow_motion.hdr",
                "HDR",
                "Dynamic range",
                listOf("Off", "On"),
                "Off",
                    CameraFeatureStatus.Unavailable,
                "Public Android high-speed sessions record SDR; On is available only if a device vendor path accepts high-speed HDR.",
            ),
            choice("slow_motion.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
        ),
        )
    }

    private fun dualRecordProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        return CameraModeProfile(
            mode = CameraModeId.DualRecording,
            modeName = CameraModeId.DualRecording.label,
            captureType = CameraCaptureType.Video,
            availableLenses = lenses,
            availableResolutions = listOf("FHD", "UHD 4K"),
            availableFrameRates = listOf("24fps", "30fps", "60fps"),
            availableAudioControls = listOf("Microphone"),
            settings = listOf(
                choice("dual_record.layout", "Layout", "Core", listOf("Picture in picture", "Split"), "Picture in picture"),
                choice("dual_record.frame_rate", "Frame rate", "Core", listOf("24fps", "30fps", "60fps"), "30fps"),
                choice("dual_record.lens", "Primary lens", "Core", lenses, "1x"),
                choice("dual_record.microphone", "Microphone", "Audio", microphoneSources(), "Mixed"),
            ),
        )
    }

    private fun nightVideoProfile(variant: GalaxyDeviceVariant): CameraModeProfile {
        val lenses = photoLenses(variant)
        val frameRates = listOf("24fps", "30fps")
        return CameraModeProfile(
            mode = CameraModeId.NightVideo,
            modeName = CameraModeId.NightVideo.label,
            captureType = CameraCaptureType.Video,
            availableLenses = lenses,
            availableResolutions = listOf("FHD", "UHD 4K"),
            availableFrameRates = frameRates,
            availableFormatOptions = listOf("HDR", "10-bit HLG"),
            availableAudioControls = listOf("Microphone"),
            availableAssistTools = listOf("Exposure monitor", "Guidelines", "Grid"),
            settings = listOf(
                choice("night_video.resolution", "Resolution", "Core", listOf("FHD", "UHD 4K"), "UHD 4K"),
                choice("night_video.frame_rate", "Frame rate", "Core", frameRates, "30fps"),
                choice("night_video.lens", "Lens", "Core", lenses, "1x"),
                choice("night_video.microphone", "Microphone", "Audio", microphoneSources(), "Auto"),
                toggle("night_video.exposure_monitor", "Exposure monitor", "Assist"),
                choice("night_video.guidelines", "Guidelines", "Assist", listOf("Off", "On"), "On"),
                choice("night_video.grid", "Guides", "Assist", gridOptions(), "Rule of Thirds"),
                choice("night_video.hdr", "HDR", "Assist", listOf("Off", "On"), "On"),
                choice("night_video.log", "10-bit HLG", "Assist", listOf("Off", "On"), "Off"),
            ),
        )
    }

    private fun hiddenLegacyProfile(mode: CameraModeId, variant: GalaxyDeviceVariant): CameraModeProfile = CameraModeProfile(
        mode = mode,
        modeName = mode.label,
        captureType = mode.captureType,
        availableLenses = photoLenses(variant),
        availableResolutions = listOf("Hidden"),
        unavailableSettings = listOf("This legacy mode is intentionally hidden from the housing UI."),
        settings = emptyList(),
        status = CameraFeatureStatus.Unavailable,
    )

    private fun photoLenses(variant: GalaxyDeviceVariant): List<String> = when (variant) {
        GalaxyDeviceVariant.S26,
        GalaxyDeviceVariant.S26Plus -> listOf("Auto", "0.6x", "1x", "3x", "front")
        GalaxyDeviceVariant.S26Ultra -> listOf("Auto", "0.6x", "1x", "3x", "5x", "front")
    }

    private fun photoMegapixels(variant: GalaxyDeviceVariant): List<String> = when (variant) {
        GalaxyDeviceVariant.S26,
        GalaxyDeviceVariant.S26Plus -> listOf("12MP", "50MP")
        GalaxyDeviceVariant.S26Ultra -> listOf("12MP", "50MP", "200MP")
    }

    private fun timerOptions(): List<String> = listOf("Off", "2s", "5s", "10s")

    private fun photoAspectRatios(): List<String> = listOf("4:3", "16:9", "1:1", "Full")

    private fun videoAspectRatios(): List<String> = listOf("16:9", "1:1", "Full")

    private fun videoFrameRates(_variant: GalaxyDeviceVariant): List<String> =
        listOf(24, 25, 30, 48, 50, 60, 90, 100, 120, 240).map { "${it}fps" }

    const val MATCH_CAPTURE = "Match capture"
    /** Slow Motion's legacy output clock: unless the diver picks another rate, a take plays at 30 fps. */
    const val SLOW_MOTION_PLAYBACK_DEFAULT = "30fps"
    private val captureRateIds = setOf("video.frame_rate", "pro_video.frame_rate", "slow_motion.frame_rate")
    private fun playbackSetting(prefix: String, defaultValue: String = MATCH_CAPTURE) = choice("$prefix.playback_fps", "Playback FPS", "File",
        listOf(MATCH_CAPTURE, "23.976fps", "24fps", "25fps", "29.97fps", "30fps", "48fps", "50fps", "60fps", "100fps", "120fps", "240fps"),
        defaultValue)

    /** Auto keeps each recording route's own encoder bit rate, exactly as the legacy app recorded. */
    const val VIDEO_BITRATE_AUTO = "Auto"

    /** Explicit real-time encoder targets in Mbit/s, stored as bare numbers. */
    private val videoBitrateLadderMbps = listOf(8, 10, 15, 20, 30, 40, 50, 60, 80, 100, 120, 160)

    private fun videoBitrateSetting(prefix: String) = choice("$prefix.video_bitrate", "Video bitrate", "File",
        listOf(VIDEO_BITRATE_AUTO) + videoBitrateLadderMbps.map(Int::toString), VIDEO_BITRATE_AUTO)

    /** A stored bit rate in whole Mbit/s; null for Auto and for anything that is not a positive whole number. */
    fun videoBitrateMbps(value: String?): Int? = value?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    /**
     * The offered rung for a stored value that is not on the current ladder: the highest offered
     * rung at or below it, else the lowest offered rung. Unparseable values resolve to [fallback].
     */
    internal fun nearestVideoBitrateOption(value: String, options: List<String>, fallback: String): String {
        val wanted = videoBitrateMbps(value) ?: return fallback
        var below: String? = null
        var belowMbps = 0
        var lowest: String? = null
        var lowestMbps = Int.MAX_VALUE
        for (option in options) {
            val mbps = videoBitrateMbps(option) ?: continue
            if (mbps <= wanted && mbps > belowMbps) { below = option; belowMbps = mbps }
            if (mbps < lowestMbps) { lowest = option; lowestMbps = mbps }
        }
        return below ?: lowest ?: fallback
    }

    /** Hides explicit rungs outside the encoders' window. Auto always remains. */
    private fun withinEncoderBitrateRange(spec: CameraSettingSpec, rangeBps: IntRange?): CameraSettingSpec {
        if (rangeBps == null) return spec
        val options = spec.options.filter { option ->
            val mbps = videoBitrateMbps(option) ?: return@filter true
            mbps.toLong() * 1_000_000L in rangeBps.first.toLong()..rangeBps.last.toLong()
        }
        return if (options.size == spec.options.size) spec else spec.copy(options = options)
    }

    /**
     * 48 and 100 fps Slow Motion are effective cadences, as in the legacy app: the camera records
     * 60 / 120 fps and Save keeps the selected share of real frames. Nothing is interpolated.
     */
    private val slowMotionFrameSelectedSources = mapOf(48 to 60, 100 to 120)

    /** Sensor cadence that records a Slow Motion capture rate. */
    fun slowMotionSourceFps(captureFps: Int): Int = slowMotionFrameSelectedSources[captureFps] ?: captureFps

    /**
     * The rate a take is written at. Slow Motion never plays faster than it captured: a 24 or
     * 30 fps take stays real time at the 30 fps default instead of being sped up.
     */
    fun effectivePlaybackFps(mode: CameraModeId, value: String?, captureFps: Int): Double {
        val selected = selectedPlaybackFps(value, captureFps)
        return if (mode == CameraModeId.SlowMotion && captureFps > 0) minOf(selected, captureFps.toDouble()) else selected
    }

    fun selectedPlaybackFps(value: String?, captureFps: Int): Double =
        value?.removeSuffix("fps")?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: captureFps.toDouble()

    private fun frameRateLabel(fps: Double): String =
        if (fps % 1.0 == 0.0) fps.toInt().toString() else fps.toString()

    private val videoResolutionOptions =
        listOf("SD 480p", "HD 720p", "FHD 1920×824", "FHD", "UHD 4K", "8K")

    private fun microphoneSources(): List<String> = listOf("Auto", "Front", "Rear", "USB", "Mixed")

    private fun microphoneGainOptions(): List<String> = listOf("-12dB", "-6dB", "0dB", "+6dB", "+12dB")

    private fun gridOptions(): List<String> = guideOptions()

    private fun guideOptions(): List<String> = listOf(
        "Rule of Thirds + Center",
        "Off",
        "Rule of Thirds",
        "Phi Grid",
        "Symmetry",
        "Fibonacci Spiral Left",
        "Fibonacci Spiral Right",
        "Fibonacci Spiral Top Left",
        "Fibonacci Spiral Top Right",
        "Golden Triangles",
        "Vanishing Point",
        "Framing Depth",
        "Landscape Depth",
        "Leading Lines",
        "Lines and Patterns",
        "4×4 Grid",
        "Square",
        "Diagonal",
    )

    private fun exposureDisplayOptions(): List<String> = listOf(
        "Off",
        "Zebra ≥70 IRE",
        "Zebra ≥95 IRE",
        "False colour",
    )

    private fun meteringOptions(): List<String> = listOf("Matrix", "Center", "Spot")

    private fun metadataSettings(prefix: String): List<CameraSettingSpec> = listOf(
        toggle(prefix + ".metadata_depth", "Dive depth metadata", "Metadata", "On"),
        toggle(prefix + ".metadata_temperature", "Water temperature metadata", "Metadata", "On"),
        toggle(prefix + ".metadata_heading", "Heading metadata", "Metadata", "On"),
        toggle(prefix + ".metadata_pressure", "Pressure metadata", "Metadata", "On"),
        toggle(prefix + ".metadata_exposure", "Exposure metadata", "Metadata", "On"),
    )

    /**
     * The native camera's ISO table, VERBATIM: MakerParameter.SENSOR_SENSITIVITY_ARRAY minus its
     * leading 0 (index 0 is the HAL's "let AE decide" sentinel — our "Auto"). Thirds of a stop
     * from 50 to 800, then whole stops to 3200. Fifteen rungs on every device that runs the
     * native APK — ProConstants.initializeIsoValues() carries no feature gate.
     *
     * The field asked for an exact native match, so the finer generated ladder this replaces is
     * deliberately gone: same values, same count, same span as the stock Pro / Pro Video dial.
     * Note what that means at the edges, because the native app means it too: manual ISO starts
     * at 50 even though the sensor floor is 25 — the 25..49 band is Auto-only there and Auto-only
     * here — and while ISO is on Auto the stock chip prints the raw metered integer from
     * CaptureResult.SENSOR_SENSITIVITY (which is why a bright scene reads "25"). We reproduce
     * that readout from [CameraState.meteredExposure].
     *
     * Identical in Pro photo and Pro Video: ISO is the one exposure control with no
     * mode-dependent clamp in the native app.
     */
    internal val isoNativeValues = listOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1600, 3200,
    )

    private val isoOptions: List<String> by lazy {
        buildList {
            add("Auto")
            isoNativeValues.forEach { add(it.toString()) }
        }
    }

    /**
     * The native camera's shutter table, VERBATIM: MakerParameter.EXPOSURE_TIME_ARRAY minus its
     * leading 0 (Auto). Thirty-seven hand-written speeds from 1/24000 to 30 seconds — roughly
     * half-stops, interrupted by a mains-flicker cluster at 1/60-1/50-1/45, a third-stop nudge at
     * 1/8, and whole stops from 1" up. There is no closed-form formula behind it; it is a hand-made
     * list and is COPIED, not generated, which is the field's explicit instruction.
     *
     * THE LABEL IS THE VALUE: every rung reaches the capture request by parsing its own text
     * through [shutterOptionNanos], and each of these labels parses back to the native table's
     * exact nanosecond entry (e.g. "1/180" -> 5555556, "1/45" -> 22222222, "0.3\"" -> 300000000).
     * Sub-second rungs keep our `"` suffix where Samsung's dial prints a bare "0.3"/"1"/"30" —
     * same value, established HUD spelling.
     *
     * What trims it, exactly as in the native app:
     *  - the FAST end by the sensor: Samsung validates against the vendor characteristic
     *    samsung.android.sensor.info.exposureTimeRange, whose floor is 1/12000 on every S24 lens
     *    ([SHUTTER_NATIVE_MIN_NS]); [applyCapabilities] applies the same floor, so 1/24000 and
     *    1/16000 exist in the table but never render there or here.
     *  - the SLOW end by mode: in video the slowest rung is one frame period (1/30 at 30 fps,
     *    1/60 at 60, 1/125 at 120 — ProUtil.getMaxVideoShutterSpeed), applied through
     *    [settingsFor]'s videoShutterCapNs; in photo the ~0.15 s public live-preview ceiling
     *    clips the long tail Samsung reaches only through its private still-capture pipeline.
     *
     * The 30" rung is gated behind SUPPORT_EXPAND_SHUTTER_SPEED in the native app; that flag is a
     * CSC lookup we cannot read, so it ships and capability clipping decides.
     */
    private val shutterNativeLabels = listOf(
        "1/24000", "1/16000", "1/12000", "1/8000", "1/6000", "1/4000", "1/3000", "1/2000",
        "1/1500", "1/1000", "1/750", "1/500", "1/350", "1/250", "1/180", "1/125", "1/90",
        "1/60", "1/50", "1/45", "1/30", "1/20", "1/15", "1/10", "1/8", "1/6", "1/4",
        "0.3\"", "0.5\"", "1\"", "2\"", "4\"", "8\"", "10\"", "15\"", "20\"", "30\"",
    )

    /**
     * The native app's fast-end floor: the lower bound of the vendor characteristic
     * samsung.android.sensor.info.exposureTimeRange (83333 ns = 1/12000 on every S24 lens), which
     * is what the stock camera's shutter dial is trimmed by — NOT the public
     * SENSOR_INFO_EXPOSURE_TIME_RANGE, whose 49856 ns floor would admit 1/16000. The runtime
     * controller reads the vendor tag when it can and falls back to this constant, so the dial
     * matches the native one either way.
     */
    const val SHUTTER_NATIVE_MIN_NS = 83_333L

    private val nativeShutterNanos by lazy {
        shutterNativeLabels.associateWith { checkNotNull(shutterOptionNanos(it)) }.also { table ->
            check(table.values.zipWithNext().all { (a, b) -> b > a }) { "shutter ladder not strictly increasing" }
        }
    }

    private val shutterOptions: List<String> by lazy { listOf("Auto") + shutterNativeLabels }

    /**
     * The nearest native rung label to a live metered exposure, by linear nanosecond distance —
     * the same metric as the native app's findNearestShutterSpeed. Used for the Auto readout
     * (Samsung snaps the metered exposure to its table before printing it) and for seeding
     * manual control from Auto. [options] is the mode's CLIPPED ladder so the snap can never
     * name a rung the current mode cannot reach.
     */
    fun nearestShutterOption(ns: Long, options: List<String>): String? {
        val target = ns.coerceAtLeast(0L)
        val table = nativeShutterNanos
        var best: String? = null
        var bestDistance = Long.MAX_VALUE
        for (option in options) {
            if (option == "Auto") continue
            val value = table[option] ?: shutterOptionNanos(option) ?: continue
            val distance = kotlin.math.abs(value - target)
            if (best == null || distance < bestDistance) {
                best = option
                bestDistance = distance
            }
        }
        return best
    }

    /**
     * The native Samsung white-balance scale, verbatim: 78 values from 2300 K through 10000 K in
     * flat 100 K steps (`kelvin_value`; MakerParameter.getColorTemperature is `step * 100`).
     *
     * The three automatic modes follow the cold end. That ordering is the wheel topology the
     * housing exposes:
     *
     *   10000 K -> Auto Continuous -> Auto Underwater -> Auto Shutter -> 2300 K
     *
     * and the exact reverse when turned the other way. Continuous leaves Samsung AWB running;
     * Shutter runs it during preview and locks its converged gain-plus-transform solution for the
     * capture/recording. The latter is deliberately not represented by a made-up Kelvin beyond
     * 10000 K: underwater neutral-card correction needs green/tint and independent channel gains,
     * not merely a longer colour-temperature rail.
     */
    private val whiteBalanceOptions: List<String> by lazy {
        buildList {
            for (kelvin in WB_MIN_KELVIN..WB_MAX_KELVIN step WB_KELVIN_STEP) add("${kelvin}K")
            add(WB_AUTO_CONTINUOUS)
            add(WB_AUTO_UNDERWATER)
            add(WB_AUTO_SHUTTER)
        }.also { ladder ->
            val kelvin = ladder.mapNotNull { it.removeSuffix("K").toIntOrNull() }
            check(kelvin.first() == WB_MIN_KELVIN && kelvin.last() == WB_MAX_KELVIN) {
                "WB ladder endpoints must be exact"
            }
            check(kelvin.zipWithNext().all { (a, b) -> b - a == WB_KELVIN_STEP }) {
                "WB ladder must use the native 100 K step"
            }
        }
    }

    /** The Samsung dial's exact bounds, step and manual-rung count. */
    const val WB_MIN_KELVIN = 2_300
    const val WB_MAX_KELVIN = 10_000
    const val WB_KELVIN_STEP = 100
    const val WB_LADDER_RUNGS = 78

    /**
     * Metered kelvin -> the nearest manual rung of the given dial, by linear kelvin distance.
     * Automatic-mode HUD readouts use this without changing the ring's selected value.
     */
    fun nearestWhiteBalanceOption(kelvin: Int, options: List<String>): String? {
        if (options === whiteBalanceOptions) {
            val offset = kelvin.coerceIn(WB_MIN_KELVIN, WB_MAX_KELVIN) - WB_MIN_KELVIN
            // At an exact midpoint the first rung in the dial wins.
            return options[(offset + (WB_KELVIN_STEP - 1) / 2) / WB_KELVIN_STEP]
        }
        var best: String? = null
        var bestDistance = Long.MAX_VALUE
        for (option in options) {
            val value = option.removeSuffix("K").toIntOrNull() ?: continue
            val distance = kotlin.math.abs(value.toLong() - kelvin)
            if (distance < bestDistance) {
                best = option
                bestDistance = distance
            }
        }
        return best
    }

    /**
     * Read-only views of the four ladders, for CameraSessionStore's restore-time snapping.
     * `get() =` rather than a direct alias so these stay lazy and cannot be read during this
     * object's construction.
     */
    val isoLadder: List<String> get() = isoOptions
    val shutterLadder: List<String> get() = shutterOptions
    val whiteBalanceLadder: List<String> get() = whiteBalanceOptions
    /** The Pro-mode +/-4.0 scale and the quick-bar +/-2.0 scale — snapped separately, matching the native split. */
    val exposureProLadder: List<String> get() = evProOptions
    val exposureQuickLadder: List<String> get() = evQuickOptions

    /**
     * The option ladders are built ONCE, not per profile lookup.
     *
     * They are constants that happen to be spelled as loops: the same 201 focus rungs and the
     * same exposure rungs, formatted identically every time. Rebuilding them per call cost a
     * [String.format] invocation each, and a focus adjustment reaches [profile] about thirty
     * times per state application at up to 500 applications per second — around a million
     * formatter calls per second on the main thread, every one of them discarded.
     *
     * [lazy] defers the value, not the delegate: the backing `$delegate` field is still assigned
     * in declaration order while this object is constructed, so it is a convenience here and not
     * a safety net. The standing rule is that no EAGERLY initialised member of this object may
     * call [profile] — such a call re-enters and reads either a not-yet-assigned ladder delegate
     * or a null [profileCache]. Today none does: every profile-derived property
     * ([allModeSettings], [defaultSettingValues], [defaultSliderSensitivities],
     * [defaultFocusCurveModes]) is itself lazy.
     */
    /**
     * 201 rungs at 0.005 spacing, matching the increment count the native camera offers.
     *
     * Three decimals is forced by the spacing: at two, 0.005 / 0.010 / 0.015 all render "0.01"
     * and every other click looks dead. The rung COUNT is load-bearing beyond display — the
     * reducer indexes into this list, so its length is literally how far one detent moves the
     * lens, which is why [com.mobiledivecontrol.core.CameraCatalog] pins it in tests.
     */
    private val focusOptions: List<String> by lazy {
        buildList {
            add("AF")
            for (step in 0..200) {
                add(String.format(Locale.US, "%.3f", step / 200.0))
            }
        }
    }

    private val underwaterFilterOptions: List<String> by lazy {
        buildList {
            add("Off")
            add("Auto")
            for (depthMeters in 0..50 step 5) {
                add("${depthMeters}m")
            }
        }
    }

    /** Samsung Expert RAW's documented 22 virtual-aperture stops, F1.4 through F16. */
    private val virtualApertureOptions: List<String> = listOf(
        "F1.4", "F1.6", "F1.8", "F2.0", "F2.2", "F2.5", "F2.8", "F3.2", "F3.5",
        "F4.0", "F4.5", "F5.0", "F5.6", "F6.3", "F7.1", "F8.0", "F9.0", "F10.0",
        "F11.0", "F13.0", "F14.0", "F16.0",
    )

    /**
     * Exposure compensation, exactly as the native camera ships it — TWO scales, one spacing.
     *
     * 0.1 EV is both the native spacing (ProUtil.getExposureValueString = step / 10.0) and the
     * hardware atom: CONTROL_AE_EXPOSURE_COMPENSATION is an integer index whose unit is
     * android.control.aeCompensationStep = 1/10 on every camera id. Nothing finer exists to ship.
     *
     * SPANS, from the decompiled app: the Pro / Pro Video dialer is the full 81-entry
     * exposure_value array, -4.0..+4.0; the quick EV bar every other mode shows is that same
     * array's middle 41 entries, -2.0..+2.0. [evProOptions] and [evQuickOptions] mirror that
     * split. Labels are the native spellings: signed one-decimal, zero printed "0.0".
     *
     * NO "Auto" RUNG, because the native app has none: EV is not auto-convertible (dialer id 3 is
     * excluded from isAutoToManualConversionSupported), it has a reset-to-0.0 affordance instead,
     * and it is live exactly while at least one of ISO / shutter is on Auto. When BOTH are manual
     * the native EV field flips to a read-only meter of the HAL's measured deviation — the
     * reducer refuses EV detents in that state and the HUD shows the metered value from
     * [CameraState.meteredExposure] instead.
     *
     * HOW +/-4.0 travels, from the decompile: through the ordinary PUBLIC key. Samsung sizes its
     * ruler from the vendor CHARACTERISTIC samsung.android.control.aeCompensationRange ([-40,40]
     * here, vs the public [-20,20]) and writes the raw index on
     * CONTROL_AE_EXPOSURE_COMPENSATION — there is no vendor request key for EV anywhere in the
     * APK, and the focusLensPos package-gate does not apply to public request metadata. The
     * runtime controller therefore reads the vendor characteristic into
     * [CameraCapabilities.evMin]/[evMax] (falling back to the public one) and writes the index
     * through the unvalidated Camera2 interop route — CameraX's setExposureCompensationIndex
     * rejects anything past the public range outright. [applyCapabilities] clips this ladder to
     * whichever range was actually read, so on a device where the vendor characteristic does not
     * resolve the dial honestly stops at +/-2.0. Whether the HAL ACTS on indices past +/-20 from
     * a third-party client is verified on-device by reading the result echo alongside
     * SENSOR_SENSITIVITY x SENSOR_EXPOSURE_TIME during the field sweep — if it saturates, the
     * clip bound is where to pull back.
     */
    private val evProOptions: List<String> by lazy { evLadder(-40..40) + EV_AUTO }
    private val evQuickOptions: List<String> by lazy { evProOptions }

    private fun evLadder(tenthsRange: IntRange): List<String> =
        tenthsRange.map { tenths -> evLabel(tenths) }

    /** Native spelling: "+%.1f" above zero, "%.1f" at and below it — zero prints "0.0". */
    fun evLabel(tenths: Int): String = String.format(
        Locale.US,
        if (tenths > 0) "+%.1f" else "%.1f",
        tenths / 10.0,
    )

    private fun focusCurveOptions(): List<String> = listOf("Linear", "SquareRoot", "Logarithmic")
}

val CameraState.primaryHighlightedEntry: CameraRailEntry
    get() = CameraCatalog.highlightedPrimaryEntry(this)

internal val CameraState.vacuumEntrySelected: Boolean
    get() = focusedZone == CameraUiZone.ModeRail && railLevel == CameraRailLevel.Primary &&
        highlightedPrimaryIndex == CameraCatalog.VACUUM_RAIL_INDEX

val CameraState.secondaryHighlightedMode: CameraModeId
    get() = CameraCatalog.highlightedSecondaryMode(this)

val CameraState.selectedSetting: CameraSettingSpec?
    get() = CameraCatalog.selectedSetting(this)
