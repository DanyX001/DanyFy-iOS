// DanyFy (https://github.com/DanyX001/DanyFy), GPL-3.0.
// Reuse requires keeping these notices intact and publishing full source under GPL-3.0.
package com.danyfy.api

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

actual open class PlatformIOException actual constructor(message: String?) : Exception(message)

actual fun currentEpochMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

private val ISO_DATETIME = Regex(
    """^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|[+-]\d{2}:?\d{2})?)?$""",
)

actual fun parseIsoEpochMs(iso: String): Long? {
    val trimmed = iso.trim()
    val m = ISO_DATETIME.matchEntire(trimmed) ?: ISO_DATETIME.matchEntire(trimmed.take(10)) ?: return null
    val year = m.groupValues[1].toIntOrNull() ?: return null
    val month = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
    val day = m.groupValues[3].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
    val hour = m.groupValues[4].toIntOrNull() ?: 0
    val minute = m.groupValues[5].toIntOrNull() ?: 0
    val second = m.groupValues[6].toIntOrNull() ?: 0
    val fracRaw = m.groupValues[7]
    val millis = if (fracRaw.isEmpty()) 0 else fracRaw.padEnd(3, '0').take(3).toIntOrNull() ?: 0
    val tz = m.groupValues[8]
    val offsetMinutes = when {
        tz.isEmpty() || tz == "Z" -> 0
        else -> {
            val sign = if (tz[0] == '-') -1 else 1
            val digits = tz.substring(1).replace(":", "")
            val tzH = digits.take(2).toIntOrNull() ?: return null
            val tzM = digits.drop(2).take(2).toIntOrNull() ?: 0
            sign * (tzH * 60 + tzM)
        }
    }
    val days = daysFromCivil(year, month, day)
    val totalSec = days * 86_400L + hour * 3_600L + minute * 60L + second - offsetMinutes * 60L
    return totalSec * 1_000L + millis
}

/** Howard Hinnant's civil-to-days algorithm (UTC epoch 1970-01-01 = 0). */
private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = (year - if (month <= 2) 1 else 0).toLong()
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val mp = month + if (month > 2) -3 else 9
    val doy = (153L * mp + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146_097 + doe - 719_468
}
