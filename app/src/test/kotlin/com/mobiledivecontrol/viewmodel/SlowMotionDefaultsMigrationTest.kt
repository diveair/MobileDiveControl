package com.mobiledivecontrol.viewmodel

import com.mobiledivecontrol.core.CameraCatalog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SlowMotionDefaultsMigrationTest {
    @Test fun persistedSlowMotionDefaultsReturnToTheLegacySilentThirtyFpsOutput() {
        val saved = mapOf(
            "slow_motion.playback_fps" to CameraCatalog.MATCH_CAPTURE,
            "slow_motion.audio_recording" to "On",
            "pro_video.playback_fps" to CameraCatalog.MATCH_CAPTURE,
            "video.audio_recording" to "On",
        )
        val migrated = migrateSlowMotionPlaybackDefaults(saved)
        assertEquals("30fps", migrated["slow_motion.playback_fps"])
        assertEquals("Off", migrated["slow_motion.audio_recording"])
        assertEquals(CameraCatalog.MATCH_CAPTURE, migrated["pro_video.playback_fps"])
        assertEquals("On", migrated["video.audio_recording"])
        assertEquals(saved.keys, migrated.keys)
    }

    @Test fun otherSlowMotionChoicesSurvive() {
        val saved = mapOf("slow_motion.playback_fps" to "24fps", "slow_motion.audio_recording" to "Off")
        assertEquals(saved, migrateSlowMotionPlaybackDefaults(saved))
        assertEquals(emptyMap<String, String>(), migrateSlowMotionPlaybackDefaults(emptyMap()))
    }

    @Test fun catalogDefaultsAlreadyMatchTheMigratedValues() {
        assertEquals(CameraCatalog.SLOW_MOTION_PLAYBACK_DEFAULT, CameraCatalog.defaultSettingValues["slow_motion.playback_fps"])
        assertEquals("Off", CameraCatalog.defaultSettingValues["slow_motion.audio_recording"])
        assertEquals(CameraCatalog.MATCH_CAPTURE, CameraCatalog.defaultSettingValues["pro_video.playback_fps"])
    }
}
