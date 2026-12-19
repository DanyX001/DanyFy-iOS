/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import com.danyfy.api.NowPlaying

/** A cursor over the playback order, held steady while taps are still arriving. */
internal class NativeSkipOrder {
    data class Track(val item: NowPlaying, val contextUri: String?)
    class Target(val track: Track, val ahead: Boolean)

    private var confirmed: Track? = null
    private var order: List<Track> = emptyList()
    private var currentIndex = -1
    private var selected = -1
    var target: Target? = null
        private set

    fun isCurrent(item: NowPlaying, contextUri: String?): Boolean =
        confirmed?.let { it.contextUri == contextUri && same(it.item, item) } == true

    fun confirm(track: Track) {
        val requested = target
        if (requested != null && !same(requested.track.item, track.item)) return
        currentIndex = when {
            confirmed?.contextUri != track.contextUri -> -1
            requested != null -> selected
            same(order.getOrNull(currentIndex), track) -> currentIndex
            else -> order.indices.singleOrNull { same(order[it], track) } ?: -1
        }
        if (currentIndex < 0) order = emptyList()
        confirmed = track
        cancel()
    }

    fun step(
        direction: Int,
        preceding: List<NowPlaying> = emptyList(),
        upcoming: List<NowPlaying> = emptyList(),
        fallbackBefore: List<NowPlaying> = emptyList(),
    ): Target? {
        val current = confirmed ?: return null
        if (target == null) {
            // When this track was reached by a jump, the items skipped over are still its predecessors.
            val savedBefore = order.take(currentIndex.coerceAtLeast(0)).asReversed().map { it.item }
            val before = when {
                preceding.isEmpty() -> savedBefore.ifEmpty { fallbackBefore }
                savedBefore.size > preceding.size && preceding.indices.all { same(savedBefore[it], preceding[it]) } -> savedBefore
                else -> preceding
            }
            currentIndex = before.size
            order = before.asReversed().map { Track(it, current.contextUri) } +
                current + upcoming.map { Track(it, current.contextUri) }
            selected = currentIndex
        }
        val next = (selected + direction).coerceIn(order.indices)
        if (next == selected) return null
        selected = next
        return Target(order[next], ahead = next > currentIndex).also { target = it }
    }

    fun cancel() {
        target = null
        selected = -1
    }

    fun reset() {
        cancel()
        confirmed = null
        order = emptyList()
        currentIndex = -1
    }

    private fun same(a: Track?, b: Track): Boolean =
        a != null && a.contextUri == b.contextUri && same(a.item, b.item)

    private fun same(a: NowPlaying, b: NowPlaying): Boolean =
        a.uri == b.uri && (a.uid == null || b.uid == null || a.uid == b.uid)
}
