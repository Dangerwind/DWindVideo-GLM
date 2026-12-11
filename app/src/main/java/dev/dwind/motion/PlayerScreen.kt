package dev.dwind.motion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay

internal val Panel = Color(0xE518211F)

/**
 * Fullscreen viewer. The video canvas always fills the window; control panels are overlays
 * whose visibility never affects the video transform. Auto-hide pauses while the user is
 * touching the screen, a dialog is open or playback is stopped.
 */
@UnstableApi
@Composable internal fun PlayerScreen(session: Session, model: MotionModel) {
    val engine = session.engine
    val study by model.study.collectAsState()
    val playing by remember(engine) { engine.transport.map { it.playing }.distinctUntilChanged() }.collectAsState(initial = false)
    var visible by rememberSaveable { mutableStateOf(true) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<Mark?>(null) }
    var touches by remember { mutableStateOf(false) }
    var activity by remember { mutableIntStateOf(0) }
    var canvas by remember { mutableStateOf<VideoCanvas?>(null) }
    val windowView = LocalView.current
    DisposableEffect(playing) {
        windowView.keepScreenOn = playing
        onDispose { windowView.keepScreenOn = false }
    }
    LaunchedEffect(playing) { if (!playing) visible = true }
    LaunchedEffect(visible, playing, touches, activity, settings, editing) {
        if (visible && playing && !touches && !settings && editing == null) {
            delay(3400)
            visible = false
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.any { it.pressed }
                    if (touches != pressed) {
                        touches = pressed
                        activity++
                    }
                }
            }
        }
    ) {
        val compact = maxHeight < 440.dp
        val aspect by remember(engine) { engine.transport.map { it.aspect }.distinctUntilChanged() }.collectAsState(initial = 1f)
        AndroidView(
            factory = { ctx ->
                VideoCanvas(ctx).also { v ->
                    canvas = v
                    v.onTap = { visible = !visible }
                    v.onViewChanged = { model.edit(engine.study.copy(view = it), save = false) }
                    v.onGestureEnd = model::persist
                    engine.attachTexture(v.texture)
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { v -> engine.detach(v.texture) },
            update = { v -> v.display(study.view, aspect) }
        )
        val cutout = Modifier.windowInsetsPadding(WindowInsets.displayCutout)
        AnimatedVisibility(visible, Modifier.align(Alignment.TopCenter).then(cutout), enter = fadeIn(), exit = fadeOut()) {
            Surface(
                shape = RoundedCornerShape(20.dp), color = Panel, contentColor = Color.White,
                modifier = Modifier.padding(6.dp).widthIn(max = 800.dp).fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tool(R.drawable.ic_back, R.string.back) { model.close() }
                    Text(
                        session.entry.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Tool(R.drawable.ic_options, R.string.settings) { settings = true }
                }
            }
        }
        if (!compact) AnimatedVisibility(visible, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
            TransportButtons(engine, engine.transport.collectAsState().value, model)
        }
        AnimatedVisibility(visible, Modifier.align(Alignment.BottomCenter).then(cutout), enter = fadeIn(), exit = fadeOut()) {
            val transport by engine.transport.collectAsState()
            Surface(
                shape = RoundedCornerShape(22.dp), color = Panel, contentColor = Color.White,
                modifier = Modifier.padding(6.dp).widthIn(max = 800.dp).fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.range_summary, clockTime(transport.position, true), clockTime(transport.duration)),
                            Modifier.weight(1f), style = MaterialTheme.typography.labelLarge
                        )
                        if (compact) TransportButtons(engine, transport, model)
                    }
                    Timeline(engine, study.points, model)
                    PointButtons(study.points, transport.seekable, { model.mark(it, engine.player.currentPosition) }, { editing = it })
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val repeatState = stringResource(if (study.repeat) R.string.active else R.string.inactive)
                        Tool(
                            R.drawable.ic_loop, R.string.loop,
                            Modifier.semantics { stateDescription = repeatState },
                            enabled = transport.seekable, tint = if (study.repeat) Mint else Color.White
                        ) { model.toggleLoop() }
                        Tool(R.drawable.ic_start, R.string.start, enabled = transport.seekable) {
                            engine.jump(study.points.a ?: 0L); model.persist()
                        }
                        Tool(if (study.muted) R.drawable.ic_muted else R.drawable.ic_audio, if (study.muted) R.string.unmute else R.string.mute) {
                            model.edit(study.copy(muted = !study.muted))
                        }
                        Tool(R.drawable.ic_zoom, R.string.zoom_reset) { canvas?.reset() }
                        Text(stringResource(R.string.zoom_factor, study.view.zoom), style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { settings = true }) {
                            Column {
                                Text(
                                    stringResource(R.string.speed_factor, study.speed), color = Amber,
                                    style = MaterialTheme.typography.labelLarge
                                )
                                Text(
                                    stringResource(R.string.actual, stringResource(R.string.speed_factor, transport.speed)),
                                    color = Color.White, style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (settings) SettingsDialog(model, { settings = false }, { settings = false; editing = it })
    editing?.let { PointDialog(it, model, { editing = null }) }
}

@UnstableApi
@Composable private fun TransportButtons(engine: Engine, t: Transport, model: MotionModel) {
    Row(
        Modifier.clip(CircleShape).background(Panel).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Tool(R.drawable.ic_rewind, R.string.rewind, tint = Color.White, enabled = t.seekable) {
            engine.jump(engine.player.currentPosition - 5000); model.persist()
        }
        FilledIconButton(
            onClick = { if (engine.player.playWhenReady) engine.pause() else engine.play(); model.persist() },
            enabled = t.ready,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Mint, contentColor = Ink)
        ) {
            Glyph(if (t.playing) R.drawable.ic_pause else R.drawable.ic_play, stringResource(if (t.playing) R.string.pause else R.string.play))
        }
        Tool(R.drawable.ic_forward, R.string.forward, tint = Color.White, enabled = t.seekable) {
            engine.jump(engine.player.currentPosition + 5000); model.persist()
        }
    }
}

@Composable private fun PointButtons(points: Points, enabled: Boolean, place: (Mark) -> Unit, edit: (Mark) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Mark.entries.forEach { mark ->
            val value = points[mark]
            val desc = stringResource(mark.label())
            val longLabel = stringResource(R.string.point_title, mark.name)
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .background(if (value == null) Color.White.copy(.06f) else mark.tint().copy(.16f))
                    .combinedClickable(enabled = enabled, onLongClickLabel = longLabel, onLongClick = { edit(mark) }, onClick = { place(mark) })
                    .semantics { contentDescription = desc }.heightIn(min = 48.dp).padding(3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(mark.name, color = mark.tint(), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                Text(
                    if (value != null) clockTime(value, true) else stringResource(R.string.point_unset),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}
