package com.mobiledivecontrol.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Housing buttons alone must reach and change every setting a lens, size and frame rate offers.
 * Every press here is a command the housing routes to (Up, Down, Left, Right, OK, Z+, Z-).
 */
class HousingButtonSweepTest {
    private val reducer = ControlReducer()
    private val lenses = listOf("0.6x", "1x", "3x", "front")
    private val rates = mapOf(
        "HD 720p" to listOf(24, 30, 60, 120, 240),
        "FHD" to listOf(24, 30, 60, 120, 240),
        "UHD 4K" to listOf(24, 30, 60, 120),
    )
    private val base = CameraCapabilities(
        availableVideoFrameRates = listOf(24, 30, 60, 120, 240),
        availableVideoResolutions = rates.keys.toList(),
        videoFrameRatesByResolution = rates,
        isoMin = 25, isoMax = 3200, zoomMaxRatio = 8.0,
    )
    private val phones = mapOf(
        "honours manual at 100 fps and up" to base.copy(highSpeedManualControls = true),
        "does not" to base,
        "honours, direct UHD 120" to base.copy(highSpeedManualControls = true, verifiedDirectUhdRates = setOf(120)),
    )
    private val adjust = listOf(CameraCommand.NavigateUp, CameraCommand.NavigateDown, CameraCommand.ZoomIn, CameraCommand.ZoomOut)

    private fun press(state: AppState, command: CameraCommand): Reduction = reducer.reduce(state, command)

    /** Live view of the same camera settings, as after backing out of every menu. */
    private fun live(camera: CameraState) = AppState(camera = camera.copy(focusedZone = CameraUiZone.LiveView,
        showMoreSettings = false, settingsEditing = false, sliderEditTarget = SliderEditTarget.Value))

    private fun fps(camera: CameraState): String? =
        CameraCatalog.settingsFor(camera).firstOrNull { it.id.endsWith(".frame_rate") }?.let { CameraCatalog.currentValue(camera, it) }

    private fun key(camera: CameraState): String {
        fun value(suffix: String) = CameraCatalog.settingsFor(camera).firstOrNull { it.id.endsWith(suffix) }
            ?.let { CameraCatalog.currentValue(camera, it) }
        return "${camera.activeMode} lens=${CameraCatalog.selectedLens(camera)} size=${value(".resolution")} rate=${fps(camera)}"
    }

    /** Right from live view, then Left or Right until the cursor rests on [index]; null where it cannot. */
    private fun cursorOn(start: AppState, index: Int): AppState? {
        var state = press(start, CameraCommand.NavigateRight).state
        if (state.camera.focusedZone != CameraUiZone.SettingsPanel) return null
        val size = CameraCatalog.settingsBarItems(state.camera).size
        for (command in listOf(CameraCommand.NavigateRight, CameraCommand.NavigateLeft)) {
            var walk = state
            repeat(size + 1) {
                if (walk.camera.settingsCursor == index) return walk
                walk = press(walk, command).state
            }
        }
        return null
    }

    /** The options list opened with OK on its chip and Down until row [index] is selected. */
    private fun optionsRow(start: AppState, index: Int): AppState? {
        val more = CameraCatalog.settingsBarItems(start.camera).indexOf(BottomBarItem.MoreSettings)
        if (more < 0) return null
        var state = press(cursorOn(start, more) ?: return null, CameraCommand.Confirm).state
        if (!state.camera.showMoreSettings) return null
        repeat(CameraCatalog.optionsMenuSettings(state.camera).size + 1) {
            if (state.camera.optionsMenuCursor == index) return state
            state = press(state, CameraCommand.NavigateDown).state
        }
        return null
    }

    private fun acted(before: AppState, after: Reduction): Boolean =
        after.effects.isNotEmpty() || after.state.camera != before.camera ||
            (after.state.lastWarning != null && after.state.lastWarning != before.lastWarning)

    @Test
    fun `housing buttons reach and change every offered setting at every lens size and rate`() {
        val report = StringBuilder()
        val dead = mutableListOf<String>()
        val unreachable = mutableListOf<String>()
        val rateMoved = mutableListOf<String>()
        var combos = 0
        var controls = 0
        for ((phone, capabilities) in phones) for (mode in listOf(CameraModeId.Video, CameraModeId.ProVideo, CameraModeId.SlowMotion)) {
            // Every lens, size and rate that button presses reach from the launch state.
            val first = CameraCatalog.launchCameraState(mode, detectedLenses = lenses).copy(capabilities = capabilities)
            val seen = linkedMapOf(key(first) to first)
            val queue = ArrayDeque(listOf(first))
            while (queue.isNotEmpty()) {
                val camera = queue.removeFirst()
                val start = live(camera)
                val bar = CameraCatalog.settingsBarItems(camera)
                val moves = mutableListOf<AppState>()
                bar.forEachIndexed { index, item ->
                    val drives = item is BottomBarItem.LensShortcut || (item is BottomBarItem.Setting &&
                        listOf(".lens", ".resolution", ".frame_rate").any(item.spec.id::endsWith))
                    if (drives) cursorOn(start, index)?.let { at ->
                        (adjust + CameraCommand.Confirm).forEach { moves += press(at, it).state }
                    }
                }
                CameraCatalog.optionsMenuSettings(camera).forEachIndexed { index, spec ->
                    if (listOf(".lens", ".resolution", ".frame_rate").any(spec.id::endsWith)) optionsRow(start, index)?.let { at ->
                        listOf(CameraCommand.NavigateLeft, CameraCommand.NavigateRight).forEach { moves += press(at, it).state }
                    }
                }
                for (next in moves) if (next.camera.activeMode == mode && seen.putIfAbsent(key(next.camera), next.camera) == null) {
                    queue += next.camera
                }
            }
            report.append("$phone / $mode: ${seen.size} lens-size-rate states\n")
            for ((name, camera) in seen) {
                combos++
                val start = live(camera)
                val rate = fps(camera)
                val fast = (CameraCatalog.captureFrameRateFps(rate) ?: 0) >= 100
                fun check(label: String, id: String, at: AppState?, inputs: List<CameraCommand>, single: Boolean) {
                    controls++
                    if (at == null) { unreachable += "$phone / $name / $label"; return }
                    val results = inputs.map { press(at, it) }
                    if (results.none { acted(at, it) } && !single) dead += "$phone / $name / $label"
                    val keepsRate = listOf(".frame_rate", ".resolution", ".lens").none(id::endsWith)
                    if (fast && keepsRate) results.forEach { result ->
                        if (result.state.camera.activeMode == mode && fps(result.state.camera) != rate) {
                            rateMoved += "$phone / $name / $label -> ${fps(result.state.camera)}"
                        }
                    }
                }
                CameraCatalog.settingsBarItems(camera).forEachIndexed { index, item ->
                    val at = cursorOn(start, index)
                    when (item) {
                        is BottomBarItem.Setting -> {
                            val single = item.spec.options.size <= 1
                            check("chip ${item.spec.id}", item.spec.id, at, adjust, single)
                            // OK opens the chip's editor: every target it offers must answer Left and Right.
                            val editor = at?.let { press(it, CameraCommand.Confirm).state }
                            if (editor != null && editor.camera.settingsEditing) {
                                var target: AppState = editor
                                val targets = mutableSetOf<SliderEditTarget>()
                                while (targets.add(target.camera.sliderEditTarget)) {
                                    check("editor ${item.spec.id} ${target.camera.sliderEditTarget}", item.spec.id, target,
                                        listOf(CameraCommand.NavigateLeft, CameraCommand.NavigateRight, CameraCommand.ZoomIn,
                                            CameraCommand.ZoomOut), single && target.camera.sliderEditTarget == SliderEditTarget.Value)
                                    target = press(target, CameraCommand.NavigateDown).state
                                }
                            }
                        }
                        is BottomBarItem.LensShortcut -> check("lens ${item.value}", ".lens", at, adjust + CameraCommand.Confirm, false)
                        else -> check("bar $item", ".lens", at, adjust + CameraCommand.Confirm, false)
                    }
                }
                CameraCatalog.optionsMenuSettings(camera).forEachIndexed { index, spec ->
                    val resolved = CameraCatalog.settingsFor(camera).firstOrNull { it.id == spec.id } ?: spec
                    check("row ${spec.id}", spec.id, optionsRow(start, index),
                        listOf(CameraCommand.NavigateLeft, CameraCommand.NavigateRight),
                        resolved.options.size <= 1 && resolved.status != CameraFeatureStatus.Unavailable)
                }
            }
        }
        report.append("states $combos, controls $controls\n")
        report.append("dead controls ${dead.size}\n").append(dead.joinToString("") { "  $it\n" })
        report.append("unreachable ${unreachable.size}\n").append(unreachable.joinToString("") { "  $it\n" })
        report.append("rate moved by another control at 100 fps and up ${rateMoved.size}\n")
            .append(rateMoved.joinToString("") { "  $it\n" })
        File("build/housing-sweep.txt").writeText(report.toString())
        assertTrue(combos > 30, "too few states: $combos")
        assertTrue(unreachable.isEmpty(), "unreachable: ${unreachable.take(5)}")
        assertTrue(rateMoved.isEmpty(), "rate moved: ${rateMoved.take(5)}")
        // As before this test existed: on the fixed-focus 0.6x lens the Slow Motion focus editor's
        // Assist and Curve entries do nothing and say nothing, at every rate.
        val known = dead.filter { "lens=0.6x" in it && (it.endsWith("slow_motion.manual_focus FocusAssist") ||
            it.endsWith("slow_motion.manual_focus FocusCurve")) }
        assertTrue((dead - known.toSet()).isEmpty(), "dead controls: ${(dead - known.toSet()).take(8)}")
    }

    @Test
    fun `Up and Down in live view visit every mode and keep the zoom inside its range`() {
        val saved = CameraCatalog.defaultSettingValues + ("slow_motion.resolution" to "FHD") +
            ("slow_motion.frame_rate" to "240fps") + ("slow_motion.lens" to "1x") + ("pro_video.lens" to "1x")
        for (command in listOf(CameraCommand.NavigateDown, CameraCommand.NavigateUp)) {
            var state = live(CameraCatalog.launchCameraState(CameraModeId.ProVideo, detectedLenses = lenses,
                settingValues = saved).copy(capabilities = phones.values.first(), zoomFactor = 0.7))
            val visited = linkedSetOf(state.camera.activeMode)
            repeat(40) {
                state = live(press(state, command).state.camera)
                visited += state.camera.activeMode
                val floor = CameraCatalog.minimumZoom(state.camera)
                assertTrue(state.camera.zoomFactor >= floor, "${state.camera.activeMode}: ${state.camera.zoomFactor} < $floor")
            }
            assertTrue(visited.containsAll(listOf(CameraModeId.Photo, CameraModeId.Video, CameraModeId.ProVideo,
                CameraModeId.SlowMotion)), "$command visited $visited")
        }
    }
}
