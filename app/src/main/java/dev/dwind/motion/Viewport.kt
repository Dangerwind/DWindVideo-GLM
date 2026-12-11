package dev.dwind.motion

import kotlin.math.min

/**
 * User view of the source frame in normalised coordinates: the source point at the
 * viewport centre plus a zoom factor relative to the fit size. Normalised values survive
 * rotation, window resizing and process death, unlike pixel offsets.
 */
data class Viewport(val zoom: Float = 1f, val x: Float = .5f, val y: Float = .5f) {
    fun safe() = Viewport(
        zoom.finite(1f).coerceIn(1f, MAX_ZOOM),
        x.finite(.5f).coerceIn(0f, 1f),
        y.finite(.5f).coerceIn(0f, 1f)
    )

    private fun Float.finite(fallback: Float) = takeIf { it.isFinite() } ?: fallback

    companion object {
        const val MAX_ZOOM = 5f
    }
}

/**
 * Pure geometry for fitting, zooming and panning. All inputs are viewport pixels and the
 * video aspect ratio; no Android types, fully unit-testable.
 */
class Geometry(val width: Float, val height: Float, aspect: Float) {
    val fitWidth = min(width, height * aspect)
    val fitHeight = fitWidth / aspect

    /**
     * Clamps the centre so the visible part of the image stays inside the viewport.
     * An axis smaller than the viewport stays centred on that axis.
     */
    fun constrain(view: Viewport): Viewport {
        val v = view.safe()
        fun axis(center: Float, size: Float, screen: Float): Float {
            // Half of the overshoot measured in source fractions; also clamps zoom=1 to .5.
            val margin = min(.5f, screen / (2 * size * v.zoom))
            return center.coerceIn(margin, 1f - margin)
        }
        return v.copy(x = axis(v.x, fitWidth, width), y = axis(v.y, fitHeight, height))
    }

    /**
     * Applies one gesture step: [factor] scales around the focal point [focusX]/[focusY]
     * in viewport pixels, [dx]/[dy] pans in viewport pixels. Keeping the focal point fixed
     * in both coordinate spaces makes pinch-zoom track the fingers exactly.
     */
    fun gesture(view: Viewport, focusX: Float, focusY: Float, dx: Float, dy: Float, factor: Float): Viewport {
        val old = constrain(view)
        val zoom = (old.zoom * factor).coerceIn(1f, Viewport.MAX_ZOOM)
        fun axis(center: Float, focus: Float, pan: Float, screen: Float, fit: Float) =
            center + (focus - pan - screen / 2) / (fit * old.zoom) - (focus - screen / 2) / (fit * zoom)
        return constrain(
            Viewport(
                zoom,
                axis(old.x, focusX, dx, width, fitWidth),
                axis(old.y, focusY, dy, height, fitHeight)
            )
        )
    }
}
