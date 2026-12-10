package com.mobiledivecontrol.ui.components

import androidx.compose.ui.graphics.Color
import com.mobiledivecontrol.core.HousingSealTransitions.Banner
import com.mobiledivecontrol.core.SafetyState
import com.mobiledivecontrol.core.SealMonitor
import com.mobiledivecontrol.core.SealState
import com.mobiledivecontrol.core.Verification
import com.mobiledivecontrol.theme.DiveColors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeakTestPresentationTest {
    private val testing = SealMonitor(banner = Banner.B16, verification = Verification.Testing)

    private fun leakTest(state: SealState, reminder: Boolean = false, answered: Boolean = false) = SafetyState(
        sealMonitor = testing, sealState = state, coverOpen = true, capCloseReminder = reminder, checkDismissed = answered)

    private fun stage(safety: SafetyState, phase: Int = 0) = requireNotNull(sealStage(safety, phase, zeroDepth = true))

    @Test fun holdIntroductionAndChipUseTheExistingCountdownClock() {
        val start = 10_000L
        assertEquals(0, leakTestPhase(null, start))
        assertEquals(0, leakTestPhase(start, start + 4_499))
        assertEquals(1, leakTestPhase(start, start + 4_500))
        assertEquals(1, leakTestPhase(start, start + 179_999))
        assertEquals(2, leakTestPhase(start, start + 180_000))
        assertEquals(2, leakTestPhase(start, start + 300_000)) // A verdict still requires verified pressure.
    }

    /** The pressure settles a second or two after the pump stops; the prompt must outlast that. */
    @Test fun capPromptIsBlueAndStaysUpOnceTheHoldStarts() {
        val asking = listOf(leakTest(SealState.MotorStopping) to 0, leakTest(SealState.WaitingForCoverClosed) to 0) +
            (0..2).flatMap { phase -> listOf(SealState.LeakMonitoring, SealState.Passed).map { leakTest(it, reminder = true) to phase } }
        for ((safety, phase) in asking) {
            val prompt = stage(safety, phase)
            assertEquals("VACUUM LEAK TEST", prompt.headline)
            assertEquals("CLOSE THE BLUE CAP", prompt.detail)
            assertEquals("Press Menu/OK for camera controls", prompt.hint)
            assertEquals(DiveColors.DiveCyan, prompt.background, "${safety.sealState} in phase $phase")
            assertTrue(prompt.centered)
        }
    }

    @Test fun answeredCapPromptLeavesOnlyTheChip() {
        for (state in listOf(SealState.MotorStopping, SealState.WaitingForCoverClosed, SealState.LeakMonitoring, SealState.Passed)) {
            for (phase in 0..2) {
                val chip = stage(leakTest(state, reminder = true, answered = true), phase)
                assertEquals("LEAK TEST", chip.headline, "$state in phase $phase")
                assertTrue(chip.plainChip && !chip.centered && chip.detail == null && chip.hint == null)
                assertEquals(if (phase == 2) Color.Yellow else DiveColors.Critical, chip.background)
            }
        }
    }

    @Test fun pumpingAndAnUnpromptedHoldLookAsBefore() {
        for (answered in listOf(false, true)) {
            val pumping = stage(leakTest(SealState.Vacuuming, answered = answered))
            assertEquals("VACUUM LEAK TEST", pumping.headline)
            assertEquals("Keep housing out of water. DOWN cancels.", pumping.hint)
            assertEquals(DiveColors.Warning, pumping.background)
            assertTrue(pumping.centered)
        }
        val introduction = stage(leakTest(SealState.LeakMonitoring))
        assertEquals("VACUUM LEAK TEST", introduction.headline)
        assertEquals("Checking seal hold. Keep housing out of water.", introduction.detail)
        assertNull(introduction.hint)
        assertEquals(DiveColors.Warning, introduction.background)
        assertTrue(introduction.centered)
        val early = stage(leakTest(SealState.LeakMonitoring), 1)
        assertEquals("LEAK TEST", early.headline)
        assertEquals(DiveColors.Critical, early.background)
        assertEquals(Color.Yellow, stage(leakTest(SealState.Passed), 2).background)
    }

    @Test fun everyPromptToCloseTheBlueCapIsBlue() {
        var prompts = 0
        for (banner in Banner.entries) for (state in SealState.entries) for (reminder in listOf(false, true))
            for (answered in listOf(false, true)) for (phase in 0..2) {
                val safety = SafetyState(sealMonitor = SealMonitor(banner = banner), sealState = state, coverOpen = true,
                    capCloseReminder = reminder, checkDismissed = answered)
                val shown = sealStage(safety, phase, zeroDepth = true) ?: continue
                if (listOfNotNull(shown.headline, shown.detail, shown.hint).none { "CLOSE THE BLUE CAP" in it }) continue
                prompts++
                assertEquals(DiveColors.DiveCyan, shown.background, "$banner in $state")
            }
        assertTrue(prompts > 0)
    }
}
