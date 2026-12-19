package com.music.spotui.video

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicVideoCacheCodecTest {
    private val map = AudioAlign.TimeMap(
        segments = listOf(AudioAlign.Segment(0L, 180_000L, 2_500L)),
        score = 0.88,
    )
    private val ready = CachedMusicVideo.Ready(
        videoUrl = "https://www.youtube.com/watch?v=4NRXx6U8ABQ",
        map = map,
        mapComplete = true,
    )

    @Test fun rejectsLegacyRulesWithoutTrackMetadata() {
        // Simulates a poisoned pre-v4 cache entry written during a crossfade.
        val legacy = JSONObject()
            .put("video", "https://www.youtube.com/watch?v=m4_9TFeMfJE")
            .put("score", 0.92)
            .put("complete", true)
            .put("rules", 3)
            .put("segments", JSONArray().put(JSONObject().put("from", 0L).put("to", 180_000L).put("offset", 0L)))

        assertNull(
            decodeMusicVideoCache(
                o = legacy,
                title = "Blinding Lights",
                artist = "The Weeknd",
                nowMs = 1_000_000L,
                noneTtlMs = 7 * 86_400_000L,
                minScore = 0.4,
            ),
        )
        assertTrue(isMusicVideoCacheExpired(legacy, nowMs = 1_000_000L, noneTtlMs = 7 * 86_400_000L))
    }

    @Test fun rejectsMismatchedTrackMetadataUnderCurrentRules() {
        val encoded = encodeMusicVideoCache(
            title = "Paint The Town Red",
            artist = "Doja Cat",
            entry = ready,
        )

        assertNull(
            decodeMusicVideoCache(
                o = encoded,
                title = "Blinding Lights",
                artist = "The Weeknd",
                nowMs = 1_000_000L,
                noneTtlMs = 7 * 86_400_000L,
                minScore = 0.4,
            ),
        )
    }

    @Test fun acceptsMatchingMetadataIgnoringCaseAndExtraWhitespace() {
        val encoded = encodeMusicVideoCache(
            title = "Blinding Lights",
            artist = "The Weeknd",
            entry = ready,
        )

        val decoded = decodeMusicVideoCache(
            o = encoded,
            title = "  blinding   lights ",
            artist = "the  weeknd",
            nowMs = 1_000_000L,
            noneTtlMs = 7 * 86_400_000L,
            minScore = 0.4,
        ) as? CachedMusicVideo.Ready

        assertNotNull(decoded)
        assertEquals(ready.videoUrl, decoded!!.videoUrl)
        assertEquals(ready.map.score, decoded.map.score, 1e-6)
        assertEquals(1, decoded.map.segments.size)
        assertTrue(decoded.mapComplete)
        assertFalse(isMusicVideoCacheExpired(encoded, nowMs = 1_000_000L, noneTtlMs = 7 * 86_400_000L))
    }

    @Test fun rejectsBlankStoredOrRequestedMetadata() {
        val missingMeta = encodeMusicVideoCache(title = "", artist = "", entry = ready)
        assertNull(
            decodeMusicVideoCache(
                o = missingMeta,
                title = "Blinding Lights",
                artist = "The Weeknd",
                nowMs = 1_000_000L,
                noneTtlMs = 7 * 86_400_000L,
                minScore = 0.4,
            ),
        )

        val valid = encodeMusicVideoCache(title = "Blinding Lights", artist = "The Weeknd", entry = ready)
        assertNull(
            decodeMusicVideoCache(
                o = valid,
                title = "   ",
                artist = "The Weeknd",
                nowMs = 1_000_000L,
                noneTtlMs = 7 * 86_400_000L,
                minScore = 0.4,
            ),
        )
    }

    @Test fun unavailableEntriesVerifyMetadataAndExpireByTtl() {
        val ttl = 7 * 86_400_000L
        val encoded = encodeMusicVideoCache(
            title = "Blinding Lights",
            artist = "The Weeknd",
            entry = CachedMusicVideo.Unavailable(at = 1_000L),
        )

        val hit = decodeMusicVideoCache(
            o = encoded,
            title = "Blinding Lights",
            artist = "The Weeknd",
            nowMs = 1_000L + ttl - 1L,
            noneTtlMs = ttl,
            minScore = 0.4,
        )
        assertTrue(hit is CachedMusicVideo.Unavailable)
        assertFalse(isMusicVideoCacheExpired(encoded, nowMs = 1_000L + ttl - 1L, noneTtlMs = ttl))

        assertNull(
            decodeMusicVideoCache(
                o = encoded,
                title = "Paint The Town Red",
                artist = "Doja Cat",
                nowMs = 1_000L + 10L,
                noneTtlMs = ttl,
                minScore = 0.4,
            ),
        )
        assertNull(
            decodeMusicVideoCache(
                o = encoded,
                title = "Blinding Lights",
                artist = "The Weeknd",
                nowMs = 1_000L + ttl,
                noneTtlMs = ttl,
                minScore = 0.4,
            ),
        )
        assertTrue(isMusicVideoCacheExpired(encoded, nowMs = 1_000L + ttl, noneTtlMs = ttl))
    }
}
