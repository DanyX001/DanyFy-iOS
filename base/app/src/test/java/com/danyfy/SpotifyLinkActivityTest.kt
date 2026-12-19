// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
package com.danyfy

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SpotifyLinkActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val track = Uri.parse("https://open.spotify.com/intl-fr/track/0123456789AbCdEfGhIjKl?si=abc")
    private val invite = Uri.parse("https://open.spotify.com/playlist/0123456789AbCdEfGhIjKl?si=abc&pt=invite-token")

    @Test
    fun spotifyWebLinksAndSharedTextResolveToThePicker() {
        val web = Intent(Intent.ACTION_VIEW, track).addCategory(Intent.CATEGORY_BROWSABLE)
        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
        for (intent in listOf(web, share)) {
            val destinations = app.packageManager.queryIntentActivities(intent.setPackage(app.packageName), 0)
            assertEquals(listOf(SpotifyLinkActivity::class.java.name), destinations.map { it.activityInfo.name })
        }
    }

    @Test
    fun systemChooserOffersBothAppsWithTheOriginalInvitation() {
        installSpotifyHandler(invite)
        val picker = start(Intent(Intent.ACTION_VIEW, invite))
        val shadow = shadowOf(picker)
        val chooser = shadow.nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertNull(chooser.getCharSequenceExtra(Intent.EXTRA_TITLE))
        assertFalse(chooser.getBooleanExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, true))

        val target = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals(MainActivity::class.java.name, target.component?.className)
        assertEquals(invite, target.data)
        assertEquals(invite, spotifyOption(chooser).data)
        assertNull(shadow.nextStartedActivity)
        assertTrue(picker.isFinishing)
    }

    @Test
    fun sharingTextOffersSpotifyThroughTheSystemChooser() {
        installSpotifyHandler(track)
        val picker = start(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Listen to this song ($track)."))
        val shadow = shadowOf(picker)
        val chooser = shadow.nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)

        val target = spotifyOption(chooser)
        assertEquals("com.spotify.music", target.`package`)
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals(track, target.data)
        assertNull(shadow.nextStartedActivity)
    }

    @Test
    fun legacyLinkKeepsItsOriginalAddressForDanyFyAndUsesSpotifysCanonicalAddress() {
        installSpotifyHandler(invite)
        val legacy = invite.buildUpon().encodedAuthority("play.spotify.com").build()
        val picker = start(Intent(Intent.ACTION_VIEW, legacy))
        val chooser = shadowOf(picker).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(legacy, chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.data)
        assertEquals(invite, spotifyOption(chooser).data)
    }

    @Test
    fun onlyDanyFyCanOpenWhenSpotifyIsAbsent() {
        val picker = start(Intent(Intent.ACTION_VIEW, track))
        val target = shadowOf(picker).nextStartedActivity
        assertEquals(MainActivity::class.java.name, target.component?.className)
        assertEquals("spotify:track:0123456789AbCdEfGhIjKl", SpotifyLinks.itemUri(target.data!!))
    }

    @Test
    fun unrelatedSharedUrlsDoNotOpenAnApp() {
        val picker = start(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://open.spotify.com.example.net/track/0123456789AbCdEfGhIjKl"))
        assertNull(shadowOf(picker).nextStartedActivity)
        assertTrue(picker.isFinishing)
    }

    private fun start(intent: Intent) =
        Robolectric.buildActivity(SpotifyLinkActivity::class.java, intent).setup().get()

    private fun installSpotifyHandler(link: Uri) {
        val spotify = Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage("com.spotify.music")
        val handler = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.spotify.music"
                name = "com.spotify.music.MainActivity"
                exported = true
            }
        }
        shadowOf(app.packageManager).addResolveInfoForIntent(spotify, handler)
    }

    private fun spotifyOption(chooser: Intent): Intent =
        checkNotNull(chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS, Intent::class.java)).single()
}
