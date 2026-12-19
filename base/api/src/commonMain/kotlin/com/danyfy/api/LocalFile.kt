package com.danyfy.api

/**
 * A "local file" of a Spotify playlist: a song the user's desktop app added from its own disk.
 * Spotify keeps only its tags, in the uri: `spotify:local:{artist}:{album}:{title}:{seconds}`,
 * URL-encoded (a space is `+`, a colon `%3A`), any part possibly empty.
 */
object LocalFile {
    const val PREFIX = "spotify:local:"

    fun isLocal(uri: Uri): Boolean = uri.startsWith(PREFIX)

    /**
     * The row for [uri], or null when it is not a local file. [uid] is the playlist row's id.
     * It is not playable from Spotify (the file lives on another device), hence `playable = false`.
     */
    fun track(uri: Uri, uid: String? = null): Track? {
        if (!isLocal(uri)) return null
        val parts = uri.removePrefix(PREFIX).split(':')
        fun decode(s: String) = decodeFormUrlComponent(s)
        fun part(i: Int) = decode(parts.getOrNull(i).orEmpty())
        val artist = part(0)
        val album = part(1)
        // A title is the last-but-one part; an unencoded colon in it must not shift the duration.
        val seconds = parts.lastOrNull()?.toLongOrNull()
        val title = if (parts.size >= 4 && seconds != null) parts.subList(2, parts.size - 1).joinToString(":") { decode(it) } else part(2)
        return Track(
            uri = uri,
            name = title,
            durationMs = (seconds ?: 0L) * 1000,
            artists = if (artist.isBlank()) emptyList() else listOf(ArtistRef("", artist)),
            album = if (album.isBlank()) null else AlbumRef("", album),
            playable = false,
            uid = uid,
        )
    }

    /** Multiplatform equivalent of `URLDecoder.decode(s, "UTF-8")` (keeps [s] intact on malformed escapes). */
    private fun decodeFormUrlComponent(s: String): String {
        if ('%' !in s && '+' !in s) return s
        val out = ByteArray(s.length)
        var size = 0
        var i = 0
        while (i < s.length) {
            when (val ch = s[i]) {
                '+' -> {
                    out[size++] = ' '.code.toByte()
                    i++
                }
                '%' -> {
                    if (i + 2 >= s.length) return s
                    val hi = hexDigit(s[i + 1])
                    val lo = hexDigit(s[i + 2])
                    if (hi < 0 || lo < 0) return s
                    out[size++] = ((hi shl 4) or lo).toByte()
                    i += 3
                }
                else -> {
                    val bytes = ch.toString().encodeToByteArray()
                    if (size + bytes.size > out.size) {
                        return decodeSlow(s)
                    }
                    bytes.copyInto(out, destinationOffset = size)
                    size += bytes.size
                    i++
                }
            }
        }
        return out.decodeToString(0, size)
    }

    private fun decodeSlow(s: String): String {
        val bytes = ArrayList<Byte>(s.length * 2)
        var i = 0
        while (i < s.length) {
            when (val ch = s[i]) {
                '+' -> { bytes.add(' '.code.toByte()); i++ }
                '%' -> {
                    if (i + 2 >= s.length) return s
                    val hi = hexDigit(s[i + 1])
                    val lo = hexDigit(s[i + 2])
                    if (hi < 0 || lo < 0) return s
                    bytes.add(((hi shl 4) or lo).toByte())
                    i += 3
                }
                else -> {
                    for (b in ch.toString().encodeToByteArray()) bytes.add(b)
                    i++
                }
            }
        }
        return bytes.toByteArray().decodeToString()
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
