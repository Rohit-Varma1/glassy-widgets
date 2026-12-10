package com.rohitvarma.glassywidgets

import java.util.Locale

/** Outlook can sync several local records for one invitation, each with a different event ID. */
internal object CalendarEventDeduplicator {
    private val whitespace = Regex("\\s+")
    private data class OccurrenceKey(
        val calendarId: Long,
        val begin: Long,
        val end: Long,
        val allDay: Boolean,
        val identity: Any,
    )

    private data class Invitation(val title: String, val organizer: String, val joinUrl: String)
    private data class Uid(val value: String)

    fun distinct(events: List<EventInstance>): List<EventInstance> {
        val unique = linkedMapOf<OccurrenceKey, EventInstance>()
        for (event in events) {
            val uid = event.uid?.trim()?.takeIf { it.isNotEmpty() }
            val organizer = event.organizer.trim().lowercase(Locale.ROOT)
            val joinUrl = event.joinUrl?.trim()?.takeIf { it.isNotEmpty() }
            val title = event.title.trim().replace(whitespace, " ")
            val identity = when {
                !event.isOutlook -> event.eventId
                uid != null -> Uid(uid)
                // A matching title/time alone is not enough to hide an event. Outlook often
                // omits the iCalendar UID, so require the same organizer AND meeting URL.
                organizer.isNotEmpty() && joinUrl != null && title.isNotEmpty() && title != "(No title)" ->
                    Invitation(title, organizer, joinUrl)
                else -> event.eventId
            }
            val key = OccurrenceKey(event.calendarId, event.begin, event.end, event.allDay, identity)
            val previous = unique[key]
            // Keep one complete source record, including its RSVP state and tap target. The
            // highest local ID is the most recently inserted copy, not a last-modified timestamp.
            if (previous == null || event.eventId > previous.eventId) unique[key] = event
        }
        return unique.values.toList()
    }
}
