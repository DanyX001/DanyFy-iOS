// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.danyfy.api

/** Platform IO exception type (`java.io.IOException` on JVM/Android, `Exception` on iOS). */
expect open class PlatformIOException(message: String?) : Exception

/** Current wall-clock time in epoch milliseconds. */
expect fun currentEpochMs(): Long

/** Parses an ISO-8601 date or timestamp ("2026-10-31", "2026-10-31T00:00:00Z") into epoch ms, or null. */
expect fun parseIsoEpochMs(iso: String): Long?
