package com.music.spotui.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.danyfy.engine.R
import com.music.spotui.data.api.SupportReminder
import com.music.spotui.data.api.SupportReminder.CustomAccent
import com.music.spotui.data.api.parseAccentHex
import com.music.spotui.data.api.toAccentHex
import com.music.spotui.data.preferences.Look
import com.music.spotui.ui.immersive.sheets.ImmersiveAlertDialog
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun AccentSwatches(look: Look, swatchSize: Dp, selectionColor: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val current = SupportReminder.accentOf(look)
    var showPicker by rememberSaveable { mutableStateOf(false) }

    FlowRow(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (accent in SupportReminder.Accent.entries) {
            AccentSwatch(
                label = stringResource(accentName(accent)),
                swatchSize = swatchSize,
                selectionColor = selectionColor,
                selected = current == accent,
                fill = Modifier.background(accent.color, CircleShape),
                onClick = { SupportReminder.setAccent(context, look, accent) },
            )
        }
        AccentSwatch(
            label = stringResource(R.string.settings_custom_accent),
            swatchSize = swatchSize,
            selectionColor = selectionColor,
            selected = current is CustomAccent,
            fill = Modifier.drawColourWheel(),
            onClick = { showPicker = true },
        )
    }

    if (showPicker) {
        CustomAccentDialog(
            initial = current?.color ?: SupportReminder.DefaultImmersiveAccent,
            look = look,
            onDismiss = { showPicker = false },
            onApply = { color ->
                SupportReminder.setAccent(context, look, CustomAccent(color))
                showPicker = false
            },
        )
    }
}

@Composable
private fun AccentSwatch(
    label: String,
    swatchSize: Dp,
    selectionColor: Color,
    selected: Boolean,
    fill: Modifier,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .semantics { contentDescription = label }
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(swatchSize)
                .then(if (selected) Modifier.border(3.dp, selectionColor, CircleShape) else Modifier)
                .then(fill),
        )
    }
}

@Composable
private fun CustomAccentDialog(initial: Color, look: Look, onDismiss: () -> Unit, onApply: (Color) -> Unit) {
    val hsv = remember(initial) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) }
    }
    var hue by rememberSaveable { mutableFloatStateOf(hsv[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(hsv[1]) }
    var brightness by rememberSaveable { mutableFloatStateOf(hsv[2]) }
    var hex by rememberSaveable { mutableStateOf(initial.toAccentHex()) }
    val color = parseAccentHex(hex)
    val preview = color ?: Color.hsv(hue % 360f, saturation, brightness)
    val controlColor = MaterialTheme.colorScheme.onSurface

    fun updateColor(newHue: Float = hue, newSaturation: Float = saturation, newBrightness: Float = brightness) {
        hue = newHue
        saturation = newSaturation
        brightness = newBrightness
        hex = Color.hsv(hue % 360f, saturation, brightness).toAccentHex()
    }

    val title: @Composable () -> Unit = { Text(stringResource(R.string.settings_custom_accent)) }
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            AccentColourWheel(
                hue = hue,
                saturation = saturation,
                preview = preview,
                modifier = Modifier.align(Alignment.CenterHorizontally),
                onSelect = { angle, distance -> updateColor(newHue = angle, newSaturation = distance) },
            )
            AccentBrightness(brightness) { updateColor(newBrightness = it) }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = hex,
                    onValueChange = { input ->
                        hex = input
                        parseAccentHex(input)?.let { edited ->
                            android.graphics.Color.colorToHSV(edited.toArgb(), hsv)
                            if (hsv[1] > 0f) hue = hsv[0]
                            if (hsv[2] > 0f) saturation = hsv[1]
                            brightness = hsv[2]
                        }
                    },
                    modifier = Modifier.weight(1f),
                    label = { Text(stringResource(R.string.settings_accent_hex)) },
                    placeholder = { Text("#RRGGBB") },
                    singleLine = true,
                    isError = hex.isNotBlank() && color == null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = controlColor,
                        focusedLabelColor = controlColor,
                        cursorColor = controlColor,
                    ),
                )
                ColorSwatch(preview, Modifier.size(42.dp))
            }
        }
    }
    val buttons = ButtonDefaults.textButtonColors(contentColor = controlColor)
    val confirm: @Composable () -> Unit = {
        TextButton(onClick = { color?.let(onApply) }, enabled = color != null, colors = buttons) {
            Text(stringResource(R.string.settings_accent_apply))
        }
    }
    val cancel: @Composable () -> Unit = {
        TextButton(onClick = onDismiss, colors = buttons) { Text(stringResource(R.string.cancel)) }
    }
    if (look == Look.IMMERSIVE) {
        ImmersiveAlertDialog(onDismiss, confirm, dismissButton = cancel, title = title, text = content)
    } else {
        AlertDialog(onDismiss, confirm, dismissButton = cancel, title = title, text = content)
    }
}

private val wheelHues = listOf(Color.Red, Color.Magenta, Color.Blue, Color.Cyan, Color.Green, Color.Yellow, Color.Red)
private val wheelSaturationOverlay = listOf(Color.White, Color.White.copy(alpha = 0f))
private val radiansPerDegree = (PI / 180.0).toFloat()

private fun Modifier.drawColourWheel(): Modifier = drawWithCache {
    val radius = size.minDimension / 2f
    if (radius <= 0f) return@drawWithCache onDrawBehind {}
    val center = Offset(size.width / 2f, size.height / 2f)
    val hue = Brush.sweepGradient(wheelHues, center = center)
    val saturation = Brush.radialGradient(wheelSaturationOverlay, center = center, radius = radius)
    onDrawBehind {
        drawCircle(hue, radius, center)
        drawCircle(saturation, radius, center)
    }
}

@Composable
internal fun AccentColourWheel(
    hue: Float,
    saturation: Float,
    preview: Color,
    modifier: Modifier,
    onSelect: (Float, Float) -> Unit,
) {
    val select by rememberUpdatedState(onSelect)
    Canvas(
        modifier.widthIn(max = 240.dp).fillMaxWidth().aspectRatio(1f).padding(12.dp)
            .drawColourWheel()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = minOf(center.x, center.y)
                    if (radius <= 0f || (down.position - center).getDistance() > radius) return@awaitEachGesture

                    fun pick(point: Offset) {
                        val delta = point - center
                        val angle = (atan2(-delta.y, delta.x) / radiansPerDegree + 360f) % 360f
                        select(angle, (delta.getDistance() / radius).coerceAtMost(1f))
                    }

                    down.consume()
                    pick(down.position)
                    drag(down.id) { change ->
                        change.consume()
                        pick(change.position)
                    }
                }
            },
    ) {
        val angle = -hue * radiansPerDegree
        val marker = center + Offset(cos(angle), sin(angle)) * (size.minDimension / 2f * saturation)
        drawCircle(Color.Black.copy(alpha = 0.7f), 11.dp.toPx(), marker)
        drawCircle(Color.White, 10.dp.toPx(), marker)
        drawCircle(preview, 8.dp.toPx(), marker)
    }
}

@Composable
private fun AccentBrightness(value: Float, onChange: (Float) -> Unit) {
    val name = stringResource(R.string.settings_accent_brightness)
    val colors = MaterialTheme.colorScheme
    Text(name, style = MaterialTheme.typography.labelLarge)
    Slider(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
        colors = SliderDefaults.colors(thumbColor = colors.onSurface, activeTrackColor = colors.onSurface),
    )
}

@Composable
private fun ColorSwatch(color: Color, modifier: Modifier) {
    Box(modifier.background(color, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
}
