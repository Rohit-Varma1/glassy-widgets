package com.rohitvarma.glassywidgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.WeekFields

class MonthModelTest {
    private val today = LocalDate.of(2026, 10, 2) // a Friday

    @Test
    fun octoberWithSundayWeeksHasFiveRowsFromSeptember27() {
        val grid = MonthModel.grid(YearMonth.of(2026, 10), WeekFields.SUNDAY_START)
        assertEquals(5, grid.weeks.size)
        assertEquals(LocalDate.of(2026, 9, 27), grid.first)
        assertEquals(LocalDate.of(2026, 10, 31), grid.last)
        assertEquals(40, grid.weekNumbers[0])
    }

    @Test
    fun mondayWeeksUseIsoNumbers() {
        val grid = MonthModel.grid(YearMonth.of(2026, 10), WeekFields.ISO)
        assertEquals(LocalDate.of(2026, 9, 28), grid.first)
        assertEquals(40, grid.weekNumbers[0])
        assertEquals(LocalDate.of(2026, 11, 1), grid.last)
    }

    @Test
    fun subtitleCountsWeeksAndDaysLeft() {
        val grid = MonthModel.grid(YearMonth.of(2026, 10), WeekFields.SUNDAY_START)
        assertEquals("Week 40 · 4 more weeks · 29 days left", MonthModel.subtitle(grid, today, true, 0))
        assertEquals("Last week · 3 days left", MonthModel.subtitle(grid, LocalDate.of(2026, 10, 28), false, 0))
        assertEquals("Week 44 · Last day of the month", MonthModel.subtitle(grid, LocalDate.of(2026, 10, 31), true, 0))
    }

    @Test
    fun subtitleForOtherMonths() {
        val next = MonthModel.grid(YearMonth.of(2026, 11), WeekFields.SUNDAY_START)
        assertEquals("Next month · 3 events", MonthModel.subtitle(next, today, true, 3))
        val past = MonthModel.grid(YearMonth.of(2026, 7), WeekFields.SUNDAY_START)
        assertEquals("3 months ago", MonthModel.subtitle(past, today, true, 0))
    }

    @Test
    fun weekProgressFillsUpToToday() {
        val grid = MonthModel.grid(YearMonth.of(2026, 10), WeekFields.SUNDAY_START)
        val progress = MonthModel.weekProgress(grid, LocalDate.of(2026, 10, 13)) // Tuesday of row 2
        assertEquals(listOf(1f, 1f, 3f / 7f, 0f, 0f), progress)
    }

    @Test
    fun multiDayAllDayEventCountsOnEveryDay() {
        val grid = MonthModel.grid(YearMonth.of(2026, 10), WeekFields.SUNDAY_START)
        val trip = allDay(LocalDate.of(2026, 10, 5), days = 3)
        val counts = MonthModel.eventCounts(listOf(trip), grid, ZoneId.of("America/New_York"))
        assertEquals(mapOf(LocalDate.of(2026, 10, 5) to 1, LocalDate.of(2026, 10, 6) to 1, LocalDate.of(2026, 10, 7) to 1), counts)
    }
}

class AgendaModelTest {
    private val zone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 10, 2)
    private val now = millis(today.atTime(11, 0))

    @Test
    fun finishedMeetingsDropAndTheOngoingOneIsNow() {
        val events = listOf(
            timed(1, today.atTime(9, 0), 30),
            timed(2, today.atTime(10, 30), 60, join = "https://teams.microsoft.com/l/meetup-join/x"),
            timed(3, today.atTime(13, 30), 30),
            timed(4, today.plusDays(1).atTime(9, 0), 30),
        )
        val rows = AgendaModel.rows(events, today, now, zone, 7)
        val ids = rows.filterIsInstance<AgendaRow.Event>().map { it.event.eventId }
        assertEquals(listOf(2L, 3L, 4L), ids)
        val ongoing = rows.filterIsInstance<AgendaRow.Event>().first()
        assertTrue(ongoing.now && ongoing.joinable)
        assertTrue(rows[2] is AgendaRow.Day)
        assertEquals(2, AgendaModel.remainingToday(events, today, now, zone))
    }

    @Test
    fun aFinishedDaySaysNothingElse() {
        val rows = AgendaModel.rows(listOf(timed(1, today.atTime(9, 0), 30)), today, now, zone, 3)
        assertEquals(listOf<AgendaRow>(AgendaRow.Message("Nothing else today")), rows)
    }

    @Test
    fun placeIsShortened() {
        assertEquals("Teams", AgendaModel.place(timed(1, today.atTime(9, 0), 30, location = "Microsoft Teams Meeting")))
        assertEquals("Room 4", AgendaModel.place(timed(1, today.atTime(9, 0), 30, location = "Room 4; Building B")))
        assertEquals("1h 30m", AgendaModel.duration(timed(1, today.atTime(9, 0), 90)))
    }

    @Test
    fun meetingLinksAreFound() {
        val text = "Join: <https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc%40thread.v2/0?context=%7b%7d> Meeting ID"
        assertEquals("https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc%40thread.v2/0?context=%7b%7d", MeetingLinks.find(text))
    }

    private fun millis(time: LocalDateTime) = time.atZone(zone).toInstant().toEpochMilli()

    private fun timed(id: Long, start: LocalDateTime, minutes: Long, join: String? = null, location: String = "") = EventInstance(
        eventId = id, calendarId = 9, title = "Meeting $id", location = location,
        begin = millis(start), end = millis(start.plusMinutes(minutes)), allDay = false, color = 0,
        tentative = false, unanswered = false, joinUrl = join, isOutlook = true,
    )
}

internal fun allDay(start: LocalDate, days: Long) = EventInstance(
    eventId = 99, calendarId = 9, title = "Trip", location = "",
    begin = start.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    end = start.plusDays(days).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    allDay = true, color = 0, tentative = false, unanswered = false, joinUrl = null, isOutlook = true,
)
