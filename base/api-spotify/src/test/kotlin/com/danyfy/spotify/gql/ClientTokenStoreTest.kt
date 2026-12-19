/* SPDX-License-Identifier: GPL-3.0-only */
package com.danyfy.spotify.gql

import com.danyfy.spotify.bridge.Bridge
import com.danyfy.spotify.bridge.BridgeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The client token is minted once and reused by the next launch (a new SpotifyHttp) from the host's store. */
class ClientTokenStoreTest {
    /** Answers the page's token.get as the bridge would. */
    private class TokenHost(val clientId: String) : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        override suspend fun evaluate(script: String) {
            val m = Regex("""DanyFy\.call\((\d+), "([^"]+)", (.*)\)\.catch""").find(script) ?: return
            val value = """{"accessToken":"web","expiresAtMs":${System.currentTimeMillis() + 3_600_000},"clientId":"$clientId","appVersion":"1.0","isAnonymous":false}"""
            messages.emit("""{"type":"result","id":${m.groupValues[1]},"ok":true,"value":$value}""")
        }
    }

    private class MemoryStore : ClientTokenStore {
        val saved = HashMap<String, String>()
        override fun load(deviceId: String) = saved[deviceId]
        override fun save(deviceId: String, text: String) { saved[deviceId] = text }
    }

    private var mints = 0
    private val sentTokens = mutableListOf<String>()
    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val r = chain.request()
        val body = if (r.url.host == "clienttoken.spotify.com") {
            mints++
            """{"granted_token":{"token":"ct$mints","expires_after_seconds":1209600}}"""
        } else { sentTokens += r.header("client-token").orEmpty(); "{}" }
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
    }).build()

    private fun launch(store: ClientTokenStore, scope: CoroutineScope, device: String = "dev1", clientId: String = "c1") =
        SpotifyHttp(http, Bridge(TokenHost(clientId), scope), deviceId = device, tokenStore = store)

    /*
     * It failed now and then: the page's answer to token.get was posted before the bridge's
     * collector had subscribed (it was launched on another thread), so the answer was lost and the
     * send waited out the call's 20 s timeout. The bridge now listens from its construction
     * (BridgeMessagesTest); the whole test is bounded well below that timeout, so a lost answer
     * fails here at once instead of hanging the run.
     */
    @Test fun aTokenKeptOnDiskIsNotMintedAgain() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { withTimeout(TEST_BOUND_MS) {
            val store = MemoryStore()
            launch(store, scope).send("GET", "https://api-partner.spotify.com/x")
            launch(store, scope).send("GET", "https://api-partner.spotify.com/x")
            assertEquals(1, mints, "the second launch reuses the stored token")
            assertEquals(listOf("ct1", "ct1"), sentTokens)
            // Another device id, or a token minted for another client id, is minted afresh.
            launch(store, scope, device = "dev2").send("GET", "https://api-partner.spotify.com/x")
            assertEquals(2, mints)
            // The web token kept from the last launch is used until it ends; once it has, the page's
            // new one (another client id) gets a client token of its own.
            store.save("dev1-web", "")
            launch(store, scope, clientId = "c2").send("GET", "https://api-partner.spotify.com/x")
            assertEquals(3, mints)
        } } finally { scope.cancel() }
    }

    @Test fun nearExpiryWebTokenFromBridgeDoesNotStormTokenGetPerRequest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var tokenGetCalls = 0
        val nearExpiryHost = object : BridgeHost {
            override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
            override suspend fun evaluate(script: String) {
                val m = Regex("""DanyFy\.call\((\d+), "([^"]+)", (.*)\)\.catch""").find(script) ?: return
                tokenGetCalls++
                // 30 s left (< 60 s threshold, > 5 s min valid): WebView still holds its current token.
                val value = """{"accessToken":"web-expiring","expiresAtMs":${System.currentTimeMillis() + 30_000},"clientId":"c1","appVersion":"1.0","isAnonymous":false}"""
                messages.emit("""{"type":"result","id":${m.groupValues[1]},"ok":true,"value":$value}""")
            }
        }
        try { withTimeout(TEST_BOUND_MS) {
            val client = SpotifyHttp(http, Bridge(nearExpiryHost, scope), deviceId = "dev-near", tokenStore = MemoryStore())
            // Simulate multiple consecutive credentials() + send() calls during the last 60 s before expiry.
            repeat(6) {
                client.credentials()
                client.send("GET", "https://api-partner.spotify.com/x")
            }
            assertEquals(1, tokenGetCalls, "near-expiry still-valid web token must back off instead of polling bridge per call")
            // An explicit forceRefresh (after a real 401) must still query the bridge immediately.
            client.credentials(forceRefresh = true)
            assertEquals(2, tokenGetCalls)
        } } finally { scope.cancel() }
    }

    private companion object {
        /** Each send answers in milliseconds here; a lost page answer would wait 20 s. */
        const val TEST_BOUND_MS = 5_000L
    }
}
