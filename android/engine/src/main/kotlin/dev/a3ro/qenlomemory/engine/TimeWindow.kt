package dev.a3ro.qenlomemory.engine

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * store.time_window: the stretch of time a query talks about ("two weeks ago", "last month", "in March"), as a wide
 * (from, to) in ms. Recall uses it as a hint that boosts memories saved in that stretch, never as a filter.
 * The phrases and the slack added on each side are store.py's, unchanged.
 */
object TimeWindow {
    private const val DAY = 86_400_000.0
    private val UNIT = mapOf("day" to 1.0, "week" to 7.0, "month" to 30.4, "year" to 365.0)
    private val NUM = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "a couple of" to 2, "a few" to 3, "several" to 4,
    )
    private val MONTHS: Map<String, Int> = buildMap {
        val full = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september",
            "october", "november", "december")
        full.forEachIndexed { i, m -> put(m, i + 1); put(m.take(3), i + 1) }
    }
    private const val N = "(\\d+|a couple of|a few|several|an?|one|two|three|four|five|six|seven|eight|nine|ten)"
    private val AGO = Regex("$N (day|week|month|year)s? ago")
    private val PAST_N = Regex("(?:past|last|previous) $N (day|week|month|year)s?")
    private val PAST = Regex("(?:past|last|this|previous) (day|week|month|year)\\b")
    private val TODAY = Regex("\\btoday\\b|\\btonight\\b|this morning")
    private val MONTH = Regex("\\b(?:in|during|on|of|since) (" +
        MONTHS.keys.sortedByDescending { it.length }.joinToString("|") + ")\\b(?:,? (\\d{4}))?")

    private fun count(word: String) = NUM[word] ?: word.toInt()

    fun of(text: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Long>? {
        val t = text.lowercase()
        // python's int() truncates toward zero, as Double.toLong() does
        fun back(lo: Double, hi: Double) = (nowMs - hi * DAY).toLong() to (nowMs - lo * DAY).toLong()
        AGO.find(t)?.let { m ->
            val n = count(m.groupValues[1]); val u = UNIT.getValue(m.groupValues[2])
            return back(maxOf(0.0, n * u - u - 2), n * u + u + 2)
        }
        PAST_N.find(t)?.let { m -> return back(0.0, count(m.groupValues[1]) * UNIT.getValue(m.groupValues[2]) + 2) }
        PAST.find(t)?.let { m ->
            return back(0.0, UNIT.getValue(m.groupValues[1]) * (if (m.value.startsWith("this")) 1 else 2) + 2)
        }
        if ("yesterday" in t) return back(0.0, 3.0)
        if (TODAY.containsMatchIn(t)) return back(0.0, 1.5)
        MONTH.find(t)?.let { m ->
            val now = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val mon = MONTHS.getValue(m.groupValues[1])
            val year = m.groupValues[2].toIntOrNull() ?: if (mon <= now.monthValue) now.year else now.year - 1
            val start = LocalDate.of(year, mon, 1)
            val end = start.plusMonths(1)
            fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
            return ms(start.minusDays(3)) to ms(end.plusDays(3))
        }
        return null
    }
}
