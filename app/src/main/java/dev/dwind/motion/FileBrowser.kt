package dev.dwind.motion

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import java.io.File

private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "mpg", "mpeg")

/**
 * In-app folder browser over direct storage: the user walks the whole filesystem tree,
 * the last visited folder is remembered, and picking a video hands its file path to the model.
 * The system SAF picker remains available as a fallback for content providers.
 */
@UnstableApi
@Composable internal fun FileBrowser(
    startFolder: String,
    onPick: (File) -> Unit,
    onDismiss: () -> Unit,
    onFolderChanged: (String) -> Unit,
    openSystemPicker: () -> Unit,
    requestAccess: () -> Unit
) {
    var folder by remember { mutableStateOf(File(startFolder.takeIf { it.isNotEmpty() && File(it).isDirectory } ?: Environment.getExternalStorageDirectory().absolutePath)) }
    var entries by remember(folder) { mutableStateOf(readFolder(folder)) }
    var permission by remember { mutableStateOf(storageGranted()) }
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
                        stringResource(R.string.storage_needed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Button(
                        onClick = requestAccess,
                        modifier = Modifier.padding(bottom = 12.dp)
                    ) { Text(stringResource(R.string.grant_access)) }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                ) {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        if (folder.parent != null) item {
                            RowItem("…", stringResource(R.string.parent_folder), false) {
                                folder = folder.parentFile ?: folder
                            }
                        }
                        if (entries.isEmpty()) item {
                            Text(
                                stringResource(R.string.folder_empty),
                                Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        items(entries, key = { it.absolutePath }) { file ->
                            RowItem(
                                file.name,
                                if (file.isDirectory) stringResource(R.string.folder) else sizeLabel(file.length()),
                                file.isDirectory
                            ) {
                                if (file.isDirectory) folder = file else onPick(file)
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

@Composable private fun RowItem(name: String, detail: String, isFolder: Boolean, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = action).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Glyph(
            if (isFolder) R.drawable.ic_folder else R.drawable.ic_film, null,
            Modifier.size(28.dp), MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (isFolder) FontWeight.SemiBold else FontWeight.Normal)
            Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Directories first (alphabetically), then videos; hidden and unreadable entries are skipped. */
private fun readFolder(folder: File): List<File> = folder.listFiles()
    ?.filter { !it.name.startsWith(".") && (it.isDirectory || it.isVideo()) }
    ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
    .orEmpty()

private fun storageGranted(): Boolean = Environment.getExternalStorageDirectory().canRead()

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
