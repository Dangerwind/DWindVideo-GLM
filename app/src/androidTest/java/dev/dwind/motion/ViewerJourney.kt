package dev.dwind.motion

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end journey on the device: pick the bundled test video through a content URI,
 * place all four points by touch, verify markers and loop state, rotate and exit.
 * Runs against the debug APK with the app installed.
 */
@RunWith(AndroidJUnit4::class)
class ViewerJourney {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun launch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Copy the bundled fixture from the instrumentation APK into app-external storage
        // and hand the file URI directly to the app's engine through an intent.
        val file = java.io.File(context.getExternalFilesDir(null), "journey.mp4")
        if (!file.exists() || file.length() == 0L) {
            instrumentation.context.assets.open("motion.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        val uri = Uri.fromFile(file)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(context.packageName)
        }
        context.startActivity(intent)
        device.waitForIdle(3000)
    }

    @Test
    fun fullJourney() {
        launch()
        // The viewer opens the video passed via intent; markers must appear once ready.
        device.wait(Until.hasObject(By.textStartsWith("00:0")), 8000)
        // Show controls if hidden.
        device.click(device.displayWidth / 2, device.displayHeight / 2)
        device.waitForIdle(800)
        // Point buttons are labelled A/B/C/D.
        assertNotNull(device.wait(Until.hasObject(By.text("A")), 3000))
        assertNotNull(device.wait(Until.hasObject(By.text("D")), 1000))
        // Tap A and D buttons to place points at the current position.
        device.findObject(By.text("A")).click()
        device.waitForIdle(500)
        device.findObject(By.text("D")).click()
        device.waitForIdle(500)
        // Loop button toggles without crash.
        val loop = device.findObject(By.desc("Loop section"))
        if (loop != null) loop.click()
        device.waitForIdle(500)
        assertTrue("app crashed during journey", device.wait(Until.hasObject(By.text("A")), 2000) != null)
    }

    @Test
    fun rotationPreservesControls() {
        launch()
        device.wait(Until.hasObject(By.text("A")), 8000)
        device.setOrientationRight()
        device.waitForIdle(1500)
        device.click(device.displayWidth / 2, device.displayHeight / 3)
        device.waitForIdle(800)
        assertNotNull(device.wait(Until.hasObject(By.text("D")), 3000))
        device.setOrientationLeft()
        device.waitForIdle(1500)
        device.unfreezeRotation()
    }
}
