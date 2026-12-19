/*
 * The shell, Home shelves and list page follow Apple Music TV
 * (https://github.com/JObersi10/apple-music-tv), GPL-3.0, android/app/src/main/java/com/applemusicktv/ui/
 * AppShell.kt, screens/HomeScreen.kt and screens/PlaylistDetailScreen.kt at 7e5c594.
 * Modified for DanyFy, 2026-12.
 *
 * Changes: Spotify TV-inspired layout in DanyFy's Immersive Mode — global artwork-tinted ambient
 * backdrop, horizontal frosted-glass top bar with live Now Playing pill + equalizer, Home with
 * 4x2 quick-access grid + shelves, Search with pill bar + 4-column tilted-art
 * Browse All grid, Library with filter pills + dense artwork grid, Settings & Account split view,
 * "Who's listening?" Profile Switcher, and QR + Code TV Sign-in.
 */
// Parts adapted from Android's Jetcaster sample (https://github.com/android/compose-samples), Copyright 2024 The Android Open Source Project, Apache License 2.0.
// Parts adapted from Android's JetStream sample (https://github.com/android/tv-samples), Copyright 2023 Google LLC, Apache License 2.0.
package com.music.spotui.ui.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.danyfy.api.Category
import com.danyfy.engine.R
import com.danyfy.host.android.DanyFyRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Features
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.entity.homeShortcuts
import com.music.spotui.data.entity.withoutDj
import com.music.spotui.di.Graph
import com.music.spotui.di.SessionActions
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.viewmodel.HomeViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Android TV mode state and phone TV preview simulator.
 */
object Tv {
    private const val PREF_FILE = "settings_prefs"
    internal const val PREF_PREVIEW = "tv_preview_mode"

    /** Live Compose state for simulating Android TV mode on a phone. */
    var preview by mutableStateOf(false)
        private set

    @Volatile private var initialized = false

    /** Loads the persisted phone TV preview flag once at startup. */
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val saved = runCatching {
            context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .getBoolean(PREF_PREVIEW, false)
        }.getOrDefault(false)
        preview = saved && !isRealTv(context)
    }

    /** True only on genuine Android TV / Leanback hardware (ignores phone TV preview). */
    fun isRealTv(context: Context): Boolean =
        (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    /** True when the user is simulating TV mode on a phone or tablet. */
    fun isPreview(context: Context): Boolean {
        if (isRealTv(context)) return false
        if (!initialized) init(context)
        return preview
    }

    /** A TV (leanback) device, or a phone/tablet currently simulating TV mode. */
    fun isTv(context: Context): Boolean = isRealTv(context) || isPreview(context)

    /** Turns TV mode preview on or off on a phone/tablet, immediately pausing haptics when enabled. */
    fun setPreview(context: Context, enabled: Boolean) {
        if (isRealTv(context)) return
        initialized = true
        preview = enabled
        runCatching {
            context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_PREVIEW, enabled).apply()
        }
        if (enabled) {
            runCatching {
                com.music.spotui.di.BeatHapticsEngine.configure(enabled = false)
                com.music.spotui.di.BeatHapticsEngine.clearPending(0L)
            }
        }
    }

    internal fun resetForTest() {
        initialized = false
        preview = false
    }
}

@Composable
fun TvApp() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { ProfileCache.ensure(ctx) }
    val accountList by DanyFyRuntime.host.accounts.list.collectAsState()
    val previewActive = Tv.preview && !Tv.isRealTv(ctx)

    val profileName = ProfileCache.name?.takeIf { it.isNotBlank() } ?: accountList.current?.name
    val profileImage = ProfileCache.imageUrl ?: accountList.current?.imageUrl

    var tab by remember { mutableStateOf(TvTab.Home) }
    var from by remember { mutableStateOf(TvTab.Home) }
    val pages = remember { mutableStateListOf<TvPage>() }

    fun select(t: TvTab) {
        if ((t == TvTab.NowPlaying || t == TvTab.Profiles || t == TvTab.SignIn) &&
            tab != TvTab.NowPlaying && tab != TvTab.Profiles && tab != TvTab.SignIn
        ) {
            from = tab
        }
        pages.clear()
        tab = t
    }
    val open: (TvPage) -> Unit = { pages += it }
    val played: () -> Unit = { select(TvTab.NowPlaying) }

    BackHandler(enabled = pages.isNotEmpty()) { pages.removeAt(pages.lastIndex) }
    BackHandler(enabled = pages.isEmpty() && (tab == TvTab.NowPlaying || tab == TvTab.Profiles || tab == TvTab.SignIn)) { tab = from }
    BackHandler(enabled = pages.isEmpty() && tab == TvTab.Extensions) { tab = TvTab.Settings }
    BackHandler(enabled = pages.isEmpty() && (tab == TvTab.Library || tab == TvTab.Search || tab == TvTab.Settings)) {
        tab = TvTab.Home
    }

    // Fullscreen chrome-less tabs (Photos 5 & 6).
    Box(Modifier.fillMaxSize()) {
        when {
            tab == TvTab.Profiles && pages.isEmpty() -> {
                TvLiveBackdrop(seed = profileName ?: "Profiles")
                TvProfileSwitcherScreen(
                    onDone = { tab = from },
                    onPairPhone = { select(TvTab.SignIn) },
                )
            }
            tab == TvTab.SignIn && pages.isEmpty() -> {
                TvSignInScreen(
                    onWebLogin = { SessionActions.addAccount(Graph.app) },
                    onBack = { tab = from },
                )
            }
            else -> {
                TvLiveFrame(
                    tab = tab,
                    onSelect = ::select,
                    profileName = profileName,
                    profileImage = profileImage,
                    fullBleed = tab == TvTab.NowPlaying,
                ) {
                    when {
                        tab == TvTab.NowPlaying -> TvNowPlaying(onArtist = { id, name -> tab = from; pages.clear(); pages += TvPage.Artist(id, name) })
                        pages.isNotEmpty() -> when (val p = pages.last()) {
                            is TvPage.Songs -> TvSongs(p.entry, played)
                            is TvPage.Artist -> TvArtist(p, open, played)
                            is TvPage.Show -> TvShow(p, played)
                            is TvPage.Category -> TvCategory(p, open)
                        }
                        tab == TvTab.Home -> TvHome(
                            onOpen = open,
                        )
                        tab == TvTab.Library -> TvLibrary(open)
                        tab == TvTab.Extensions -> TvExtensions()
                        tab == TvTab.Settings -> TvSettingsScreen(
                            onOpenExtensions = { select(TvTab.Extensions) },
                            onOpenProfiles = { select(TvTab.Profiles) },
                            onOpenSignIn = { select(TvTab.SignIn) },
                            onExitPreview = if (previewActive) ({ Tv.setPreview(ctx, false) }) else null,
                        )
                        else -> TvSearch(open, played)
                    }
                }
            }
        }
        // In-app TV updater host (auto-checks + D-pad download/install dialog).
        TvUpdateHost(autoPrompt = tab != TvTab.SignIn)
    }
}

/** Isolated backdrop reading live cover URL without recomposing Home/Library/Search pages. */
@Composable
private fun TvLiveBackdrop(seed: String) {
    val cover by Graph.currentSongState.coverUri
    TvImmersiveBackdrop(coverUrl = cover, seed = seed)
}

/** Isolated live TopBar reading live playback state without recomposing the page body below it. */
@Composable
private fun TvLiveTopBar(
    selected: TvTab,
    profileName: String?,
    profileImage: String?,
    onSelect: (TvTab) -> Unit,
    modifier: Modifier = Modifier,
    onExitPreview: (() -> Unit)? = null,
) {
    val title by Graph.currentSongState.title
    val artist by Graph.currentSongState.singer
    val cover by Graph.currentSongState.coverUri
    val playing by Graph.currentSongState.playingState
    val summary = remember(title, artist, cover, playing) {
        TvNowPlayingSummary(title = title, artist = artist, coverUrl = cover, playing = playing)
    }
    TvTopBar(
        selected = selected,
        nowPlaying = summary,
        profileName = profileName,
        profileImage = profileImage,
        onSelect = onSelect,
        modifier = modifier,
        onExitPreview = onExitPreview,
    )
}

/** Live shell wrapper that isolates playback state changes to backdrop & top bar alone. */
@Composable
private fun TvLiveFrame(
    tab: TvTab,
    onSelect: (TvTab) -> Unit,
    profileName: String? = null,
    profileImage: String? = null,
    fullBleed: Boolean = tab == TvTab.NowPlaying,
    page: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val previewActive = Tv.preview && !Tv.isRealTv(ctx)
    Box(Modifier.fillMaxSize()) {
        if (tab != TvTab.NowPlaying) {
            TvLiveBackdrop(seed = "DanyFy")
        } else {
            Box(Modifier.fillMaxSize().background(TvDeepBg))
        }
        Box(Modifier.fillMaxSize().padding(top = if (fullBleed) 0.dp else TvBarHeight)) {
            page()
        }
        TvLiveTopBar(
            selected = tab,
            profileName = profileName,
            profileImage = profileImage,
            onSelect = onSelect,
            modifier = Modifier.align(Alignment.TopCenter),
            onExitPreview = if (previewActive) ({ Tv.setPreview(ctx, false) }) else null,
        )
    }
}

/**
 * Global Immersive TV Frame: renders the artwork-reactive [TvImmersiveBackdrop] behind every screen
 * and floats the frosted-glass horizontal [TvTopBar] across the top (also used by Roborazzi tests).
 */
@Composable
internal fun TvFrame(
    tab: TvTab,
    onSelect: (TvTab) -> Unit,
    nowPlaying: TvNowPlayingSummary = TvNowPlayingSummary(),
    profileName: String? = null,
    profileImage: String? = null,
    fullBleed: Boolean = tab == TvTab.NowPlaying,
    page: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val previewActive = Tv.preview && !Tv.isRealTv(ctx)
    Box(Modifier.fillMaxSize()) {
        if (tab != TvTab.NowPlaying) {
            TvImmersiveBackdrop(coverUrl = nowPlaying.coverUrl, seed = nowPlaying.title.ifBlank { "DanyFy" })
        } else {
            Box(Modifier.fillMaxSize().background(TvDeepBg))
        }
        // Full-bleed pages (Now Playing) draw right up behind the glass top bar.
        Box(Modifier.fillMaxSize().padding(top = if (fullBleed) 0.dp else TvBarHeight)) {
            page()
        }
        TvTopBar(
            selected = tab,
            nowPlaying = nowPlaying,
            profileName = profileName,
            profileImage = profileImage,
            onSelect = onSelect,
            modifier = Modifier.align(Alignment.TopCenter),
            onExitPreview = if (previewActive) ({ Tv.setPreview(ctx, false) }) else null,
        )
    }
}

/** Home: 4x2 Quick-Access Grid + Horizontal Shelves in Immersive Mode. */
@Composable
private fun TvHome(
    onOpen: (TvPage) -> Unit,
) {
    val vm: HomeViewModel = viewModel()
    val home by vm.home.collectAsState()
    val feed = (home as? Response.Success)?.data
    when {
        feed == null && home is Response.Loading -> Box(Modifier.fillMaxSize()) { TvShelfSkeleton(hero = false) }
        feed == null -> TvRetry { vm.retry() }
        else -> TvHomeShelves(
            greeting = feed.greeting,
            feedSections = feed.sections,
            onOpen = onOpen,
        )
    }
}

/**
 * Stateless Home layout in Immersive Mode:
 * 1. 4x2 Quick-Access Grid (8 compact frosted-glass horizontal tiles with Liked Songs first)
 * 2. Horizontal shelves ("Popular radio", "Jump back in", "Made for you", etc.)
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvHomeShelves(
    greeting: String,
    feedSections: List<HomeSection>,
    onOpen: (TvPage) -> Unit,
) {
    val likedName = stringResource(R.string.collection_liked_songs_title)
    val homeName = stringResource(R.string.navigationbar_musicappitems_home_title)
    val sections = remember(feedSections, likedName) {
        feedSections.withoutDj()
            .map { s -> s.copy(items = s.items.filter { it.page(likedName) != null }) }
            .filter { it.items.isNotEmpty() }
    }
    // Extract 8 quick-access tiles (Liked Songs first, then first untitled/lead section items).
    val leadSection = sections.firstOrNull()
    val leadUntitled = leadSection != null && leadSection.title.isBlank()
    val shortcuts = remember(sections, likedName) {
        val raw = if (leadUntitled) leadSection?.items else sections.flatMap { it.items }.distinctBy { it.name }.take(8)
        homeShortcuts(raw, feedEmpty = sections.isEmpty(), facet = "", likedName = likedName).orEmpty().take(8)
    }
    val shelfSections = remember(sections, leadUntitled) {
        if (leadUntitled) sections.drop(1) else sections
    }

    val firstFocus = remember { FocusRequester() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 480.dp
        val edgePad = if (compact) 24.dp else TvSpace.start
        val cardSize = if (compact) 142.dp else 166.dp

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = if (compact) 10.dp else 16.dp, bottom = 52.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 20.dp else 26.dp),
        ) {
            if (greeting.isNotBlank()) {
                item(key = "greeting", contentType = "greeting") {
                    Text(
                        text = greeting,
                        style = TvType.headlineLarge,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = edgePad),
                    )
                }
            }

            // 1. 4x2 Quick-Access Grid.
            if (shortcuts.isNotEmpty()) {
                item(key = "quick_grid", contentType = "quick_grid") {
                    val cols = 4
                    val rows = shortcuts.chunked(cols)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = edgePad),
                        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                    ) {
                        rows.forEachIndexed { rIdx, rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth().focusRestorer(),
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
                            ) {
                                rowItems.forEachIndexed { cIdx, item ->
                                    val page = item.page(likedName)
                                    val isLiked = item is HomeItem.Playlist && item.id == Api.HomeCache.LIKED_SONGS_ID
                                    TvQuickTile(
                                        title = item.name,
                                        coverUrl = item.imageUrl,
                                        isLiked = isLiked,
                                        modifier = Modifier.weight(1f).then(if (rIdx == 0 && cIdx == 0) Modifier.focusRequester(firstFocus) else Modifier),
                                        onClick = { page?.let(onOpen) },
                                    )
                                }
                                repeat(cols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }

            // 2. Horizontal shelves ("Popular radio", "Made for you", etc.).
            itemsIndexed(shelfSections, key = { i, s -> "$i:${s.title}" }, contentType = { _, _ -> "shelf" }) { sIdx, section ->
                Column(Modifier.fillMaxWidth()) {
                    val title = section.title.ifBlank { greeting.ifBlank { homeName } }
                    TvSectionTitle(title, Modifier.padding(start = edgePad))
                    LazyRow(
                        modifier = Modifier.focusRestorer(),
                        contentPadding = PaddingValues(horizontal = edgePad, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else TvSpace.item),
                    ) {
                        itemsIndexed(
                            section.items,
                            key = { j, it -> "$j:${it.name}:${it.imageUrl}" },
                            contentType = { _, it -> if (it is HomeItem.Artist) "artist" else "card" },
                        ) { cIdx, item ->
                            val page = item.page(likedName) ?: return@itemsIndexed
                            TvAlbumCard(
                                title = item.name,
                                subtitle = item.subtitleText(),
                                coverUrl = item.imageUrl,
                                size = cardSize,
                                round = item is HomeItem.Artist,
                                modifier = if (shortcuts.isEmpty() && sIdx == 0 && cIdx == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            ) { onOpen(page) }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(sections.isNotEmpty()) {
        if (shortcuts.isNotEmpty() || shelfSections.isNotEmpty()) {
            runCatching { delay(80); firstFocus.requestFocus() }
        }
    }
}

/** The page a Home card opens, or null for one the TV cannot open. */
private fun HomeItem.page(likedName: String): TvPage? = when (this) {
    is HomeItem.Album -> if (id.isBlank()) null else TvPage.Songs(LibraryEntry(id, name, artists.ifBlank { subtitle }, imageUrl, isPlaylist = false, uri = "spotify:album:$id"))
    is HomeItem.Playlist -> when {
        id == Api.HomeCache.LIKED_SONGS_ID -> TvPage.Songs(LibraryEntry("collection", likedName, "", imageUrl, isPlaylist = true, uri = LIKED))
        id.isNotBlank() -> TvPage.Songs(LibraryEntry(id, name, subtitle, imageUrl, isPlaylist = true, uri = "spotify:playlist:$id"))
        else -> null
    }
    is HomeItem.Artist -> if (id.isBlank()) null else TvPage.Artist(id, name)
    is HomeItem.Show -> if (id.isBlank() || isEpisode || !Features.PODCASTS) null else TvPage.Show(id, name)
}

private fun HomeItem.subtitleText(): String = when (this) {
    is HomeItem.Album -> artists.ifBlank { subtitle }
    is HomeItem.Playlist -> subtitle
    is HomeItem.Show -> subtitle
    is HomeItem.Artist -> ""
}

/** Filter chips for Your Library matching Photo 3. */
internal enum class TvLibraryFilter { All, Playlists, Artists, Albums }

/** Your Library: Filter pills ("All", "Playlists", "Artists", "Albums") + dense artwork grid (Photo 3). */
@Composable
private fun TvLibrary(onOpen: (TvPage) -> Unit) {
    val context = LocalContext.current
    var folder by remember { mutableStateOf<LibraryEntry?>(null) }
    var entries by remember { mutableStateOf<List<LibraryEntry>?>(null) }
    var filter by remember { mutableStateOf(TvLibraryFilter.All) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    BackHandler(enabled = folder != null) { folder = null }
    LaunchedEffect(folder, attempt) {
        failed = false
        val f = folder
        val flow = if (f == null) Graph.api.getLibraryRoot() else Graph.api.getLibraryFolder(f.folderUri)
        when (val r = flow.first { it !is Response.Loading }) {
            is Response.Success -> {
                val liked = LibraryEntry(
                    "collection",
                    context.getString(R.string.collection_liked_songs_title),
                    context.getString(R.string.assisted_curation_search_playlist),
                    Api.HomeCache.LIKED_COVER,
                    isPlaylist = true,
                    uri = LIKED,
                )
                entries = (if (f == null) listOf(liked) else emptyList()) + r.data.filter { it.folderUri.isNotEmpty() || it.opens() }.filterNot { it.uri == LIKED }
            }
            else -> failed = true
        }
    }
    val list = entries
    when {
        failed && list == null -> TvRetry { attempt++ }
        list == null -> TvShelfSkeleton()
        else -> TvLibraryContent(
            entries = list,
            selectedFilter = filter,
            onSelectFilter = { filter = it },
            onClick = { e -> if (e.folderUri.isNotEmpty()) folder = e else onOpen(e.page()) },
        )
    }
}

/** Stateless Your Library grid with filter chips (shared by live app & Roborazzi screenshots). */
@Composable
internal fun TvLibraryContent(
    entries: List<LibraryEntry>,
    selectedFilter: TvLibraryFilter,
    onSelectFilter: (TvLibraryFilter) -> Unit,
    onClick: (LibraryEntry) -> Unit,
) {
    val first = remember { FocusRequester() }
    val hasArtists = remember(entries) { entries.any { ":artist:" in it.uri } }
    val hasAlbums = remember(entries) { entries.any { ":album:" in it.uri } }
    val availableFilters = remember(hasArtists, hasAlbums) {
        buildList {
            add(TvLibraryFilter.All)
            add(TvLibraryFilter.Playlists)
            if (hasArtists) add(TvLibraryFilter.Artists)
            if (hasAlbums) add(TvLibraryFilter.Albums)
        }
    }
    val shown = remember(entries, selectedFilter) {
        when (selectedFilter) {
            TvLibraryFilter.All -> entries
            TvLibraryFilter.Playlists -> entries.filter { it.isPlaylist || it.uri == LIKED || it.folderUri.isNotEmpty() || ":playlist:" in it.uri }
            TvLibraryFilter.Artists -> entries.filter { ":artist:" in it.uri }
            TvLibraryFilter.Albums -> entries.filter { ":album:" in it.uri }
        }
    }

    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        // Filter chips row matching Photo 3 ("All", "Playlists", ...).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvSpace.start, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            availableFilters.forEach { f ->
                val labelRes = when (f) {
                    TvLibraryFilter.All -> R.string.tv_library_all
                    TvLibraryFilter.Playlists -> R.string.tv_library_playlists
                    TvLibraryFilter.Artists -> R.string.tv_library_artists
                    TvLibraryFilter.Albums -> R.string.tv_library_albums
                }
                TvFilterChip(label = stringResource(labelRes), selected = f == selectedFilter) {
                    onSelectFilter(f)
                }
            }
        }
        // Dense 6-7 column artwork grid (exact Photo 3 proportions).
        LazyVerticalGrid(
            columns = GridCells.Adaptive(122.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = TvSpace.start, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            itemsIndexed(
                shown,
                key = { i, it -> "$i:${it.uri.ifEmpty { it.folderUri.ifEmpty { it.spotifyId } }}" },
                contentType = { _, it -> if (":artist:" in it.uri) "artist" else "card" },
            ) { i, e ->
                val kindLabel = when {
                    e.uri == LIKED -> stringResource(R.string.assisted_curation_search_playlist)
                    ":artist:" in e.uri -> stringResource(R.string.artist_subtitle)
                    ":album:" in e.uri -> stringResource(R.string.album)
                    else -> stringResource(R.string.assisted_curation_search_playlist)
                }
                val meta = if (e.subtitle.isNotBlank() && !e.subtitle.equals(kindLabel, ignoreCase = true)) {
                    "$kindLabel • ${e.subtitle}"
                } else {
                    kindLabel
                }
                TvAlbumCard(
                    title = e.name,
                    subtitle = meta,
                    coverUrl = e.coverUri,
                    size = 122.dp,
                    round = ":artist:" in e.uri,
                    isLiked = e.uri == LIKED,
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                ) { onClick(e) }
            }
        }
    }
    LaunchedEffect(shown) { if (shown.isNotEmpty()) runCatching { delay(80); first.requestFocus() } }
}

/** One tile in TV Search's "Browse all" grid (Photo 2). */
internal data class TvBrowseCategory(
    val uri: String,
    val title: String,
    val color: Color,
    val imageUrl: String,
)

/**
 * Search: full-width pill search bar ("What do you want to play?") + colorful 4-column tilted-art
 * "Browse all" grid (Photo 2) when idle, switching cleanly to results when searching.
 */
@Composable
private fun TvSearch(onOpen: (TvPage) -> Unit, onPlayed: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<SearchResults?>(null) }
    var failed by remember { mutableStateOf(false) }

    val rawCategories by produceState<List<Category>>(emptyList()) {
        value = try {
            DanyFyRuntime.api.home.categories()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    val browseTiles = remember(rawCategories) {
        val live = rawCategories
            .filter { Features.PODCASTS || !it.title.contains("odcast", ignoreCase = true) }
            .map { c ->
                val color = runCatching { Color(android.graphics.Color.parseColor(c.color ?: "#3A3A4A")) }
                    .getOrDefault(Color(0xFF3A3A4A))
                TvBrowseCategory(c.uri, c.title, color, c.images.firstOrNull()?.url.orEmpty())
            }
        live.ifEmpty { defaultTvBrowseCategories() }
    }

    LaunchedEffect(asked) {
        if (asked.isBlank()) {
            found = null
            failed = false
            return@LaunchedEffect
        }
        failed = false
        when (val r = Graph.api.searchEverything(asked).first { it !is Response.Loading }) {
            is Response.Success -> found = r.data
            else -> failed = true
        }
    }

    TvSearchContent(
        query = query,
        onQueryChange = {
            query = it
            if (it.isBlank()) {
                asked = ""
                found = null
            }
        },
        onSubmit = { asked = query.trim() },
        asked = asked,
        found = found,
        failed = failed,
        categories = browseTiles,
        onCategoryClick = { cat -> onOpen(TvPage.Category(cat.uri, cat.title, cat.color)) },
        onOpen = onOpen,
        onSong = { s -> play(s, null, listOf(s)); onPlayed() },
        emptyText = context.getString(R.string.assisted_curation_search_empty_view_no_result_title, asked),
    )
}

internal fun defaultTvBrowseCategories(): List<TvBrowseCategory> = listOf(
    TvBrowseCategory("Music", "Music", Color(0xFFE8115B), ""),
    TvBrowseCategory("New Releases", "New Releases", Color(0xFFE85D04), ""),
    TvBrowseCategory("Pop", "Pop", Color(0xFF2D7D9A), ""),
    TvBrowseCategory("Hip-Hop", "Hip-Hop", Color(0xFF537AA1), ""),
    TvBrowseCategory("Rock", "Rock", Color(0xFF006450), ""),
    TvBrowseCategory("Latin", "Latin", Color(0xFF1E64C8), ""),
    TvBrowseCategory("Charts", "Charts", Color(0xFF8D67AB), ""),
    TvBrowseCategory("Dance/Electronic", "Dance/Electronic", Color(0xFF477D95), ""),
    TvBrowseCategory("Mood", "Mood", Color(0xFFD81B60), ""),
    TvBrowseCategory("Indie", "Indie", Color(0xFFBA5D07), ""),
    TvBrowseCategory("Workout", "Workout", Color(0xFF777777), ""),
    TvBrowseCategory("Focus", "Focus", Color(0xFF4F378B), ""),
)

/** Stateless TV Search screen matching Photo 2 (pill search bar + colorful 4-column Browse all). */
@Composable
internal fun TvSearchContent(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    asked: String,
    found: SearchResults?,
    failed: Boolean,
    categories: List<TvBrowseCategory>,
    onCategoryClick: (TvBrowseCategory) -> Unit,
    onOpen: (TvPage) -> Unit,
    onSong: (SongsModel) -> Unit,
    emptyText: String = "",
) {
    val fieldFocus = remember { FocusRequester() }
    var searchFocused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { delay(80); fieldFocus.requestFocus() } }

    Column(Modifier.fillMaxSize().padding(top = 12.dp)) {
        // Full-width pill-shaped frosted Search Bar (exact Photo 2 silhouette).
        val barShape = RoundedCornerShape(50)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvSpace.start)
                .height(54.dp)
                .clip(barShape)
                .background(if (searchFocused) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.08f))
                .border(
                    width = if (searchFocused) 2.5.dp else 1.dp,
                    color = if (searchFocused) Color.White else TvGlassBorder,
                    shape = barShape,
                )
                .padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = if (searchFocused) Color.White else Color.White.copy(alpha = 0.68f),
                modifier = Modifier.size(24.dp),
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.tv_search_placeholder),
                        style = TvType.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.Normal),
                        color = Color.White.copy(alpha = 0.55f),
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TvType.titleMedium.copy(fontSize = 16.sp, color = Color.White),
                    cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(fieldFocus)
                        .onFocusChanged { searchFocused = it.isFocused },
                )
            }
            if (query.isNotEmpty()) {
                TvIconButton(
                    icon = Icons.Rounded.Close,
                    label = stringResource(android.R.string.cancel),
                    size = 32.dp,
                    onClick = { onQueryChange("") },
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        when {
            failed -> Text(
                stringResource(R.string.search_failed),
                color = TvSubtle,
                fontSize = 16.sp,
                modifier = Modifier.padding(start = TvSpace.start),
            )
            asked.isBlank() || found == null -> {
                Text(
                    text = stringResource(R.string.tv_browse_all),
                    style = TvType.headlineSmall,
                    color = Color.White,
                    modifier = Modifier.padding(start = TvSpace.start, bottom = 14.dp),
                )
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = TvSpace.start, end = TvSpace.start, bottom = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(categories, key = { i, c -> "$i:${c.uri}" }, contentType = { _, _ -> "category" }) { _, cat ->
                        TvBrowseCategoryCard(
                            title = cat.title,
                            color = cat.color,
                            imageUrl = cat.imageUrl,
                            onClick = { onCategoryClick(cat) },
                        )
                    }
                }
            }
            found.isEmpty() -> Text(
                emptyText,
                color = TvSubtle,
                fontSize = 16.sp,
                modifier = Modifier.padding(start = TvSpace.start),
            )
            else -> TvSearchResults(found, onOpen, onSong)
        }
    }
}

private fun SearchResults.isEmpty() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty() && (!Features.PODCASTS || shows.isEmpty())

@Composable
internal fun TvSearchResults(f: SearchResults, onOpen: (TvPage) -> Unit, onSong: (SongsModel) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (f.songs.isNotEmpty()) item("songs") {
            Column(Modifier.padding(horizontal = TvSpace.start)) {
                TvSectionTitle(stringResource(R.string.assisted_curation_search_filter_songs), Modifier)
                val songs = f.songs.take(8)
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    listOf(songs.take(4), songs.drop(4)).forEach { part ->
                        Column(Modifier.weight(1f)) { part.forEach { s -> TvSongRow(s, null) { onSong(s) } } }
                    }
                }
            }
        }
        val artists = f.artists.filter { it.id.isNotBlank() }
        if (artists.isNotEmpty()) item("artists") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_artists)) {
                itemsIndexed(artists, key = { i, a -> "$i:${a.id}" }) { _, a ->
                    TvAlbumCard(a.name, "", a.coverUri, 140.dp, round = true) { onOpen(TvPage.Artist(a.id, a.name)) }
                }
            }
        }
        val albums = f.albums.filter { it.spotifyId.isNotBlank() }
        if (albums.isNotEmpty()) item("albums") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_albums)) {
                itemsIndexed(albums, key = { i, a -> "$i:${a.spotifyId}" }) { _, a ->
                    TvAlbumCard(a.name, a.artists, a.coverUri, 166.dp) {
                        onOpen(TvPage.Songs(LibraryEntry(a.spotifyId, a.name, a.artists, a.coverUri, isPlaylist = false, uri = "spotify:album:${a.spotifyId}")))
                    }
                }
            }
        }
        if (f.playlists.isNotEmpty()) item("playlists") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_playlists)) {
                itemsIndexed(f.playlists, key = { i, e -> "$i:${e.uri}" }) { _, e ->
                    TvAlbumCard(e.name, e.subtitle, e.coverUri, 166.dp) { onOpen(TvPage.Songs(e)) }
                }
            }
        }
        val shows = if (Features.PODCASTS) f.shows.filter { it.id.isNotBlank() } else emptyList()
        if (shows.isNotEmpty()) item("shows") {
            TvShelf(stringResource(R.string.assisted_curation_search_filter_podcasts)) {
                itemsIndexed(shows, key = { i, sh -> "$i:${sh.id}" }) { _, sh ->
                    TvAlbumCard(sh.name, sh.publisher, sh.coverUri, 166.dp) { onOpen(TvPage.Show(sh.id, sh.name)) }
                }
            }
        }
    }
}

/** A list's page: its cover, name, Play and Shuffle on the left; its songs on the right. */
@Composable
private fun TvSongs(entry: LibraryEntry, onPlayed: () -> Unit) {
    val vm: PlayerViewModel = viewModel()
    var page by remember(entry) { mutableStateOf<ContextPageModel?>(null) }
    var failed by remember(entry) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(entry, attempt) {
        failed = false
        val id = entry.uri.substringAfterLast(':')
        val flow = when {
            entry.uri == LIKED -> Graph.api.getLikedPage()
            ":album:" in entry.uri -> Graph.api.getAlbumPage(id)
            else -> Graph.api.getPlaylistPage(id)
        }
        flow.collect { r ->
            when (r) {
                is Response.Success -> page = r.data
                is Response.Loading -> Unit
                else -> if (page == null) failed = true
            }
        }
    }
    val p = page
    when {
        failed && p == null -> TvRetry { attempt++ }
        p == null -> TvShelfSkeleton(rows = 2)
        else -> TvSongsPage(
            entry,
            p,
            onPlay = { p.tracks.firstOrNull()?.let { vm.updateShuffleState(false); play(it, p.uri, p.tracks); onPlayed() } },
            onShuffle = { if (p.tracks.isNotEmpty()) { vm.updateShuffleState(true); play(p.tracks.random(), p.uri, p.tracks); onPlayed() } },
            onSong = { s -> play(s, p.uri, p.tracks); onPlayed() },
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvSongsPage(entry: LibraryEntry, p: ContextPageModel, onPlay: () -> Unit, onShuffle: () -> Unit, onSong: (SongsModel) -> Unit) {
    val cover = p.coverUri.ifBlank { entry.coverUri }
    val name = p.name.ifBlank { entry.name }
    TvBackdrop(cover, name, Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().padding(start = TvSpace.detailStart, end = TvSpace.start, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(TvSpace.twoColumn)) {
            val playFocus = remember { FocusRequester() }
            Column(Modifier.width(TvDetailCover)) {
                val coverShape = RoundedCornerShape(14.dp)
                TvCover(
                    cover,
                    Modifier.size(TvDetailCover).then(if (TvCaps.isTvHardware || TvCaps.isWeak) Modifier else Modifier.shadow(24.dp, coverShape)),
                    coverShape,
                    seed = name,
                )
                Text(
                    name,
                    style = TvType.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = TvSpace.default),
                )
                val owner = p.ownerName.ifBlank { entry.subtitle }
                if (owner.isNotBlank()) Text(owner, style = TvType.titleSmall, color = TvAccent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.tracks.isNotEmpty()) Text(
                    pluralStringResource(R.plurals.liked_songs_header_metadata_text, p.tracks.size, p.tracks.size),
                    style = TvType.bodySmall,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(Modifier.padding(top = TvSpace.default), horizontalArrangement = Arrangement.spacedBy(TvSpace.small + TvSpace.tiny)) {
                    TvPillButton(Icons.Default.PlayArrow, stringResource(R.string.immersive_player_play), filled = true, modifier = Modifier.focusRequester(playFocus), onClick = onPlay)
                    TvPillButton(Icons.Default.Shuffle, stringResource(R.string.immersive_shell_shuffle), filled = false, onClick = onShuffle)
                }
            }
            LazyColumn(Modifier.weight(1f).focusRestorer(), contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                itemsIndexed(p.tracks, key = { i, s -> "$i:${s.url}" }, contentType = { _, _ -> "song" }) { i, s -> TvSongRow(s, i + 1) { onSong(s) } }
            }
            LaunchedEffect(p.tracks.isNotEmpty()) { if (p.tracks.isNotEmpty()) runCatching { delay(80); playFocus.requestFocus() } }
        }
    }
}

internal val TvDetailCover = 256.dp
private val TvPillRound = RoundedCornerShape(50)
private val TvRowRound = RoundedCornerShape(10.dp)
private val TvRowThumbRound = RoundedCornerShape(6.dp)

@Composable
internal fun TvPillButton(icon: ImageVector, label: String, filled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "buttonFocus")
    val baseFill = if (filled) Color.White else Color(0x26FFFFFF)
    val content = if (focused || filled) TvInverseOnSurface else Color.White
    Row(
        modifier.graphicsLayer { val sc = 1f + 0.08f * f.value; scaleX = sc; scaleY = sc }
            .clip(TvPillRound)
            .drawBehind { drawRect(lerp(baseFill, TvOnSurface, f.value)) }
            .border(1.dp, if (focused) Color.White else Color.White.copy(alpha = 0.22f), TvPillRound)
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(start = 16.dp, end = 20.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = content, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = TvType.titleSmall, color = content, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun TvSongRow(s: SongsModel, number: Int?, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val f = animateFloatAsState(if (focused) 1f else 0f, tween(110), label = "rowFocus")
    val fg = if (focused) TvInverseOnSurface else Color.White
    val sub = if (focused) TvInverseOnSurface.copy(alpha = 0.72f) else TvSubtle
    Row(
        Modifier.fillMaxWidth()
            .graphicsLayer { val sc = 1f + 0.02f * f.value; scaleX = sc; scaleY = sc }
            .clip(TvRowRound)
            .drawBehind {
                val a = f.value
                if (a > 0.01f) drawRect(TvOnSurface.copy(alpha = a))
            }
            .onFocusChanged { focused = it.isFocused }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) Box(Modifier.width(34.dp)) {
            if (focused) Icon(Icons.Default.PlayArrow, null, tint = fg, modifier = Modifier.size(20.dp))
            else Text("$number", style = TvType.bodyMedium, color = TvSubtle)
        }
        else TvCover(s.coverUri, Modifier.size(44.dp), TvRowThumbRound, seed = s.title)
        Column(Modifier.weight(1f).padding(start = if (number == null) 14.dp else 0.dp)) {
            Text(s.title, style = TvType.bodyLarge, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.singer, style = TvType.bodySmall, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.durationMs > 0) Text(formatMs(s.durationMs.toLong()), style = TvType.bodySmall, color = sub, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
internal fun TvRetry(onRetry: () -> Unit) {
    val focus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        TvPillButton(Icons.Default.Refresh, stringResource(R.string.retry_button), filled = false, modifier = Modifier.focusRequester(focus), onClick = onRetry)
    }
    LaunchedEffect(Unit) { runCatching { delay(80); focus.requestFocus() } }
}

private const val LIKED = "spotify:collection:tracks"

private fun LibraryEntry.opens() = ":playlist:" in uri || ":album:" in uri || ":artist:" in uri || uri == LIKED ||
    (Features.PODCASTS && ":show:" in uri)

private fun LibraryEntry.page(): TvPage = when {
    ":artist:" in uri -> TvPage.Artist(uri.substringAfterLast(':'), name)
    ":show:" in uri -> TvPage.Show(uri.substringAfterLast(':'), name)
    else -> TvPage.Songs(this)
}

internal fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

private fun play(song: SongsModel, contextUri: String?, songs: List<SongsModel>) {
    SongPlayer.playSong(song.url, contextUri = contextUri, songs = songs)
    Graph.currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, songs.indexOf(song).coerceAtLeast(0), song.album)
}
