package com.music.spotui.di

import com.danyfy.engine.Cluster
import com.danyfy.engine.ClusterDevice
import com.danyfy.spotify.bridge.BridgeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdResumePolicyTest {
    private fun cluster(
        activeDeviceId: String? = null,
        trackUri: String? = null,
        contextUri: String? = null,
        positionMs: Long = 0L,
    ) = Cluster(
        activeDeviceId = activeDeviceId,
        devices = listOf(ClusterDevice(id = "self-dev", name = "Phone", type = "Computer")),
        trackUri = trackUri,
        contextUri = contextUri,
        paused = true,
        positionMs = positionMs,
        timestampMs = 0L,
        durationMs = 180_000L,
    )

    @Test
    fun claimsInactiveClusterWhenSessionPresent() {
        val c = cluster(
            activeDeviceId = null,
            trackUri = "spotify:track:5rmaqVw5NzTkiiRkcwqc6e",
            contextUri = "spotify:playlist:P1",
        )
        assertTrue(ColdResumePolicy.shouldClaimCluster(playsElsewhere = false, cluster = c, selfDeviceId = "self-dev"))
        assertFalse(
            ColdResumePolicy.shouldClaimCluster(
                playsElsewhere = false,
                cluster = cluster(activeDeviceId = "self-dev", trackUri = "spotify:track:t1"),
                selfDeviceId = "self-dev",
            ),
        )
        assertFalse(
            ColdResumePolicy.shouldClaimCluster(
                playsElsewhere = false,
                cluster = cluster(activeDeviceId = null, trackUri = null, contextUri = null),
                selfDeviceId = "self-dev",
            ),
        )
    }

    @Test
    fun picksClusterThenLocalPlayThenRestoredTargetSkippingAds() {
        val fromCluster = ColdResumePolicy.pickColdResumeTarget(
            cluster = cluster(
                activeDeviceId = null,
                trackUri = "spotify:track:5rmaqVw5NzTkiiRkcwqc6e",
                contextUri = "spotify:playlist:P1",
                positionMs = 42_000L,
            ),
            lastLocalPlay = AdRecoveryTarget("spotify:playlist:P1", "spotify:track:5rmaqVw5NzTkiiRkcwqc6e", index = 7, shuffle = true),
            restoredTarget = RestoredTrackTarget("spotify:playlist:P2", "spotify:track:old", positionMs = 5_000L),
        )!!
        assertEquals("spotify:playlist:P1", fromCluster.contextUri)
        assertEquals("spotify:track:5rmaqVw5NzTkiiRkcwqc6e", fromCluster.trackUri)
        assertEquals(7, fromCluster.index)
        assertEquals(true, fromCluster.shuffle)
        assertEquals(42_000L, fromCluster.positionMs)

        val fromRestored = ColdResumePolicy.pickColdResumeTarget(
            cluster = cluster(activeDeviceId = null, trackUri = "spotify:ad:1", contextUri = null),
            lastLocalPlay = null,
            restoredTarget = RestoredTrackTarget("spotify:playlist:P2", "spotify:track:restored", positionMs = 19_500L),
        )!!
        assertEquals("spotify:playlist:P2", fromRestored.contextUri)
        assertEquals("spotify:track:restored", fromRestored.trackUri)
        assertEquals(19_500L, fromRestored.positionMs)

        assertNull(
            ColdResumePolicy.pickColdResumeTarget(
                cluster = cluster(activeDeviceId = null, trackUri = "spotify:ad:1", contextUri = "spotify:ad:2"),
                lastLocalPlay = null,
                restoredTarget = RestoredTrackTarget("spotify:ad:3", null),
            ),
        )
    }

    @Test
    fun failedTransferSkipsLoadWaitImmediatelyWithoutStalling() = runBlocking {
        var waited = false
        var failedMsg: String? = null
        val claimed = ColdResumePolicy.claimClusterBeforeCommand(
            shouldClaim = true,
            transfer = { error("HTTP 500") },
            awaitActiveNow = { waited = true },
            onFailure = { failedMsg = it.message },
        )
        assertFalse(claimed)
        assertFalse("must not wait 6s on LOAD_WAIT_MS when transfer failed", waited)
        assertEquals("HTTP 500", failedMsg)
    }

    @Test
    fun transferRetriesAfterTheSpotifyPageReloads() = runBlocking {
        val ready = MutableStateFlow(false)
        var attempts = 0
        ColdResumePolicy.transferWhenPageReady(ready, isCurrent = { true }) {
            if (++attempts == 1) {
                launch { ready.value = true }
                throw BridgeException("not ready")
            }
            assertTrue(ready.value)
        }
        assertEquals(2, attempts)
    }

    @Test
    fun aSupersededTransferDoesNotRetryWhenThePageReturns() = runBlocking {
        val ready = MutableStateFlow(false)
        var attempts = 0
        val result = runCatching {
            ColdResumePolicy.transferWhenPageReady(ready, isCurrent = { false }) {
                attempts++
                launch { ready.value = true }
                throw BridgeException("not ready")
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, attempts)
    }

    @Test
    fun dropRecoveryExtrapolatesPositionAndBuildsPlanForActivePlaybackOnly() {
        assertEquals(
            138_000L,
            DropRecoveryPolicy.computeLivePositionMs(
                positionMs = 120_000L,
                playing = true,
                elapsedMs = 18_000L,
                durationMs = 216_000L,
            ),
        )
        assertEquals(
            215_000L,
            DropRecoveryPolicy.computeLivePositionMs(
                positionMs = 214_500L,
                playing = true,
                elapsedMs = 5_000L,
                durationMs = 216_000L,
            ),
        )
        assertEquals(
            40_000L,
            DropRecoveryPolicy.computeLivePositionMs(
                positionMs = 40_000L,
                playing = false,
                elapsedMs = 15_000L,
                durationMs = 216_000L,
            ),
        )

        val now = com.danyfy.engine.NativeEngine.Now(
            uri = "spotify:track:2vdt2d2siW2kIfFfCpEVsN",
            name = "Больно",
            artists = "NYUSHA",
            album = "Выбирать чудо",
            imageUrl = null,
            durationMs = 216_000L,
            playing = true,
            positionMs = 100_000L,
            atMs = 1_000L,
            contextUri = "spotify:playlist:P1",
        )
        val localPlay = AdRecoveryTarget(
            contextUri = "spotify:playlist:P1",
            trackUri = "spotify:track:2vdt2d2siW2kIfFfCpEVsN",
            index = 3,
            order = listOf("spotify:track:a", "spotify:track:2vdt2d2siW2kIfFfCpEVsN"),
            shuffle = true,
        )
        val plan = DropRecoveryPolicy.buildResumePlan(
            now = now,
            clockMs = 39_000L,
            lastLocalPlay = localPlay,
            mirrors = false,
            playsElsewhere = false,
            enabled = true,
            recoveringAd = false,
            watchActive = false,
        )!!
        assertEquals("spotify:playlist:P1", plan.contextUri)
        assertEquals("spotify:track:2vdt2d2siW2kIfFfCpEVsN", plan.trackUri)
        assertEquals(1, plan.index)
        assertEquals(listOf("spotify:track:a", "spotify:track:2vdt2d2siW2kIfFfCpEVsN"), plan.order)
        assertEquals(false, plan.shuffle)
        assertEquals(138_000L, plan.positionMs)

        // Paused, mirroring, ad-recovering, or ad tracks must NOT auto-resume on drop.
        assertNull(DropRecoveryPolicy.buildResumePlan(now.copy(playing = false, buffering = false), 39_000L, localPlay, false, false, true, false, false))
        assertNull(DropRecoveryPolicy.buildResumePlan(now.copy(uri = "spotify:ad:1"), 39_000L, localPlay, false, false, true, false, false))
        assertNull(DropRecoveryPolicy.buildResumePlan(now, 39_000L, localPlay, mirrors = true, playsElsewhere = false, enabled = true, recoveringAd = false, watchActive = false))
    }

    @Test
    fun isRecoverablePlayerFailureIncludesIoTimeoutsAndParsingErrorsWithout429OrFatalDrm() {
        assertTrue(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT"))
        assertTrue(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_IO_UNSPECIFIED"))
        assertTrue(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_TIMEOUT"))
        assertTrue(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_PARSING_CONTAINER_MALFORMED"))
        assertTrue(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_DRM_CONTENT_ERROR"))

        assertFalse(DropRecoveryPolicy.isRecoverablePlayerFailure("player: 429 Too Many Requests"))
        assertFalse(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_DRM_SCHEME_UNSUPPORTED"))
        assertFalse(DropRecoveryPolicy.isRecoverablePlayerFailure("player: ERROR_CODE_DRM_PROVISIONING_FAILED"))
        assertFalse(DropRecoveryPolicy.isRecoverablePlayerFailure("dealer: disconnected"))
    }

    @Test
    fun awaitRecoveryWindowWakesEarlyOnNetworkHandoffAndWaitsWhileOffline() = runBlocking {
        val wake = MutableStateFlow(0L)
        val t0 = System.currentTimeMillis()
        val emitter = launch {
            delay(40)
            wake.value = 1L
        }
        var awaitOnlineCalls = 0
        DropRecoveryPolicy.awaitRecoveryWindow(
            backoffMs = 5_000L,
            networkWake = wake,
            isOnline = { true },
            awaitOnline = { awaitOnlineCalls++ },
        )
        emitter.join()
        assertTrue("expected early wake before 5s backoff", System.currentTimeMillis() - t0 < 1_500L)
        assertEquals(0, awaitOnlineCalls)

        var online = false
        DropRecoveryPolicy.awaitRecoveryWindow(
            backoffMs = 0L,
            networkWake = wake,
            isOnline = { online },
            awaitOnline = {
                awaitOnlineCalls++
                online = true
            },
        )
        assertEquals(1, awaitOnlineCalls)
        assertTrue(online)
    }
}
