package com.danyfy.host.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class LastExitTest {

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and 0x7fL.inv()) != 0L) {
            out.write(((v.toInt() and 0x7f) or 0x80))
            v = v ushr 7
        }
        out.write(v.toInt() and 0x7f)
    }

    private fun writeTag(out: ByteArrayOutputStream, field: Int, wireType: Int) =
        writeVarint(out, ((field shl 3) or wireType).toLong())

    private fun writeBytesField(out: ByteArrayOutputStream, field: Int, data: ByteArray) {
        writeTag(out, field, 2)
        writeVarint(out, data.size.toLong())
        out.write(data)
    }

    private fun writeStringField(out: ByteArrayOutputStream, field: Int, text: String) =
        writeBytesField(out, field, text.toByteArray(Charsets.UTF_8))

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeTag(out, field, 0)
        writeVarint(out, value)
    }

    private fun buildFrame(fileName: String, functionName: String = "", offset: Long = 0L, relPc: Long = 0L): ByteArray {
        val out = ByteArrayOutputStream()
        if (relPc != 0L) writeVarintField(out, 1, relPc)
        if (functionName.isNotEmpty()) writeStringField(out, 4, functionName)
        if (offset != 0L) writeVarintField(out, 5, offset)
        if (fileName.isNotEmpty()) writeStringField(out, 6, fileName)
        return out.toByteArray()
    }

    private fun buildThread(id: Long, name: String, frames: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarintField(out, 1, id)
        if (name.isNotEmpty()) writeStringField(out, 2, name)
        frames.forEach { writeBytesField(out, 4, it) }
        return out.toByteArray()
    }

    @Test
    fun parsesProtobufTombstonePrioritizingCrashingThreadAndAbortMessage() {
        val signal = ByteArrayOutputStream().apply {
            writeVarintField(this, 1, 6L)
            writeStringField(this, 2, "SIGABRT")
            writeStringField(this, 4, "SI_TKILL")
        }.toByteArray()

        val cause = ByteArrayOutputStream().apply {
            writeStringField(this, 1, "triggered native abort")
        }.toByteArray()

        val parkedThread = buildThread(
            id = 2001L,
            name = "binder:100_2",
            frames = listOf(
                buildFrame("/apex/com.android.art/lib64/libart.so", "art::Thread::Park(bool, long)", 32L),
            ),
        )
        val crashingThread = buildThread(
            id = 1042L,
            name = "Chrome_InProcGpu",
            frames = listOf(
                buildFrame("/apex/com.android.runtime/lib64/bionic/libc.so", "abort", 168L),
                buildFrame("/data/app/com.google.android.webview/base.apk!libwebviewchromium.so", relPc = 0x1a2b3cL),
            ),
        )
        val audioThread = buildThread(
            id = 1099L,
            name = "engine-playback",
            frames = listOf(
                buildFrame("/system/lib64/libmedia_jni.so", "android_media_MediaCodec_getName", 24L),
                buildFrame("/data/app/com.danyfy.beta/base.apk", "zn5.I", 12L),
            ),
        )

        val tombstone = ByteArrayOutputStream().apply {
            writeVarintField(this, 5, 1000L) // pid
            writeVarintField(this, 6, 1042L) // crashing tid
            writeBytesField(this, 10, signal)
            // Simulated unknown memory_mappings chunk to verify wire-type skipping.
            writeBytesField(this, 17, ByteArray(16) { 0x42 })
            writeStringField(this, 14, "[FATAL:gl_context.cc(42)] Check failed: context.")
            writeBytesField(this, 15, cause)
            listOf(2001L to parkedThread, 1042L to crashingThread, 1099L to audioThread).forEach { (k, v) ->
                val entry = ByteArrayOutputStream().apply {
                    writeVarintField(this, 1, k)
                    writeBytesField(this, 2, v)
                }.toByteArray()
                writeBytesField(this, 16, entry)
            }
        }.toByteArray()

        val lines = LastExit.tombstoneLines(tombstone)
        assertTrue(lines.first().contains("SIGABRT (SI_TKILL) pid=1000 tid=1042"))
        assertTrue(lines.any { it == "abort: [FATAL:gl_context.cc(42)] Check failed: context." })
        assertTrue(lines.any { it == "cause: triggered native abort" })

        val crashHeaderIdx = lines.indexOfFirst { it == "crashing thread 1042 (Chrome_InProcGpu):" }
        val siblingHeaderIdx = lines.indexOfFirst { it == "thread 1099 (engine-playback):" }
        assertTrue("crashing thread missing: $lines", crashHeaderIdx > 0)
        assertTrue("crashing thread must precede sibling threads: $lines", siblingHeaderIdx > crashHeaderIdx)
        assertTrue(lines.any { it.contains("libc.so (abort+168)") })
        assertTrue(lines.any { it.contains("libwebviewchromium.so+0x1a2b3c") })
        assertFalse("idle parked pool thread should be omitted", lines.any { it.contains("binder:100_2") })
    }

    @Test
    fun fallsBackToAsciiScanForNonProtobufPayload() {
        val raw = "noise\u0000SIGSEGV\u0000/data/app/base.apk!libfoo.so\u0000ok".toByteArray()
        val lines = LastExit.tombstoneLines(raw)
        assertTrue(lines.any { it == "SIGSEGV" })
        assertTrue(lines.any { it.contains("libfoo.so") })
    }
}
