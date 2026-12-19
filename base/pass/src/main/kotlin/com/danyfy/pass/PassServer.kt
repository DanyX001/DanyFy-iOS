package com.danyfy.pass

import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The receiving side: listens on the local network for one transfer, for [lifetimeMs] at most,
 * and shows [invite] as a QR code meanwhile. A request that does not open with this invitation's
 * key and token is refused; the first good one ends it. [onPayload] applies what came and answers
 * whether it worked; [onDone] is told once, with the payload or null (stopped, timed out).
 */
class PassServer(
    private val deviceName: String,
    private val onPayload: (PassPayload) -> Boolean,
    private val lifetimeMs: Long = 10 * 60_000L,
    private val onDone: (PassPayload?) -> Unit = {},
    host: String? = PassInvite.localAddress(),
) {
    private val keys = PassCrypto.keyPair()
    private val token = PassCrypto.randomBytes(16)
    private val address = host ?: throw IllegalStateException("no local network")
    private val server = ServerSocket().apply { reuseAddress = true; soTimeout = 1_000; bind(InetSocketAddress(InetAddress.getByName(address), 0)) }
    private val over = AtomicBoolean(false)

    val invite = PassInvite(address, server.localPort, keys.public.encoded, token, deviceName)

    fun start(): PassServer {
        Thread({ serve() }, "pass-server").apply { isDaemon = true; start() }
        return this
    }

    fun stop() { if (over.compareAndSet(false, true)) { runCatching { server.close() }; runCatching { onDone(null) } } }

    private fun serve() {
        val until = System.currentTimeMillis() + lifetimeMs
        while (!over.get() && System.currentTimeMillis() < until) {
            val s = runCatching { server.accept() }.getOrNull() ?: continue
            // Never let a malformed request, socket timeout, or OOM on a weak TV crash the process.
            runCatching { s.use { handle(it) } }
        }
        stop()
    }

    private fun handle(s: Socket) {
        s.soTimeout = 30_000
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        fun answer(code: Int, text: String, contentType: String = "text/plain; charset=utf-8") {
            val body = text.encodeToByteArray()
            val statusText = when (code) {
                200 -> "OK"
                403 -> "Forbidden"
                404 -> "Not Found"
                413 -> "Payload Too Large"
                else -> "Error"
            }
            runCatching {
                out.write("HTTP/1.1 $code $statusText\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
                out.write(body)
                out.flush()
                runCatching { s.shutdownOutput() }
            }
        }
        val request = readLine(input) ?: return
        val headers = generateSequence { readLine(input)?.takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }

        // Browser pairing helper (Option 2 on TV Sign-in): opening http://<tv-ip>:<port> on a phone
        // browser displays the matching verification code and a deep link straight into DanyFy.
        if (request.startsWith("GET / ") || request.startsWith("GET /link ") || request.startsWith("GET /?")) {
            answer(200, browserPairingHtml(invite), contentType = "text/html; charset=utf-8")
            return
        }
        if (!request.startsWith("POST /pass ")) return answer(404, "not here")
        val length = headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..MAX_BODY } ?: return answer(413, "too large")
        val body = try {
            ByteArray(length).also { buf ->
                var read = 0
                while (read < length) {
                    val n = input.read(buf, read, length - read)
                    if (n < 0) return
                    read += n
                }
            }
        } catch (_: OutOfMemoryError) {
            return answer(413, "too large for receiver memory")
        }
        val payload = runCatching { decodeSealedPayload(body) }.getOrNull() ?: return answer(403, "refused")
        val ok = runCatching { onPayload(payload) }.getOrDefault(false)
        answer(if (ok) 200 else 500, if (ok) "ok" else "not applied")
        if (ok && over.compareAndSet(false, true)) {
            // Brief settle after shutdownOutput() so the sender finishes reading HTTP 200 before
            // the server socket closes and the receiver transitions into the signed-in UI.
            runCatching { Thread.sleep(150L) }
            runCatching { server.close() }
            runCatching { onDone(payload) }
        }
    }

    /**
     * Parses `b64(senderKey).b64(nonce).b64(box)` directly from raw bytes without allocating an
     * intermediate full-body UTF-16 String + split copy, cutting peak heap by >60% on low-RAM TVs.
     */
    private fun decodeSealedPayload(body: ByteArray): PassPayload {
        val dot = '.'.code.toByte()
        var dot1 = -1
        var dot2 = -1
        for (i in body.indices) {
            if (body[i] == dot) {
                if (dot1 < 0) dot1 = i
                else { dot2 = i; break }
            }
        }
        require(dot1 > 0 && dot2 > dot1 + 1 && dot2 < body.lastIndex) { "malformed body" }
        val d = Base64.getUrlDecoder()
        val senderKey = d.decode(body.copyOfRange(0, dot1))
        val nonce = d.decode(body.copyOfRange(dot1 + 1, dot2))
        val box = d.decode(body.copyOfRange(dot2 + 1, body.size))
        return PassPayload.of(PassCrypto.open(keys, token, PassCrypto.Sealed(senderKey, nonce, box)))
    }

    private fun readLine(input: InputStream): String? {
        val b = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (b.isEmpty()) null else b.toString()
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            if (b.length > 8_192) return null
            b.append(c.toChar())
        }
    }

    companion object {
        /** Settings, extensions and session: well under this. */
        const val MAX_BODY = 48 * 1024 * 1024

        internal fun browserPairingHtml(invite: PassInvite): String {
            fun esc(s: String) = s
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
            val link = esc(invite.toText())
            val name = esc(invite.name.ifBlank { "DanyFy TV" })
            val code = invite.verificationCode()
            val boxes = code.map { "<span class=\"c\">$it</span>" }.joinToString("")
            return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Sign in on $name · DanyFy</title>
<style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0a0b0f;color:#f5f5f8;font-family:system-ui,-apple-system,sans-serif;padding:24px;box-sizing:border-box}
.card{max-width:420px;width:100%;background:rgba(28,29,36,.88);border:1px solid rgba(255,255,255,.14);border-radius:22px;padding:28px;text-align:center;box-shadow:0 24px 60px rgba(0,0,0,.55)}
h1{margin:0 0 8px;font-size:24px}p{margin:0 0 20px;color:#a0a2ac;font-size:14px;line-height:1.5}
.code{display:flex;gap:8px;justify-content:center;margin:18px 0 24px}
.c{width:42px;height:48px;display:flex;align-items:center;justify-content:center;border-radius:10px;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.18);font-size:20px;font-weight:800}
.btn{display:block;padding:14px 22px;border-radius:999px;background:#fff;color:#0e0f13;text-decoration:none;font-weight:700;font-size:16px}
.note{margin-top:16px;font-size:12px;color:#80828d}
</style></head><body><div class="card">
<h1>Connect to $name</h1>
<p>Confirm this code matches your TV screen, then tap below to open DanyFy and send your sign-in over Wi-Fi.</p>
<div class="code">$boxes</div>
<a class="btn" href="$link">Open in DanyFy App</a>
<p class="note">Encrypted end-to-end on your local Wi-Fi network.</p>
</div></body></html>"""
        }
    }
}

/** The sending side: seals [payload] for [invite] and posts it. Throws with the reason it failed. */
object PassClient {
    fun send(invite: PassInvite, payload: PassPayload) {
        val sealed = PassCrypto.seal(invite.key, invite.token, payload.toBytes())
        val e = Base64.getUrlEncoder().withoutPadding()
        val body = "${e.encodeToString(sealed.senderKey)}.${e.encodeToString(sealed.nonce)}.${e.encodeToString(sealed.box)}".encodeToByteArray()
        // A plain socket: Android's cleartext rule (no http:// to an address without TLS) is for
        // its HTTP clients; the transfer is encrypted end to end on its own.
        val code = Socket().use { s ->
            s.connect(InetSocketAddress(invite.host, invite.port), 8_000)
            s.soTimeout = 60_000
            val out = s.getOutputStream()
            out.write("POST /pass HTTP/1.1\r\nHost: ${invite.host}:${invite.port}\r\nContent-Type: application/octet-stream\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
            out.write(body)
            out.flush()
            val status = s.getInputStream().bufferedReader().readLine().orEmpty()
            status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        }
        if (code != 200) throw java.io.IOException(
            when (code) {
                0 -> "the TV closed the connection (update both devices and try again)"
                403 -> "the other device refused it (its code changed?)"
                413 -> "the transfer was too large for the other device"
                500 -> "the other device could not apply it"
                else -> "HTTP $code"
            },
        )
    }
}
