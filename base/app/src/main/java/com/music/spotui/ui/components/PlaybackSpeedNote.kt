package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danyfy.engine.R
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.di.LocalPlayer
import kotlin.math.abs

/** Shows a changed local playback speed and resets it to 1× on tap. */
@Composable
fun PlaybackSpeedNote(tint: Color, accent: Color, modifier: Modifier = Modifier) {
    val speed = EqualizerPref.speed
    if (!LocalPlayer.active.value || abs(speed - 1f) < 0.01f) return
    val context = LocalContext.current
    val label = if (speed % 1f == 0f) "%.0f".format(speed) else "%.2f".format(speed).trimEnd('0')
    Text(
        stringResource(R.string.playback_speed_note, label),
        color = tint,
        fontSize = 12.sp,
        modifier = modifier
            .background(accent.copy(alpha = 0.16f), RoundedCornerShape(50))
            .clickable { EqualizerPref.setSpeed(context, 1f) }
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
