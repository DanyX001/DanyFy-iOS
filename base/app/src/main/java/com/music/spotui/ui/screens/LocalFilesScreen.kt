package com.music.spotui.ui.screens

import com.music.spotui.ui.theme.headerTint
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppAccent

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.navigationBarsPadding
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavController
import com.danyfy.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.local.LocalFolder
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.theme.AppBackground

private const val CLASSIC_LOCAL_VIEW_ALL = "\u0000all"

/**
 * "Local Files": opens on the device's audio folders with an "All songs" button at the top, then
 * drills into either all tracks or one folder's tracks, played by [LocalPlayer].
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun LocalFilesScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var granted by remember { mutableStateOf(LocalMusic.hasPermission(context)) }
    var askedOnce by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf<List<LocalTrack>?>(null) }
    var find by remember { mutableStateOf("") }
    var selectedView by rememberSaveable { mutableStateOf<String?>(null) }
    var resumedOnce by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok; askedOnce = true
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val nowGranted = LocalMusic.hasPermission(context)
        granted = nowGranted
        if (resumedOnce && nowGranted) {
            scope.launch { tracks = LocalMusic.tracks(context, refresh = true) }
        }
        resumedOnce = true
    }
    LaunchedEffect(granted) { if (granted) tracks = LocalMusic.tracks(context, refresh = true) }

    val rootFolderLabel = stringResource(R.string.local_files_root_folder)
    val folders = remember(tracks, rootFolderLabel) { LocalMusic.folderGroups(tracks.orEmpty(), rootFolderLabel) }
    val activeFolder: LocalFolder? = remember(folders, selectedView) {
        val key = selectedView
        if (key != null && key != CLASSIC_LOCAL_VIEW_ALL) folders.firstOrNull { it.path == key } else null
    }
    LaunchedEffect(tracks, selectedView, activeFolder) {
        if (tracks != null && selectedView != null && selectedView != CLASSIC_LOCAL_VIEW_ALL && activeFolder == null) {
            selectedView = null
            find = ""
        }
    }

    val foldersListState = rememberLazyListState()
    val tracksListState = rememberLazyListState()
    LaunchedEffect(selectedView) {
        if (selectedView != null) tracksListState.scrollToItem(0)
    }

    val goBackToFolders: () -> Unit = {
        find = ""
        selectedView = null
    }
    BackHandler(enabled = selectedView != null, onBack = goBackToFolders)

    val np by SongPlayer.nowPlaying
    val playingLocal = LocalPlayer.active.value
    val activeLocalId = if (playingLocal) np.uri.removePrefix("local:").toLongOrNull() else null
    var adding by remember { mutableStateOf<LocalTrack?>(null) }
    adding?.let { t -> AddLocalToPlaylistSheet(t, onDismiss = { adding = null }) }
    var choosingFolders by remember { mutableStateOf(false) }
    if (choosingFolders) LocalFoldersSheet(
        onChanged = { scope.launch { tracks = LocalMusic.tracks(context) } },
        onDismiss = { choosingFolders = false },
    )

    val localTitle = stringResource(R.string.local_files_title)
    val allTitle = stringResource(R.string.local_files_all_button)
    val isFoldersHome = selectedView == null
    val isAllView = selectedView == CLASSIC_LOCAL_VIEW_ALL

    Box(Modifier.fillMaxSize().background(AppBackground)) {
        when {
            !granted -> EmptyState(
                title = stringResource(R.string.local_files_empty_section_title),
                subtitle = stringResource(R.string.local_files_empty_section_subtitle),
                button = stringResource(if (askedOnce) R.string.local_files_empty_section_button_go_to_settings else R.string.local_files_empty_section_dialog_permission_rationale_accept),
            ) {
                if (askedOnce) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                else launcher.launch(LocalMusic.permission)
            }
            tracks == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(color = AppAccent)
            }
            tracks?.isEmpty() == true -> EmptyState(
                title = stringResource(R.string.local_files_empty_section_no_files_title),
                subtitle = stringResource(R.string.local_files_none_subtitle),
                button = stringResource(R.string.local_folders_manage),
            ) { choosingFolders = true }
            isFoldersHome -> {
                val totalCount = tracks?.size ?: 0
                LazyColumn(state = foldersListState, modifier = Modifier.fillMaxSize()) {
                    item(key = "folders-header-block") {
                        Column(
                            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(headerTint(Color(0xFF2E5C46), 0f), AppBackground)))
                                .statusBarsPadding().padding(horizontal = 16.dp),
                        ) {
                            Spacer(Modifier.height(56.dp))
                            Text(localTitle, color = AppText, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                            val summary = if (folders.isNotEmpty()) {
                                "${pluralStringResource(R.plurals.local_folders_count, folders.size, folders.size)} · " +
                                    pluralStringResource(R.plurals.local_files_count, totalCount, totalCount)
                            } else {
                                pluralStringResource(R.plurals.local_files_count, totalCount, totalCount)
                            }
                            Text(summary, color = AppMuted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.OutlinedButton(
                                    onClick = { choosingFolders = true },
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7F7F7F)),
                                ) { Text(stringResource(R.string.local_folders_manage), color = AppText, fontSize = 13.sp) }
                            }
                        }
                    }
                    item(key = "all-songs-button") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(AppAccent.copy(alpha = 0.16f))
                                .pressable(0.97f) { find = ""; selectedView = CLASSIC_LOCAL_VIEW_ALL }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(AppAccent),
                            ) {
                                Icon(Icons.Rounded.LibraryMusic, contentDescription = null, tint = Color.Black, modifier = Modifier.size(22.dp))
                            }
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(allTitle, color = AppText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(pluralStringResource(R.plurals.local_files_count, totalCount, totalCount), color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = AppAccent, modifier = Modifier.size(22.dp))
                        }
                    }
                    item(key = "folders-section-label") {
                        Text(
                            stringResource(R.string.local_folders_title),
                            color = AppText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
                        )
                    }
                    items(folders, key = { "folder:${it.path}" }) { folder ->
                        val countLabel = pluralStringResource(R.plurals.local_files_count, folder.count, folder.count)
                        val folderSubtitle = if (folder.relativePath.isNotBlank()) "$countLabel · ${folder.relativePath}" else countLabel
                        val playingFolder = activeLocalId != null && folder.tracks.any { it.id == activeLocalId }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .pressable(0.97f) { find = ""; selectedView = folder.path }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (playingFolder) AppAccent.copy(alpha = 0.18f) else tone(0xFF282828)),
                            ) {
                                Icon(
                                    Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = if (playingFolder) AppAccent else AppMuted,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(
                                    folder.name,
                                    color = if (playingFolder) AppAccent else AppText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(folderSubtitle, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = AppMuted, modifier = Modifier.size(22.dp))
                        }
                    }
                    item { Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace())) }
                }
            }
            else -> {
                val currentTracks = if (isAllView) tracks.orEmpty() else activeFolder?.tracks.orEmpty()
                val headerTitle = if (isAllView) allTitle else activeFolder?.name ?: localTitle
                val countText = pluralStringResource(R.plurals.local_files_count, currentTracks.size, currentTracks.size)
                val relPath = activeFolder?.relativePath.orEmpty()
                val headerSubtitle = if (!isAllView && relPath.isNotBlank()) {
                    "$countText · $relPath"
                } else {
                    countText
                }
                val playbackContext = if (isAllView) localTitle else activeFolder?.name ?: localTitle
                val playbackUri = if (isAllView) LocalMusic.CONTEXT_URI_ALL else LocalMusic.folderContextUri(activeFolder?.path.orEmpty())
                val playingThisList = playingLocal && LocalPlayer.contextUri == playbackUri
                LazyColumn(state = tracksListState, modifier = Modifier.fillMaxSize()) {
                    item(key = "tracks-header") {
                        Column(
                            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(headerTint(Color(0xFF2E5C46), 0f), AppBackground)))
                                .statusBarsPadding().padding(horizontal = 16.dp),
                        ) {
                            Spacer(Modifier.height(56.dp))
                            Image(
                                painterResource(if (isAllView) R.drawable.local_files_cover else R.drawable.folder_cover),
                                null,
                                modifier = Modifier.align(Alignment.CenterHorizontally).size(180.dp).clip(RoundedCornerShape(8.dp)),
                            )
                            Text(headerTitle, color = AppText, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 20.dp))
                            Text(headerSubtitle, color = AppMuted, fontSize = 14.sp,
                                modifier = Modifier.padding(top = 4.dp))
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isAllView) {
                                    androidx.compose.material3.OutlinedButton(
                                        onClick = { choosingFolders = true },
                                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7F7F7F)),
                                    ) { Text(stringResource(R.string.local_folders_manage), color = AppText, fontSize = 13.sp) }
                                }
                                Spacer(Modifier.weight(1f))
                                Icon(painterResource(R.drawable.ic_player_shuffle), stringResource(R.string.play_mode_item_shuffle_title), tint = AppText,
                                    modifier = Modifier.size(28.dp).pressable {
                                        if (currentTracks.isNotEmpty()) {
                                            LocalPlayer.play(currentTracks, currentTracks.indices.random(), shuffle = true, context = playbackContext, contextUri = playbackUri)
                                        }
                                    })
                                Spacer(Modifier.width(20.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.size(56.dp)
                                        .pressable(0.92f) {
                                            when {
                                                playingThisList && SongPlayer.isPlaying() -> SongPlayer.pause()
                                                playingThisList -> SongPlayer.play()
                                                else -> LocalPlayer.play(currentTracks, 0, context = playbackContext, contextUri = playbackUri)
                                            }
                                        }
                                        .clip(CircleShape).background(AppAccent),
                                ) {
                                    com.music.spotui.ui.components.PlayPauseIcon(playingThisList && SongPlayer.isPlaying(),
                                        stringResource(R.string.content_description_play_button), tint = Color.Black, modifier = Modifier.size(26.dp))
                                }
                            }
                        }
                    }
                    item(key = "find") {
                        com.music.spotui.ui.components.FindInListField(
                            find,
                            { find = it },
                            if (isAllView) stringResource(R.string.local_files_find_hint)
                            else stringResource(R.string.local_files_find_in_folder, activeFolder?.name.orEmpty()),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    val shown = currentTracks.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
                    if (shown.isEmpty() && find.isNotBlank()) item(key = "find-empty") {
                        com.music.spotui.ui.components.FindInListEmpty(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
                    }
                    itemsIndexed(shown, key = { _, t -> "track:${t.id}" }) { _, t ->
                        val current = playingLocal && np.uri == "local:${t.id}"
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            // The whole active view plays from this song, even when the list is filtered.
                            modifier = Modifier.fillMaxWidth().pressable(0.97f) {
                                LocalPlayer.play(currentTracks, currentTracks.indexOf(t).coerceAtLeast(0), context = playbackContext, contextUri = playbackUri)
                            }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            GlideImage(
                                model = t.artUri, contentDescription = null, contentScale = ContentScale.Crop,
                                loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.local_files_cover),
                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)),
                            )
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(t.title, color = if (current) AppAccent else AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (t.artist.isNotBlank()) Text(t.artist, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.context_menu_add_to_playlist), tint = AppText,
                                modifier = Modifier.size(24.dp).pressable(0.92f) { adding = t })
                        }
                    }
                    item { Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace())) }
                }
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.statusBarsPadding().padding(12.dp).size(40.dp).clip(CircleShape)
                .background(AppBackground.copy(alpha = 0.4f)).pressable {
                    if (isFoldersHome) navController.navigateUp() else goBackToFolders()
                },
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }
    }
}

@Composable
private fun EmptyState(title: String, subtitle: String, button: String?, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
    ) {
        Image(painterResource(R.drawable.local_files_cover), null, modifier = Modifier.size(120.dp).clip(RoundedCornerShape(6.dp)))
        Text(title, color = AppText, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 24.dp))
        Text(subtitle, color = AppMuted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        if (button != null) Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(top = 24.dp).height(48.dp).pressable(0.96f, onClick = onClick)
                .clip(RoundedCornerShape(50)).background(AppText).padding(horizontal = 28.dp),
        ) {
            Text(button, color = com.music.spotui.ui.theme.AppBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
    }
}


/** The phone's music folders, each shown in Local Files or left out (WhatsApp audio…). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun LocalFoldersSheet(onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var folders by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var version by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { folders = LocalMusic.folders(context) }
    com.music.spotui.ui.components.LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.local_folders_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 20.dp))
            Text(stringResource(R.string.local_folders_detail), color = AppMuted, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            LazyColumn {
                items(folders.size) { i ->
                    val (folder, count) = folders[i]
                    @Suppress("UNUSED_EXPRESSION") version
                    val shown = !com.music.spotui.data.local.LocalFolders.isExcluded(context, folder)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            val name = folder.trimEnd('/').substringAfterLast('/').ifBlank { folder.ifBlank { "/" } }
                            Text(name, color = AppText, fontSize = 15.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("$folder · ${pluralStringResource(R.plurals.local_files_count, count, count)}", color = Color(0xFF9A9A9A),
                                fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        androidx.compose.material3.Switch(
                            checked = shown,
                            onCheckedChange = {
                                com.music.spotui.data.local.LocalFolders.set(context, folder, it)
                                version++
                                onChanged()
                            },
                            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = AppAccent),
                        )
                    }
                }
            }
        }
    }
}
