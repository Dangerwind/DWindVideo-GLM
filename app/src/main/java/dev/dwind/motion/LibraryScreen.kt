package dev.dwind.motion

import android.net.Uri
import androidx.core.net.toUri
import androidx.compose.foundation.background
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import java.util.Locale

internal fun clockTime(ms: Long, precise: Boolean = false): String {
    val p = ms.coerceAtLeast(0)
    val seconds = p / 1000
    val base = if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    return if (precise) base + String.format(Locale.ROOT, ".%03d", p % 1000) else base
}

@Composable internal fun Glyph(icon: Int, label: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), label, modifier, tint)

@Composable internal fun Tool(
    icon: Int,
    label: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    action: () -> Unit
) {
    IconButton(onClick = action, modifier = modifier, enabled = enabled) {
        Glyph(icon, stringResource(label), tint = if (enabled) tint else tint.copy(alpha = .38f))
    }
}

@Composable internal fun Confirm(text: Int, dismiss: () -> Unit, action: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        text = { Text(stringResource(text)) },
        confirmButton = { TextButton(onClick = { action(); dismiss() }) { Text(stringResource(R.string.confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@UnstableApi
@Composable internal fun LibraryScreen(model: MotionModel, browse: () -> Unit, requestAccess: () -> Unit) {
    val history by model.history.collectAsState()
    val loading by model.loading.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableIntStateOf(0) }
    var resetUri by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 24.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(R.drawable.app_icon, null, Modifier.size(34.dp), Color.Unspecified)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.app_name), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Box {
                        Tool(R.drawable.ic_more, R.string.more) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            for ((action, question) in listOf(R.string.history_clear to R.string.clear_confirm, R.string.reset_app to R.string.reset_confirm)) {
                                DropdownMenuItem(text = { Text(stringResource(action)) }, onClick = { menu = false; confirm = question })
                            }
                        }
                    }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item {
                        Column(Modifier.padding(top = 28.dp, bottom = 16.dp)) {
                            Text(stringResource(R.string.library), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Medium)
                            if (history.isEmpty()) Text(
                                stringResource(R.string.library_empty), Modifier.padding(top = 8.dp),
                                style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant
                            )
                            Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = browse, enabled = !loading) {
                                    Glyph(R.drawable.ic_folder, null)
                                    Spacer(Modifier.width(10.dp))
                                    Text(stringResource(if (loading) R.string.opening else R.string.browse_files))
                                }
                                TextButton(onClick = { browse() }, enabled = !loading) {
                                    Text(stringResource(R.string.system_picker))
                                }
                            }
                        }
                    }
                    if (history.isNotEmpty()) item {
                        Text(
                            stringResource(R.string.recent), Modifier.padding(vertical = 8.dp),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    items(history, key = { it.uri }) { entry ->
                        var more by remember { mutableStateOf(false) }
                        Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainer) {
                            Row(
                                Modifier.fillMaxWidth().clickable { model.open(entry.uri.toUri()) }.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(46.dp).background(colors.secondaryContainer, RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Glyph(R.drawable.ic_film, null, tint = colors.onSecondaryContainer)
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                    if (entry.duration > 0) Text(
                                        clockTime(entry.duration),
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                                    )
                                }
                                Box {
                                    Tool(R.drawable.ic_more, R.string.more) { more = true }
                                    DropdownMenu(more, { more = false }) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.forget)) }, onClick = {
                                            more = false; resetUri = entry.uri; confirm = R.string.reset_video_confirm
                                        })
                                        DropdownMenuItem(text = { Text(stringResource(R.string.hide_entry)) }, onClick = {
                                            more = false; model.write { model.library.hide(entry.uri) }
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirm != 0) Confirm(confirm, { confirm = 0 }) {
        val selected = confirm
        model.write {
            when (selected) {
                R.string.clear_confirm -> model.library.clearHistory()
                R.string.reset_confirm -> model.library.clearAll()
                R.string.reset_video_confirm -> model.library.forgetSettings(resetUri)
            }
        }
    }
}