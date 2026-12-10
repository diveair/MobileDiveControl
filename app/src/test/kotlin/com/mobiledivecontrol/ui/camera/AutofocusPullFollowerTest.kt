package com.mobiledivecontrol.ui.camera

import kotlin.math.abs
import kotlin.math.sin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutofocusPullFollowerTest {
    private val frame = 1.0 / 60.0
    private val near = 17.0

    /** Runs [frames] at 60 fps with a target on every other frame, as the camera delivers them. */
    private fun run(follower: AutofocusPullFollower, frames: Int, maxSpeed: Double = 100.0, target: (Int) -> Double): List<Double> {
        val path = ArrayList<Double>(frames)
        for (i in 0 until frames) {
            follower.step(if (i % 2 == 0) target(i) else Double.NaN, frame, maxSpeed, near)
            path += follower.position
        }
        return path
    }

    @Test
    fun `near to infinity pull eases in, never overshoots and lands in about a second and a half`() {
        val follower = AutofocusPullFollower().apply { reset(8.0) }
        val path = run(follower, 240) { 0.0 }
        assertTrue(path.zipWithNext().all { (a, b) -> b <= a + 1e-12 }, "monotone")
        assertTrue(path.all { it >= 0.0 }, "no overshoot past infinity")
        val speeds = path.zipWithNext().map { (a, b) -> abs(b - a) / frame }
        assertTrue(speeds.max() <= AutofocusPullFollower.MAX_SPEED_D_PER_S + 1e-9, "speed ceiling ${speeds.max()}")
        // Ease-in: the first moving frame takes far less than the cruising step.
        val firstMove = speeds.first { it > 0.0 }
        assertTrue(firstMove < 0.3 * speeds.max(), "first step $firstMove of ${speeds.max()}")
        // No frame changes speed by more than a quarter of the ceiling: nothing slams.
        val jolt = speeds.zipWithNext().maxOf { (a, b) -> abs(b - a) }
        assertTrue(jolt < 0.25 * AutofocusPullFollower.MAX_SPEED_D_PER_S, "jolt $jolt")
        val landed = path.indexOfFirst { it < 0.1 }
        assertTrue(landed in 60..110, "landed at frame $landed")
        assertFalse(follower.moving)
        assertEquals(0.0, follower.position, AutofocusPullFollower.STOP_DIOPTERS)
    }

    @Test
    fun `infinity to near pull mirrors it and stops at the near limit`() {
        val follower = AutofocusPullFollower().apply { reset(0.0) }
        val path = run(follower, 300) { 40.0 }
        assertTrue(path.zipWithNext().all { (a, b) -> b >= a - 1e-12 })
        assertTrue(path.max() <= near)
        assertEquals(near, follower.position, AutofocusPullFollower.STOP_DIOPTERS)
    }

    @Test
    fun `target noise inside the depth of field never moves the lens`() {
        val follower = AutofocusPullFollower().apply { reset(8.0) }
        var writes = 0
        for (i in 0 until 1200) {
            val noisy = 8.0 + 0.11 * sin(i * 1.7) * sin(i * 0.31)
            if (follower.step(if (i % 2 == 0) noisy else Double.NaN, frame, 100.0, near) != null) writes++
        }
        assertEquals(0, writes)
        assertEquals(8.0, follower.position, 0.0)
    }

    @Test
    fun `a real change starts a pull within a fifth of a second`() {
        val follower = AutofocusPullFollower().apply { reset(2.0) }
        val path = run(follower, 12) { 3.5 }
        assertTrue(path.last() > 2.0, "moved by frame 12")
        assertTrue(follower.moving)
    }

    @Test
    fun `one stray target does not start a pull`() {
        val follower = AutofocusPullFollower().apply { reset(2.0) }
        val path = run(follower, 120) { i -> if (i == 10) 9.0 else 2.0 }
        assertTrue(path.all { it == 2.0 })
    }

    @Test
    fun `the ramp setting slows the pull`() {
        val fast = AutofocusPullFollower().apply { reset(8.0) }
        val slow = AutofocusPullFollower().apply { reset(8.0) }
        val fastPath = run(fast, 600) { 0.0 }
        val slowPath = run(slow, 600, maxSpeed = 2.0) { 0.0 }
        assertTrue(slowPath.indexOfFirst { it < 0.1 } > 2 * fastPath.indexOfFirst { it < 0.1 })
        assertTrue(slowPath.zipWithNext().maxOf { (a, b) -> abs(b - a) / frame } <= 2.0 + 1e-9)
    }

    @Test
    fun `retargeting mid pull turns without a jolt`() {
        val follower = AutofocusPullFollower().apply { reset(8.0) }
        val path = run(follower, 240) { i -> if (i < 40) 0.0 else 6.0 }
        val speeds = path.zipWithNext().map { (a, b) -> (b - a) / frame }
        assertTrue(speeds.zipWithNext().maxOf { (a, b) -> abs(b - a) } < 0.25 * AutofocusPullFollower.MAX_SPEED_D_PER_S)
        assertEquals(6.0, follower.position, 0.05)
    }

    @Test
    fun `nothing is written while resting and writes stay coarse enough while moving`() {
        val follower = AutofocusPullFollower().apply { reset(4.0) }
        var writes = 0
        var last = 4.0
        for (i in 0 until 240) {
            val out = follower.step(if (i % 2 == 0) 1.0 else Double.NaN, frame, 100.0, near)
            if (out != null) {
                writes++
                if (follower.moving) assertTrue(abs(out - last) >= AutofocusPullFollower.WRITE_STEP_DIOPTERS - 1e-12)
                last = out
            }
        }
        assertTrue(writes in 20..200, "writes $writes")
        for (i in 0 until 120) assertNull(follower.step(if (i % 2 == 0) 1.0 else Double.NaN, frame, 100.0, near))
    }

    @Test
    fun `bad inputs hold the lens instead of moving it`() {
        val follower = AutofocusPullFollower().apply { reset(Double.NaN) }
        assertEquals(0.0, follower.position, 0.0)
        follower.reset(-3.0)
        assertEquals(0.0, follower.position, 0.0)
        follower.reset(5.0)
        assertNull(follower.step(Double.NaN, Double.NaN, Double.NaN, near))
        assertNull(follower.step(Double.POSITIVE_INFINITY, -1.0, -5.0, near))
        repeat(200) { follower.step(0.0, 10.0, Double.NaN, nearest = 3.0, farthest = 9.0) }
        assertTrue(follower.position in 3.0..9.0 || follower.position == 3.0, "clamped ${follower.position}")
    }
}
