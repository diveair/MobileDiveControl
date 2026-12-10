package com.mobiledivecontrol.ui.camera

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EglConnectRetryTest {
    // EGL14 codes written out, so a wrong constant in the policy fails here.
    private val badAlloc = 0x3003
    private val badNativeWindow = 0x300B
    private val retryable = intArrayOf(badAlloc, badNativeWindow)

    private fun label(error: Int) = "error=0x${Integer.toHexString(error)}"

    @Test fun `a window still held by the previous producer is retried from the first attempt to the last`() {
        for (error in retryable) {
            assertTrue(eglConnectRetryable(error, 0), label(error))
            assertTrue(eglConnectRetryable(error, EGL_CONNECT_MAX_RETRIES - 1), label(error))
        }
    }

    @Test fun `the retry budget ends and out-of-range attempts give up`() {
        for (error in retryable) {
            assertFalse(eglConnectRetryable(error, EGL_CONNECT_MAX_RETRIES), label(error))
            assertFalse(eglConnectRetryable(error, Int.MAX_VALUE), label(error))
            assertFalse(eglConnectRetryable(error, -1), label(error))
        }
    }

    @Test fun `any other EGL error gives up at once`() {
        // EGL_SUCCESS, EGL_BAD_CONFIG, EGL_BAD_DISPLAY, EGL_BAD_MATCH
        for (error in intArrayOf(0x3000, 0x3005, 0x3008, 0x3009)) {
            assertFalse(eglConnectRetryable(error, 0), label(error))
        }
    }

    @Test fun `the retry window lasts about one and a half seconds`() {
        val windowMs = EGL_CONNECT_MAX_RETRIES * EGL_CONNECT_RETRY_DELAY_MS
        assertTrue(windowMs in 1_400L..1_600L, "windowMs=$windowMs")
    }
}
