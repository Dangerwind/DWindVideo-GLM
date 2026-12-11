package dev.dwind.motion

import kotlin.math.min

/** Timeline marks in mandatory order: A ≤ B < C ≤ D with A < D. */
enum class Mark { A, B, C, D }

enum class PointError { OUTSIDE, ORDER, TOO_SHORT }

/**
 * Four user-placed points on the original video timeline.
 * Partial configurations are allowed: only complete pairs become active.
 */
data class Points(val a: Long? = null, val b: Long? = null, val c: Long? = null, val d: Long? = null) {
    operator fun get(mark: Mark): Long? = when (mark) {
        Mark.A -> a
        Mark.B -> b
        Mark.C -> c
        Mark.D -> d
    }

    fun with(mark: Mark, value: Long?) = when (mark) {
        Mark.A -> copy(a = value)
        Mark.B -> copy(b = value)
        Mark.C -> copy(c = value)
        Mark.D -> copy(d = value)
    }

    /**
     * Checks the strict order rule against the video duration.
     * Equality is allowed between A–B and C–D but both active intervals must be long enough
     * for the media engine to position reliably.
     */
    fun validate(duration: Long): PointError? {
        val placed = Mark.entries.mapNotNull { this[it] }
        if (placed.any { it < 0 || it > duration }) return PointError.OUTSIDE
        if (placed.zipWithNext().any { (first, next) -> first > next }) return PointError.ORDER
        if (a != null && d != null && d - a < MIN_LOOP_MS) return PointError.TOO_SHORT
        if (b != null && c != null && c - b < MIN_SLOW_MS) return PointError.TOO_SHORT
        return null
    }

    /**
     * The repeating interval when looping is enabled.
     * Without A and D the whole video repeats; a single boundary never activates.
     */
    fun loop(duration: Long, enabled: Boolean): LongRange? = when {
        !enabled || duration <= 0 -> null
        a == null && d == null -> 0L until duration
        a != null && d != null && d > a -> a until d
        else -> null
    }

    val slowComplete: Boolean get() = b != null && c != null && c > b!!

    companion object {
        // Chosen after instrumented tests: Media3 exact seeks are reliable from ~100 ms intervals,
        // shorter sections made the loop boundary outrun the ramp calculations.
        const val MIN_LOOP_MS = 250L
        const val MIN_SLOW_MS = 100L
    }
}

/**
 * Speed for the original-video position P inside B–C:
 * first [enterPercent] of B–C ramps 1.0→S, the middle holds S, the last [exitPercent] ramps S→1.0.
 * Percentages refer to source timeline distance, not played time.
 */
object SpeedProfile {
    const val MIN_SPEED = 0.1f
    const val DEFAULT_SPEED = 0.5f
    const val MAX_SPEED = 1f

    fun slowed(position: Long, b: Long, c: Long): Boolean = position in b until c

    fun speedAt(position: Long, b: Long, c: Long, target: Float, enterPercent: Int, exitPercent: Int): Float {
        if (!slowed(position, b, c)) return 1f
        val length = (c - b).coerceAtLeast(1L).toDouble()
        val safe = target.coerceIn(MIN_SPEED, 1f)
        // Ramp length in source milliseconds; clamped so overlapping ramps still reach S at the midpoint.
        fun ramp(percent: Int) = (length * percent.coerceIn(0, 50) / 100.0)
        fun progress(distance: Double, span: Double): Double =
            if (span <= 0.0 || distance >= span) 1.0 else (distance / span).coerceIn(0.0, 1.0)
        val inT = progress((position - b).toDouble(), ramp(enterPercent))
        val outT = progress((c - position).toDouble(), ramp(exitPercent))
        val t = min(inT, outT)
        // Smoothstep keeps both ramp ends flat, avoiding audible speed jumps.
        val shaped = t * t * (3 - 2 * t)
        return (1 + (safe - 1) * shaped).toFloat()
    }
}

/**
 * Everything the viewer can change for one video. Immutable; the UI edits copies
 * and the engine publishes derived playback state separately in [Transport].
 */
data class Study(
    val points: Points = Points(),
    val speed: Float = SpeedProfile.DEFAULT_SPEED,
    val enter: Int = 10,
    val exit: Int = 10,
    val repeat: Boolean = false,
    val muted: Boolean = false,
    val muteSlow: Boolean = false,
    val view: Viewport = Viewport(),
    val position: Long = 0
) {
    fun slowedSection(position: Long): Boolean {
        val b = points.b ?: return false
        val c = points.c ?: return false
        return SpeedProfile.slowed(position, b, c)
    }

    fun speedAt(position: Long): Float {
        val b = points.b ?: return 1f
        val c = points.c ?: return 1f
        return SpeedProfile.speedAt(position, b, c, speed, enter, exit)
    }

    /**
     * Playback start position honouring the active loop: resuming outside the interval
     * jumps back to its start, while a paused user keeps the frame they inspected.
     */
    fun startAt(position: Long, duration: Long): Long {
        val loop = points.loop(duration, repeat)
        if (loop != null && position !in loop) return loop.first
        return if (position >= duration && duration > 0) 0 else position
    }

    /**
     * Repairs persisted state after the file changed or the record was damaged:
     * points outside the new duration are dropped one by one, keeping earlier valid marks.
     */
    fun restored(duration: Long): Study {
        var safe = Points()
        for (mark in Mark.entries) {
            val value = points[mark] ?: continue
            val candidate = safe.with(mark, value.coerceIn(0L, duration))
            if (candidate.validate(duration) == null) safe = candidate
        }
        return copy(
            points = safe,
            position = position.coerceIn(0L, duration),
            repeat = repeat && safe.loop(duration, true) != null,
            speed = speed.takeIf { it.isFinite() }?.coerceIn(SpeedProfile.MIN_SPEED, 1f) ?: SpeedProfile.DEFAULT_SPEED,
            enter = enter.coerceIn(0, 50),
            exit = exit.coerceIn(0, 50),
            view = view.safe()
        )
    }
}
