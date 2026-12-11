package dev.dwind.motion

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.TextureView
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.hypot
import kotlin.math.abs

/**
 * Video surface with gesture handling. The TextureView is permanent: zoom and pan are
 * GPU matrix transforms, so playback, seeking and speed changes never recreate the surface.
 *
 * Gesture rules: single tap (confirmed after the double-tap window) toggles controls,
 * double tap animates zoom 1×↔2× around the touched point, one finger pans when zoomed,
 * two fingers pinch-zoom around the midpoint with simultaneous panning. Finger count
 * transitions send a cancel to the tap detector to avoid misfires.
 */
class VideoCanvas(context: Context) : FrameLayout(context) {
    // Fit and zoom can leave part of the TextureView uncovered in either orientation.
    val texture = TextureView(context).apply { isOpaque = false }
    var onTap: () -> Unit = {}
    var onViewChanged: (Viewport) -> Unit = {}
    var onGestureEnd: () -> Unit = {}
    private var view = Viewport()
    private var aspect = 1f
    private val matrix = Matrix()
    private var animation: ValueAnimator? = null
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f
    private var dragging = false
    private var multi = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            performClick()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            animateZoom(if (view.zoom > 1.01f) 1f else 2f, e.x, e.y)
            return true
        }
    }).also { it.setIsLongpressEnabled(false) }

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        addView(texture, LayoutParams(-1, -1))
        isClickable = true
    }

    fun display(value: Viewport, ratio: Float) {
        if (value == view && ratio == aspect) return
        // A new aspect invalidates the cached geometry even if the viewport is unchanged;
        // the transform then re-fits the first frame before playback starts.
        view = value
        aspect = ratio.takeIf { it.isFinite() && it > 0f } ?: 1f
        transform()
    }

    private fun geometry() = Geometry(width.toFloat(), height.toFloat(), aspect)

    /** Maps the normalised viewport to the TextureView matrix; content box centered in view.
     *  Invalidate forces the paused surface to redraw, so zoom changes and the first
     *  frame are visible immediately without playback. */
    private fun transform() {
        if (width <= 0 || height <= 0) return
        val g = geometry()
        val v = g.constrain(view)
        val w = g.fitWidth * v.zoom
        val h = g.fitHeight * v.zoom
        matrix.setScale(w / width, h / height)
        matrix.postTranslate(width / 2f - w * v.x, height / 2f - h * v.y)
        texture.setTransform(matrix)
        texture.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = transform()

    override fun performClick(): Boolean {
        super.performClick()
        onTap()
        return true
    }

    fun reset() = animateZoom(1f, width / 2f, height / 2f)

    private fun change(value: Viewport) {
        view = value
        transform()
        onViewChanged(value)
    }

    private fun animateZoom(target: Float, x: Float, y: Float) {
        animation?.cancel()
        if (width <= 0 || height <= 0) return
        val from = view
        val g = geometry()
        animation = ValueAnimator.ofFloat(from.zoom, target).apply {
            duration = ANIMATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { change(g.gesture(from, x, y, 0f, 0f, (it.animatedValue as Float) / from.zoom)) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: android.animation.Animator) = onGestureEnd()
            })
            start()
        }
    }

    // Single taps call performClick in the confirmed-tap callback, after the double-tap window.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            animation?.cancel()
            multi = false
            dragging = false
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && !multi) {
            multi = true
            val cancel = MotionEvent.obtain(e)
            cancel.action = MotionEvent.ACTION_CANCEL
            taps.onTouchEvent(cancel)
            cancel.recycle()
        }
        if (!multi) taps.onTouchEvent(e)
        // Track up to two fingers, skipping the one being lifted so spans do not jump.
        val ids = (0 until e.pointerCount)
            .filter { action != MotionEvent.ACTION_POINTER_UP || it != e.actionIndex }.take(2)
        if (ids.isEmpty()) return true
        val i = ids.first()
        val j = ids.last()
        val x = (e.getX(i) + e.getX(j)) / 2
        val y = (e.getY(i) + e.getY(j)) / 2
        val span = hypot(e.getX(i) - e.getX(j), e.getY(i) - e.getY(j))
        if (action == MotionEvent.ACTION_MOVE) {
            val dx = x - lastX
            val dy = y - lastY
            if (!dragging && !multi && abs(dx) + abs(dy) < slop) return true
            dragging = true
            if (width > 0 && height > 0 && (multi || view.zoom > 1))
                change(geometry().gesture(view, x, y, dx, dy, if (lastSpan > 1 && span > 1) span / lastSpan else 1f))
        }
        lastX = x
        lastY = y
        lastSpan = span
        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && (multi || dragging)) onGestureEnd()
        return true
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val ANIMATION_MS = 190L
    }
}
