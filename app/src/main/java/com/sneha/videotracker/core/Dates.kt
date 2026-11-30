package com.sneha.videotracker.core

import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object Dates {
    private val fallbackPatterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEE, dd MMM yyyy HH:mm zzz",
        "dd MMM yyyy HH:mm:ss Z",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd",
        "MMM d, yyyy",
        "MMMM d, yyyy",
        "d MMM yyyy",
        "MM/dd/yyyy",
    )

    private val relative = Regex("""(?i)^(an?|\d+)\s*(second|sec|minute|min|hour|hr|day|week|month|year)s?\s+ago$""")

    /** "3 days ago", "an hour ago", "today", "yesterday" → epoch millis (relative to [now]), or null. */
    fun parseRelative(raw: String?, now: Long = System.currentTimeMillis()): Long? {
        val s = raw?.trim()?.lowercase() ?: return null
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        fun midnight(daysBack: Int) = cal.apply {
            add(java.util.Calendar.DAY_OF_YEAR, -daysBack)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        if (s == "today" || s == "just now") return if (s == "today") midnight(0) else now
        if (s == "yesterday") return midnight(1)
        val m = relative.find(s) ?: return null
        val n = m.groupValues[1].toLongOrNull() ?: 1L
        val unit = when (m.groupValues[2]) {
            "second", "sec" -> 1_000L
            "minute", "min" -> 60_000L
            "hour", "hr" -> 3_600_000L
            "day" -> 86_400_000L
            "week" -> 7 * 86_400_000L
            "month" -> 30 * 86_400_000L
            else -> 365 * 86_400_000L
        }
        // Day-or-longer units only say which day: snap to that day's midnight so the value is stable between refreshes
        return if (unit >= 86_400_000L) midnight(0) - n * unit else now - n * unit
    }

    /** True for values with a day but no time of day ("2026-11-30", "Nov 30, 2026", "2 days ago", "yesterday"). */
    fun isDayOnly(raw: String?): Boolean {
        val s = raw?.trim()?.lowercase() ?: return false
        return !s.contains(':') && (Regex("""\d{4}""").containsMatchIn(s) || Regex("""day|week|month|year|today""").containsMatchIn(s))
    }

    /** Parses RSS (RFC 822) and Atom (ISO 8601) dates to epoch millis, or null. Also understands "2 days ago". */
    fun parse(raw: String?): Long? {
        val s = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        parseRelative(s)?.let { return it }
        runCatching { return OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        runCatching { return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
        for (p in fallbackPatterns) {
            runCatching {
                val f = SimpleDateFormat(p, Locale.US).apply { isLenient = false }
                return f.parse(s)!!.time
            }
        }
        return null
    }
}
