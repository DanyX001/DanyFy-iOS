package com.music.spotui.data.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateReadPacerTest {
    @Test
    fun multipleSlicesShareThePlaybackBudget() = runTest {
        val pacer = UpdateReadPacer({ true }, { false }) { testScheduler.currentTime }
        val reads = (1..4).map {
            async {
                val bytes = pacer.bytesToRead(65_536)
                bytes to testScheduler.currentTime
            }
        }
        assertEquals(listOf(0L, 32L, 64L, 96L), reads.map { it.await().second })
        assertEquals(List(4) { 8192 }, reads.map { it.await().first })
    }

    @Test
    fun buffersGetPriorityAndPausingMusicRestoresDownloadSpeed() = runTest {
        var active = true
        val pacer = UpdateReadPacer({ active }, { true }) { testScheduler.currentTime }
        assertEquals(8192, pacer.bytesToRead(65_536))
        assertEquals(8192, pacer.bytesToRead(65_536))
        assertEquals(250L, testScheduler.currentTime)
        active = false
        assertEquals(65_536, pacer.bytesToRead(65_536))
        assertEquals(250L, testScheduler.currentTime)
    }
}
