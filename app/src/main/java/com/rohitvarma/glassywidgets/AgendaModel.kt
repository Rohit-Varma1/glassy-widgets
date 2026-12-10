package com.rohitvarma.glassywidgets

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal sealed interface AgendaRow {
    data class Day(val date: LocalDate, val label: String) : AgendaRow
    data class Event(val event: EventInstance, val date: LocalDate, val now: Boolean, val joinable: Boolean) : AgendaRow
    data class Message(val text: String) : AgendaRow
}

internal object AgendaModel {
    /**
     * Today's remaining events first (the widget header already names today), then each later day
     * that has something on it. Days with nothing are skipped to keep the list short.
     */
    fun rows(events: List<EventInstance>, today: LocalDate, nowMillis: Long, zone: ZoneId, days: Int): List<AgendaRow> {
        val rows = mutableListOf<AgendaRow>()
        for (offset in 0 until days) {
            val date = today.plusDays(offset.toLong())
            val dayEvents = eventsOn(events, date, today, nowMillis, zone)
            if (offset == 0) {
                if (dayEvents.isEmpty()) rows += AgendaRow.Message(if (events.any { it.startDate(zone) == today }) "Nothing else today" else "Nothing on today")
            } else if (dayEvents.isNotEmpty()) {
                rows += AgendaRow.Day(date, dayLabel(date, today))
            }
            for (event in dayEvents) {
                val now = !event.allDay && event.begin <= nowMillis && nowMillis < event.end
                rows += AgendaRow.Event(event, date, now, joinable = offset == 0 && !event.allDay && event.joinUrl != null)
            }
        }
        return rows
    }

    /** All-day events show on every day they cover; timed ones on the day they start, or today while still on. */
    fun eventsOn(events: List<EventInstance>, date: LocalDate, today: LocalDate, nowMillis: Long, zone: ZoneId): List<EventInstance> =
        events.filter { event ->
            if (event.allDay) {
                !date.isBefore(event.startDate(zone)) && !date.isAfter(event.endDate(zone))
            } else if (date == today) {
                event.end > nowMillis && !event.startDate(zone).isAfter(today)
            } else {
                event.startDate(zone) == date
            }
        }.sortedWith(compareBy<EventInstance>({ !it.allDay }, { it.begin }, { it.title }))

    /** Timed events still to come or still on today. */
    fun remainingToday(events: List<EventInstance>, today: LocalDate, nowMillis: Long, zone: ZoneId): Int =
        eventsOn(events, today, today, nowMillis, zone).count { !it.allDay }

    fun dayLabel(date: LocalDate, today: LocalDate, locale: Locale = Locale.getDefault()): String {
        val short = DateTimeFormatter.ofPattern("EEE, MMM d", locale).format(date)
        return when (date) {
            today.plusDays(1) -> "Tomorrow · $short"
            else -> short
        }
    }

    fun headerDate(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(date)
            .replace(Regex(""",?\s*${date.year}"""), "")

    /** "30m", "1h", "1h 30m"; nothing for zero-length reminders. */
    fun duration(event: EventInstance): String? {
        val minutes = ((event.end - event.begin) / 60_000).toInt()
        if (minutes <= 0 || event.allDay) return null
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> "${m}m"
            m == 0 -> "${h}h"
            else -> "${h}h ${m}m"
        }
    }

    /** A short place: "Teams" instead of "Microsoft Teams Meeting", the first room of a list, no raw links. */
    fun place(event: EventInstance): String? {
        val location = event.location.trim()
        val fromLink = event.joinUrl?.let { MeetingLinks.label(it) }
        if (location.isEmpty()) return fromLink
        if (location.contains("Microsoft Teams", ignoreCase = true)) return "Teams"
        if (location.startsWith("http", ignoreCase = true)) return fromLink ?: "Online"
        return location.split(';').map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("http") } ?: fromLink
    }
}
