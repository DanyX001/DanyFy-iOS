// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package com.danyfy.engine.android

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.danyfy.engine.Http
import com.danyfy.engine.HttpRequest
import com.danyfy.engine.HttpResponse
import com.danyfy.engine.PlayableMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Wakes pending CDN retry backoffs immediately when Android reports a network handoff or restore. */
object CdnNetworkSignal {
    private val _generation = MutableStateFlow(0L)
    val generation: Long get() = _generation.value

    fun notifyNetworkChanged() {
        _generation.update { it + 1L }
    }

    suspend fun awaitChange(sinceGen: Long) { _generation.first { it != sinceGen } }

    internal suspend fun awaitChangeOrDelay(sinceGen: Long, timeoutMs: Long) {
        if (timeoutMs <= 0L || _generation.value != sinceGen) return
        withTimeoutOrNull(timeoutMs) {
            awaitChange(sinceGen)
        }
    }
}

private class NonRetryableCdnStatusException(val status: Int) : IOException("HTTP $status")

internal class CancelledAudioException(
    message: String,
    cause: Throwable? = null,
    val fileId: String? = null,
) : InterruptedIOException(message) {
    init { if (cause != null) initCause(cause) }
}

/**
 * Remembers fast vs. stalled/failing CDN hosts across tracks within one player session.
 * A host that fails or stalls past [SLOW_HOST_MS] is deprioritized for [PENALTY_MS] while still
 * staying available as a fallback; resets automatically on Android network changes.
 */
internal class CdnHostPreference(private val nowMs: () -> Long = System::currentTimeMillis) {
    private val penalizedUntil = ConcurrentHashMap<String, Long>()
    @Volatile private var preferredHost: String? = null
    @Volatile private var lastNetworkGen = CdnNetworkSignal.generation

    private fun refreshForNetwork() {
        val gen = CdnNetworkSignal.generation
        if (gen != lastNetworkGen) {
            lastNetworkGen = gen
            reset()
        }
    }

    fun reset() {
        penalizedUntil.clear()
        preferredHost = null
    }

    fun noteSuccess(host: String, elapsedMs: Long) {
        refreshForNetwork()
        if (elapsedMs >= SLOW_HOST_MS) {
            penalizedUntil[host] = nowMs() + PENALTY_MS
            if (preferredHost == host) preferredHost = null
        } else {
            penalizedUntil.remove(host)
            preferredHost = host
        }
    }

    fun noteSlowOrFailed(host: String) {
        refreshForNetwork()
        penalizedUntil[host] = nowMs() + PENALTY_MS
        if (preferredHost == host) preferredHost = null
    }

    /** Orders [urls] so healthy preferred hosts come first and recently stalled/failed hosts come last. */
    fun order(urls: List<String>, startIndex: Int): List<String> {
        if (urls.size <= 1) return urls
        refreshForNetwork()
        val now = nowMs()
        val safeStart = startIndex.coerceIn(0, urls.lastIndex)
        val rotated = List(urls.size) { attempt -> urls[(safeStart + attempt) % urls.size] }
        val pref = preferredHost
        return rotated.withIndex().sortedWith(
            compareBy<IndexedValue<String>>(
                { (_, url) ->
                    val h = hostOf(url)
                    val until = penalizedUntil[h]
                    when {
                        until != null && until > now -> 2
                        pref != null && h == pref -> 0
                        else -> 1
                    }
                },
                { it.index },
            ),
        ).map { it.value }
    }

    companion object {
        internal const val SLOW_HOST_MS = 3_000L
        internal const val PENALTY_MS = 5 * 60_000L

        internal fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/')

        internal fun providerKey(host: String): String =
            host.substringBefore('.').substringBefore("-tls").substringBefore("-quic")
    }
}

/**
 * One audio file on the CDN, cut the way the Web Player fetched it: the first request is
 * `bytes=0-{offset-1}` (ftyp + moov + sidx, 1292 bytes in audio-init, 2026-11-10), then exactly one
 * seektable segment per request (NATIVE-PLAYBACK.md section 6). [uri] is a private scheme: the
 * tokenised CDN URL never reaches Media3 (its errors and logs print the URI).
 */
internal class CdnItem(
    val media: PlayableMedia,
    private val http: Http,
    private val hostPreference: CdnHostPreference = CdnHostPreference(),
    private val log: (String) -> Unit,
) {
    val uri: Uri = Uri.parse("danyfy-cdn://audio/${media.fileId}")

    /** Chunk starts: 0, the first segment's offset, every next segment, then the file's end. */
    private val bounds: LongArray = buildList {
        add(0L)
        if (media.firstSegmentOffset > 0) add(media.firstSegmentOffset)
        media.segments.forEach { if (it.byteRange.first > last()) add(it.byteRange.first) }
        media.segments.lastOrNull()?.let { add(it.byteRange.last + 1) }
    }.toLongArray()

    /** File size from the seektable, or [C.LENGTH_UNSET] without one. */
    val length: Long = if (media.segments.isEmpty()) C.LENGTH_UNSET.toLong() else bounds.last()

    /** Bytes fetched ahead by [prefetch] or lookahead, by chunk start; taken once by the data source. */
    private val ready = ConcurrentHashMap<Long, ByteArray>()
    private val inFlight = ConcurrentHashMap<Long, Deferred<ByteArray>>()
    private val itemScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var cancelled = false
    val isCancelled: Boolean get() = cancelled
    @Volatile private var initBytesSnapshot: ByteArray? = null
    @Volatile var hasClearLeadIn: Boolean = false
        private set
    @Volatile var prefetchJob: Deferred<Unit>? = null
    @Volatile internal var requestTimeoutMs: Long = 12_000L
    @Volatile internal var hedgeDelayMs: Long = DEFAULT_HEDGE_DELAY_MS
    @Volatile internal var retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS
    @Volatile private var urlIndex = 0

    private fun recordInitBytes(bytes: ByteArray) {
        if (bytes.isEmpty() || initBytesSnapshot != null) return
        initBytesSnapshot = bytes
        hasClearLeadIn = hasClearMp4aSampleEntry(bytes)
    }

    fun cancel() {
        cancelled = true
        prefetchJob?.cancel()
        inFlight.values.forEach { it.cancel() }
        inFlight.clear()
        ready.clear()
        initBytesSnapshot = null
        itemScope.cancel()
    }

    /** Set by the player when the item is loaded: first-bytes latency counts from there. */
    @Volatile var loadedAtMs = 0L
    val totalBytes = AtomicLong()
    fun hasActiveFetch(): Boolean = !cancelled && inFlight.isNotEmpty()
    val segmentsFetched = AtomicInteger()
    val fetchMs = AtomicLong()
    @Volatile var firstBytesLatencyMs = 0L

    /** The chunk holding [position]: the init chunk or one segment, as an inclusive range. */
    fun chunkAt(position: Long): LongRange {
        if (length == C.LENGTH_UNSET.toLong()) return position..Long.MAX_VALUE
        val i = bounds.indexOfLast { it <= position }.coerceIn(0, bounds.size - 2)
        return bounds[i] until bounds[i + 1]
    }

    /** The chunk start immediately following [chunkStart], if any. */
    fun nextChunkStart(chunkStart: Long): Long? {
        if (length == C.LENGTH_UNSET.toLong()) return null
        val i = bounds.indexOfFirst { it == chunkStart }
        return if (i >= 0 && i + 1 < bounds.size - 1) bounds[i + 1] else null
    }

    /** Awaits only the init chunk (0..firstSegmentOffset) without removing it from [ready], so PSSH extraction reads the exact MP4 moov box. */
    suspend fun awaitInit(): ByteArray? {
        if (cancelled || length == C.LENGTH_UNSET.toLong() || bounds.size < 2) return null
        ready[0L]?.let { return it }
        enqueueLookahead(0L)
        val bytes = inFlight[0L]?.await() ?: ready[0L]
        return bytes?.takeIf { it.isNotEmpty() } ?: ready[0L]?.takeIf { it.isNotEmpty() }
    }

    /** The init chunk and the first segment, for a switch that starts without a network round trip. */
    suspend fun prefetch() {
        if (cancelled || length == C.LENGTH_UNSET.toLong()) return
        val targets = bounds.take(minOf(2, bounds.size - 1))
        for (start in targets) {
            enqueueLookahead(start)
        }
        for (start in targets) {
            if (cancelled) throw CancellationException("cdn item cancelled")
            if (ready.containsKey(start)) continue
            val bytes = inFlight[start]?.await()
            if ((bytes == null || bytes.isEmpty()) && !ready.containsKey(start)) {
                val fetched = fetch(chunkAt(start), prefetch = true)
                if (start == 0L) recordInitBytes(fetched)
                ready[start] = fetched
            }
        }
    }

    fun takeReady(start: Long): ByteArray? = ready.remove(start)
    fun peekInit(): ByteArray? = ready[0L] ?: initBytesSnapshot

    /** Fetches chunk [start] once, deduplicating any in-flight lookahead request. */
    suspend fun fetchChunk(start: Long, prefetch: Boolean = false): ByteArray {
        if (cancelled) throw CancellationException("cdn item cancelled")
        ready.remove(start)?.let {
            if (start == 0L) recordInitBytes(it)
            return it
        }
        val bytes = startChunkFetch(start) { ready.remove(start) ?: fetch(chunkAt(start), prefetch = prefetch) }.await()
        ready.remove(start)
        // A failed speculative fetch leaves an empty result. A real read still gets its
        // own retry, including a network change that landed just as lookahead failed.
        val resolved = if (bytes.isEmpty() && !prefetch) fetch(chunkAt(start)) else bytes
        if (start == 0L) recordInitBytes(resolved)
        return resolved
    }

    /** Direct un-chunked fetch bound to this item's cancellable scope. */
    suspend fun fetchDirect(range: LongRange): ByteArray =
        withContext(itemScope.coroutineContext) {
            fetch(range).also { if (range.first == 0L) recordInitBytes(it) }
        }

    /** Prefetches the next 3 seektable segments in the background so Wi-Fi jitter or update downloads stay buffered. */
    fun triggerLookahead(currentChunkStart: Long) {
        if (cancelled) return
        var cursor = currentChunkStart
        repeat(3) {
            cursor = nextChunkStart(cursor) ?: return
            enqueueLookahead(cursor)
        }
    }

    /** Starts background fetches for only the init chunk and first audio segment so cold/skip loads don't contend on segment 2. */
    fun warmInitialChunks() {
        if (cancelled || length == C.LENGTH_UNSET.toLong()) return
        enqueueLookahead(0L)
        nextChunkStart(0L)?.let(::enqueueLookahead)
    }

    private fun enqueueLookahead(targetStart: Long) {
        if (cancelled || ready.containsKey(targetStart) || inFlight.containsKey(targetStart) || ready.size >= MAX_READY_CHUNKS) return
        startChunkFetch(targetStart) {
            try {
                val bytes = fetch(chunkAt(targetStart), prefetch = true)
                if (targetStart == 0L) recordInitBytes(bytes)
                ready.putIfAbsent(targetStart, bytes)
                bytes
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ByteArray(0)
            }
        }
    }

    private fun startChunkFetch(start: Long, fetchBytes: suspend () -> ByteArray): Deferred<ByteArray> {
        inFlight[start]?.let { return it }
        val request = itemScope.async(start = CoroutineStart.LAZY) { fetchBytes() }
        val existing = inFlight.putIfAbsent(start, request)
        if (existing != null) {
            request.cancel()
            return existing
        }
        request.invokeOnCompletion { inFlight.remove(start, request) }
        request.start()
        return request
    }

    private sealed interface AttemptOutcome {
        data class Ok(val url: String, val body: ByteArray, val elapsedMs: Long) : AttemptOutcome
        data class Fail(val error: Exception, val transient: Boolean) : AttemptOutcome
        data object NetworkChanged : AttemptOutcome
    }

    private suspend fun executeSingleUrl(
        url: String,
        range: LongRange,
        rangeHeader: String,
        prefetch: Boolean,
        timeoutMs: Long,
    ): AttemptOutcome {
        val t0 = System.currentTimeMillis()
        val host = CdnHostPreference.hostOf(url)
        return try {
            val r = withTimeout(timeoutMs) {
                http.request(HttpRequest("GET", url, media.cdnHeaders + ("range" to rangeHeader)))
            }
            val ms = System.currentTimeMillis() - t0
            log("cdn $rangeHeader -> ${r.status} ${r.body.size} B in $ms ms ($host${if (prefetch) ", preload" else ""})")
            val body = when (r.status) {
                206 -> r.body
                // A server that ignores Range sends the whole file: keep the asked part.
                200 -> r.body.copyOfRange(
                    range.first.toInt().coerceAtMost(r.body.size),
                    if (range.last == Long.MAX_VALUE) r.body.size else (range.last + 1).toInt().coerceAtMost(r.body.size),
                )
                401, 403, 404, 410, 451 -> throw NonRetryableCdnStatusException(r.status)
                else -> throw IOException("HTTP ${r.status}")
            }
            AttemptOutcome.Ok(url, body, ms)
        } catch (e: InterruptedException) {
            throw InterruptedIOException("cdn fetch interrupted")
        } catch (e: Exception) {
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            val transient = e !is NonRetryableCdnStatusException
            if (transient) hostPreference.noteSlowOrFailed(host)
            log("cdn $rangeHeader failed on $host: ${e.message}")
            AttemptOutcome.Fail(e, transient)
        }
    }

    /**
     * Fetches [primaryUrl], hedging onto [hedgeUrl] after [hedgeAfterMs] if the primary host stalls.
     * Cancels the slower sibling immediately once a usable response arrives or the network changes.
     */
    private suspend fun fetchWithOptionalHedge(
        primaryUrl: String,
        hedgeUrl: String?,
        range: LongRange,
        rangeHeader: String,
        prefetch: Boolean,
        generation: Long,
        timeoutMs: Long,
        hedgeAfterMs: Long,
    ): Pair<AttemptOutcome, Boolean> = supervisorScope {
        val primary = async { executeSingleUrl(primaryUrl, range, rangeHeader, prefetch, timeoutMs) }
        val handoff = async { CdnNetworkSignal.awaitChange(generation) }
        val canHedge = hedgeUrl != null && hedgeAfterMs in 1L until timeoutMs
        var hedge: Deferred<AttemptOutcome>? = null
        var hedgeLaunched = false
        try {
            if (!canHedge) {
                val res = select<AttemptOutcome> {
                    primary.onAwait { it }
                    handoff.onAwait { AttemptOutcome.NetworkChanged }
                }
                return@supervisorScope res to false
            }
            val timer = async { delay(hedgeAfterMs) }
            val firstStep: Any = try {
                select<Any> {
                    primary.onAwait { it }
                    handoff.onAwait { AttemptOutcome.NetworkChanged }
                    timer.onAwait { Unit }
                }
            } finally {
                timer.cancel()
            }
            if (firstStep is AttemptOutcome) {
                return@supervisorScope firstStep to false
            }
            val primaryHost = CdnHostPreference.hostOf(primaryUrl)
            val hedgeHost = CdnHostPreference.hostOf(hedgeUrl!!)
            log("cdn $rangeHeader slow on $primaryHost (>=${hedgeAfterMs}ms), hedging on $hedgeHost")
            hedgeLaunched = true
            val h = async { executeSingleUrl(hedgeUrl, range, rangeHeader, prefetch, timeoutMs) }
            hedge = h
            val (firstFromPrimary, firstOutcome) = select<Pair<Boolean, AttemptOutcome>> {
                primary.onAwait { true to it }
                h.onAwait { false to it }
                handoff.onAwait { false to AttemptOutcome.NetworkChanged }
            }
            if (firstOutcome is AttemptOutcome.NetworkChanged) {
                return@supervisorScope AttemptOutcome.NetworkChanged to true
            }
            if (firstOutcome is AttemptOutcome.Ok) {
                if (!firstFromPrimary) hostPreference.noteSlowOrFailed(primaryHost)
                return@supervisorScope firstOutcome to true
            }
            val remaining = if (firstFromPrimary) h else primary
            val secondOutcome = select<AttemptOutcome> {
                remaining.onAwait { it }
                handoff.onAwait { AttemptOutcome.NetworkChanged }
            }
            if (secondOutcome is AttemptOutcome.Ok || secondOutcome is AttemptOutcome.NetworkChanged) {
                if (secondOutcome is AttemptOutcome.Ok && firstFromPrimary) hostPreference.noteSlowOrFailed(primaryHost)
                return@supervisorScope secondOutcome to true
            }
            val f1 = firstOutcome as AttemptOutcome.Fail
            val f2 = secondOutcome as AttemptOutcome.Fail
            AttemptOutcome.Fail(f2.error, f1.transient || f2.transient) to true
        } finally {
            handoff.cancel()
            primary.cancel()
            hedge?.cancel()
        }
    }

    /**
     * Picks a distinct-host hedge partner: prioritizes a different CDN provider family (e.g.
     * Akamai vs Fastly) over non-QUIC same-provider mirrors, falling back to QUIC only last.
     */
    private fun pickHedgeIndex(ordered: List<String>, primaryIdx: Int, tried: BooleanArray): Int? {
        val primaryHost = CdnHostPreference.hostOf(ordered[primaryIdx])
        val primaryProvider = CdnHostPreference.providerKey(primaryHost)
        var diffProviderQuic: Int? = null
        var sameProviderNonQuic: Int? = null
        var sameProviderQuic: Int? = null
        for (j in (primaryIdx + 1) until ordered.size) {
            if (tried[j]) continue
            val host = CdnHostPreference.hostOf(ordered[j])
            if (host == primaryHost) continue
            val diffProvider = CdnHostPreference.providerKey(host) != primaryProvider
            val nonQuic = "-quic" !in host
            when {
                diffProvider && nonQuic -> return j
                nonQuic -> if (sameProviderNonQuic == null) sameProviderNonQuic = j
                diffProvider -> if (diffProviderQuic == null) diffProviderQuic = j
                else -> if (sameProviderQuic == null) sameProviderQuic = j
            }
        }
        return sameProviderNonQuic ?: diffProviderQuic ?: sameProviderQuic
    }

    /** One range from the CDN, trying healthy/preferred hosts first and hedging slow primaries. */
    suspend fun fetch(range: LongRange, prefetch: Boolean = false): ByteArray {
        val urls = media.cdnUrls
        var last: Exception? = null
        val delays = retryDelaysMs
        var round = 0
        var generation = CdnNetworkSignal.generation
        while (true) {
            var transientFailureSeen = false
            val ordered = hostPreference.order(urls, urlIndex)
            val tried = BooleanArray(ordered.size)
            for (idx in ordered.indices) {
                if (cancelled) throw CancellationException("cdn item cancelled")
                if (tried[idx]) continue
                tried[idx] = true
                val url = ordered[idx]
                val hedgeIdx = pickHedgeIndex(ordered, idx, tried)
                val hasMoreAfter = (idx + 1 until ordered.size).any { !tried[it] && it != hedgeIdx }
                val attemptTimeout = if (hasMoreAfter || hedgeIdx != null) minOf(requestTimeoutMs, FAST_MIRROR_TIMEOUT_MS) else requestTimeoutMs
                val rangeHeader = if (range.last == Long.MAX_VALUE) "bytes=${range.first}-" else "bytes=${range.first}-${range.last}"
                val (outcome, usedHedge) = fetchWithOptionalHedge(
                    primaryUrl = url,
                    hedgeUrl = hedgeIdx?.let { ordered[it] },
                    range = range,
                    rangeHeader = rangeHeader,
                    prefetch = prefetch,
                    generation = generation,
                    timeoutMs = attemptTimeout,
                    hedgeAfterMs = hedgeDelayMs,
                )
                if (usedHedge && hedgeIdx != null) tried[hedgeIdx] = true
                when (outcome) {
                    AttemptOutcome.NetworkChanged -> {
                        transientFailureSeen = true
                        break
                    }
                    is AttemptOutcome.Ok -> {
                        val winnerHost = CdnHostPreference.hostOf(outcome.url)
                        hostPreference.noteSuccess(winnerHost, outcome.elapsedMs)
                        val rawIdx = urls.indexOf(outcome.url)
                        if (rawIdx >= 0) urlIndex = rawIdx
                        totalBytes.addAndGet(outcome.body.size.toLong())
                        fetchMs.addAndGet(outcome.elapsedMs)
                        if (range.first >= media.firstSegmentOffset && media.firstSegmentOffset > 0) segmentsFetched.incrementAndGet()
                        if (firstBytesLatencyMs == 0L && loadedAtMs > 0 && !prefetch) firstBytesLatencyMs = System.currentTimeMillis() - loadedAtMs
                        return outcome.body
                    }
                    is AttemptOutcome.Fail -> {
                        if (outcome.transient) transientFailureSeen = true
                        last = outcome.error
                    }
                }
                if (CdnNetworkSignal.generation != generation) break
            }
            val currentGeneration = CdnNetworkSignal.generation
            if (currentGeneration != generation) {
                generation = currentGeneration
                round = 0
                continue
            }
            if (!transientFailureSeen || round >= delays.size || cancelled) break
            CdnNetworkSignal.awaitChangeOrDelay(generation, delays[round++])
            val nextGeneration = CdnNetworkSignal.generation
            if (nextGeneration != generation) {
                generation = nextGeneration
                round = 0
            }
        }
        throw IOException("every CDN URL failed for ${media.fileId}: ${last?.message}", last)
    }

    /** Average transfer rate of the fetches so far, bits per second. */
    fun bandwidthBps(): Long = fetchMs.get().takeIf { it > 0 }?.let { totalBytes.get() * 8_000 / it } ?: 0

    companion object {
        private const val MAX_READY_CHUNKS = 6
        internal const val DEFAULT_HEDGE_DELAY_MS = 1_500L
        private const val FAST_MIRROR_TIMEOUT_MS = 5_000L
        private val DEFAULT_RETRY_DELAYS_MS = longArrayOf(400L, 1_000L, 2_000L)
    }
}

/**
 * Media3's view of a [CdnItem]: a progressive source whose reads become the Web Player's range
 * requests, one whole chunk at a time over the engine's [Http] (Chromium, same stack as the API
 * calls). Whole chunks are what MSE appends too (`ms_first_append_done_latency`), and a segment
 * is about 165 KB, so holding one in memory is cheap.
 *
 * The player reads it with FragmentedMp4Extractor: the init chunk carries a `sidx` with the 16
 * fragment offsets (audio-init), so seeks land exactly on a seektable segment start and open a
 * new range there, as the Web Player's resume at 60.3 s did (`bytes=991353-1156735`).
 */
@OptIn(UnstableApi::class)
internal class SegmentDataSource(private val items: (Uri) -> CdnItem?) : BaseDataSource(true) {
    private var item: CdnItem? = null
    private var spec: DataSpec? = null
    private var buffer = ByteArray(0)
    private var bufferAt = 0
    private var position = 0L
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        val it = items(dataSpec.uri) ?: throw IOException("unknown item ${dataSpec.uri}")
        item = it
        spec = dataSpec
        transferInitializing(dataSpec)
        position = dataSpec.position
        val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) position + dataSpec.length
            else if (it.length != C.LENGTH_UNSET.toLong()) it.length else Long.MAX_VALUE
        remaining = end - position
        load(it)
        transferStarted(dataSpec)
        return if (end == Long.MAX_VALUE) C.LENGTH_UNSET.toLong() else remaining
    }

    private fun load(it: CdnItem) {
        if (it.isCancelled) throw CancelledAudioException("cdn fetch cancelled", fileId = it.media.fileId)
        val chunk = it.chunkAt(position)
        val last = if (remaining == Long.MAX_VALUE) chunk.last else minOf(chunk.last, position + remaining - 1)
        if (position == chunk.first && last == chunk.last) {
            // A demand read joins the work for this range through fetchChunk.
            it.takeReady(chunk.first)?.takeIf { b -> b.isNotEmpty() }?.let { bytes ->
                buffer = bytes
                bufferAt = 0
                if (remaining > buffer.size) it.triggerLookahead(chunk.first)
                return
            }
            buffer = try {
                runBlocking { it.fetchChunk(chunk.first) }
            } catch (e: InterruptedException) {
                throw InterruptedIOException("cdn fetch interrupted")
            } catch (e: CancellationException) {
                throw CancelledAudioException("cdn fetch cancelled", e, it.media.fileId)
            }
            bufferAt = 0
            if (buffer.isEmpty()) throw IOException("empty CDN answer at $position")
            if (remaining > buffer.size) it.triggerLookahead(chunk.first)
            return
        }
        buffer = try {
            runBlocking { it.fetchDirect(position..last) }
        } catch (e: InterruptedException) {
            throw InterruptedIOException("cdn fetch interrupted")
        } catch (e: CancellationException) {
            throw CancelledAudioException("cdn fetch cancelled", e, it.media.fileId)
        }
        bufferAt = 0
        if (buffer.isEmpty()) throw IOException("empty CDN answer at $position")
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val it = item ?: throw IOException("not open")
        if (bufferAt >= buffer.size) {
            if (it.length != C.LENGTH_UNSET.toLong() && position >= it.length) return C.RESULT_END_OF_INPUT
            load(it)
        }
        val n = minOf(length.toLong(), (buffer.size - bufferAt).toLong(), remaining).toInt()
        System.arraycopy(buffer, bufferAt, target, offset, n)
        bufferAt += n
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        if (spec != null) {
            spec = null
            item = null
            buffer = ByteArray(0)
            transferEnded()
        }
    }

    class Factory(private val items: (Uri) -> CdnItem?) : DataSource.Factory {
        override fun createDataSource(): DataSource = SegmentDataSource(items)
    }
}

/** The Widevine `pssh` box of an MP4 init chunk (moov's child), or null. */
internal fun widevinePssh(init: ByteArray): ByteArray? {
    if (DanyFyRustBridge.available) return DanyFyRustBridge.extractWidevinePssh(init)
    fun u32(at: Int) = ((init[at].toLong() and 0xff) shl 24) or ((init[at + 1].toLong() and 0xff) shl 16) or
        ((init[at + 2].toLong() and 0xff) shl 8) or (init[at + 3].toLong() and 0xff)
    fun type(at: Int) = String(init, at + 4, 4, Charsets.ISO_8859_1)
    val systemId = byteArrayOf(0xed.toByte(), 0xef.toByte(), 0x8b.toByte(), 0xa9.toByte(), 0x79, 0xd6.toByte(), 0x4a, 0xce.toByte(),
        0xa3.toByte(), 0xc8.toByte(), 0x27, 0xdc.toByte(), 0xd5.toByte(), 0x1d, 0x21, 0xed.toByte())
    fun scan(from: Int, to: Int): ByteArray? {
        var at = from
        while (at + 8 <= to) {
            val size = u32(at).toInt()
            if (size < 8 || at + size > to) return null
            when (type(at)) {
                "moov" -> scan(at + 8, at + size)?.let { return it }
                "pssh" -> if (size >= 28 && init.copyOfRange(at + 12, at + 28).contentEquals(systemId)) return init.copyOfRange(at, at + size)
            }
            at += size
        }
        return null
    }
    return scan(0, init.size)
}

/**
 * Returns true iff the MP4 init chunk's `stsd` sample table contains a direct clear `mp4a` entry
 * (Spotify's unencrypted opening fragment before `enca` encrypted segments start). Stepping
 * box-by-box ignores `frma("mp4a")` nested inside `enca -> sinf`.
 */
internal fun hasClearMp4aSampleEntry(init: ByteArray): Boolean {
    fun u32(at: Int): Long =
        ((init[at].toLong() and 0xff) shl 24) or
            ((init[at + 1].toLong() and 0xff) shl 16) or
            ((init[at + 2].toLong() and 0xff) shl 8) or
            (init[at + 3].toLong() and 0xff)

    fun tag(at: Int): Int =
        ((init[at].toInt() and 0xff) shl 24) or
            ((init[at + 1].toInt() and 0xff) shl 16) or
            ((init[at + 2].toInt() and 0xff) shl 8) or
            (init[at + 3].toInt() and 0xff)

    val boxMoov = 0x6d6f6f76 // "moov"
    val boxTrak = 0x7472616b // "trak"
    val boxMdia = 0x6d646961 // "mdia"
    val boxMinf = 0x6d696e66 // "minf"
    val boxStbl = 0x7374626c // "stbl"
    val boxStsd = 0x73747364 // "stsd"
    val boxMp4a = 0x6d703461 // "mp4a"

    fun scan(from: Int, to: Int): Boolean {
        var at = from
        while (at + 8 <= to) {
            val rawSize = u32(at)
            val headerSize: Int
            val size: Long
            if (rawSize == 1L) {
                if (at + 16 > to) return false
                headerSize = 16
                if (u32(at + 8) != 0L) return false
                size = u32(at + 12)
            } else if (rawSize == 0L) {
                headerSize = 8
                size = (to - at).toLong()
            } else {
                headerSize = 8
                size = rawSize
            }
            if (size < headerSize || at + size > to) return false
            val end = (at + size).toInt()
            when (tag(at + 4)) {
                boxMoov, boxTrak, boxMdia, boxMinf, boxStbl -> {
                    if (scan(at + headerSize, end)) return true
                }
                boxStsd -> {
                    val entriesStart = at + headerSize + 8
                    if (entriesStart <= end) {
                        var pos = entriesStart
                        while (pos + 8 <= end) {
                            val entrySize = u32(pos)
                            if (entrySize < 8 || pos + entrySize > end) break
                            if (tag(pos + 4) == boxMp4a) return true
                            pos += entrySize.toInt()
                        }
                    }
                }
            }
            at = end
        }
        return false
    }
    return scan(0, init.size)
}
