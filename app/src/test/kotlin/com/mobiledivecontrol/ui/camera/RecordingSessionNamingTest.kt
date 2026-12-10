package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecordingSessionNamingTest {
    @Test fun `takes published separately are numbered from one after the session name`() {
        assertEquals("DiveControl_1764700000000_1.mp4", partDisplayName("DiveControl_1764700000000.mp4", 0))
        assertEquals("DiveControl_1764700000000_2.mp4", partDisplayName("DiveControl_1764700000000.mp4", 1))
        assertEquals("DiveControl_1764700000000_12.mp4", partDisplayName("DiveControl_1764700000000.mp4", 11))
    }

    @Test fun `a recovered session keeps the name its recording would have had`() {
        assertEquals(
            "DiveControl_1764700000000.mp4",
            recoveredSessionDisplayName("session-1764700000000-918273645546372", 42L),
        )
    }

    @Test fun `an unreadable session start falls back to the workspace time`() {
        for (name in listOf("session-unknown-1", "session-0-1", "session--1", "session-99999999999999999999-1")) {
            assertEquals("DiveControl_42.mp4", recoveredSessionDisplayName(name, 42L), name)
        }
    }
}
