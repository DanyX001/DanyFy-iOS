/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.tv

import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.danyfy.engine.BuildConfig
import com.danyfy.engine.R
import com.danyfy.host.android.DanyFyRuntime
import com.danyfy.pass.PassInvite
import com.danyfy.pass.PassServer
import com.danyfy.power.EnergySettings
import com.music.spotui.data.api.AppUpdater
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.UpdateChecker
import com.music.spotui.data.api.rememberUpdateCheckState
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.di.Graph
import com.music.spotui.di.SessionActions
import com.music.spotui.pass.PassAndroid
import com.music.spotui.pass.PassQr
import com.music.spotui.ui.components.ProfileAvatar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Data model for a profile circle on the "Who's listening?" screen. */
internal data class TvAccountItem(
    val profileId: String,
    val name: String,
    val imageUrl: String?,
    val active: Boolean,
    val removable: Boolean,
)

/**
 * TV Settings & Account split screen matching Photo 4 in Immersive Mode:
 * Left: clean wide frosted-glass setting rows (Updates, About, Extensions, Switch Account, Pair with Phone,
 * Crossfade, Energy Saver).
 * Right: centered large circular user avatar, display name, app/device metadata, and
 * "Forget me on this device" pill button.
 */
@Composable
internal fun TvSettingsScreen(
    onOpenExtensions: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenSignIn: () -> Unit,
    onExitPreview: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { ProfileCache.ensure(ctx) }
    val lyricsEnabled = remember(ctx) { TvLyricsPref.ensure(ctx) }.let { TvLyricsPref.enabled }
    val accountList by DanyFyRuntime.host.accounts.list.collectAsState()
    val energy by EnergySettings.state.collectAsState()
    val updaterState by AppUpdater.state.collectAsState()
    val updateCheck = rememberUpdateCheckState(ctx)
    val knownUpdate = com.music.spotui.updateRelease.value
        ?: remember(updaterState, updateCheck.checking, updateCheck.message) { UpdateChecker.known(ctx) }
    val updateSubtitle = tvUpdateSubtitle(ctx, knownUpdate, updaterState, updateCheck)
    val updateHighlighted = knownUpdate != null || updaterState != AppUpdater.State.Idle
    var crossfadeSec by remember { mutableIntStateOf(CrossfadePref.seconds) }
    var showAbout by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }

    val displayName = ProfileCache.name?.takeIf { it.isNotBlank() }
        ?: accountList.current?.name?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.spotify_account)
    val avatarUrl = ProfileCache.imageUrl ?: accountList.current?.imageUrl
    val deviceLine = remember {
        val brand = Build.BRAND?.replaceFirstChar { it.uppercase() }.orEmpty()
        val model = Build.MODEL.orEmpty()
        "Brand: ${brand.ifBlank { "Android" }}  Model: ${model.ifBlank { "TV" }}"
    }

    TvSettingsContent(
        displayName = displayName,
        avatarUrl = avatarUrl,
        versionLine = "DanyFy Beta ${BuildConfig.VERSION_NAME}",
        engineLine = "Engine: Native Immersive TV",
        deviceLine = deviceLine,
        crossfadeSeconds = crossfadeSec,
        lyricsEnabled = lyricsEnabled,
        energySaver = energy.manualSaver,
        updateSubtitle = updateSubtitle,
        updateHighlighted = updateHighlighted,
        onCheckUpdate = {
            when {
                updaterState is AppUpdater.State.ReadyToInstall -> AppUpdater.launchPendingInstall(ctx)
                knownUpdate != null -> com.music.spotui.showUpdateRelease(knownUpdate)
                else -> scope.launch { updateCheck.run() }
            }
        },
        onOpenExtensions = onOpenExtensions,
        onOpenProfiles = onOpenProfiles,
        onOpenSignIn = onOpenSignIn,
        onCycleCrossfade = {
            val steps = listOf(0, 3, 5, 8)
            val next = steps.firstOrNull { it > crossfadeSec } ?: 0
            CrossfadePref.set(ctx, next)
            crossfadeSec = next
        },
        onToggleLyrics = { TvLyricsPref.set(ctx, !TvLyricsPref.enabled) },
        onToggleSaver = { EnergySettings.setSaver(!energy.manualSaver) },
        onOpenAbout = { showAbout = true },
        onForgetDevice = { confirmLogout = true },
        onExitPreview = onExitPreview,
    )

    if (showAbout) {
        TvAboutDialog(onDismiss = { showAbout = false })
    }
    if (confirmLogout) {
        TvConfirmDialog(
            title = stringResource(R.string.tv_settings_forget_device),
            body = stringResource(R.string.tv_settings_forget_confirm),
            confirmLabel = stringResource(R.string.connect_device_menu_logout),
            destructive = true,
            onDismiss = { confirmLogout = false },
            onConfirm = {
                confirmLogout = false
                SessionActions.logout(Graph.app)
            },
        )
    }
}

/** Stateless TV Settings split screen (shared by live app & Roborazzi screenshots). */
@Composable
internal fun TvSettingsContent(
    displayName: String,
    avatarUrl: String?,
    versionLine: String,
    engineLine: String,
    deviceLine: String,
    crossfadeSeconds: Int,
    energySaver: Boolean,
    onOpenExtensions: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenSignIn: () -> Unit,
    onCycleCrossfade: () -> Unit,
    onToggleSaver: () -> Unit,
    onOpenAbout: () -> Unit,
    onForgetDevice: () -> Unit,
    onExitPreview: (() -> Unit)? = null,
    lyricsEnabled: Boolean = true,
    onToggleLyrics: () -> Unit = {},
    updateSubtitle: String = stringResource(R.string.tv_update_current_subtitle, BuildConfig.VERSION_NAME),
    updateHighlighted: Boolean = false,
    onCheckUpdate: () -> Unit = {},
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { delay(80); firstFocus.requestFocus() } }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = TvSpace.start, vertical = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left column: Clean wide settings cards (Photo 4 silhouette in Immersive glass).
        LazyColumn(
            modifier = Modifier.weight(0.56f).fillMaxHeight(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "updates") {
                TvSettingsCard(
                    icon = Icons.Rounded.SystemUpdate,
                    title = stringResource(R.string.tv_update_card_title),
                    subtitle = updateSubtitle,
                    accent = updateHighlighted,
                    modifier = Modifier.focusRequester(firstFocus),
                    onClick = onCheckUpdate,
                )
            }
            item(key = "about") {
                TvSettingsCard(
                    icon = Icons.Rounded.Info,
                    title = stringResource(R.string.tv_settings_about_title),
                    subtitle = stringResource(R.string.tv_settings_about_subtitle),
                    onClick = onOpenAbout,
                )
            }
            item(key = "extensions") {
                TvSettingsCard(
                    icon = Icons.Rounded.Extension,
                    title = stringResource(R.string.tv_nav_extensions),
                    subtitle = stringResource(R.string.tv_settings_extensions_subtitle),
                    onClick = onOpenExtensions,
                )
            }
            item(key = "profiles") {
                TvSettingsCard(
                    icon = Icons.Rounded.People,
                    title = stringResource(R.string.tv_settings_accounts_title),
                    subtitle = stringResource(R.string.tv_settings_accounts_subtitle),
                    onClick = onOpenProfiles,
                )
            }
            item(key = "pair") {
                TvSettingsCard(
                    icon = Icons.Rounded.QrCode2,
                    title = stringResource(R.string.tv_settings_pair_title),
                    subtitle = stringResource(R.string.tv_settings_pair_subtitle),
                    onClick = onOpenSignIn,
                )
            }
            item(key = "crossfade") {
                TvSettingsCard(
                    icon = Icons.Rounded.GraphicEq,
                    title = stringResource(R.string.tv_settings_crossfade_title),
                    subtitle = if (crossfadeSeconds > 0) stringResource(R.string.tv_settings_crossfade_on, crossfadeSeconds)
                    else stringResource(R.string.tv_settings_crossfade_off),
                    onClick = onCycleCrossfade,
                )
            }
            item(key = "lyrics") {
                TvSettingsCard(
                    icon = Icons.Rounded.Lyrics,
                    title = stringResource(R.string.tv_settings_lyrics_title),
                    subtitle = stringResource(if (lyricsEnabled) R.string.tv_settings_lyrics_on else R.string.tv_settings_lyrics_off),
                    onClick = onToggleLyrics,
                )
            }
            item(key = "saver") {
                TvSettingsCard(
                    icon = Icons.Rounded.Bolt,
                    title = stringResource(R.string.tv_settings_saver_title),
                    subtitle = stringResource(if (energySaver) R.string.tv_settings_saver_on else R.string.tv_settings_saver_off),
                    onClick = onToggleSaver,
                )
            }
            if (onExitPreview != null) {
                item(key = "exit_preview") {
                    TvSettingsCard(
                        icon = Icons.Rounded.PhoneAndroid,
                        title = stringResource(R.string.tv_exit_preview),
                        subtitle = stringResource(R.string.settings_tv_preview_detail),
                        onClick = onExitPreview,
                    )
                }
            }
        }

        // Right column: Large circular profile avatar, bold name, metadata & Forget button (Photo 4!).
        Column(
            modifier = Modifier.weight(0.44f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(146.dp)
                    .drawBehind {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.08f),
                            radius = size.minDimension / 2 + 16.dp.toPx(),
                        )
                    }
                    .clip(CircleShape)
                    .border(2.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                ProfileAvatar(url = avatarUrl, name = displayName, size = 144.dp)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = displayName,
                style = TvType.headlineLarge.copy(fontWeight = FontWeight.ExtraBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(versionLine, style = TvType.bodySmall.copy(color = Color.White.copy(alpha = 0.72f)), textAlign = TextAlign.Center)
            Text(engineLine, style = TvType.bodySmall.copy(color = Color.White.copy(alpha = 0.62f)), textAlign = TextAlign.Center)
            Text(deviceLine, style = TvType.bodySmall.copy(color = Color.White.copy(alpha = 0.56f)), textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            TvOutlinedPillButton(
                label = stringResource(R.string.tv_settings_forget_device),
                onClick = onForgetDevice,
            )
        }
    }
}

@Composable
private fun TvSettingsCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "setCard")
    val shape = RoundedCornerShape(10.dp)
    val baseBg = if (accent) TvEqGreen.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.08f)
    val focusBg = Color.White.copy(alpha = 0.22f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { val s = 1f + 0.015f * f.value; scaleX = s; scaleY = s }
            .clip(shape)
            .drawBehind { drawRect(lerp(baseBg, focusBg, f.value)) }
            .border(
                width = if (focused) TvFocusBorder else 1.dp,
                color = when {
                    focused -> Color.White
                    accent -> TvEqGreen.copy(alpha = 0.45f)
                    else -> TvGlassBorder
                },
                shape = shape,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = when {
                accent -> TvEqGreen
                focused -> Color.White
                else -> Color.White.copy(alpha = 0.72f)
            },
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = TvType.titleLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = TvType.bodySmall.copy(color = if (accent) TvEqGreen.copy(alpha = 0.95f) else Color.White.copy(alpha = if (focused) 0.9f else 0.68f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun TvAboutDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .clip(RoundedCornerShape(22.dp))
                .tvGlass(RoundedCornerShape(22.dp), strong = true)
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "DanyFy Beta ${BuildConfig.VERSION_NAME}",
                style = TvType.headlineSmall,
                color = Color.White,
            )
            Text(
                "GPL-3.0 Open Source · Immersive Android TV Experience",
                style = TvType.bodyMedium,
                color = TvSubtle,
            )
            TvSupport()
            TvOutlinedPillButton(label = stringResource(R.string.settings_sign_in_close), onClick = onDismiss)
        }
    }
}

/**
 * Fullscreen "Who's listening?" Profile Switcher screen matching Photo 5 in Immersive Mode:
 * - Top-left: DanyFy logo + Back
 * - Top-right: "Pair with phone" pill
 * - Center: "Who's listening?", horizontal row of circular avatars with thick white focus rings,
 *   display names, contextual "Remove" pill under focused account, and bottom "Add account" pill.
 */
@Composable
internal fun TvProfileSwitcherScreen(
    onDone: () -> Unit,
    onPairPhone: () -> Unit,
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { ProfileCache.ensure(ctx) }
    val host = DanyFyRuntime.host
    val list by host.accounts.list.collectAsState()
    var confirmRemove by remember { mutableStateOf<TvAccountItem?>(null) }

    val accounts = remember(list, ProfileCache.name, ProfileCache.imageUrl) {
        val active = list.current ?: com.danyfy.host.android.SavedAccount(profile = list.active)
        val raw = listOf(active) + list.accounts.filter { it.profile != list.active }
            .sortedWith(compareBy<com.danyfy.host.android.SavedAccount> { !it.known }.thenByDescending { it.usedAt })
        raw.map { acc ->
            val isActive = acc.profile == list.active
            val name = (if (isActive) ProfileCache.name else null)?.takeIf { it.isNotBlank() }
                ?: acc.name?.takeIf { it.isNotBlank() }
                ?: "Spotify account"
            val image = (if (isActive) ProfileCache.imageUrl else null) ?: acc.imageUrl
            TvAccountItem(
                profileId = acc.profile,
                name = name,
                imageUrl = image,
                active = isActive,
                removable = raw.size > 1 || isActive,
            )
        }
    }

    TvProfileSwitcherContent(
        accounts = accounts,
        onBack = onDone,
        onSelectAccount = { acc ->
            if (acc.active) onDone()
            else SessionActions.switchAccount(Graph.app, acc.profileId)
        },
        onRemoveAccount = { acc -> confirmRemove = acc },
        onAddAccount = {
            if (host.multiProfile) SessionActions.addAccount(Graph.app) else onPairPhone()
        },
        onPairPhone = onPairPhone,
    )

    confirmRemove?.let { acc ->
        TvConfirmDialog(
            title = stringResource(R.string.accounts_remove_title, acc.name),
            body = stringResource(R.string.accounts_remove_text),
            confirmLabel = stringResource(R.string.accounts_remove),
            destructive = true,
            onDismiss = { confirmRemove = null },
            onConfirm = {
                confirmRemove = null
                SessionActions.removeAccount(ctx, acc.profileId)
            },
        )
    }
}

/** Stateless "Who's listening?" Profile Switcher (live + Roborazzi screenshots). */
@Composable
internal fun TvProfileSwitcherContent(
    accounts: List<TvAccountItem>,
    onBack: () -> Unit,
    onSelectAccount: (TvAccountItem) -> Unit,
    onRemoveAccount: (TvAccountItem) -> Unit,
    onAddAccount: () -> Unit,
    onPairPhone: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    var focusedProfileId by remember(accounts) { mutableStateOf(accounts.firstOrNull()?.profileId) }
    LaunchedEffect(Unit) { runCatching { delay(80); firstFocus.requestFocus() } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = TvSpace.start, vertical = 28.dp),
    ) {
        // Top-left: DanyFy mark + Back action.
        Row(
            modifier = Modifier.align(Alignment.TopStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TvTopCircleIconCompat(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.accessibility_navigate_back),
                onClick = onBack,
            )
            Image(
                painter = painterResource(R.drawable.ic_launcher_foreground),
                contentDescription = stringResource(R.string.brand_name),
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f)),
            )
        }

        // Top-right: Pair with phone pill (matches Photo 5's top-right pill button).
        TvOutlinedPillButton(
            label = stringResource(R.string.tv_profiles_pair),
            modifier = Modifier.align(Alignment.TopEnd),
            onClick = onPairPhone,
        )

        // Center: "Who's listening?" + circular avatar cards + bottom "Add account" pill.
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.tv_profiles_title),
                style = TvType.displayMedium.copy(fontWeight = FontWeight.ExtraBold),
                color = Color.White,
            )
            Spacer(Modifier.height(34.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(42.dp),
                verticalAlignment = Alignment.Top,
            ) {
                accounts.take(5).forEachIndexed { i, acc ->
                    val isSelectedColumn = focusedProfileId == acc.profileId
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(156.dp),
                    ) {
                        var avatarFocused by remember { mutableStateOf(false) }
                        val f by animateFloatAsState(if (avatarFocused) 1f else 0f, tween(150), label = "profAv")
                        Box(
                            modifier = Modifier
                                .size(134.dp)
                                .then(if (i == 0) Modifier.focusRequester(firstFocus) else Modifier)
                                .graphicsLayer { val s = 1f + 0.08f * f; scaleX = s; scaleY = s }
                                .drawBehind {
                                    if (f > 0f) {
                                        drawCircle(
                                            color = Color.White.copy(alpha = 0.16f * f),
                                            radius = size.minDimension / 2 + 12.dp.toPx(),
                                        )
                                    }
                                }
                                .clip(CircleShape)
                                .border(
                                    width = if (avatarFocused) 3.5.dp else if (acc.active) 2.dp else 1.dp,
                                    color = if (avatarFocused) Color.White else if (acc.active) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.16f),
                                    shape = CircleShape,
                                )
                                .onFocusChanged {
                                    avatarFocused = it.isFocused
                                    if (it.isFocused) focusedProfileId = acc.profileId
                                }
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                                    onSelectAccount(acc)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            ProfileAvatar(url = acc.imageUrl, name = acc.name, size = 130.dp)
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = acc.name,
                            style = TvType.titleLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                            color = if (avatarFocused || acc.active) Color.White else Color.White.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(10.dp))
                        if (acc.removable && isSelectedColumn) {
                            TvOutlinedPillButton(
                                label = stringResource(R.string.tv_profiles_remove),
                                compact = true,
                                onClick = { onRemoveAccount(acc) },
                            )
                        } else {
                            Spacer(Modifier.height(34.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(26.dp))
            TvOutlinedPillButton(
                label = stringResource(R.string.tv_profiles_add),
                onClick = onAddAccount,
            )
        }
    }
}

/**
 * Fullscreen TV Sign-in & QR Pairing screen matching Photo 6 in Immersive Mode:
 * - Option 1 (left): Live `PassServer` QR code + mobile scanning instructions + "Log in" pill for WebView login.
 * - Option 2 (right): Step 1 local pairing link badge + Step 2 6-character boxed pairing code.
 */
@Composable
fun TvSignInScreen(
    onWebLogin: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var inviteText by remember { mutableStateOf<String?>(null) }
    var hostLabel by remember { mutableStateOf("danyfy://pass") }
    var pairingCode by remember { mutableStateOf("DNYF26") }
    var receivedFrom by remember { mutableStateOf<String?>(null) }
    var offline by remember { mutableStateOf(false) }
    val activeServer = remember { mutableStateOf<PassServer?>(null) }
    val updaterState by AppUpdater.state.collectAsState()
    val updateCheck = rememberUpdateCheckState(ctx)
    var availableUpdate by remember { mutableStateOf(UpdateChecker.known(ctx)) }

    // Silently check for updates even before signing in so TV users can always update in-app.
    LaunchedEffect(Unit) {
        UpdateChecker.check(ctx)?.let { availableUpdate = it }
    }

    LaunchedEffect(Unit) {
        val name = Build.MODEL.orEmpty().ifBlank { "Android TV" }
        val server = withContext(Dispatchers.IO) {
            runCatching {
                PassServer(
                    deviceName = name,
                    onPayload = { PassAndroid.apply(ctx.applicationContext, it) },
                    onDone = { payload ->
                        if (payload != null) {
                            val from = payload.from.ifBlank { "Phone" }
                            Handler(Looper.getMainLooper()).post {
                                receivedFrom = from
                                PassAndroid.activateReceived(ctx.applicationContext, from)
                                if (onBack != null) {
                                    Handler(Looper.getMainLooper()).postDelayed({ onBack() }, 900L)
                                }
                            }
                        }
                    },
                ).start()
            }.getOrNull()
        }
        if (server == null) {
            offline = true
        } else {
            activeServer.value = server
            inviteText = server.invite.toText()
            hostLabel = "http://${server.invite.host}:${server.invite.port}"
            pairingCode = server.invite.verificationCode()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            val srv = activeServer.value
            activeServer.value = null
            if (srv != null) Thread { runCatching { srv.stop() } }.start()
        }
    }

    val previewActive = Tv.preview && !Tv.isRealTv(ctx)
    val updateLabel = when {
        updateCheck.checking -> stringResource(R.string.tv_update_checking)
        updaterState is AppUpdater.State.Downloading -> {
            val pct = ((updaterState as AppUpdater.State.Downloading).progress * 100f).toInt().coerceIn(0, 100)
            stringResource(R.string.tv_update_downloading_pct, pct)
        }
        updaterState is AppUpdater.State.ReadyToInstall -> stringResource(R.string.tv_update_install_now)
        availableUpdate != null -> stringResource(R.string.tv_update_available_pill, availableUpdate!!.version)
        else -> stringResource(R.string.tv_update_check_btn)
    }

    Box(Modifier.fillMaxSize()) {
        TvImmersiveBackdrop(coverUrl = "", seed = "SignIn")
        TvSignInContent(
            qrPayload = inviteText,
            linkDisplay = hostLabel,
            codeChars = pairingCode,
            offline = offline,
            receivedFrom = receivedFrom,
            onWebLogin = onWebLogin,
            onBack = onBack,
            onExitPreview = if (previewActive && onBack == null) ({ Tv.setPreview(ctx, false) }) else null,
            updateLabel = updateLabel,
            updateHighlighted = availableUpdate != null || updaterState != AppUpdater.State.Idle,
            onCheckUpdate = {
                when {
                    updaterState is AppUpdater.State.ReadyToInstall -> AppUpdater.launchPendingInstall(ctx)
                    availableUpdate != null -> com.music.spotui.showUpdateRelease(availableUpdate!!)
                    else -> scope.launch {
                        updateCheck.run()
                        val latest = UpdateChecker.known(ctx)
                        if (latest != null) {
                            availableUpdate = latest
                        } else if (!updateCheck.message.isNullOrBlank()) {
                            android.widget.Toast.makeText(ctx, updateCheck.message, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
        )
        // Standalone Sign-in screen (before TvApp starts): host the TV Update Dialog here too.
        if (onBack == null) {
            TvUpdateHost(autoPrompt = false)
        }
    }
}

/** Deterministic 6-character alphanumeric verification code derived from a live [PassInvite]. */
internal fun pairingVerificationCode(invite: PassInvite): String = invite.verificationCode()

/** Stateless TV Sign-in screen (shared by live app & Roborazzi screenshots). */
@Composable
internal fun TvSignInContent(
    qrPayload: String?,
    linkDisplay: String,
    codeChars: String,
    offline: Boolean = false,
    receivedFrom: String? = null,
    onWebLogin: () -> Unit,
    onBack: (() -> Unit)? = null,
    onExitPreview: (() -> Unit)? = null,
    updateLabel: String? = null,
    updateHighlighted: Boolean = false,
    onCheckUpdate: (() -> Unit)? = null,
) {
    val loginFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { delay(100); loginFocus.requestFocus() } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 64.dp, vertical = 38.dp),
    ) {
        // Header row: "Sign in to DanyFy" + optional Update / Exit preview pills.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (onBack != null) {
                    TvTopCircleIconCompat(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.accessibility_navigate_back),
                        onClick = onBack,
                    )
                }
                Text(
                    text = stringResource(R.string.tv_signin_title),
                    style = TvType.displayMedium.copy(fontWeight = FontWeight.ExtraBold),
                    color = Color.White,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!updateLabel.isNullOrBlank() && onCheckUpdate != null) {
                    TvOutlinedPillButton(
                        label = updateLabel,
                        compact = true,
                        accent = updateHighlighted,
                        onClick = onCheckUpdate,
                    )
                }
                if (onExitPreview != null) {
                    TvOutlinedPillButton(label = stringResource(R.string.tv_exit_preview), onClick = onExitPreview)
                }
            }
        }

        Spacer(Modifier.height(34.dp))

        // Two-column split separated by a vertical hairline divider (exact Photo 6 layout).
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Option 1: Scan this QR code + Log in button.
            Column(
                modifier = Modifier.weight(1f).padding(end = 36.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.tv_signin_option1), style = TvType.bodyLarge, color = TvSubtle)
                    Text(stringResource(R.string.tv_signin_scan_qr), style = TvType.headlineSmall.copy(fontSize = 24.sp), color = Color.White)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    when {
                        receivedFrom != null -> {
                            Box(
                                Modifier
                                    .size(196.dp)
                                    .tvGlass(RoundedCornerShape(16.dp), strong = true)
                                    .padding(18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    stringResource(R.string.pass_received, receivedFrom),
                                    style = TvType.titleMedium,
                                    color = TvEqGreen,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        qrPayload != null -> {
                            Box(
                                Modifier
                                    .size(196.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White)
                                    .padding(10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                PassQr(qrPayload, Modifier.fillMaxSize())
                            }
                        }
                        else -> {
                            Box(
                                Modifier
                                    .size(196.dp)
                                    .tvGlass(RoundedCornerShape(16.dp), strong = true)
                                    .padding(18.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(if (offline) R.string.pass_no_network else R.string.extensions_loading),
                                    style = TvType.bodySmall,
                                    color = if (offline) Color(0xFFFF8A80) else TvSubtle,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.tv_signin_scan_hint),
                        style = TvType.bodyLarge.copy(color = Color.White.copy(alpha = 0.85f), lineHeight = 23.sp),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(stringResource(R.string.tv_signin_already_have), style = TvType.bodyMedium, color = TvSubtle)
                    TvOutlinedPillButton(
                        label = stringResource(R.string.tv_signin_login_btn),
                        modifier = Modifier.focusRequester(loginFocus),
                        onClick = onWebLogin,
                    )
                }
            }

            // Crisp vertical hairline divider (Photo 6).
            Box(
                Modifier
                    .width(1.dp)
                    .fillMaxHeight(0.76f)
                    .background(Color.White.copy(alpha = 0.18f)),
            )

            // Option 2: Use your phone on Wi-Fi + link box + 6 character code boxes.
            Column(
                modifier = Modifier.weight(1f).padding(start = 44.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.tv_signin_option2), style = TvType.bodyLarge, color = TvSubtle)
                    Text(stringResource(R.string.tv_signin_browser), style = TvType.headlineSmall.copy(fontSize = 24.sp), color = Color.White)
                }

                // Step 1: Local pairing address pill.
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("1", style = TvType.titleMedium, color = TvSubtle, modifier = Modifier.padding(top = 2.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.tv_signin_step1), style = TvType.bodyMedium, color = Color.White.copy(alpha = 0.88f))
                        Box(
                            Modifier
                                .tvGlass(RoundedCornerShape(8.dp), strong = true)
                                .padding(horizontal = 22.dp, vertical = 14.dp),
                        ) {
                            Text(
                                text = linkDisplay.ifBlank { "danyfy://pass" },
                                style = TvType.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                }

                // Step 2: 6 individual dark-glass character boxes (exact Photo 6 code tiles!).
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("2", style = TvType.titleMedium, color = TvSubtle, modifier = Modifier.padding(top = 2.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.tv_signin_step2), style = TvType.bodyMedium, color = Color.White.copy(alpha = 0.88f))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            val padded = codeChars.uppercase().padEnd(6, '•').take(6)
                            padded.forEach { ch ->
                                Box(
                                    modifier = Modifier
                                        .size(width = 44.dp, height = 50.dp)
                                        .tvGlass(RoundedCornerShape(8.dp), strong = true),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = ch.toString(),
                                        style = TvType.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        color = Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Outlined white pill button matching Photos 4, 5, and 6 — turns solid white on focus. */
@Composable
internal fun TvOutlinedPillButton(
    label: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    destructive: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "outPill")
    val shape = RoundedCornerShape(50)
    val baseBg = if (accent) TvEqGreen.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f)
    val focusBg = when {
        destructive -> Color(0xFFFF453A)
        accent -> TvEqGreen
        else -> Color.White
    }
    val fg = when {
        focused && destructive -> Color.White
        focused -> Color(0xFF0E0F13)
        destructive -> Color(0xFFFF6961)
        accent -> TvEqGreen
        else -> Color.White
    }
    Box(
        modifier = modifier
            .graphicsLayer { val s = 1f + 0.06f * f.value; scaleX = s; scaleY = s }
            .clip(shape)
            .drawBehind { drawRect(lerp(baseBg, focusBg, f.value)) }
            .border(
                width = if (focused) 2.dp else 1.25.dp,
                color = when {
                    focused -> Color.White
                    destructive -> Color(0xFFFF453A).copy(alpha = 0.65f)
                    accent -> TvEqGreen.copy(alpha = 0.72f)
                    else -> Color.White.copy(alpha = 0.55f)
                },
                shape = shape,
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(
                horizontal = if (compact) 18.dp else 26.dp,
                vertical = if (compact) 7.dp else 11.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = if (compact) 13.sp else 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun TvTopCircleIconCompat(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    TvIconButton(icon = icon, label = contentDescription, size = 40.dp, onClick = onClick)
}

@Composable
private fun TvConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { delay(80); cancelFocus.requestFocus() } }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 480.dp)
                .clip(RoundedCornerShape(20.dp))
                .tvGlass(RoundedCornerShape(20.dp), strong = true)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, style = TvType.headlineSmall, color = Color.White)
            Text(body, style = TvType.bodyMedium, color = TvSubtle)
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                TvOutlinedPillButton(
                    label = stringResource(android.R.string.cancel),
                    compact = true,
                    modifier = Modifier.focusRequester(cancelFocus),
                    onClick = onDismiss,
                )
                TvOutlinedPillButton(
                    label = confirmLabel,
                    compact = true,
                    destructive = destructive,
                    onClick = onConfirm,
                )
            }
        }
    }
}
