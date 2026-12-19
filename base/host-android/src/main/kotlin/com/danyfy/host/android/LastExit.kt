package com.danyfy.host.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File

/**
 * How the app last ended, put back in the diagnostic report of the next run: the report lives in
 * memory and died with the process, so a crash or a freeze ("app isn't responding") left nothing
 * to read (reported: crashes while typing in a playlist's search, with an empty report after).
 *
 * - A Kotlin/Java crash: its stack, written to storage by the default handler before Android ends
 *   the app, read and deleted at the next start.
 * - A freeze Android ended (ANR) or a native crash: Android's own record of the exit (API 30+),
 *   with the main thread's stack for an ANR.
 *
 * Release builds rename the app's classes: the build's mapping file reads them back.
 */
object LastExit {
    private const val FILE = "last_crash.txt"
    private const val PREFS = "last_exit"
    private const val SEEN = "seen_at"

    /** Called first thing at start: records crashes from now on, reports the last exit. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    append("crash on ").append(thread.name).append(": ").append(error.toString()).append('\n')
                    error.stackTrace.take(40).forEach { append("  at ").append(it.toString()).append('\n') }
                    generateSequence(error.cause) { it.cause }.take(3).forEach { c ->
                        append("caused by ").append(c.toString()).append('\n')
                        c.stackTrace.take(15).forEach { append("  at ").append(it.toString()).append('\n') }
                    }
                }
                File(app.filesDir, FILE).writeText(text)
            }
            previous?.uncaughtException(thread, error)
        }
        runCatching { reportCrashFile(app) }
        runCatching { reportExitInfo(app) }
    }

    private fun reportCrashFile(context: Context) {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) return
        Logbook.log("previous run crashed:")
        f.readLines().take(60).forEach { Logbook.log("  $it") }
        f.delete()
    }

    private fun reportExitInfo(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5).filter { it.timestamp > seen }
        exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong(SEEN, it).apply() }
        for (e in exits.sortedBy { it.timestamp }) {
            val reason = when (e.reason) {
                ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> continue
                ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_SIGNALED -> continue
                else -> "reason ${e.reason}"
            }
            val at = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(e.timestamp))
            Logbook.log("previous exit at $at: $reason${e.description?.let { " ($it)" } ?: ""}")
            // An ANR's trace: the main thread's stack is what was holding it.
            if (e.reason == ApplicationExitInfo.REASON_ANR) runCatching {
                val trace = e.traceInputStream?.bufferedReader()?.use { it.readText() } ?: return@runCatching
                val main = trace.substringAfter("\"main\"", "").lineSequence().take(30).toList()
                main.forEach { Logbook.log("  $it") }
            }
            // A native crash's record is Android's tombstone (a protobuf): its readable strings, the
            // abort message, the signal and the stack's libraries and functions, say where it was
            // (dev 3135 crashed natively and the report had nothing but "native crash").
            if (e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) runCatching {
                val bytes = e.traceInputStream?.use { it.readBytes() } ?: return@runCatching
                tombstoneLines(bytes).forEach { Logbook.log("  $it") }
            }
        }
    }

    /**
     * Extracts readable diagnostic lines from Android's protobuf tombstone (`tombstone.proto`):
     * signal, abort message, causes, crashing thread backtrace first (`tid`), and relevant active
     * sibling threads. Falls back to raw printable ASCII matching if decoding fails.
     */
    internal fun tombstoneLines(bytes: ByteArray): List<String> =
        parseProtobufTombstone(bytes)?.takeIf { it.isNotEmpty() } ?: fallbackAsciiLines(bytes)

    private const val MAX_TOMBSTONE_LINES = 60
    private const val MAX_CRASH_FRAMES = 24
    private const val MAX_SIBLING_THREADS = 4
    private const val MAX_SIBLING_FRAMES = 8
    private const val MAX_LINE_CHARS = 240

    private fun parseProtobufTombstone(bytes: ByteArray): List<String>? {
        val doc = decodeTombstone(bytes) ?: return null
        val out = ArrayList<String>(MAX_TOMBSTONE_LINES)
        fun addLine(line: String) {
            if (out.size < MAX_TOMBSTONE_LINES && line.isNotBlank()) out += line.take(MAX_LINE_CHARS)
        }

        val headerParts = buildList<String> {
            if (doc.signalName.isNotEmpty()) {
                val code = doc.signalCodeName.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
                add("${doc.signalName}$code")
            }
            if (doc.pid != 0L) add("pid=${doc.pid}")
            if (doc.tid != 0L) add("tid=${doc.tid}")
            if (doc.hasFaultAddress) add("fault=0x${doc.faultAddress.toULong().toString(16)}")
        }
        if (headerParts.isNotEmpty()) addLine(headerParts.joinToString(" "))

        doc.abortMessage.trim().takeIf { it.isNotEmpty() }?.let {
            addLine("abort: ${it.replace('\n', ' ')}")
        }
        doc.causes.distinct().take(3).forEach { cause ->
            addLine("cause: ${cause.replace('\n', ' ')}")
        }

        val crashing = doc.threads.firstOrNull { doc.tid != 0L && (it.id == doc.tid || it.mapKey == doc.tid) }
        if (crashing != null) {
            appendThread(crashing, label = "crashing thread", maxFrames = MAX_CRASH_FRAMES, addLine = ::addLine)
        }

        val siblings = doc.threads
            .asSequence()
            .filter { it !== crashing && isRelevantSibling(it) }
            .take(MAX_SIBLING_THREADS)
        for (thread in siblings) {
            if (out.size >= MAX_TOMBSTONE_LINES) break
            appendThread(thread, label = "thread", maxFrames = MAX_SIBLING_FRAMES, addLine = ::addLine)
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun appendThread(thread: ProtoThread, label: String, maxFrames: Int, addLine: (String) -> Unit) {
        val idPart = (thread.id.takeIf { it != 0L } ?: thread.mapKey).takeIf { it != 0L }?.toString() ?: "?"
        val namePart = thread.name.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
        addLine("$label $idPart$namePart:")
        thread.backtraceNotes.take(2).forEach { note -> addLine("  note: $note") }
        thread.frames.take(maxFrames).forEachIndexed { idx, frame ->
            addLine("  ${formatFrame(idx, frame)}")
        }
    }

    private fun isRelevantSibling(thread: ProtoThread): Boolean {
        if (thread.frames.isEmpty()) return false
        val hasAppOrMedia = thread.frames.any { f ->
            f.fileName.contains(".apk", ignoreCase = true) ||
                f.fileName.contains("libmedia", ignoreCase = true) ||
                f.fileName.contains("libwebviewchromium", ignoreCase = true) ||
                f.fileName.contains("danyfy", ignoreCase = true)
        }
        if (!hasAppOrMedia && thread.name != "main") return false
        val firstFn = thread.frames.first().functionName
        val isIdlePool = thread.frames.size <= 8 && (
            firstFn.contains("Thread::Park") ||
                firstFn.contains("Monitor::Wait") ||
                firstFn.contains("TaskProcessor::RunAllTasks")
            )
        return !isIdlePool
    }

    private fun formatFrame(index: Int, frame: ProtoFrame): String {
        val file = frame.fileName.ifEmpty { "<unknown>" }
        val loc = if (frame.functionName.isNotEmpty()) {
            val plus = if (frame.functionOffset > 0L) "+${frame.functionOffset}" else ""
            "$file (${frame.functionName}$plus)"
        } else if (frame.relPc != 0L) {
            "$file+0x${frame.relPc.toString(16)}"
        } else {
            file
        }
        return "#${index.toString().padStart(2, '0')} $loc"
    }

    private fun fallbackAsciiLines(bytes: ByteArray): List<String> {
        val strings = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { if (cur.length >= 6) strings += cur.toString(); cur.setLength(0) }
        for (b in bytes) { val c = b.toInt() and 0xff; if (c in 0x20..0x7e) cur.append(c.toChar()) else flush() }
        flush()
        val wanted = Regex("abort|signal|SIG[A-Z]+|JNI|Exception|Error|\\.so\\b|\\.apk|java_|Java_|onnx|art::", RegexOption.IGNORE_CASE)
        return strings.filter { wanted.containsMatchIn(it) }.distinct().take(40).map { it.take(200) }
    }

    private data class ProtoFrame(
        var relPc: Long = 0L,
        var functionName: String = "",
        var functionOffset: Long = 0L,
        var fileName: String = "",
    )

    private data class ProtoThread(
        var mapKey: Long = 0L,
        var id: Long = 0L,
        var name: String = "",
        val frames: ArrayList<ProtoFrame> = ArrayList(),
        val backtraceNotes: ArrayList<String> = ArrayList(),
    )

    private class ProtoTombstone {
        var pid: Long = 0L
        var tid: Long = 0L
        var signalName: String = ""
        var signalCodeName: String = ""
        var hasFaultAddress: Boolean = false
        var faultAddress: Long = 0L
        var abortMessage: String = ""
        val causes: ArrayList<String> = ArrayList()
        val threads: ArrayList<ProtoThread> = ArrayList()
    }

    private fun decodeTombstone(bytes: ByteArray): ProtoTombstone? {
        if (bytes.isEmpty()) return null
        val r = ProtoReader(bytes, 0, bytes.size)
        val out = ProtoTombstone()
        while (r.hasRemaining()) {
            val tag = r.readTag() ?: return null
            when (tag ushr 3) {
                5 -> if ((tag and 7) == 0) out.pid = r.readVarint() ?: return null else if (!r.skipField(tag)) return null
                6 -> if ((tag and 7) == 0) out.tid = r.readVarint() ?: return null else if (!r.skipField(tag)) return null
                10 -> if ((tag and 7) == 2) {
                    val sub = r.readSubReader() ?: return null
                    if (!decodeSignal(sub, out)) return null
                } else if (!r.skipField(tag)) return null
                14 -> if ((tag and 7) == 2) out.abortMessage = r.readUtf8() ?: return null else if (!r.skipField(tag)) return null
                15 -> if ((tag and 7) == 2) {
                    val sub = r.readSubReader() ?: return null
                    decodeCause(sub)?.let { out.causes += it }
                } else if (!r.skipField(tag)) return null
                16 -> if ((tag and 7) == 2) {
                    val sub = r.readSubReader() ?: return null
                    decodeThreadMapEntry(sub)?.let { out.threads += it }
                } else if (!r.skipField(tag)) return null
                else -> if (!r.skipField(tag)) return null
            }
        }
        val hasUseful = out.signalName.isNotEmpty() || out.abortMessage.isNotEmpty() || out.causes.isNotEmpty() ||
            out.threads.any { it.frames.isNotEmpty() }
        return if (hasUseful) out else null
    }

    private fun decodeSignal(r: ProtoReader, out: ProtoTombstone): Boolean {
        while (r.hasRemaining()) {
            val tag = r.readTag() ?: return false
            when (tag ushr 3) {
                2 -> if ((tag and 7) == 2) out.signalName = r.readUtf8() ?: return false else if (!r.skipField(tag)) return false
                4 -> if ((tag and 7) == 2) out.signalCodeName = r.readUtf8() ?: return false else if (!r.skipField(tag)) return false
                8 -> if ((tag and 7) == 0) out.hasFaultAddress = (r.readVarint() ?: return false) != 0L else if (!r.skipField(tag)) return false
                9 -> if ((tag and 7) == 0) out.faultAddress = r.readVarint() ?: return false else if (!r.skipField(tag)) return false
                else -> if (!r.skipField(tag)) return false
            }
        }
        return true
    }

    private fun decodeCause(r: ProtoReader): String? {
        var readable = ""
        while (r.hasRemaining()) {
            val tag = r.readTag() ?: return null
            if ((tag ushr 3) == 1 && (tag and 7) == 2) {
                readable = r.readUtf8() ?: return null
            } else if (!r.skipField(tag)) {
                return null
            }
        }
        return readable.takeIf { it.isNotBlank() }
    }

    private fun decodeThreadMapEntry(r: ProtoReader): ProtoThread? {
        var key = 0L
        var thread: ProtoThread? = null
        while (r.hasRemaining()) {
            val tag = r.readTag() ?: return null
            when (tag ushr 3) {
                1 -> if ((tag and 7) == 0) key = r.readVarint() ?: return null else if (!r.skipField(tag)) return null
                2 -> if ((tag and 7) == 2) {
                    val sub = r.readSubReader() ?: return null
                    thread = decodeThread(sub) ?: return null
                } else if (!r.skipField(tag)) return null
                else -> if (!r.skipField(tag)) return null
            }
        }
        return thread?.also { it.mapKey = key }
    }

    private fun decodeThread(r: ProtoReader): ProtoThread? {
        val thread = ProtoThread()
        while (r.hasRemaining()) {
            val tag = r.readTag() ?: return null
            when (tag ushr 3) {
                1 -> if ((tag and 7) == 0) thread.id = r.readVarint() ?: return null else if (!r.skipField(tag)) return null
                2 -> if ((tag and 7) == 2) thread.name = r.readUtf8() ?: return null else if (!r.skipField(tag)) return null
                4 -> if ((tag and 7) == 2) {
                    val sub = r.readSubReader() ?: return null
                    thread.frames += decodeFrame(sub) ?: return null
                } else if (!r.skipField(tag)) return null
                7 -> if ((tag and 7) == 2) thread.backtraceNotes += r.readUtf8() ?: return null else if (!r.skipField(tag)) return null
                else -> if (!r.skipField(tag)) return null
            }
        }
        return thread
    }

    private fun decodeFrame(r: ProtoReader): ProtoFrame? {
        val frame = ProtoFrame()
        while (r.hasRemaining()) {
            val tag = r.readTag() ?: return null
            when (tag ushr 3) {
                1 -> if ((tag and 7) == 0) frame.relPc = r.readVarint() ?: return null else if (!r.skipField(tag)) return null
                4 -> if ((tag and 7) == 2) frame.functionName = r.readUtf8() ?: return null else if (!r.skipField(tag)) return null
                5 -> if ((tag and 7) == 0) frame.functionOffset = r.readVarint() ?: return null else if (!r.skipField(tag)) return null
                6 -> if ((tag and 7) == 2) frame.fileName = r.readUtf8() ?: return null else if (!r.skipField(tag)) return null
                else -> if (!r.skipField(tag)) return null
            }
        }
        return frame
    }

    private class ProtoReader(private val buf: ByteArray, private var pos: Int, private val end: Int) {
        fun hasRemaining(): Boolean = pos < end

        fun readTag(): Int? {
            val v = readVarint() ?: return null
            if (v <= 0L || v > Int.MAX_VALUE) return null
            return v.toInt()
        }

        fun readVarint(): Long? {
            var shift = 0
            var result = 0L
            while (shift < 64) {
                if (pos >= end) return null
                val b = buf[pos++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            return null
        }

        fun readSubReader(): ProtoReader? {
            val len = readVarint() ?: return null
            if (len < 0L || len > (end - pos).toLong()) return null
            val subEnd = pos + len.toInt()
            return ProtoReader(buf, pos, subEnd).also { pos = subEnd }
        }

        fun readUtf8(): String? {
            val len = readVarint() ?: return null
            if (len < 0L || len > (end - pos).toLong()) return null
            val start = pos
            pos += len.toInt()
            return String(buf, start, len.toInt(), Charsets.UTF_8)
        }

        fun skipField(tag: Int): Boolean = when (tag and 7) {
            0 -> readVarint() != null
            1 -> if (end - pos >= 8) { pos += 8; true } else false
            2 -> {
                val len = readVarint() ?: return false
                if (len < 0L || len > (end - pos).toLong()) false else { pos += len.toInt(); true }
            }
            5 -> if (end - pos >= 4) { pos += 4; true } else false
            else -> false
        }
    }
}
