/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import com.danyfy.api.ItemKind
import com.danyfy.api.NowPlaying
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NativeSkipOrderTest {
    @Test fun previousAfterANextBurstIncludesTracksThatNeverStarted() {
        val order = NativeSkipOrder()
        order.confirm(track("one"))
        assertEquals("two", order.step(1, upcoming = listOf(item("two"), item("three"), item("four")))?.track?.item?.name)
        assertEquals("three", order.step(1)?.track?.item?.name)
        val target = order.step(1)
        assertEquals("four", target?.track?.item?.name)
        order.confirm(track("two"))
        assertSame(target, order.target)
        order.confirm(track("four"))
        assertNull(order.target)
        assertEquals("three", order.step(-1)?.track?.item?.name)
        assertEquals("two", order.step(-1)?.track?.item?.name)
    }

    @Test fun previousFromAMidPlaylistPickUsesQueueOrderAndStopsAtTheStart() {
        val order = NativeSkipOrder()
        order.confirm(track("three"))
        assertEquals("two", order.step(-1, preceding = listOf(item("two"), item("one")))?.track?.item?.name)
        assertEquals("one", order.step(-1)?.track?.item?.name)
        assertNull(order.step(-1))
        assertEquals("one", order.target?.track?.item?.name)
        order.confirm(track("one"))
        assertNull(order.step(-1))
    }

    @Test fun tapsInOppositeDirectionsUseTheSameQueueSnapshot() {
        val order = NativeSkipOrder()
        order.confirm(track("two"))
        assertEquals("three", order.step(1, preceding = listOf(item("one")), upcoming = listOf(item("three")))?.track?.item?.name)
        assertEquals("two", order.step(-1)?.track?.item?.name)
        assertEquals("one", order.step(-1)?.track?.item?.name)
    }

    @Test fun aNewNativePredecessorOverridesTheSavedWindow() {
        val order = NativeSkipOrder()
        order.confirm(track("one"))
        order.step(1, upcoming = listOf(item("three")))
        order.confirm(track("three"))
        assertEquals("two", order.step(-1, preceding = listOf(item("two")))?.track?.item?.name)
    }

    @Test fun aMatchingLoadCanConfirmWithANormalizedContextWithoutKeepingTheOldWindow() {
        val order = NativeSkipOrder()
        order.confirm(track("one"))
        order.step(1, upcoming = listOf(item("two")))
        order.confirm(track("two").copy(contextUri = "spotify:playlist:replacement"))
        assertNull(order.target)
        assertNull(order.step(-1))
    }

    private fun track(label: String) = NativeSkipOrder.Track(item(label), "spotify:playlist:test")
    private fun item(label: String) = NowPlaying(
        kind = ItemKind.TRACK,
        uri = "spotify:track:$label",
        uid = null,
        name = label,
        artists = emptyList(),
        album = null,
        imageUrl = null,
        durationMs = 180_000L,
    )
}
