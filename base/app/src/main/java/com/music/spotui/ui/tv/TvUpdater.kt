/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.tv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.danyfy.engine.BuildConfig
import com.danyfy.engine.R
import com.music.spotui.data.api.AppUpdater
import com.music.spotui.data.api.UpdateCheckState
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.preferences.AutoUpdateCheckPref
import com.music.spotui.extensions.ProtectedSurfaceEffect
import com.music.spotui.updateMinimized
import com.music.spotui.updateRelease
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * In-app updater host for Android TV:
 * - Periodically checks [UpdateChecker] in the background when [autoPrompt] is true.
 * - Observes [AppUpdater.state] and automatically resumes installation when the user returns
 *   from Android TV's "Install unknown apps" settings page.
 * - Displays a D-pad-focused Immersive frosted-glass update dialog.
 */
@Composable
internal fun TvUpdateHost(autoPrompt: Boolean = true) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var release by updateRelease
    var minimized by updateMinimized
    val state by AppUpdater.state.collectAsState()

    LaunchedEffect(owner, autoPrompt) {
        if (!autoPrompt) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (AutoUpdateCheckPref.on) {
                    UpdateChecker.check(context)?.let { found ->
                        if (release == null) release = found
                    }
                }
                delay(UpdateChecker.PERIODIC_MS)
            }
        }
    }

    LaunchedEffect(state, release) {
        if (release == null && state != AppUpdater.State.Idle) {
            release = AppUpdater.currentRelease ?: UpdateChecker.known(context)
        }
        if (release == null || state == AppUpdater.State.Idle) {
            minimized = false
        }
        if (state is AppUpdater.State.NeedsPermission || state is AppUpdater.State.Failed) {
            minimized = false
        }
    }

    val r = release ?: return

    ProtectedSurfaceEffect(com.danyfy.extensions.ProtectedSurface.UPDATE)

    // Returning from TV "Install unknown apps" with permission granted -> continue automatically.
    DisposableEffect(owner.lifecycle, r) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                AppUpdater.state.value == AppUpdater.State.NeedsPermission &&
                AppUpdater.canInstall(context)
            ) {
                AppUpdater.startUpdate(context, r)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    if (minimized) return

    val dismiss = {
        minimized = false
        AppUpdater.reset(context)
        UpdateChecker.dismiss(context, r)
        release = null
    }
    val cancelDownload = {
        minimized = false
        AppUpdater.reset(context)
        release = null
    }

    TvUpdateDialog(
        release = r,
        state = state,
        currentVersion = BuildConfig.VERSION_NAME,
        onPrimary = {
            val byHand = (state as? AppUpdater.State.Failed)?.onlyByHand == true
            when {
                state is AppUpdater.State.Downloading -> minimized = true
                state is AppUpdater.State.Paused -> AppUpdater.resumeUpdate(context, r)
                state == AppUpdater.State.Installing -> minimized = true
                r.apkUrl.isBlank() || byHand -> {
                    minimized = false
                    AppUpdater.reset(context)
                    release = null
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(r.pageUrl))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure {
                        Toast.makeText(context, r.pageUrl, Toast.LENGTH_LONG).show()
                    }
                }
                state is AppUpdater.State.ReadyToInstall -> AppUpdater.launchPendingInstall(context)
                state == AppUpdater.State.NeedsPermission && !AppUpdater.canInstall(context) -> {
                    if (!AppUpdater.openInstallSettings(context)) {
                        Toast.makeText(context, R.string.tv_update_no_settings, Toast.LENGTH_LONG).show()
                    }
                }
                else -> AppUpdater.startUpdate(context, r)
            }
        },
        onPause = { AppUpdater.pauseUpdate(context) },
        onDismiss = {
            when (state) {
                is AppUpdater.State.Downloading,
                is AppUpdater.State.Paused,
                AppUpdater.State.Installing -> minimized = true
                else -> dismiss()
            }
        },
        onCancelDownload = cancelDownload,
    )
}

/** Formats downloaded / total update bytes into a crisp living-room progress label. */
internal fun formatTvUpdateBytes(downloadedBytes: Long, totalBytes: Long): String {
    fun mb(bytes: Long) = String.format(Locale.US, "%.1f MB", bytes.coerceAtLeast(0L) / (1024.0 * 1024.0))
    return when {
        totalBytes > 0L -> "${mb(downloadedBytes)} / ${mb(totalBytes)}"
        downloadedBytes > 0L -> mb(downloadedBytes)
        else -> ""
    }
}

/** Human-readable status line for the TV Settings update row. */
internal fun tvUpdateSubtitle(
    context: Context,
    known: UpdateChecker.Release?,
    updaterState: AppUpdater.State,
    checkState: UpdateCheckState,
): String = when (updaterState) {
    is AppUpdater.State.Downloading -> {
        val pct = if (updaterState.progress >= 0f) (updaterState.progress * 100f).toInt().coerceIn(0, 100) else -1
        if (pct >= 0) context.getString(R.string.tv_update_downloading_pct, pct)
        else context.getString(R.string.tv_update_downloading_indeterminate)
    }
    is AppUpdater.State.Paused -> {
        val pct = if (updaterState.progress >= 0f) (updaterState.progress * 100f).toInt().coerceIn(0, 100) else 0
        context.getString(R.string.tv_update_paused_pct, pct)
    }
    AppUpdater.State.Installing -> context.getString(R.string.tv_update_installing)
    is AppUpdater.State.ReadyToInstall -> context.getString(R.string.tv_update_ready)
    AppUpdater.State.NeedsPermission -> context.getString(R.string.tv_update_open_settings)
    is AppUpdater.State.Failed -> updaterState.message
    AppUpdater.State.Idle -> when {
        checkState.checking -> context.getString(R.string.tv_update_checking)
        known != null -> context.getString(R.string.tv_update_available_subtitle, known.version)
        !checkState.message.isNullOrBlank() -> checkState.message!!
        else -> context.getString(R.string.tv_update_current_subtitle, BuildConfig.VERSION_NAME)
    }
}

/** D-pad-first Immersive frosted-glass TV Update Dialog. */
@Composable
internal fun TvUpdateDialog(
    release: UpdateChecker.Release,
    state: AppUpdater.State,
    currentVersion: String = BuildConfig.VERSION_NAME,
    onPrimary: () -> Unit,
    onPause: () -> Unit,
    onDismiss: () -> Unit,
    onCancelDownload: () -> Unit,
) {
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { delay(80); primaryFocus.requestFocus() } }

    val primaryLabel = when (state) {
        is AppUpdater.State.Downloading -> stringResource(R.string.tv_update_hide)
        is AppUpdater.State.Paused -> stringResource(R.string.tv_update_resume)
        AppUpdater.State.Installing -> stringResource(R.string.tv_update_hide)
        is AppUpdater.State.ReadyToInstall -> stringResource(R.string.tv_update_install_now)
        AppUpdater.State.NeedsPermission -> stringResource(R.string.tv_update_open_settings)
        is AppUpdater.State.Failed -> stringResource(if (state.onlyByHand) R.string.settings_sign_in_close else R.string.tv_update_retry)
        AppUpdater.State.Idle -> stringResource(R.string.tv_update_download_now)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 500.dp, max = 640.dp)
                .clip(RoundedCornerShape(24.dp))
                .tvGlass(RoundedCornerShape(24.dp), strong = true)
                .padding(horizontal = 32.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(TvEqGreen.copy(alpha = 0.16f))
                        .border(1.dp, TvEqGreen.copy(alpha = 0.42f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = TvEqGreen,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.tv_update_available_title, release.version),
                        style = TvType.headlineSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Installed: Beta $currentVersion",
                        style = TvType.bodySmall,
                        color = TvSubtle,
                    )
                }
            }

            if (release.notes.isNotBlank()) {
                val scroll = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 176.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = release.notes,
                        style = TvType.bodyMedium.copy(lineHeight = 21.sp),
                        color = Color.White.copy(alpha = 0.86f),
                        modifier = Modifier.verticalScroll(scroll),
                    )
                }
            }

            when (state) {
                is AppUpdater.State.Downloading -> {
                    TvUpdateProgressBlock(
                        progress = state.progress,
                        downloadedBytes = state.downloadedBytes,
                        totalBytes = state.totalBytes,
                        paused = false,
                    )
                }
                is AppUpdater.State.Paused -> {
                    TvUpdateProgressBlock(
                        progress = state.progress,
                        downloadedBytes = state.downloadedBytes,
                        totalBytes = state.totalBytes,
                        paused = true,
                    )
                }
                AppUpdater.State.Installing -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.tv_update_installing),
                            style = TvType.bodyMedium,
                            color = TvEqGreen,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TvUpdateProgressBar(fraction = 1f)
                    }
                }
                is AppUpdater.State.ReadyToInstall -> {
                    Text(
                        text = stringResource(R.string.tv_update_ready),
                        style = TvType.bodyMedium,
                        color = TvEqGreen,
                    )
                }
                AppUpdater.State.NeedsPermission -> {
                    Text(
                        text = stringResource(R.string.tv_update_permission_hint),
                        style = TvType.bodyMedium,
                        color = Color(0xFFFFD166),
                    )
                }
                is AppUpdater.State.Failed -> {
                    Text(
                        text = state.message,
                        style = TvType.bodyMedium,
                        color = Color(0xFFFF8A80),
                    )
                }
                AppUpdater.State.Idle -> Unit
            }

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (state) {
                    is AppUpdater.State.Downloading -> {
                        TvOutlinedPillButton(
                            label = stringResource(R.string.tv_update_pause),
                            compact = true,
                            onClick = onPause,
                        )
                        TvOutlinedPillButton(
                            label = stringResource(android.R.string.cancel),
                            compact = true,
                            destructive = true,
                            onClick = onCancelDownload,
                        )
                    }
                    is AppUpdater.State.Paused -> {
                        TvOutlinedPillButton(
                            label = stringResource(android.R.string.cancel),
                            compact = true,
                            destructive = true,
                            onClick = onCancelDownload,
                        )
                    }
                    else -> {
                        TvOutlinedPillButton(
                            label = stringResource(R.string.tv_update_later),
                            compact = true,
                            onClick = onDismiss,
                        )
                    }
                }
                TvOutlinedPillButton(
                    label = primaryLabel,
                    accent = state is AppUpdater.State.Idle || state is AppUpdater.State.ReadyToInstall,
                    modifier = Modifier.focusRequester(primaryFocus),
                    onClick = onPrimary,
                )
            }
        }
    }
}

@Composable
private fun TvUpdateProgressBlock(
    progress: Float,
    downloadedBytes: Long,
    totalBytes: Long,
    paused: Boolean,
) {
    val pct = if (progress >= 0f) (progress * 100f).toInt().coerceIn(0, 100) else -1
    val statusText = when {
        paused -> stringResource(R.string.tv_update_paused_pct, pct.coerceAtLeast(0))
        pct >= 0 -> stringResource(R.string.tv_update_downloading_pct, pct)
        else -> stringResource(R.string.tv_update_downloading_indeterminate)
    }
    val sizeText = formatTvUpdateBytes(downloadedBytes, totalBytes)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = statusText,
                style = TvType.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (paused) Color(0xFFFFD166) else Color.White,
            )
            if (sizeText.isNotEmpty()) {
                Text(sizeText, style = TvType.bodySmall, color = TvSubtle)
            }
        }
        TvUpdateProgressBar(
            fraction = if (progress >= 0f) progress.coerceIn(0.02f, 1f) else 0.30f,
            tint = if (paused) Color(0xFFFFD166) else TvEqGreen,
        )
    }
}

@Composable
private fun TvUpdateProgressBar(
    fraction: Float,
    tint: Color = TvEqGreen,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.14f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(tint),
        )
    }
}
