package com.music.spotui.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danyfy.engine.R
import com.danyfy.extensions.Action
import com.danyfy.extensions.Catalog
import com.danyfy.extensions.PageContent
import com.danyfy.extensions.Setting
import com.danyfy.extensions.Store
import com.danyfy.extensions.StoreAction
import com.danyfy.extensions.SurfaceGuard
import com.music.spotui.extensions.ExtensionDevicePolicy
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionUpdates
import com.music.spotui.extensions.Extensions
import com.music.spotui.extensions.Grants
import com.music.spotui.extensions.InstalledExtension
import com.music.spotui.extensions.Registry
import com.music.spotui.extensions.actionIcon
import com.music.spotui.extensions.askLabel
import com.music.spotui.ui.screens.ActionRow
import com.music.spotui.ui.screens.Dot
import com.music.spotui.ui.screens.ExtIcon
import com.music.spotui.ui.screens.ExtPill
import com.music.spotui.ui.screens.ExtensionPageBody
import com.music.spotui.ui.screens.InstallPrompt
import com.music.spotui.ui.screens.RefusedNeedsOk
import com.music.spotui.ui.screens.RepoChangedWarning
import com.music.spotui.ui.screens.StorePreviewGallery
import com.music.spotui.ui.screens.Tags
import com.music.spotui.ui.screens.UpdateNeedsOk
import com.music.spotui.ui.screens.UrlDialog
import com.music.spotui.ui.screens.Warning
import com.music.spotui.ui.screens.appVersion
import com.music.spotui.ui.screens.authorLine
import com.music.spotui.ui.screens.categoryLabel
import com.music.spotui.ui.screens.checkResult
import com.music.spotui.ui.screens.hasPackagePicker
import com.music.spotui.ui.screens.iconOf
import com.music.spotui.ui.screens.incompatibleLine
import com.music.spotui.ui.screens.incompatibleWith
import com.music.spotui.ui.screens.installFromStore
import com.music.spotui.ui.screens.networkEditors
import com.music.spotui.ui.screens.offer
import com.music.spotui.ui.screens.previewsOf
import com.music.spotui.ui.screens.rememberEnabler
import com.music.spotui.ui.screens.rememberPackagePicker
import com.music.spotui.ui.screens.saveSetting
import com.music.spotui.ui.screens.settingInitial
import com.music.spotui.ui.screens.stateLine
import com.music.spotui.ui.screens.toastError
import com.music.spotui.ui.screens.tvDialogFocus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface TvExtRoute {
    data object Home : TvExtRoute
    data class StoreEntry(val id: String) : TvExtRoute
    data class InstalledDetail(val id: String) : TvExtRoute
    data class WebPage(val id: String) : TvExtRoute
}

/**
 * TV-native Extensions tab: D-pad friendly Store & Installed browser, repository/URL install,
 * settings editors, and phone-only filtering (Beat Haptics stays on phones).
 */
@Composable
internal fun TvExtensions() {
    var route by remember { mutableStateOf<TvExtRoute>(TvExtRoute.Home) }
    BackHandler(enabled = route !is TvExtRoute.Home) {
        route = when (val current = route) {
            is TvExtRoute.WebPage -> TvExtRoute.InstalledDetail(current.id)
            else -> TvExtRoute.Home
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (val r = route) {
            TvExtRoute.Home -> TvExtensionsHome(
                onOpenStoreEntry = { route = TvExtRoute.StoreEntry(it) },
                onOpenInstalled = { route = TvExtRoute.InstalledDetail(it) },
            )
            is TvExtRoute.StoreEntry -> TvExtensionStoreDetail(
                id = r.id,
                onBack = { route = TvExtRoute.Home },
                onOpenInstalled = { route = TvExtRoute.InstalledDetail(it) },
            )
            is TvExtRoute.InstalledDetail -> TvExtensionInstalledDetail(
                id = r.id,
                onBack = { route = TvExtRoute.Home },
                onOpenStore = { route = TvExtRoute.StoreEntry(it) },
                onOpenPage = { route = TvExtRoute.WebPage(it) },
            )
            is TvExtRoute.WebPage -> TvExtensionWebPage(
                id = r.id,
                onBack = { route = TvExtRoute.InstalledDetail(r.id) },
            )
        }
        InstallPrompt()
    }
}

internal data class TvExtRepoUi(
    val url: String,
    val name: String,
    val official: Boolean,
    val loading: Boolean,
    val error: String?,
    val entries: List<Catalog.Entry>,
)

@Composable
private fun TvExtensionsHome(
    onOpenStoreEntry: (String) -> Unit,
    onOpenInstalled: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val errors by Extensions.errors.collectAsState()
    val statuses by Extensions.statuses.collectAsState()
    val signIns by Extensions.signIns.collectAsState()
    val repos by ExtensionStore.repos.collectAsState()
    val busy by ExtensionStore.busy.collectAsState()
    val pickFile = rememberPackagePicker()
    val canPickFile = remember(ctx) { hasPackagePicker(ctx) }
    val enable = rememberEnabler()
    var askUrl by remember { mutableStateOf(false) }
    var askRepo by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(if (registry.extensions.isEmpty()) 0 else 1) }

    LaunchedEffect(registry.repositories) { ExtensionStore.refresh(registry.repositories) }

    val filteredCatalogs = repos.values.mapNotNull { r ->
        r.catalog?.let { c ->
            r.url to c.copy(extensions = ExtensionDevicePolicy.filterForDevice(isTv = true, c.extensions))
        }
    }
    val installedCodes = registry.extensions.associate { it.id to it.versionCode }
    val updates = Store.updates(filteredCatalogs, installedCodes, appVersion) +
        registry.extensions.filter { it.pendingUpdate != null }.map { it.id }

    val officialShown = remember(repos) { ExtensionStore.officialShown() }
    val storeSources = ExtensionStore.sources(registry.repositories)
        .filter { !ExtensionStore.isOfficial(it) || officialShown || repos[it]?.loading == true || repos[it]?.error != null }

    val repoItems = storeSources.map { url ->
        val repo = repos[url] ?: ExtensionStore.Repo(url, loading = true)
        val filtered = ExtensionDevicePolicy.filterForDevice(isTv = true, repo.catalog?.extensions.orEmpty())
        TvExtRepoUi(
            url = url,
            name = repo.catalog?.name ?: runCatching { java.net.URI(url).host }.getOrNull() ?: url,
            official = ExtensionStore.isOfficial(url),
            loading = repo.loading,
            error = repo.error,
            entries = filtered,
        )
    }

    TvExtensionsContent(
        tab = tab,
        onSelectTab = { tab = it },
        updates = updates,
        downloading = downloading,
        canPickFile = canPickFile,
        repos = repoItems,
        registry = registry,
        busy = busy,
        errors = errors,
        statuses = statuses,
        signIns = signIns,
        onRefresh = { ExtensionStore.refresh(registry.repositories, force = true) },
        onAddRepo = { askRepo = true },
        onInstallUrl = { askUrl = true },
        onInstallFile = pickFile,
        onRemoveRepo = { Extensions.removeRepository(it) },
        onInstallEntry = { repoUrl, entry -> scope.launch { installFromStore(ctx, repoUrl, entry) } },
        onOpenStoreEntry = { id -> if (id in installedCodes) onOpenInstalled(id) else onOpenStoreEntry(id) },
        onOpenInstalled = onOpenInstalled,
        onToggleInstalled = { id, on -> enable(id, on) },
        onUninstall = { id -> scope.launch { Extensions.uninstall(id) } },
        onDismissSignIn = { Extensions.dismissSignIn(it) },
    )

    if (askUrl) {
        UrlDialog(
            title = R.string.extensions_install_url,
            hint = R.string.extensions_url_hint_tv,
            allowRepoShorthand = true,
            onDismiss = { askUrl = false },
        ) { url ->
            askUrl = false
            downloading = true
            scope.launch {
                val gitHub = com.danyfy.extensions.GitHubRepo.parse(url)?.takeIf { !url.endsWith(".zip") }
                runCatching {
                    if (gitHub != null) ExtensionUpdates.fromGitHub(gitHub)
                    else Extensions.downloadPackage(url).let { (zip, p) -> ExtensionUpdates.Fetched(zip, p, null) }
                }
                    .onSuccess { f -> offer(ctx, f.zip, f.origin?.page() ?: url, f.origin) }
                    .onFailure { toastError(ctx, it) }
                downloading = false
            }
        }
    }
    if (askRepo) {
        UrlDialog(
            title = R.string.extensions_repository_add,
            hint = R.string.extensions_repository_hint,
            warning = R.string.extensions_repository_warning,
            onDismiss = { askRepo = false },
        ) { url ->
            askRepo = false
            Extensions.addRepository(url)
            tab = 0
        }
    }
}

/** Stateless TV Extensions browser (shared by live screen and Roborazzi TV screenshots). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TvExtensionsContent(
    tab: Int,
    onSelectTab: (Int) -> Unit,
    updates: Set<String>,
    downloading: Boolean,
    canPickFile: Boolean,
    repos: List<TvExtRepoUi>,
    registry: Registry,
    busy: Set<String>,
    errors: Map<String, String>,
    statuses: Map<String, com.danyfy.extensions.ExtensionStatus>,
    signIns: Map<String, String>,
    onRefresh: () -> Unit,
    onAddRepo: () -> Unit,
    onInstallUrl: () -> Unit,
    onInstallFile: () -> Unit,
    onRemoveRepo: (String) -> Unit,
    onInstallEntry: (String, Catalog.Entry) -> Unit,
    onOpenStoreEntry: (String) -> Unit,
    onOpenInstalled: (String) -> Unit,
    onToggleInstalled: (String, Boolean) -> Unit,
    onUninstall: (String) -> Unit,
    onDismissSignIn: (String) -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    val installedCodes = remember(registry) { registry.extensions.associate { it.id to it.versionCode } }
    var confirmUninstall by remember { mutableStateOf<InstalledExtension?>(null) }

    LaunchedEffect(Unit) { runCatching { delay(80); firstFocus.requestFocus() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = TvSpace.start, end = TvSpace.start, top = 16.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "tv_ext_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.extensions_title), style = TvType.headlineLarge)
                Text(stringResource(R.string.extensions_tv_subtitle), style = TvType.bodyMedium, color = TvSubtle)
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvExtPillButton(
                        label = stringResource(R.string.extensions_tab_store),
                        selected = tab == 0,
                        modifier = Modifier.focusRequester(firstFocus),
                        onClick = { onSelectTab(0) },
                    )
                    val installedTitle = stringResource(R.string.extensions_installed)
                    TvExtPillButton(
                        label = if (updates.isNotEmpty()) "$installedTitle (${updates.size})" else installedTitle,
                        selected = tab == 1,
                        onClick = { onSelectTab(1) },
                    )
                    TvExtPillButton(
                        label = stringResource(R.string.extensions_repository_refresh),
                        icon = Icons.Default.Refresh,
                        onClick = onRefresh,
                    )
                    TvExtPillButton(
                        label = stringResource(R.string.extensions_repository_add),
                        icon = Icons.Default.Add,
                        onClick = onAddRepo,
                    )
                    TvExtPillButton(
                        label = stringResource(R.string.extensions_install_url),
                        icon = Icons.Default.Link,
                        onClick = onInstallUrl,
                    )
                    if (canPickFile) {
                        TvExtPillButton(
                            label = stringResource(R.string.extensions_install_file),
                            icon = Icons.Default.FolderOpen,
                            onClick = onInstallFile,
                        )
                    }
                }
                if (downloading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = TvAccent, strokeWidth = 2.dp)
                        Text(stringResource(R.string.extensions_loading), style = TvType.bodyMedium, color = TvSubtle)
                    }
                }
            }
        }

        if (tab == 0) {
            if (repos.isEmpty()) {
                item(key = "tv_ext_empty_store") {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF141418)).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(stringResource(R.string.extensions_empty_title), style = TvType.titleLarge)
                        Text(stringResource(R.string.extensions_empty_body), style = TvType.bodyMedium, color = TvSubtle)
                    }
                }
            } else {
                repos.forEach { repo ->
                    item(key = "tv_repo_hdr:${repo.url}") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(repo.name, style = TvType.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (repo.official) ExtPill(stringResource(R.string.extensions_official_badge), Color.White, TvAccent)
                                    else ExtPill(stringResource(R.string.extensions_repo_yours), Warning, Warning.copy(alpha = 0.18f))
                                }
                                Text(repo.url, style = TvType.bodySmall.copy(fontFamily = FontFamily.Monospace), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                repo.error?.let {
                                    Text(stringResource(R.string.extensions_repo_error, it), color = Warning, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                                }
                            }
                            if (repo.loading) {
                                CircularProgressIndicator(Modifier.size(22.dp), color = TvAccent, strokeWidth = 2.dp)
                            }
                            if (!repo.official) {
                                TvExtPillButton(
                                    label = stringResource(R.string.extensions_repository_remove),
                                    icon = Icons.Default.Delete,
                                    onClick = { onRemoveRepo(repo.url) },
                                )
                            }
                        }
                    }

                    if (!repo.loading && repo.entries.isEmpty() && repo.error == null) {
                        item(key = "tv_repo_empty:${repo.url}") {
                            Text(stringResource(R.string.extensions_repo_empty), style = TvType.bodyMedium, color = TvSubtle)
                        }
                    }

                    items(repo.entries, key = { "tv_store:${repo.url}:${it.id}" }) { entry ->
                        val action = Store.action(entry, installedCodes[entry.id], appVersion)
                        TvStoreExtensionRow(
                            repoUrl = repo.url,
                            entry = entry,
                            action = action,
                            busy = entry.id in busy,
                            registry = registry,
                            onOpen = { onOpenStoreEntry(entry.id) },
                            onInstall = { onInstallEntry(repo.url, entry) },
                            onOpenInstalled = { onOpenInstalled(entry.id) },
                        )
                    }
                }
            }
        } else {
            if (signIns.isNotEmpty()) {
                items(signIns.entries.toList(), key = { "tv_signin:${it.key}" }) { (id, detail) ->
                    val name = registry.find(id)?.name ?: id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1C22)).padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.extension_sign_in_needed, name), style = TvType.titleMedium)
                            if (detail.isNotBlank()) Text(detail, style = TvType.bodySmall)
                        }
                        TvExtPillButton(stringResource(R.string.extension_sign_in), accent = true, onClick = { onOpenInstalled(id) })
                        TvExtPillButton(stringResource(R.string.extension_sign_in_later), onClick = { onDismissSignIn(id) })
                    }
                }
            }

            if (registry.extensions.isEmpty()) {
                item(key = "tv_ext_none") {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF141418)).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(R.string.extensions_none), style = TvType.titleMedium, color = TvSubtle)
                        TvExtPillButton(stringResource(R.string.extensions_browse_store), accent = true, onClick = { onSelectTab(0) })
                    }
                }
            } else {
                items(registry.extensions, key = { "tv_inst:${it.id}" }) { ext ->
                    TvInstalledExtensionRow(
                        ext = ext,
                        error = errors[ext.id],
                        status = statuses[ext.id],
                        hasUpdate = ext.id in updates,
                        onOpen = { onOpenInstalled(ext.id) },
                        onToggle = { on -> onToggleInstalled(ext.id, on) },
                        onRequestUninstall = { confirmUninstall = ext },
                    )
                }
            }
        }
    }

    confirmUninstall?.let { ext ->
        TvUninstallDialog(
            name = ext.name,
            onDismiss = { confirmUninstall = null },
            onConfirm = {
                confirmUninstall = null
                onUninstall(ext.id)
            },
        )
    }
}

@Composable
private fun TvStoreExtensionRow(
    repoUrl: String,
    entry: Catalog.Entry,
    action: StoreAction,
    busy: Boolean,
    registry: Registry,
    onOpen: () -> Unit,
    onInstall: () -> Unit,
    onOpenInstalled: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .tvCard(shape, 16.dp, focusedScale = 1.015f, onClick = onOpen)
                .background(Color(0xFF16161B))
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ExtIcon(entry.id, entry.name, iconOf(repoUrl, entry), null, size = 56.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(entry.name, style = TvType.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TvVersionPill(entry.version)
                    ExtPill(stringResource(categoryLabel(entry.category())), TvAccent, TvAccent.copy(alpha = 0.18f))
                }
                if (action == StoreAction.INCOMPATIBLE) {
                    Text(incompatibleLine(entry), color = Warning, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(
                        entry.description.ifBlank { authorLine(entry.author, entry.repo) },
                        style = TvType.bodyMedium,
                        color = TvSubtle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                incompatibleWith(entry, registry)?.let {
                    Text(it, color = Warning, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TvActionIcons(entry.preview().asks())
            }
        }
        TvStoreActionButton(action = action, busy = busy, onInstall = onInstall, onOpen = onOpenInstalled)
    }
}

@Composable
private fun TvInstalledExtensionRow(
    ext: InstalledExtension,
    error: String?,
    status: com.danyfy.extensions.ExtensionStatus?,
    hasUpdate: Boolean,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRequestUninstall: () -> Unit,
) {
    val pkg = remember(ext.id, ext.sha256) { Extensions.pkg(ext.id) }
    val m = pkg?.manifest
    val phoneOnly = remember(ext.id, pkg) {
        ExtensionDevicePolicy.isPhoneOnly(ext.id) || (pkg != null && ExtensionDevicePolicy.isPhoneOnly(pkg))
    }
    val state = stateLine(ext, error, status)
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .tvCard(shape, 16.dp, focusedScale = 1.015f, onClick = onOpen)
                .background(Color(0xFF16161B))
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box {
                ExtIcon(ext.id, ext.name, null, pkg?.icon, size = 54.dp)
                if (state != null) Box(Modifier.align(Alignment.TopEnd)) { Dot(state.second) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        ext.name,
                        style = TvType.titleLarge,
                        color = if (ext.enabled && !phoneOnly) TvTitle else TvSubtle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TvVersionPill(ext.version)
                    if (hasUpdate && !phoneOnly) {
                        ExtPill(stringResource(R.string.extensions_update_badge), TvAccent, TvAccent.copy(alpha = 0.22f))
                    }
                    if (phoneOnly) {
                        ExtPill(stringResource(R.string.extension_phone_only), Color.Black, Warning)
                    }
                }
                when {
                    phoneOnly -> Text(stringResource(R.string.extension_phone_only_note), color = Warning, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    state != null -> Text(state.first, color = state.second, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    !ext.enabled -> Text(stringResource(R.string.extension_off), style = TvType.bodyMedium, color = TvSubtle)
                    else -> Text(
                        m?.description?.ifBlank { null } ?: authorLine(ext.author, ext.origin?.repo),
                        style = TvType.bodyMedium,
                        color = TvSubtle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                m?.let { TvActionIcons(it.asks().filter { a -> a.key in ext.granted }) }
            }
        }
        TvExtPillButton(
            label = when {
                phoneOnly -> stringResource(R.string.extension_off)
                ext.enabled -> stringResource(R.string.extension_enabled)
                else -> stringResource(R.string.extension_off)
            },
            selected = ext.enabled && !phoneOnly,
            enabled = !phoneOnly,
            onClick = { if (!phoneOnly) onToggle(!ext.enabled) },
        )
        TvExtPillButton(
            label = stringResource(R.string.extension_uninstall),
            icon = Icons.Default.Delete,
            destructive = true,
            onClick = onRequestUninstall,
        )
    }
}

@Composable
private fun TvExtensionStoreDetail(
    id: String,
    onBack: () -> Unit,
    onOpenInstalled: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val repos by ExtensionStore.repos.collectAsState()
    val busy by ExtensionStore.busy.collectAsState()
    LaunchedEffect(registry.repositories) { ExtensionStore.refresh(registry.repositories) }
    val found = remember(repos, id) { Store.newest(ExtensionStore.read())[id] }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(found != null) { runCatching { delay(80); firstFocus.requestFocus() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = TvSpace.start, end = TvSpace.start, top = 16.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "store_detail_back") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvExtPillButton(
                    label = stringResource(R.string.accessibility_navigate_back),
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    modifier = if (found == null) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = onBack,
                )
                Text(found?.second?.name ?: id, style = TvType.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (found == null) {
            item(key = "store_detail_missing") {
                Text(stringResource(R.string.extension_not_listed), style = TvType.bodyLarge, color = TvSubtle)
            }
            return@LazyColumn
        }
        val (repoUrl, e) = found
        val installed = registry.find(id)
        val phoneOnly = ExtensionDevicePolicy.isPhoneOnly(e)
        val action = if (phoneOnly) StoreAction.INCOMPATIBLE else Store.action(e, installed?.versionCode, appVersion)
        val previewManifest = e.preview()
        val previews = previewsOf(repoUrl, e)

        item(key = "store_detail_header") {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF16161B)).padding(22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                ExtIcon(e.id, e.name, iconOf(repoUrl, e), installed?.let { Extensions.pkg(id)?.icon }, size = 76.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(e.name, style = TvType.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(authorLine(e.author, e.repo), style = TvType.bodyMedium, color = TvSubtle)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvVersionPill(e.version)
                        ExtPill(stringResource(categoryLabel(e.category())), TvAccent, TvAccent.copy(alpha = 0.18f))
                        if (phoneOnly) ExtPill(stringResource(R.string.extension_phone_only), Color.Black, Warning)
                    }
                    if (phoneOnly) {
                        Text(stringResource(R.string.extension_phone_only_note), color = Warning, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    } else if (action == StoreAction.INCOMPATIBLE) {
                        Text(incompatibleLine(e), color = Warning, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    } else if (action == StoreAction.UPDATE && installed != null) {
                        Text(stringResource(R.string.extension_update_from, installed.version, e.version), color = TvSubtle, fontSize = 13.sp)
                    }
                }
                TvStoreActionButton(
                    action = action,
                    busy = id in busy,
                    modifier = Modifier.focusRequester(firstFocus),
                    onInstall = { if (!phoneOnly) scope.launch { installFromStore(ctx, repoUrl, e) } },
                    onOpen = { onOpenInstalled(id) },
                )
            }
        }
        if (e.description.isNotBlank()) {
            item(key = "store_detail_desc") {
                Text(e.description, style = TvType.bodyLarge, color = TvTitle)
            }
        }
        if (e.tags.isNotEmpty()) {
            item(key = "store_detail_tags") { Tags(e.tags) }
        }
        if (previews.isNotEmpty()) {
            item(key = "store_detail_preview") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.extension_preview), style = TvType.titleLarge)
                    StorePreviewGallery(previews, Modifier.widthIn(max = 560.dp))
                }
            }
        }
        if (e.changelog.isNotBlank()) {
            item(key = "store_detail_changelog") {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF141418)).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(stringResource(R.string.extension_changelog), style = TvType.titleMedium)
                    Text(e.changelog, style = TvType.bodyMedium, color = TvSubtle)
                }
            }
        }
        item(key = "store_detail_actions") {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF141418)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.actions_title), style = TvType.titleMedium)
                val asks = previewManifest.asksShown().sortedByDescending { it.critical }
                asks.forEach { ActionRow(it) }
                if (asks.any { it.critical }) {
                    Text(stringResource(R.string.actions_critical_warning), color = Warning, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        item(key = "store_detail_meta") {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF141418)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.extension_details), style = TvType.titleMedium)
                TvDetailLine(R.string.extension_detail_id, e.id, mono = true)
                e.updatedAt?.let { TvDetailLine(R.string.extension_detail_updated, it.take(10)) }
                e.minAppVersion?.let { TvDetailLine(R.string.extension_detail_min_app, it) }
                if (e.size > 0) TvDetailLine(R.string.extension_detail_size, "${(e.size + 1023) / 1024} KB")
                if (e.sha256.isNotBlank()) TvDetailLine(R.string.extension_detail_sha, e.sha256.take(16) + "…", mono = true)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvExtensionInstalledDetail(
    id: String,
    onBack: () -> Unit,
    onOpenStore: (String) -> Unit,
    onOpenPage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val registry by Extensions.registry.collectAsState()
    val errors by Extensions.errors.collectAsState()
    val statuses by Extensions.statuses.collectAsState()
    val logTick by Extensions.logTick.collectAsState()
    val repos by ExtensionStore.repos.collectAsState()
    val busy by ExtensionStore.busy.collectAsState()
    val checking by ExtensionUpdates.checking.collectAsState()
    LaunchedEffect(registry.repositories) { ExtensionStore.refresh(registry.repositories) }
    val e = registry.find(id)
    val pkg = remember(id, e?.sha256) { Extensions.pkg(id) }
    val m = pkg?.manifest
    val pickFile = rememberPackagePicker()
    val canPickFile = remember(ctx) { hasPackagePicker(ctx) }
    var uninstall by remember { mutableStateOf(false) }
    val enable = rememberEnabler()
    val listed = remember(repos, id) { Store.newest(ExtensionStore.read())[id] }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(e != null) { runCatching { delay(80); firstFocus.requestFocus() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = TvSpace.start, end = TvSpace.start, top = 16.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "inst_back") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                TvExtPillButton(
                    label = stringResource(R.string.accessibility_navigate_back),
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    modifier = if (e == null || m == null) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = onBack,
                )
                Text(e?.name ?: id, style = TvType.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (e == null || m == null) {
            item(key = "inst_none") {
                Text(stringResource(R.string.extensions_none), style = TvType.bodyLarge, color = TvSubtle)
            }
            return@LazyColumn
        }

        val phoneOnly = ExtensionDevicePolicy.isPhoneOnly(m, pkg.script)

        item(key = "inst_header") {
            val state = stateLine(e, errors[id], statuses[id])
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF16161B)).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    ExtIcon(e.id, e.name, null, pkg.icon, size = 72.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(e.name, style = TvType.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(authorLine(e.author, e.origin?.repo), style = TvType.bodyMedium, color = TvSubtle)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvVersionPill(e.version)
                            ExtPill(stringResource(categoryLabel(m.category())), TvAccent, TvAccent.copy(alpha = 0.18f))
                            if (phoneOnly) ExtPill(stringResource(R.string.extension_phone_only), Color.Black, Warning)
                        }
                        val statusText = when {
                            phoneOnly -> stringResource(R.string.extension_phone_only_note)
                            state != null -> state.first
                            Extensions.isRunning(id) -> stringResource(R.string.extension_running)
                            else -> stringResource(R.string.extension_not_running)
                        }
                        val statusColor = when {
                            phoneOnly -> Warning
                            state != null -> state.second
                            Extensions.isRunning(id) -> TvAccent
                            else -> TvSubtle
                        }
                        Text(statusText, color = statusColor, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvExtPillButton(
                        label = if (!phoneOnly && e.enabled) stringResource(R.string.extension_enabled) else stringResource(R.string.extension_off),
                        selected = !phoneOnly && e.enabled,
                        enabled = !phoneOnly,
                        modifier = Modifier.focusRequester(firstFocus),
                        onClick = { if (!phoneOnly) enable(id, !e.enabled) },
                    )
                    if (!phoneOnly && listed != null && listed.second.versionCode > e.versionCode && e.pendingUpdate == null && e.origin == null) {
                        val (repoUrl, entry) = listed
                        val action = Store.action(entry, e.versionCode, appVersion)
                        TvStoreActionButton(action = action, busy = id in busy, onInstall = { scope.launch { installFromStore(ctx, repoUrl, entry) } }, onOpen = {})
                    }
                    if (!phoneOnly && Extensions.hasPage(id)) {
                        TvExtPillButton(stringResource(R.string.ext_open_page), onClick = { onOpenPage(id) })
                    }
                    if (e.origin != null) {
                        TvExtPillButton(
                            label = stringResource(R.string.extension_check_updates),
                            enabled = id !in checking,
                            onClick = {
                                scope.launch {
                                    val r = ExtensionUpdates.check(id, manual = true)
                                    android.widget.Toast.makeText(ctx, ctx.getString(checkResult(r)), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                    e.previous?.let { prev ->
                        TvExtPillButton(
                            label = stringResource(R.string.extension_revert, prev.version),
                            onClick = {
                                scope.launch {
                                    runCatching { ExtensionUpdates.revert(id) }
                                        .onSuccess { android.widget.Toast.makeText(ctx, ctx.getString(R.string.extension_reverted, prev.version), android.widget.Toast.LENGTH_SHORT).show() }
                                        .onFailure { toastError(ctx, it) }
                                }
                            },
                        )
                    }
                    if (listed != null && !phoneOnly) {
                        TvExtPillButton(stringResource(R.string.extension_see_in_store), onClick = { onOpenStore(id) })
                    }
                    if (canPickFile) {
                        TvExtPillButton(stringResource(R.string.extension_update_file), onClick = pickFile)
                    }
                    TvExtPillButton(
                        label = stringResource(R.string.extension_uninstall),
                        icon = Icons.Default.Delete,
                        destructive = true,
                        onClick = { uninstall = true },
                    )
                }
            }
        }

        if (e.updateBlocked != null || ExtensionStore.identityChanged(e)) {
            item(key = "inst_repo_changed") { RepoChangedWarning() }
        }
        val refused = Grants.refused(e, m)
        if (!phoneOnly && refused.isNotEmpty()) {
            item(key = "inst_refused") {
                RefusedNeedsOk(m.asksShown().filter { it.key in refused }) {
                    scope.launch { Extensions.acceptAll(id); enable(id, true) }
                }
            }
        }
        if (!phoneOnly) {
            e.pendingUpdate?.let { p ->
                item(key = "inst_pending") {
                    UpdateNeedsOk(
                        e.name, e.version, p,
                        onAccept = { scope.launch { runCatching { ExtensionUpdates.accept(id) }.onFailure { toastError(ctx, it) } } },
                        onKeep = { ExtensionUpdates.keepCurrent(id) },
                    )
                }
            }
        }

        if (!phoneOnly && m.settings.isNotEmpty()) {
            item(key = "inst_settings_hdr") {
                Text(stringResource(R.string.extension_settings), style = TvType.headlineSmall)
            }
            item(key = "inst_settings") {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF141418)).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    m.settings.forEach { s ->
                        networkEditors(id, s).forEach { editor -> TvSettingEditor(id, editor) }
                    }
                }
            }
        }

        if (m.description.isNotBlank()) {
            item(key = "inst_desc") { Text(m.description, style = TvType.bodyLarge, color = TvTitle) }
        }

        item(key = "inst_actions") {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF141418)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(R.string.actions_title), style = TvType.titleMedium)
                m.asksShown().sortedByDescending { it.critical }.forEach { ActionRow(it) }
                if (e.rawGrants.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.ext_grants_title), style = TvType.titleMedium)
                    e.rawGrants.forEach { g ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(g.toString(), style = TvType.bodySmall.copy(fontFamily = FontFamily.Monospace, color = TvTitle), modifier = Modifier.weight(1f))
                            TvExtPillButton(stringResource(R.string.ext_grant_revoke), destructive = true, onClick = { Extensions.revokeRawGrant(id, g) })
                        }
                    }
                }
            }
        }

        item(key = "inst_meta") {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF141418)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.extension_details), style = TvType.titleMedium)
                TvDetailLine(R.string.extension_detail_id, e.id, mono = true)
                TvDetailLine(R.string.extension_detail_source, e.source)
                TvDetailLine(R.string.extension_detail_sha, e.sha256.take(16) + "…", mono = true)
            }
        }

        item(key = "inst_log") {
            val lines = remember(id, logTick) { Extensions.logLines(id) }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0xFF141418)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.extension_log), style = TvType.titleMedium)
                    if (lines.isNotEmpty()) {
                        TvExtPillButton(stringResource(R.string.extension_log_clear), onClick = { Extensions.clearLog(id) })
                    }
                }
                if (lines.isEmpty()) {
                    Text(stringResource(R.string.extension_log_empty), style = TvType.bodySmall)
                } else {
                    lines.takeLast(60).asReversed().forEach { line ->
                        Text(line, color = TvSubtle, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }

    if (uninstall && e != null) {
        TvUninstallDialog(
            name = e.name,
            onDismiss = { uninstall = false },
            onConfirm = {
                uninstall = false
                scope.launch {
                    Extensions.uninstall(id)
                    onBack()
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvSettingEditor(id: String, s: Setting) {
    var value by remember(id, s.key) { mutableStateOf(settingInitial(id, s)) }
    fun save(v: String) {
        value = v
        saveSetting(id, s, v)
    }
    when (s.type) {
        "toggle" -> {
            val checked = value == "true"
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(s.label, style = TvType.titleMedium)
                    if (s.description.isNotBlank()) Text(s.description, style = TvType.bodySmall)
                }
                TvExtPillButton(
                    label = stringResource(if (checked) R.string.extension_enabled else R.string.extension_off),
                    selected = checked,
                    onClick = { save((!checked).toString()) },
                )
            }
        }
        "button" -> {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(s.label, style = TvType.titleMedium)
                    if (s.description.isNotBlank()) Text(s.description, style = TvType.bodySmall)
                }
                TvExtPillButton(label = s.label, accent = true, onClick = { Extensions.pressSetting(id, s.key) })
            }
        }
        "choice" -> {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s.label, style = TvType.titleMedium)
                if (s.description.isNotBlank()) Text(s.description, style = TvType.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.options.forEach { opt ->
                        TvExtPillButton(
                            label = s.optionLabel(opt),
                            selected = value == opt,
                            onClick = { save(opt) },
                        )
                    }
                }
            }
        }
        else -> {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(s.label, style = TvType.titleMedium)
                OutlinedTextField(
                    value = value,
                    onValueChange = ::save,
                    singleLine = true,
                    visualTransformation = if (s.type == "secret") PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when (s.type) {
                            "number" -> KeyboardType.Number
                            "secret" -> KeyboardType.Password
                            else -> KeyboardType.Text
                        },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TvTitle,
                        unfocusedTextColor = TvTitle,
                        focusedBorderColor = TvOnSurface,
                        unfocusedBorderColor = Color(0xFF3E3E44),
                        focusedContainerColor = Color(0xFF1C1C22),
                        unfocusedContainerColor = Color(0xFF1C1C22),
                        cursorColor = TvAccent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (s.description.isNotBlank()) Text(s.description, style = TvType.bodySmall)
            }
        }
    }
}

@Composable
private fun TvExtensionWebPage(id: String, onBack: () -> Unit) {
    val registry by Extensions.registry.collectAsState()
    val e = registry.find(id)
    val m = remember(id, e?.sha256) { Extensions.manifest(id) }
    val loaded by produceState<Result<PageContent?>?>(null, id) { value = runCatching { Extensions.page(id) } }
    val shield by SurfaceGuard.app.state.collectAsState()
    val granted = e?.granted.orEmpty()
    val hosts = m?.hosts().orEmpty()
    val network = Action.NETWORK.key in granted
    val any = Action.NETWORK_ANY in granted

    Column(Modifier.fillMaxSize().background(TvBg).padding(horizontal = TvSpace.start, vertical = 12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(bottom = 12.dp),
        ) {
            TvExtPillButton(stringResource(R.string.accessibility_navigate_back), icon = Icons.AutoMirrored.Filled.ArrowBack, onClick = onBack)
            Column {
                Text(loaded?.getOrNull()?.title ?: e?.name ?: id, style = TvType.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.ext_from, e?.name ?: id), style = TvType.bodySmall)
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp))) {
            ExtensionPageBody(id, loaded, hosts, network, any, shield.isNotEmpty())
        }
    }
}

@Composable
private fun TvStoreActionButton(
    action: StoreAction,
    busy: Boolean,
    modifier: Modifier = Modifier,
    onInstall: () -> Unit,
    onOpen: () -> Unit,
) {
    when {
        busy -> Box(modifier.widthIn(min = 124.dp).height(44.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(22.dp), color = TvAccent, strokeWidth = 2.5.dp)
        }
        action == StoreAction.INSTALL -> TvExtPillButton(
            label = stringResource(R.string.extensions_install),
            accent = true,
            modifier = modifier,
            onClick = onInstall,
        )
        action == StoreAction.UPDATE -> TvExtPillButton(
            label = stringResource(R.string.extensions_update),
            selected = true,
            modifier = modifier,
            onClick = onInstall,
        )
        action == StoreAction.INSTALLED -> TvExtPillButton(
            label = stringResource(R.string.extensions_up_to_date),
            modifier = modifier,
            onClick = onOpen,
        )
        else -> TvExtPillButton(
            label = stringResource(R.string.extensions_install),
            enabled = false,
            modifier = modifier,
            onClick = {},
        )
    }
}

@Composable
private fun TvExtPillButton(
    label: String,
    icon: ImageVector? = null,
    selected: Boolean = false,
    accent: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    val baseFill = when {
        !enabled -> Color(0xFF1A1A1E)
        accent -> TvAccent
        selected -> Color(0x38FFFFFF)
        destructive -> Warning.copy(alpha = 0.16f)
        else -> Color(0xFF1C1C22)
    }
    val fill by animateColorAsState(if (focused && enabled) TvOnSurface else baseFill, tween(140), label = "tvExtPillFill")
    val scale by animateFloatAsState(if (focused && enabled) 1.05f else 1f, tween(140), label = "tvExtPillScale")
    val contentColor = when {
        !enabled -> TvSubtle.copy(alpha = 0.55f)
        focused -> TvInverseOnSurface
        accent -> Color.White
        destructive -> Warning
        else -> TvTitle
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(fill)
            .border(
                width = if (focused && enabled) 2.5.dp else 1.dp,
                color = when {
                    focused && enabled -> Color.White
                    selected -> Color.White.copy(alpha = 0.32f)
                    else -> Color.White.copy(alpha = 0.10f)
                },
                shape = shape,
            )
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(18.dp))
        }
        Text(label, color = contentColor, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun TvDetailLine(label: Int, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(stringResource(label), color = TvSubtle, fontSize = 13.sp, modifier = Modifier.width(130.dp))
        Text(value, color = TvTitle, fontSize = 13.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
    }
}

@Composable
private fun TvVersionPill(version: String) =
    ExtPill(if (version.startsWith("v")) version else "v$version", TvSubtle, Color(0xFF282830))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvActionIcons(asks: List<com.danyfy.extensions.Ask>, max: Int = 6) {
    if (asks.isEmpty()) return
    val sorted = asks.sortedByDescending { it.critical }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        sorted.take(max).forEach { a ->
            val c = if (a.critical) Warning else TvAccent
            Box(
                Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(c.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(actionIcon(a.action), contentDescription = stringResource(askLabel(a)), tint = c, modifier = Modifier.size(13.dp))
            }
        }
        if (sorted.size > max) {
            Text("+${sorted.size - max}", color = TvSubtle, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 2.dp, vertical = 3.dp))
        }
    }
}

@Composable
private fun TvUninstallDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    com.music.spotui.ui.components.LookAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1C1C22),
        text = { Text(stringResource(R.string.extension_uninstall_confirm, name), color = TvTitle) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.tvDialogFocus(RoundedCornerShape(8.dp))) {
                Text(stringResource(R.string.extension_uninstall), color = Warning)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.tvDialogFocus(RoundedCornerShape(8.dp))) {
                Text(stringResource(R.string.extensions_cancel), color = TvTitle)
            }
        },
    )
}
