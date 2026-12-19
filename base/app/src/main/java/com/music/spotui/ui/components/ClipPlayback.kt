package com.music.spotui.ui.components

import java.util.concurrent.atomic.AtomicInteger

/**
 * How many full-screen video surfaces are on screen (Canvas clip, music video). The seasonal
 * overlay reads it to halve its cadence while a clip is playing: the video already spends the
 * frame budget, and snowflakes stepping at 30 fps instead of 60 look the same.
 */
object ClipPlayback {
    private val active = AtomicInteger(0)

    fun enter() { active.incrementAndGet() }

    fun exit() { active.updateAndGet { if (it > 0) it - 1 else 0 } }

    fun isActive(): Boolean = active.get() > 0
}
