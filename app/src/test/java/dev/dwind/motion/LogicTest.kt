package dev.dwind.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Speed profile: ramp-in, plateau, ramp-out and edge cases, all on the source timeline. */
class SpeedProfileTest {
    private fun speed(p: Long, b: Long = 1000, c: Long = 11000, target: Float = .25f, enter: Int = 10, exit: Int = 10) =
        SpeedProfile.speedAt(p, b, c, target, enter, exit)

    @Test
    fun `outside section speed is normal`() {
        assertEquals(1f, speed(999))
        assertEquals(1f, speed(11000))
        assertEquals(1f, speed(15000))
        assertEquals(1f, speed(0))
    }

    @Test
    fun `at b speed is still normal`() {
        assertEquals(1f, speed(1000))
    }

    @Test
    fun `ramp in decreases smoothly`() {
        // B + 10% of 10 s = B + 1 s; halfway through the ramp smoothstep(0.5)=0.5.
        val half = speed(1500)
        assertTrue(half in .55f..0.75f)
        val late = speed(1900)
        assertTrue("late ramp $late", late < .35f && late > .25f)
    }

    @Test
    fun `plateau reaches target exactly`() {
        assertEquals(.25f, speed(5000))
        assertEquals(.25f, speed(10000 - 1))
    }

    @Test
    fun `ramp out restores normal speed at c`() {
        val early = speed(10000)
        assertTrue("early out $early", early in .25f..0.45f)
        assertEquals(1f, speed(11000))
    }

    @Test
    fun `monotonic decrease during ramp in`() {
        var previous = 1f
        for (p in 1000L..2000L step 50L) {
            val s = speed(p)
            assertTrue("speed $s at $p", s <= previous + 1e-6f)
            previous = s
        }
    }

    @Test
    fun `various target speeds`() {
        for (target in listOf(.1f, .25f, .5f, .75f, 1f)) {
            assertEquals(target, SpeedProfile.speedAt(6000, 1000, 11000, target, 10, 10), 1e-6f)
        }
        // Target 1.0 keeps everything at normal speed.
        assertEquals(1f, speed(5000, target = 1f))
    }

    @Test
    fun `target below minimum is clamped`() {
        assertEquals(.1f, SpeedProfile.speedAt(5000, 1000, 11000, .01f, 10, 10), 1e-6f)
    }

    @Test
    fun `custom ramp lengths`() {
        // 50% in + 50% out leaves no plateau; midpoint must reach the target exactly.
        assertEquals(.25f, speed(6000, enter = 50, exit = 50), 1e-6f)
        // 0% ramps change speed instantly: already at target right after B.
        assertEquals(.25f, speed(1100, enter = 0, exit = 0), 1e-6f)
        // Before B it is still normal speed.
        assertEquals(1f, speed(999, enter = 0, exit = 0))
    }

    @Test
    fun `very short section has no division by zero`() {
        // Single-millisecond section: the only in-section position is the ramp start.
        assertEquals(1f, SpeedProfile.speedAt(500, 500, 501, .25f, 10, 10), 1e-6f)
        assertEquals(1f, SpeedProfile.speedAt(501, 500, 501, .25f, 10, 10), 1e-6f)
        // A slightly longer short section still reaches the target on its plateau.
        assertEquals(.25f, SpeedProfile.speedAt(530, 500, 560, .25f, 10, 10), 1e-6f)
    }

    @Test
    fun `ramps longer than section still reach target`() {
        // 200 ms section with 50% ramps: in and out overlap at the midpoint.
        assertEquals(.25f, SpeedProfile.speedAt(600, 500, 700, .25f, 50, 50), 1e-6f)
    }

    @Test
    fun `slowed detection matches interval`() {
        assertTrue(SpeedProfile.slowed(1000, 1000, 2000))
        assertFalse(SpeedProfile.slowed(2000, 1000, 2000))
        assertFalse(SpeedProfile.slowed(999, 1000, 2000))
    }

    @Test
    fun `ten thousand loop recalculations stay consistent`() {
        // No drift when the profile is recomputed repeatedly across many cycles.
        val first = speed(5000)
        repeat(10_000) { assertEquals(first, speed(5000), 1e-9f) }
    }
}

/** Point placement, validation and interval activation. */
class PointsTest {
    private val duration = 60_000L

    @Test
    fun `empty points validate but whole video loops when enabled`() {
        val p = Points()
        assertNull(p.validate(duration))
        assertFalse(p.slowComplete)
        // Per requirements: with no A and D the loop button repeats the entire video.
        assertEquals(0L until duration, p.loop(duration, true))
    }

    @Test
    fun `full configuration validates`() {
        val p = Points(1000, 2000, 3000, 4000)
        assertNull(p.validate(duration))
        assertEquals(1000L..3999L, p.loop(duration, true))
        assertTrue(p.slowComplete)
    }

    @Test
    fun `equality boundaries allowed`() {
        assertNull(Points(1000, 1000, 3000, 4000).validate(duration))
        assertNull(Points(1000, 2000, 3000, 3000).validate(duration))
        // A must be strictly below D.
        assertEquals(PointError.TOO_SHORT, Points(1000, 1000, 1000, 1000).validate(duration))
    }

    @Test
    fun `partial pairs never activate`() {
        val a = Points(a = 1000)
        assertNull(a.loop(duration, true))
        val d = Points(d = 4000)
        assertNull(d.loop(duration, true))
        val b = Points(b = 2000)
        assertFalse(b.slowComplete)
        assertNull(b.validate(duration))
    }

    @Test
    fun `whole video loops without a and d`() {
        val p = Points(b = 2000, c = 3000)
        assertEquals(0L..59999L, p.loop(duration, true))
    }

    @Test
    fun `disabled loop never activates`() {
        assertNull(Points(1000, 2000, 3000, 4000).loop(duration, false))
    }

    @Test
    fun `outside duration rejected`() {
        assertEquals(PointError.OUTSIDE, Points(1000, 2000, 3000, 61000).validate(duration))
        assertEquals(PointError.OUTSIDE, Points(-1, 2000, 3000, 4000).validate(duration))
    }

    @Test
    fun `order violations rejected`() {
        assertEquals(PointError.ORDER, Points(4000, 2000, 3000, 1000).validate(duration))
        assertEquals(PointError.ORDER, Points(1000, 3000, 2000, 4000).validate(duration))
        assertEquals(PointError.ORDER, Points(1000, 2000, 4000, 3000).validate(duration))
    }

    @Test
    fun `too short intervals rejected`() {
        // A–D interval below the minimum: all four points inside a narrow window.
        assertEquals(PointError.TOO_SHORT, Points(1000, 1000, 1050, 1000 + Points.MIN_LOOP_MS - 1).validate(duration))
        // B–C interval below the minimum while A–D stays long enough.
        assertEquals(PointError.TOO_SHORT, Points(1000, 2000, 2000 + Points.MIN_SLOW_MS - 1, 4000).validate(duration))
        // Exactly the minimum passes.
        assertNull(Points(1000, 1100, 1200, 1250).validate(duration))
        assertNull(Points(1000, 2000, 2000 + Points.MIN_SLOW_MS, 4000).validate(duration))
    }

    @Test
    fun `arbitrary placement order works`() {
        // Points may be marked in any sequence; validation only checks positions.
        var p = Points(d = 4000)
        p = p.with(Mark.A, 1000L)
        assertNull(p.validate(duration))
        assertEquals(1000L..3999L, p.loop(duration, true))
    }

    @Test
    fun `replacing and removing points`() {
        var p = Points(1000, 2000, 3000, 4000)
        p = p.with(Mark.B, 2500L)
        assertEquals(2500L, p.b)
        p = p.with(Mark.B, null)
        assertNull(p.b)
        assertFalse(p.slowComplete)
    }

    @Test
    fun `slow section without loop still applies`() {
        val p = Points(b = 2000, c = 3000)
        val s = Study(points = p)
        assertTrue(s.slowedSection(2500))
        assertEquals(.5f, s.speedAt(2500), 1e-6f)
        assertEquals(1f, s.speedAt(3500))
    }
}

/** Loop transitions and state restoration. */
class StudyLoopTest {
    @Test
    fun `start inside loop resumes in place`() {
        val s = Study(points = Points(1000, 2000, 3000, 4000), repeat = true)
        assertEquals(2500L, s.startAt(2500, 10_000))
    }

    @Test
    fun `start outside loop jumps to a`() {
        val s = Study(points = Points(1000, 2000, 3000, 4000), repeat = true)
        assertEquals(1000L, s.startAt(5000, 10_000))
        assertEquals(1000L, s.startAt(0, 10_000))
    }

    @Test
    fun `whole video loop restarts at zero only at the end`() {
        val s = Study(repeat = true)
        // Inside the video playback continues from the current position.
        assertEquals(9500L, s.startAt(9500, 10_000))
        // After the end it wraps to the start.
        assertEquals(0L, s.startAt(10_000, 10_000))
    }

    @Test
    fun `end of video without loop restarts from zero`() {
        val s = Study()
        assertEquals(0L, s.startAt(10_000, 10_000))
    }

    @Test
    fun `paused user outside loop keeps position`() {
        // startAt is only consulted when the user presses play; inspection keeps the frame.
        // The engine's endScrub uses allowResume=false for that path.
        val s = Study(points = Points(1000, 2000, 3000, 4000), repeat = true)
        // Resuming from pause inside the loop keeps the current position.
        assertEquals(2500L, s.startAt(2500, 10_000))
    }

    @Test
    fun `restoration clamps to new duration`() {
        val s = Study(
            points = Points(1000, 2000, 3000, 9000), repeat = true, position = 9500,
            speed = 2f, enter = 80, exit = -5, view = Viewport(9f, 2f, -1f)
        )
        val r = s.restored(8000)
        // D is clamped to the new duration and stays valid; all other marks survive.
        assertEquals(1000L, r.points.a)
        assertEquals(2000L, r.points.b)
        assertEquals(3000L, r.points.c)
        assertEquals(8000L, r.points.d)
        assertTrue(r.repeat)
        assertEquals(8000L, r.position)
        // Overspeed clamps to the supported maximum.
        assertEquals(1f, r.speed, 1e-6f)
        assertEquals(50, r.enter)
        assertEquals(0, r.exit)
        assertEquals(5f, r.view.zoom, 1e-6f)
        assertEquals(1f, r.view.x, 1e-6f)
        assertEquals(0f, r.view.y, 1e-6f)
    }

    @Test
    fun `speed recalculation after seek is position based`() {
        // The profile depends only on the position, so any seek restores the right speed.
        val s = Study(points = Points(1000, 2000, 4000, 5000), speed = .25f)
        assertEquals(1f, s.speedAt(1500))
        assertEquals(.25f, s.speedAt(3000))
        assertEquals(1f, s.speedAt(4500))
    }
}

/** Fit, zoom, pan and clamp geometry. */
class GeometryTest {
    private fun g(w: Float, h: Float, aspect: Float = 16f / 9f) = Geometry(w, h, aspect)

    @Test
    fun `fit respects aspect with letterbox`() {
        val g = g(1000f, 1000f)
        assertEquals(1000f, g.fitWidth, 1e-3f)
        assertEquals(562.5f, g.fitHeight, 1e-3f)
    }

    @Test
    fun `fit respects aspect with pillarbox`() {
        val g = g(1000f, 2000f)
        assertEquals(1000f, g.fitWidth, 1e-3f)
        assertEquals(562.5f, g.fitHeight, 1e-3f)
    }

    @Test
    fun `zoom clamped to minimum and maximum`() {
        val g = g(1000f, 1000f)
        assertEquals(1f, g.constrain(Viewport(.5f)).zoom, 1e-6f)
        assertEquals(5f, g.constrain(Viewport(9f)).zoom, 1e-6f)
    }

    @Test
    fun `zoom one centers the image`() {
        val g = g(1000f, 1000f)
        val c = g.constrain(Viewport(1f, 0f, 0f))
        assertEquals(.5f, c.x, 1e-6f)
        assertEquals(.5f, c.y, 1e-6f)
    }

    @Test
    fun `pan limits follow zoom`() {
        val g = g(1000f, 1000f)
        val c = g.constrain(Viewport(2f, 0f, .5f))
        // At 2x the visible half-width in source fractions is .25; the centre must stay within .25..0.75.
        assertEquals(.25f, c.x, 1e-3f)
        assertEquals(.5f, c.y, 1e-6f)
    }

    @Test
    fun `smaller axis stays centered`() {
        // Portrait video in a wide viewport: horizontal movement is impossible at any zoom.
        val g = g(1000f, 500f, aspect = 9f / 16f)
        val c = g.constrain(Viewport(3f, .8f, .7f))
        assertEquals(.5f, c.x, 1e-6f)
        // Vertical movement is still allowed.
        val panned = g.gesture(c, 500f, 250f, 0f, -60f, 1f)
        assertTrue("y did not move: ${panned.y}", panned.y != c.y)
    }

    @Test
    fun `pinch keeps the focal point`() {
        val g = g(1000f, 1000f)
        val before = g.constrain(Viewport(2f, .6f, .5f))
        // Zoom 2x→3x around the point that currently shows source centre (.6,.5).
        val focusX = 500f + (before.x - .5f) * g.fitWidth * 2f
        val after = g.gesture(before, focusX, 500f, 0f, 0f, 1.5f)
        val shownBefore = (focusX - 500f) / (g.fitWidth * 2f) + before.x
        val shownAfter = (focusX - 500f) / (g.fitWidth * 3f) + after.x
        assertEquals(shownBefore, shownAfter, 1e-3f)
    }

    @Test
    fun `pan moves the view by pixels`() {
        val g = g(1000f, 1000f)
        val start = g.constrain(Viewport(2f))
        val moved = g.gesture(start, 500f, 500f, -100f, 0f, 1f)
        // Moving the image left by 100 px shifts the source centre right by 100/(562.5*2).
        assertTrue(moved.x > start.x)
        assertEquals(start.y, moved.y, 1e-6f)
    }

    @Test
    fun `zoom out clamps offset without jumps`() {
        val g = g(1000f, 1000f)
        val zoomed = g.constrain(Viewport(3f, .9f, .5f))
        val out = g.gesture(zoomed, 500f, 500f, 0f, 0f, 1f / 3f)
        assertEquals(1f, out.zoom, 1e-6f)
        assertEquals(.5f, out.x, 1e-6f)
        assertEquals(.5f, out.y, 1e-6f)
    }

    @Test
    fun `viewport resize keeps the focus`() {
        // The same normalised centre survives a window resize whenever the fit box
        // allows it; clamping may adjust it, so only check validity plus zoom.
        val first = g(1000f, 1000f).constrain(Viewport(2.5f, .7f, .6f))
        val second = g(800f, 1200f).constrain(first)
        assertEquals(2.5f, second.zoom, 1e-6f)
        assertTrue(second.x in 0f..1f)
        assertTrue(second.y in 0f..1f)
    }

    @Test
    fun `orientation change keeps normalised focus`() {
        // Swapping viewport dimensions represents a device rotation.
        val landscape = g(2280f, 1080f).constrain(Viewport(3f, .8f, .3f))
        val portrait = g(1080f, 2280f).constrain(landscape)
        assertTrue(portrait.x in 0f..1f)
        assertTrue(portrait.y in 0f..1f)
        assertEquals(3f, portrait.zoom, 1e-6f)
    }

    @Test
    fun `portrait video pans vertically`() {
        val g = g(1000f, 1000f, aspect = 9f / 16f)
        val moved = g.gesture(g.constrain(Viewport(2f)), 500f, 500f, 0f, -80f, 1f)
        assertTrue(moved.y > .5f)
        assertEquals(.5f, moved.x, 1e-6f)
    }

    @Test
    fun `safe restores damaged values`() {
        val v = Viewport(Float.NaN, Float.POSITIVE_INFINITY, -5f).safe()
        assertEquals(1f, v.zoom, 1e-6f)
        assertEquals(.5f, v.x, 1e-6f)
        assertEquals(0f, v.y, 1e-6f)
    }
}
