package com.music.spotui.di

import android.app.Application
import android.app.Notification
import android.content.Intent
import android.os.Looper
import android.support.v4.media.session.MediaSessionCompat
import com.danyfy.host.android.NowPlayingInfo
import com.danyfy.host.android.PlaybackControls
import com.danyfy.host.android.PlaybackService
import com.danyfy.host.android.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackServiceResumeTest {
    private lateinit var service: ServiceController<PlaybackService>
    private lateinit var mediaControls: MediaSessionCompat.Callback
    private val plays = mutableListOf<Boolean>()
    private val likes = mutableListOf<Boolean>()
    private val repeats = mutableListOf<Boolean>()
    private val track = NowPlayingInfo("song", "Title", "Artist", "Album", null, 200_000L, 0L, playing = true)

    @Before
    fun createBoundService() {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        mediaControls = ReflectionHelpers.getField(service.get(), "callback")
        PlaybackService.controls = object : PlaybackControls {
            override fun play() { plays += PlaybackService.isForeground }
            override fun pause() = Unit
            override fun next() = Unit
            override fun previous() = Unit
            override fun seekTo(ms: Long) = Unit
            override fun setLiked(liked: Boolean) { likes += liked }
            override fun toggleRepeatOne() {
                val enabled = repeats.lastOrNull() != true
                repeats += enabled
                PlaybackService.update(service.get(), track.copy(repeatOne = enabled))
            }
            override fun playFromMediaId(mediaId: String) = Unit
            override fun playFromSearch(query: String) = Unit
            override fun setRemoteVolume(volume: Int) = Unit
        }
    }

    @After
    fun destroyService() {
        service.destroy()
        PlaybackService.controls = null
        PlaybackService.end()
    }

    @Test
    fun recentItemPlaysOnceTheServiceIsInTheForeground() {
        assertFalse(PlaybackService.isForeground)
        mediaControls.onPlayFromMediaId("resume", null)
        assertTrue(plays.isEmpty())

        startService()
        startService()
        assertEquals(listOf(true), plays)
    }

    @Test
    fun pauseCancelsAPlayWaitingForServiceStartup() {
        mediaControls.onPlay()
        mediaControls.onPause()
        startService()
        assertTrue(plays.isEmpty())
    }

    @Test
    fun expandedNotificationCentersTransportBetweenWorkingLikeAndRepeatActions() {
        val player = service.get()
        PlaybackService.update(player, track)
        val notification = shadowOf(player).lastForegroundNotification
        val actions = notification.actions
        assertEquals(
            listOf(R.string.df_like, R.string.df_previous, R.string.df_pause, R.string.df_next, R.string.df_repeat_song)
                .map(player::getString),
            actions.map { it.title.toString() },
        )
        assertEquals(
            listOf(R.drawable.df_ic_like, R.drawable.df_ic_previous, R.drawable.df_ic_pause, R.drawable.df_ic_next,
                R.drawable.df_ic_repeat),
            actions.map { it.getIcon().resId },
        )
        assertEquals(listOf(1, 2, 3), notification.extras.getIntArray(Notification.EXTRA_COMPACT_ACTIONS)?.toList())
        actions.first().actionIntent.send()
        val repeatAction = actions.last().actionIntent
        repeatAction.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true), likes)
        assertEquals(listOf(true), repeats)
        val session = ReflectionHelpers.getField<MediaSessionCompat>(player, "session")
        val repeatOn = session.controller.playbackState.customActions.last()
        assertEquals(R.drawable.df_ic_repeat_one, repeatOn.icon)
        assertEquals(player.getString(R.string.df_repeat_off), repeatOn.name)

        repeatAction.send()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(true, false), repeats)
        assertEquals(R.drawable.df_ic_repeat, session.controller.playbackState.customActions.last().icon)
    }

    private fun startService() {
        val player = service.get()
        player.onStartCommand(Intent(player, PlaybackService::class.java), 0, 1)
    }
}
