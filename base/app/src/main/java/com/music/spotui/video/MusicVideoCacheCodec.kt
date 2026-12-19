package com.music.spotui.video

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Bumped when the search finds clips it missed before (Spotify-confirmed label uploads, "$" names),
 * refuses ones it wrongly took (artist, title, other versions, length: MusicVideoMatch), or changes
 * cache identity validation (v4 stores and checks track title/artist so crossfade-mismatched clips
 * written by older builds are invalidated immediately).
 */
internal const val MUSIC_VIDEO_MATCH_RULES = 4

private val WHITESPACE_RUN = Regex("\\s+")

internal fun normalizeTrackMeta(value: String): String =
    value.trim().replace(WHITESPACE_RUN, " ").lowercase(Locale.ROOT)

internal fun trackMetaMatches(
    storedTitle: String,
    storedArtist: String,
    requestedTitle: String,
    requestedArtist: String,
): Boolean {
    val sTitle = normalizeTrackMeta(storedTitle)
    val sArtist = normalizeTrackMeta(storedArtist)
    val rTitle = normalizeTrackMeta(requestedTitle)
    val rArtist = normalizeTrackMeta(requestedArtist)
    return sTitle.isNotEmpty() && sArtist.isNotEmpty() && sTitle == rTitle && sArtist == rArtist
}

internal sealed interface CachedMusicVideo {
    data class Ready(
        val videoUrl: String,
        val map: AudioAlign.TimeMap,
        val mapComplete: Boolean,
    ) : CachedMusicVideo

    data class Unavailable(val at: Long) : CachedMusicVideo
}

internal fun encodeMusicVideoCache(
    title: String,
    artist: String,
    entry: CachedMusicVideo,
    rules: Int = MUSIC_VIDEO_MATCH_RULES,
): JSONObject {
    val o = JSONObject()
        .put("rules", rules)
        .put("title", title)
        .put("artist", artist)
    when (entry) {
        is CachedMusicVideo.Ready -> {
            o.put("video", entry.videoUrl)
                .put("score", entry.map.score)
                .put("complete", entry.mapComplete)
                .put("segments", JSONArray().apply {
                    entry.map.segments.forEach {
                        put(JSONObject().put("from", it.songStartMs).put("to", it.songEndMs).put("offset", it.offsetMs))
                    }
                })
        }
        is CachedMusicVideo.Unavailable -> {
            o.put("none", true).put("at", entry.at)
        }
    }
    return o
}

internal fun decodeMusicVideoCache(
    o: JSONObject,
    title: String,
    artist: String,
    nowMs: Long,
    noneTtlMs: Long,
    minScore: Double,
    minRules: Int = MUSIC_VIDEO_MATCH_RULES,
): CachedMusicVideo? {
    if (o.optInt("rules") < minRules) return null
    if (!trackMetaMatches(o.optString("title"), o.optString("artist"), title, artist)) return null
    if (o.optBoolean("none")) {
        val at = o.optLong("at")
        return if (nowMs - at < noneTtlMs) CachedMusicVideo.Unavailable(at) else null
    }
    val score = o.getDouble("score")
    require(score.isFinite() && score >= minScore)
    val jsonSegments = o.getJSONArray("segments")
    val segments = (0 until jsonSegments.length()).map { i ->
        val s = jsonSegments.getJSONObject(i)
        AudioAlign.Segment(s.getLong("from"), s.getLong("to"), s.getLong("offset"))
    }
    require(segments.isNotEmpty())
    require(segments.all { it.songStartMs >= 0 && it.songEndMs > it.songStartMs })
    require(segments.zipWithNext().all { (a, b) -> a.songEndMs <= b.songStartMs })
    val video = o.getString("video")
    require(video.isNotBlank())
    return CachedMusicVideo.Ready(video, AudioAlign.TimeMap(segments, score), mapComplete = o.optBoolean("complete"))
}

internal fun isMusicVideoCacheExpired(
    o: JSONObject,
    nowMs: Long,
    noneTtlMs: Long,
    minRules: Int = MUSIC_VIDEO_MATCH_RULES,
): Boolean = o.optInt("rules") < minRules || (o.optBoolean("none") && nowMs - o.optLong("at") >= noneTtlMs)
