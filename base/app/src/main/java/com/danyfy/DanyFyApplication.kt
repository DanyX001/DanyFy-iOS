// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.danyfy

import android.app.Application
import android.content.Context
import android.support.v4.media.MediaBrowserCompat
import com.danyfy.host.android.MediaLibrary
import com.danyfy.host.android.PlaybackService
import com.music.spotui.di.AutoBrowser
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Starts the Spotify session, the UI singletons and the playback service bindings. */
class DanyFyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.music.spotui.data.AppLanguage.ensureInitialEnglish(this)
        com.music.spotui.ui.tv.Tv.init(this)
        // A crash or a freeze of the last run, back in this run's diagnostic report.
        com.danyfy.host.android.LastExit.install(this)
        com.music.spotui.data.api.AppUpdater.attach(this)
        com.danyfy.power.EnergySettings.init(this)
        // How much visual work this device can afford: the Immersive glass, snow and skeletons follow it.
        com.danyfy.power.PerformanceMode.init(this)
        // Detect TV hardware/specs before Graph.init so Glide & PerformanceMode configure for TV,
        // then apply preference overrides after Graph.init (MusicVideoPref reads Graph.app).
        com.music.spotui.ui.tv.TvCaps.detect(this)
        // Spotify session (hidden Web Player + API), caches, downloads, data saver.
        Graph.init(this)
        com.music.spotui.ui.tv.TvCaps.apply(this)
        SongPlayer.attachEngine(Graph.currentSongState)
        // Headphones or Bluetooth gone: pause rather than play on the speaker.
        com.music.spotui.di.NoisyAudio.register(this)
        // Downloaded songs are no longer reported to Spotify: drop the old report queue,
        // whose replays sent play commands that took over the Web Player.
        runCatching { java.io.File(filesDir, "wrapped_queue.json").delete() }
        PlaybackService.library = object : MediaLibrary {
            override suspend fun children(context: Context, parentId: String): List<MediaBrowserCompat.MediaItem> =
                AutoBrowser.children(context, parentId)
            override suspend fun search(query: String): List<MediaBrowserCompat.MediaItem> = AutoBrowser.search(query)
        }
        // The report's header: the extensions installed, with their versions.
        com.danyfy.host.android.Logbook.headerExtras = {
            val all = com.music.spotui.extensions.Extensions.registry.value.extensions
            listOf("extensions" to (all.joinToString { "${it.id} ${it.version}${if (it.enabled) "" else " (off)"}" }.ifEmpty { "none" })) +
                // The last plays through the extensions, newest first, masked (no query strings, headers or stored values).
                com.music.spotui.extensions.Extensions.attempts.last().map { "play attempt" to it.summary() }
        }
        // New releases of the artists followed, said in a notification (a setting).
        com.music.spotui.data.NewReleaseNotifier.start(this)
        // Another account kept on the phone takes over: its own quality and extension settings.
        followAccount()
    }

    /**
     * The quality and the extensions' settings are the account's (see ProfilePrefs): when another
     * account becomes the active one, its streaming level goes to the player and each extension
     * hears its settings as that account has them.
     */
    private fun followAccount() {
        if (!com.danyfy.host.android.DanyFyRuntime.isStarted) return
        val ctx = this
        com.danyfy.host.android.DanyFyRuntime.scope.launch {
            com.danyfy.host.android.DanyFyRuntime.host.accounts.list
                .map { it.active }.distinctUntilChanged().drop(1)
                .collect {
                    com.danyfy.host.android.Logbook.log("account: settings of the account now in use (quality, extensions)")
                    com.music.spotui.data.preferences.applyStreamingQuality(ctx)
                    com.music.spotui.extensions.Extensions.profileChanged()
                }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching { com.bumptech.glide.Glide.get(this).trimMemory(level) }
        if (level >= TRIM_MEMORY_RUNNING_LOW || level >= TRIM_MEMORY_BACKGROUND) {
            com.music.spotui.data.api.Api.HomeCache.trimMemory()
            com.music.spotui.ui.look.clearMeshPaletteCache()
            if (level >= TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_COMPLETE) {
                com.music.spotui.ui.screens.ContextViewModel.clearCache()
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { com.bumptech.glide.Glide.get(this).clearMemory() }
        com.music.spotui.data.api.Api.HomeCache.trimMemory()
        com.music.spotui.ui.look.clearMeshPaletteCache()
        com.music.spotui.ui.screens.ContextViewModel.clearCache()
    }
}
