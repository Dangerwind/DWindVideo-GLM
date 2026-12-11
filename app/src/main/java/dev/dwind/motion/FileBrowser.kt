package dev.dwind.motion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import java.io.File

private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "mpg", "mpeg")

/**
 * In-app folder browser over direct storage: the user walks the whole filesystem tree,
 * the last visited folder is remembered, and picking a video hands its file path to the model.
 * The system SAF picker remains available as a fallback for content providers.
 *
 * Access strategy: the ordinary runtime media permission is requested first (a simple system
 * dialog; on API 30–32 it grants read access to shared storage, on 33+ videos specifically).
 * If the user denies twice, the flow escalates to the all-files-access settings screen, which
 * also covers filtered folders outside the media collections. Every resume re-evaluates the
 * state, so coming back from settings or the dialog refreshes the listing immediately.
 */
@UnstableApi
@Composable internal fun FileBrowser(
    startFolder: String,
    onPick: (File) -> Unit,
    onDismiss: () -> Unit,
    onFolderChanged: (String) -> Unit,
    openSystemPicker: () -> Unit,
    openAppSettings: () -> Unit,
    requestAllFiles: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var folder by remember {
        mutableStateOf(File(startFolder.takeIf { it.isNotEmpty() && File(it).isDirectory }
            ?: Environment.getExternalStorageDirectory().absolutePath))
    }
    var permission by remember { mutableStateOf(storageGranted(context)) }
    // True when Android stopped showing the permission dialog ("don't ask again" after
    // double deny): the request then returns instantly denied and only app settings help.
    var blocked by remember { mutableStateOf(false) }
    // Returning from settings or the permission dialog fires ON_RESUME.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permission = storageGranted(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val runtimePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = storageGranted(context)
        if (!granted && !permission) {
            val activity = context.findActivity()
            val canStillAsk = activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(activity, mediaPermission())
            blocked = !canStillAsk
        }
    }
    // Entries re-read when the folder changes or access state flips; null means the folder
    // exists but could not be listed (access denied), an empty list is a genuinely empty folder.
    var entries by remember(folder, permission) { mutableStateOf(if (permission) readFolder(folder) else null) }
    // Keep the remembered folder in sync even when the dialog is dismissed mid-navigation.
    DisposableEffect(folder) {
        onFolderChanged(folder.absolutePath)
        onDispose { }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(folder.displayPath(), maxLines = 2, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column {
                if (!permission) {
                    Text(
                        stringResource(if (blocked) R.string.storage_blocked else R.string.storage_needed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                        if (blocked) {
                            Button(onClick = openAppSettings) { Text(stringResource(R.string.open_settings)) }
                            TextButton(onClick = requestAllFiles) { Text(stringResource(R.string.all_files)) }
                        } else {
                            Button(onClick = { runtimePermission.launch(mediaPermission()) }) {
                                Text(stringResource(R.string.grant_access))
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                ) {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        if (folder.parent != null) item {
                            RowItem("…", stringResource(R.string.parent_folder), false, clickable = true) {
                                folder = folder.parentFile ?: folder
                            }
                        }
                        when {
                            permission && entries == null -> item {
                                Text(
                                    stringResource(R.string.storage_needed),
                                    Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            permission && entries?.isEmpty() == true -> item {
                                Text(
                                    stringResource(R.string.folder_empty),
                                    Modifier.padding(16.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            entries != null -> items(entries!!, key = { it.absolutePath }) { file ->
                                RowItem(
                                    file.name,
                                    if (file.isDirectory) stringResource(R.string.folder) else sizeLabel(file.length()),
                                    file.isDirectory,
                                    clickable = file.isDirectory || file.isVideo()
                                ) {
                                    when {
                                        file.isDirectory -> folder = file
                                        file.isVideo() -> onPick(file)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = openSystemPicker) { Text(stringResource(R.string.system_picker)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable private fun RowItem(name: String, detail: String, isFolder: Boolean, clickable: Boolean, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (clickable) Modifier.clickable(onClick = action) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Glyph(
            when {
                isFolder -> R.drawable.ic_folder
                clickable -> R.drawable.ic_film
                else -> R.drawable.ic_options
            }, null,
            Modifier.size(28.dp),
            if (clickable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                name,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (isFolder) FontWeight.SemiBold else FontWeight.Normal,
                color = if (clickable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * All non-hidden entries, directories first. Videos are recognised by extension; other
 * files stay visible (dimmed, not clickable) so nothing in the folder is hidden from the
 * user — a video the engine cannot guess by name is still findable.
 * Returns null when the folder cannot be listed, i.e. storage access is missing.
 */
private fun readFolder(folder: File): List<File>? = folder.listFiles()?.let { files ->
    files.filter { !it.name.startsWith(".") }
        .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
}

/** The media permission applicable to this Android version. */
private fun mediaPermission(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE

/**
 * True when the browser can list files: either the runtime media permission is granted
 * (covers shared storage on API 30–32 and video collections on 33+) or full file access
 * is on (covers arbitrary folders such as app-private directories).
 */
private fun storageGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, mediaPermission()) == PackageManager.PERMISSION_GRANTED ||
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

private fun sizeLabel(bytes: Long): String = when {
    bytes >= 1 shl 30 -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9)
    bytes >= 1 shl 20 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1e6)
    bytes >= 1 shl 10 -> String.format(java.util.Locale.ROOT, "%.0f KB", bytes / 1e3)
    else -> "$bytes B"
}

/** "/storage/emulated/0/Video/clip.mp4" → "Video/clip.mp4" style shortening for the title. */
private fun File.displayPath(): String {
    val root = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
    val path = absolutePath.trimEnd('/')
    return when {
        path == root -> "Storage"
        path.startsWith("$root/") -> path.removePrefix("$root/")
        else -> path
    }
}

/** Whether a file looks like a video the engine can open. */
internal fun File.isVideo(): Boolean = extension.lowercase() in VIDEO_EXTENSIONS

/** Unwraps ContextWrapper chains (including Compose's ContextThemeWrapper) to the host Activity. */
private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
