package com.maxrave.simpmusic.expect

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterMediumStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.dateWithTimeIntervalSince1970
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

actual fun platformOsName(): String = "iOS"

actual fun <R> platformSynchronized(
    lock: Any,
    block: () -> R,
): R = block()

@OptIn(ExperimentalTime::class)
actual fun platformCurrentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

private val nanoOrigin = TimeSource.Monotonic.markNow()

actual fun platformNanoTime(): Long = nanoOrigin.elapsedNow().inWholeNanoseconds

actual fun platformIsRtl(text: String): Boolean =
    text.any { ch ->
        val code = ch.code
        (code in 0x0590..0x08FF) || (code in 0xFB1D..0xFDFF) || (code in 0xFE70..0xFEFF)
    }

actual fun platformFormatEpochMillis(epochMillis: Long): String {
    if (epochMillis <= 0L) return "Never"
    val formatter =
        NSDateFormatter().apply {
            dateStyle = NSDateFormatterMediumStyle
            timeStyle = NSDateFormatterShortStyle
        }
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(epochMillis / 1000.0))
}

actual fun platformFileLength(path: String): Long = 0L

actual fun platformReadText(path: String): String = ""

actual fun platformReadBytesRange(
    path: String,
    from: Long,
): ByteArray = ByteArray(0)

actual fun platformWriteBytes(
    path: String,
    bytes: ByteArray?,
) {}
