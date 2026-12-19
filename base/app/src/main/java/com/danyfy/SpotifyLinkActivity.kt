// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
package com.danyfy

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.danyfy.engine.R
import com.music.spotui.data.AppLanguage

class SpotifyLinkActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrapBaseContext(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = SpotifyLinks.fromIntent(intent)
        if (link == null) {
            showUnavailable()
            return
        }
        val danyfy = if (SpotifyLinks.opensInDanyFy(link)) {
            Intent(Intent.ACTION_VIEW, link, this, MainActivity::class.java)
        } else null
        val spotify = spotifyIntent(link, danyfy != null)
        val target = if (danyfy != null && spotify != null) {
            // Supply both targets so the chooser uses them even when Android routes the link here by default.
            Intent.createChooser(danyfy, null)
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(spotify))
                .putExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, false)
        } else {
            danyfy ?: spotify
        }
        if (target == null) showUnavailable() else open(target)
    }

    private fun spotifyIntent(link: Uri, danyfyCanOpen: Boolean): Intent? {
        val view = Intent(Intent.ACTION_VIEW, link)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage("com.spotify.music")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (view.resolveActivity(packageManager) != null) return view
        // The current Spotify app can handle older player URLs under its canonical host.
        if (!danyfyCanOpen || SpotifyLinks.isShortLink(link)) return null
        val canonical = SpotifyLinks.playerLink(link)
        if (canonical == link) return null
        view.data = canonical
        return view.takeIf { it.resolveActivity(packageManager) != null }
    }

    private fun open(target: Intent) {
        try {
            startActivity(target)
            finish()
        } catch (_: ActivityNotFoundException) {
            showUnavailable()
        }
    }

    private fun showUnavailable() {
        Toast.makeText(this, R.string.spotify_link_picker_unavailable, Toast.LENGTH_SHORT).show()
        finish()
    }
}
