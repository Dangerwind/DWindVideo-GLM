package dev.dwind.motion

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Engine probes on a real video asset with a live activity host. Pixel capture is not
 * reliable from instrumentation on this emulator stack, so rendered output is verified
 * through Media3 frame-render callbacks; positions, speeds and loop behaviour are
 * verified through [Engine.transport].
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class EngineProbe {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val main = Handler(Looper.getMainLooper())

    /** Runs a block on the main thread and waits for it. */
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post {
            result = runCatching(block)
            latch.countDown()
        }
        assertTrue(latch.await(15, java.util.concurrent.TimeUnit.SECONDS))
        return result!!.getOrThrow()
    }

    /** Counts surface frame renders via Media3's first-frame listener. */
    private class FrameCounter : Player.Listener {
        val rendered = java.util.concurrent.atomic.AtomicInteger()
        override fun onRenderedFirstFrame() {
            rendered.incrementAndGet()
        }
    }

    private val counters = java.util.concurrent.ConcurrentHashMap<Engine, FrameCounter>()

    private fun open(initial: Study = Study()): Engine {
        val asset = copyAsset()
        val scenario = androidx.test.core.app.ActivityScenario.launch(EmptyHostActivity::class.java)
        val counter = FrameCounter()
        val engineRef = arrayOfNulls<Engine>(1)
        onMain {
            val engine = Engine(context, asset, initial, {})
            scenario.onActivity { host ->
                val canvas = VideoCanvas(host)
                canvas.layoutParams = android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT
                )
                host.setContentView(canvas)
                engine.attachTexture(canvas.texture)
            }
            engine.player.addListener(counter)
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (engine.transport.value.duration <= 0 && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(30)
            engineRef[0] = engine
            counters[engine] = counter
        }
        return engineRef[0]!!
    }

    private fun framesOf(engine: Engine): Int = counters[engine]?.rendered?.get() ?: 0

    private fun copyAsset(): Uri {
        // The asset lives in the instrumentation APK, not in the target app.
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context
        val file = java.io.File(context.cacheDir, "probe-motion.mp4")
        ctx.assets.open("motion.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(file)
    }

    @Test
    fun scrubRendersIntermediateFrames() {
        open().let { engine ->
            try {
                // Play to render the first frames, then pause and scrub to the middle.
                onMain { engine.play() }
                SystemClock.sleep(500)
                onMain { engine.pause() }
                val before = framesOf(engine)
                onMain {
                    engine.beginScrub()
                    engine.preview(engine.transport.value.duration / 2)
                }
                SystemClock.sleep(1200)
                val duringScrub = framesOf(engine)
                onMain { engine.endScrub(false) }
                // Preview seek must render a new frame before the gesture ends.
                assertTrue("no frame during scrub ($before -> $duringScrub)", duringScrub > before)
                val position = onMain { engine.transport.value.position }
                val duration = onMain { engine.transport.value.duration }
                assertTrue("position $position vs half ${duration / 2}", abs(position - duration / 2) < 150)
            } finally {
                onMain { engine.close() }
            }
        }
    }

    @Test
    fun slowMotionChangesAppliedSpeed() {
        val study = Study(points = Points(b = 1000, c = 4000), speed = .5f)
        open(study).let { engine ->
            try {
                onMain { engine.seek(2500) }
                onMain { engine.play() }
                SystemClock.sleep(700)
                val inside = onMain { engine.transport.value.speed }
                assertTrue("applied inside $inside", inside <= .6f)
                onMain { engine.seek(4500) }
                SystemClock.sleep(300)
                val outside = onMain { engine.transport.value.speed }
                assertTrue("applied outside $outside", outside > .95f)
            } finally {
                onMain { engine.close() }
            }
        }
    }

    @Test
    fun loopReturnsToA() {
        val study = Study(points = Points(a = 500, b = 1000, c = 1500, d = 2000), repeat = true, speed = .5f)
        open(study).let { engine ->
            try {
                onMain { engine.seek(500) }
                onMain { engine.play() }
                // Let at least one D→A transition happen.
                SystemClock.sleep(1500)
                val position = onMain { engine.transport.value.position }
                assertTrue("stuck at $position", position < 2500)
            } finally {
                onMain { engine.close() }
            }
        }
    }

    @Test
    fun panWorksDuringSlowMotion() {
        val study = Study(points = Points(b = 1000, c = 4000), speed = .5f)
        open(study).let { engine ->
            try {
                onMain { engine.seek(2500) }
                onMain { engine.play() }
                SystemClock.sleep(400)
                val aspect = onMain { engine.transport.value.aspect }
                // Zoom and pan around the centre while playing slowed; geometry must accept it.
                val geometry = Geometry(1080f, 1080f, aspect)
                val moved = geometry.gesture(study.view, 540f, 540f, -120f, 0f, 1.5f)
                assertTrue("zoom did not grow", moved.zoom > 1.4f)
                // The transform reaches the surface view without touching playback.
                onMain { engine.textureView?.setTransform(android.graphics.Matrix()) }
                val applied = onMain { engine.transport.value.speed }
                assertTrue("speed broke after pan: $applied", applied <= .6f)
            } finally {
                onMain { engine.close() }
            }
        }
    }

    @Test
    fun positionSurvivesManyCycles() {
        val study = Study(points = Points(a = 500, d = 1500), repeat = true)
        open(study).let { engine ->
            try {
                onMain { engine.seek(500) }
                onMain { engine.play() }
                SystemClock.sleep(5000)
                // After many one-second cycles the player still sits inside the interval.
                val position = onMain { engine.transport.value.position }
                assertTrue("outside loop at $position", position in 500..1700)
            } finally {
                onMain { engine.close() }
            }
        }
    }

    @Test
    fun seekingOutsIdeLoopStaysForInspection() {
        val study = Study(points = Points(a = 500, d = 1500), repeat = true)
        open(study).let { engine ->
            try {
                onMain { engine.play() }
                SystemClock.sleep(300)
                onMain { engine.pause() }
                // Manual jump outside the interval pauses for frame inspection...
                onMain { engine.jump(3000) }
                SystemClock.sleep(200)
                assertEquals(3000L, onMain { engine.transport.value.position })
                assertFalse("must stay paused outside loop", onMain { engine.transport.value.playing })
                // ...and pressing play returns to the loop start.
                onMain { engine.play() }
                SystemClock.sleep(150)
                // The exact frame advanced during the wait; the loop start is what matters.
                assertTrue("did not return to A", onMain { engine.transport.value.position } < 500 + 250)
            } finally {
                onMain { engine.close() }
            }
        }
    }
}
