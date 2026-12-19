// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
package com.danyfy

import android.content.Intent
import android.net.Uri

internal object SpotifyLinks {
    private val playerHosts = setOf("open.spotify.com", "spotify.com", "www.spotify.com", "play.spotify.com")
    private val shortHosts = setOf("spotify.link", "spoti.fi")
    private val sharedUrl = Regex("""https://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val item = Regex("""/(?:intl-[a-z-]+/)?(track|album|playlist|artist|show|episode)/([A-Za-z0-9]{22})/?""")
    private val blend = Regex("""/(?:intl-[a-z-]+/)?blend/(?:taste-match|invitation)/[A-Za-z0-9]+/?""")

    fun fromIntent(intent: Intent): Uri? = when (intent.action) {
        Intent.ACTION_VIEW -> webLink(intent.data)
        Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { text ->
            sharedUrl.findAll(text).firstNotNullOfOrNull { match ->
                webLink(Uri.parse(match.value.trimEnd('.', ',', '!', '?', ')', ']', '}')))
            }
        }
        else -> null
    }

    fun webLink(uri: Uri?): Uri? {
        if (uri == null || !uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.encodedAuthority?.lowercase() ?: return null
        return uri.normalizeScheme().takeIf { host in playerHosts || host in shortHosts }
    }

    fun itemUri(uri: Uri): String? {
        if (uri.host?.lowercase() !in playerHosts) return null
        val match = item.matchEntire(uri.encodedPath.orEmpty()) ?: return null
        return "spotify:${match.groupValues[1]}:${match.groupValues[2]}"
    }

    fun isShortLink(uri: Uri): Boolean =
        uri.host?.lowercase() in shortHosts && uri.encodedPath.orEmpty().length > 1

    fun opensInDanyFy(uri: Uri): Boolean =
        itemUri(uri) != null || isShortLink(uri) ||
            (uri.host?.lowercase() in playerHosts && blend.matches(uri.encodedPath.orEmpty()))

    fun playerLink(uri: Uri): Uri =
        if (isShortLink(uri)) uri.buildUpon().encodedAuthority(uri.host?.lowercase()).build()
        else uri.buildUpon().encodedAuthority("open.spotify.com").build()
}
