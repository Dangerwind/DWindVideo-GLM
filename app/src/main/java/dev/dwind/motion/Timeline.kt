package dev.dwind.motion

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import kotlin.math.abs
import kotlin.math.roundToLong

internal fun Mark.label() = when (this) {
    Mark.A -> R.string.mark_a
    Mark.B -> R.string.mark_b
    Mark.C -> R.string.mark_c
    Mark.D -> R.string.mark_d
}

internal fun Mark.tint() = if (this == Mark.A || this == Mark.D) Mint else Amber

/**
 * Interactive timeline drawn on a Compose canvas: playback line, loop interval (mint),
 * slow section (amber), lettered markers and the position dot.
 *
 * Touching near a marker in the top strip drags that marker; touching elsewhere scrubs
 * the video with intermediate frames and restores the previous playing state on release.
 */
@UnstableApi
@Composable internal fun Timeline(engine: Engine, points: Points, model: MotionModel) {
    val t by engine.transport.collectAsState()
    var marker by remember { mutableStateOf<Mark?>(null) }
    var pending by remember { mutableLongStateOf(0L) }
    val currentPoints by rememberUpdatedState(points)
    val label = stringResource(R.string.timeline)
    val density = LocalDensity.current
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER } }
    Canvas(
        Modifier.fillMaxWidth().height(48.dp).semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(t.position.toFloat().coerceIn(0f, t.duration.toFloat()), 0f..t.duration.toFloat())
            setProgress { if (t.seekable) engine.jump(it.roundToLong()); t.seekable }
        }.pointerInput(engine) {
            val pad = with(density) { 9.dp.toPx() }
            val markerY = with(density) { 20.dp.toPx() }
            val markerSnap = with(density) { 13.dp.toPx() }
            try {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val duration = engine.transport.value.duration
                    if (duration <= 0 || !engine.transport.value.seekable) return@awaitEachGesture
                    val width = (size.width - 2 * pad).coerceAtLeast(1f)
                    fun position(x: Float) = (((x - pad) / width).coerceIn(0f, 1f) * duration.toDouble()).roundToLong()
                    val nearest = Mark.entries.mapNotNull { m ->
                        currentPoints[m]?.let { m to abs(pad + width * it / duration - down.position.x) }
                    }.minByOrNull { it.second }
                    marker = nearest?.first?.takeIf { down.position.y < markerY && nearest.second < markerSnap }
                    pending = marker?.let { currentPoints[it] } ?: position(down.position.x)
                    if (marker == null) {
                        engine.beginScrub((with(density) { 2.dp.toPx() } / width).toDouble().coerceIn(0.0, 1.0))
                        engine.preview(pending)
                    }
                    down.consume()
                    var moved = false
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.position != down.position) moved = true
                        if (marker == null || moved) pending = position(change.position.x)
                        if (marker == null) engine.preview(pending)
                        change.consume()
                    } while (change.pressed)
                    val edited = marker
                    if (edited == null) {
                        engine.endScrub()
                        model.persist()
                    } else if (moved) model.mark(edited, pending)
                    marker = null
                }
            } finally {
                // The gesture stream can end via cancellation; never leave scrubbing mode on.
                engine.endScrub(false)
            }
        }
    ) {
        val pad = 9.dp.toPx()
        val width = size.width - 2 * pad
        val duration = t.duration.coerceAtLeast(1L)
        fun x(position: Long) = pad + width * (position.toDouble() / duration).coerceIn(0.0, 1.0).toFloat()
        val y = size.height * .68f
        val shown = marker?.let { points.with(it, pending) } ?: points
        fun line(first: Long?, last: Long?, color: Color, thick: Float) {
            if (first != null && last != null) drawLine(color, Offset(x(first), y), Offset(x(last), y), thick.dp.toPx())
        }
        line(0, duration, Color(0xFF63706E), 3f)
        line(shown.a, shown.d, Mint, 5f)
        line(shown.b, shown.c, Amber, 7f)
        paint.textSize = 12.dp.toPx()
        for (m in Mark.entries) {
            val time = shown[m] ?: continue
            val px = x(time)
            drawLine(m.tint(), Offset(px, y - 9.dp.toPx()), Offset(px, y + 6.dp.toPx()), 1.5.dp.toPx())
            paint.color = m.tint().toArgb()
            drawContext.canvas.nativeCanvas.drawText(m.name, px, y - 12.dp.toPx(), paint)
        }
        drawCircle(Color.White, 6.dp.toPx(), Offset(x(t.position), y))
    }
}
