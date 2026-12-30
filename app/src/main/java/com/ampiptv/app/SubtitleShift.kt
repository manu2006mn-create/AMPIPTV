package com.ampiptv.app

/**
 * Deplasarea timpilor dintr-un fișier WebVTT, pentru sincronizarea
 * subtitrării externe cu filmul.
 *
 * Media3/ExoPlayer nu are un API direct de offset pentru subtitrări
 * externe, așa că rescriem timpii cue-urilor: offset pozitiv =
 * traducerea apare mai devreme (timpii scad), offset negativ =
 * traducerea apare mai târziu (timpii cresc). Timpii nu coboară
 * sub zero. Restul fișierului (text, setări de poziție) rămâne intact.
 */
object SubtitleShift {

    // 00:01:23.456 --> 00:01:25.000  (orele pot lipsi: 01:23.456)
    private val cueRegex = Regex(
        """((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})\s+-->\s+((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})"""
    )

    fun shiftWebVtt(content: String, offsetMs: Long): String {
        if (offsetMs == 0L) return content
        return cueRegex.replace(content) { match ->
            val start = parseTimestamp(match.groupValues[1])
            val end = parseTimestamp(match.groupValues[2])
            if (start == null || end == null) {
                match.value
            } else {
                val newStart = (start - offsetMs).coerceAtLeast(0L)
                val newEnd = (end - offsetMs).coerceAtLeast(newStart)
                "${formatTimestamp(newStart)} --> ${formatTimestamp(newEnd)}"
            }
        }
    }

    private fun parseTimestamp(value: String): Long? {
        val parts = value.replace(',', '.').split(":")
        return try {
            when (parts.size) {
                3 -> parts[0].toLong() * 3_600_000L +
                    parts[1].toLong() * 60_000L +
                    (parts[2].toDouble() * 1000).toLong()
                2 -> parts[0].toLong() * 60_000L +
                    (parts[1].toDouble() * 1000).toLong()
                else -> null
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun formatTimestamp(ms: Long): String {
        val hours = ms / 3_600_000L
        val minutes = (ms % 3_600_000L) / 60_000L
        val seconds = (ms % 60_000L) / 1000L
        val millis = ms % 1000L
        return "%02d:%02d:%02d.%03d".format(hours, minutes, seconds, millis)
    }
}
