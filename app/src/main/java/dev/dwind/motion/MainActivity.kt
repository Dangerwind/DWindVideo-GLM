package dev.dwind.motion

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi

internal val Mint = Color(0xFF86E8C5)
internal val Ink = Color(0xFF102422)
internal val Amber = Color(0xFFFFC68E)

@UnstableApi
class MainActivity : ComponentActivity() {
    private val model: MotionModel by viewModels()
    private var external: Uri? = null
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) result.data?.data?.let(model::open)
    }
    private val allFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Returning from the all-files-access screen re-evaluates access inside the browser.
    }

    private fun systemPicker() {
        // SAF document picker: no broad storage permission, persistable grant for reopening.
        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        })
    }

    private fun requestAllFiles() {
        allFiles.launch(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }

    private fun openAppSettings() {
        allFiles.launch(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Videos can be handed over by other apps (files, document providers).
        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data?.let { external = it }
        setContent {
            val session by model.session.collectAsState()
            val message by model.message.collectAsState()
            val dark = isSystemInDarkTheme() || session != null
            val scheme = if (dark) darkColorScheme(
                primary = Mint, onPrimary = Ink,
                surface = Color(0xFF111918), background = Color(0xFF101716), secondary = Amber
            ) else lightColorScheme(
                primary = Color(0xFF006B50), onPrimary = Color.White,
                surface = Color(0xFFF6F9F5), background = Color(0xFFF6F9F5), secondary = Color(0xFF875326)
            )
            MaterialTheme(colorScheme = scheme) {
                val active = session
                val viewing = active != null
                LaunchedEffect(viewing, dark) {
                    val bars = WindowCompat.getInsetsController(window, window.decorView)
                    bars.isAppearanceLightStatusBars = !dark
                    bars.isAppearanceLightNavigationBars = !dark
                    bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    if (viewing) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
                }
                // An ACTION_VIEW target opens once, before any user library choice.
                LaunchedEffect(external) {
                    external?.let {
                        model.open(it)
                        external = null
                    }
                }
                var browsing by rememberSaveable { mutableStateOf(false) }
                val lastFolder by model.library.lastFolder.collectAsState(initial = "")
                BackHandler(enabled = browsing) { browsing = false }
                if (browsing) FileBrowser(
                    startFolder = lastFolder,
                    onPick = { browsing = false; model.open(android.net.Uri.fromFile(it)) },
                    onDismiss = { browsing = false },
                    onFolderChanged = { model.write { model.library.setLastFolder(it) } },
                    openSystemPicker = { browsing = false; systemPicker() },
                    openAppSettings = { openAppSettings() },
                    requestAllFiles = { requestAllFiles() }
                )
                BackHandler(enabled = viewing) { model.close() }
                if (active == null) LibraryScreen(model, { browsing = true }, ::requestAllFiles)
                else key(active.engine) { PlayerScreen(active, model) }
                message?.let { id ->
                    AlertDialog(
                        onDismissRequest = { model.message.value = null },
                        title = { Text(stringResource(R.string.notice)) },
                        text = { Text(stringResource(id)) },
                        confirmButton = { TextButton(onClick = { model.message.value = null }) { Text(stringResource(R.string.done)) } },
                        dismissButton = if (id in ERROR_CHOICES) ({
                            TextButton(onClick = { model.message.value = null; browsing = true }) { Text(stringResource(R.string.choose)) }
                        }) else null
                    )
                }
            }
        }
    }

    override fun onStop() {
        // Playback never continues in the background; configuration changes keep playing.
        if (!isChangingConfigurations) model.background()
        super.onStop()
    }

    companion object {
        private val ERROR_CHOICES = setOf(
            R.string.file_missing, R.string.codec_error, R.string.play_error,
            R.string.format_error, R.string.decode_error
        )
    }
}
