package dev.dwind.motion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import kotlin.math.roundToInt

@Composable private fun Adjustment(
    label: Int,
    amount: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit,
    done: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(amount, style = MaterialTheme.typography.labelLarge)
    }
    var local by remember(value) { mutableFloatStateOf(value) }
    Slider(local, { local = it; change(it) }, valueRange = range, onValueChangeFinished = done)
}

@UnstableApi
@Composable internal fun SettingsDialog(model: MotionModel, dismiss: () -> Unit, edit: (Mark) -> Unit) {
    val s by model.study.collectAsState()
    val engine = model.session.value?.engine ?: return
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Adjustment(
                    R.string.settings_speed, stringResource(R.string.speed_factor, s.speed), s.speed,
                    SpeedProfile.MIN_SPEED..SpeedProfile.MAX_SPEED,
                    { model.edit(engine.study.copy(speed = (it * 100).roundToInt() / 100f), false) }, model::persist
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (speed in listOf(.1f, .25f, .5f, .75f, 1f)) {
                        FilterChip(
                            s.speed == speed, { model.edit(engine.study.copy(speed = speed)) },
                            label = { Text(stringResource(R.string.speed_factor, speed)) }
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Adjustment(
                    R.string.ramp_in, stringResource(R.string.percent_value, s.enter), s.enter.toFloat(), 0f..50f,
                    { model.edit(engine.study.copy(enter = it.roundToInt()), false) }, model::persist
                )
                Adjustment(
                    R.string.ramp_out, stringResource(R.string.percent_value, s.exit), s.exit.toFloat(), 0f..50f,
                    { model.edit(engine.study.copy(exit = it.roundToInt()), false) }, model::persist
                )
                Row(
                    Modifier.fillMaxWidth().clickable { model.edit(s.copy(muteSlow = !s.muteSlow)) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.mute_slow), Modifier.weight(1f))
                    Switch(s.muteSlow, { model.edit(s.copy(muteSlow = it)) })
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Text(stringResource(R.string.edit_points), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.mark_hint), style = MaterialTheme.typography.bodySmall)
                Row {
                    Mark.entries.forEach { mark ->
                        TextButton(onClick = { edit(mark) }, modifier = Modifier.weight(1f)) { Text(mark.name, color = mark.tint()) }
                    }
                }
                TextButton(onClick = { model.edit(s.copy(points = Points(), repeat = false)) }) {
                    Text(stringResource(R.string.clear_points))
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.done)) } }
    )
}

@UnstableApi
@Composable internal fun PointDialog(mark: Mark, model: MotionModel, dismiss: () -> Unit) {
    val engine = model.session.value?.engine ?: return
    val initial = engine.study.points[mark] ?: engine.player.currentPosition
    var text by rememberSaveable(mark) { mutableStateOf(initial.toString()) }
    var error by rememberSaveable { mutableIntStateOf(0) }
    fun apply(position: Long?) {
        val invalid = engine.study.points.with(mark, position).validate(engine.transport.value.duration)
        if (invalid != null) {
            error = if (invalid == PointError.TOO_SHORT) R.string.point_short else R.string.point_order
        } else {
            model.mark(mark, position)
            dismiss()
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.point_title, mark.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(mark.label()), Modifier.padding(bottom = 12.dp))
                OutlinedTextField(
                    text, { text = it; error = 0 }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(stringResource(R.string.time_hint)) }, isError = error != 0,
                    supportingText = if (error != 0) ({ Text(stringResource(error)) }) else null
                )
                TextButton(onClick = { apply(engine.player.currentPosition) }) { Text(stringResource(R.string.set_here)) }
                TextButton(onClick = { apply(null) }, enabled = engine.study.points[mark] != null) { Text(stringResource(R.string.remove)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { val p = text.toLongOrNull(); if (p == null) error = R.string.type_time else apply(p) }) {
                Text(stringResource(R.string.done))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
