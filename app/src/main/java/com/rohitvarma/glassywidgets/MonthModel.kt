package com.rohitvarma.glassywidgets

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

/** The weeks shown for one month: whole rows from the week holding the 1st to the week holding the last day. */
internal data class MonthGrid(
    val month: YearMonth,
    val weeks: List<List<LocalDate>>,
    val weekNumbers: List<Int>,
) {
    val first: LocalDate get() = weeks.first().first()
    val last: LocalDate get() = weeks.last().last()

    /** Which row holds [date], or -1. */
    fun rowOf(date: LocalDate): Int = weeks.indexOfFirst { date in it }
}

internal object MonthModel {
    fun grid(month: YearMonth, weekFields: WeekFields): MonthGrid {
        val start = month.atDay(1).with(TemporalAdjusters.previousOrSame(weekFields.firstDayOfWeek))
        val end = month.atEndOfMonth()
        val weeks = mutableListOf<List<LocalDate>>()
        var rowStart = start
        while (!rowStart.isAfter(end)) {
            weeks += (0L until 7L).map { rowStart.plusDays(it) }
            rowStart = rowStart.plusWeeks(1)
        }
        val numbers = weeks.map { it.first().get(weekFields.weekOfWeekBasedYear()) }
        return MonthGrid(month, weeks, numbers)
    }

    /** How full each week's bar segment is: past weeks full, this week up to and including today. */
    fun weekProgress(grid: MonthGrid, today: LocalDate): List<Float> {
        val viewed = grid.month
        val current = YearMonth.from(today)
        return when {
            viewed.isBefore(current) -> grid.weeks.map { 1f }
            viewed.isAfter(current) -> grid.weeks.map { 0f }
            else -> {
                val row = grid.rowOf(today)
                grid.weeks.mapIndexed { i, week ->
                    when {
                        i < row -> 1f
                        i > row -> 0f
                        else -> (week.indexOf(today) + 1) / 7f
                    }
                }
            }
        }
    }

    /** The line under the month name: where today sits in the month, or how far away the month is. */
    fun subtitle(grid: MonthGrid, today: LocalDate, showWeekNumber: Boolean, eventCount: Int): String {
        val current = YearMonth.from(today)
        val viewed = grid.month
        if (viewed != current) {
            val months = ChronoUnit.MONTHS.between(current, viewed).toInt()
            val distance = when (months) {
                1 -> "Next month"
                -1 -> "Last month"
                else -> if (months > 0) "In $months months" else "${-months} months ago"
            }
            return if (eventCount > 0) "$distance · ${plural(eventCount, "event")}" else distance
        }
        val row = grid.rowOf(today)
        val parts = mutableListOf<String>()
        if (showWeekNumber) parts += "Week ${grid.weekNumbers[row]}"
        val weeksAfter = grid.weeks.size - 1 - row
        val daysLeft = (viewed.lengthOfMonth() - today.dayOfMonth)
        when {
            daysLeft == 0 -> parts += "Last day of the month"
            weeksAfter == 0 -> parts += "Last week · ${plural(daysLeft, "day")} left"
            else -> {
                parts += plural(weeksAfter, "more week")
                parts += "${plural(daysLeft, "day")} left"
            }
        }
        return parts.joinToString(" · ")
    }

    /** How many events touch each date, counting a multi-day event on every day it covers. */
    fun eventCounts(events: List<EventInstance>, grid: MonthGrid, zone: ZoneId): Map<LocalDate, Int> {
        val counts = HashMap<LocalDate, Int>()
        for (event in events) {
            var day = maxOf(event.startDate(zone), grid.first)
            val last = minOf(event.endDate(zone), grid.last)
            while (!day.isAfter(last)) {
                counts[day] = (counts[day] ?: 0) + 1
                day = day.plusDays(1)
            }
        }
        return counts
    }

    private fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"
}
