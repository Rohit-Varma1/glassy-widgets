package com.rohitvarma.glassywidgets

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarEventDeduplicatorTest {
    private val meeting = EventInstance(
        eventId = 441, calendarId = 9, title = "Integration follow-up", location = "Teams",
        begin = 1791309600000, end = 1791311400000, allDay = false, color = 0,
        tentative = true, unanswered = false, joinUrl = "https://teams.microsoft.com/l/meetup-join/example",
        isOutlook = true, organizer = "organizer@example.com",
    )

    @Test
    fun fiveOutlookCopiesBecomeOneWithAnIntactSourceRecordRegardlessOfQueryOrder() {
        val latest = meeting.copy(eventId = 565, unanswered = true)
        val copies = listOf(meeting, meeting.copy(eventId = 463), meeting.copy(eventId = 467), meeting.copy(eventId = 542), latest)
        assertEquals(listOf(latest), CalendarEventDeduplicator.distinct(copies))
        assertEquals(listOf(latest), CalendarEventDeduplicator.distinct(copies.reversed()))
    }

    @Test
    fun otherOccurrencesCalendarsAndDifferentMeetingsStayVisible() {
        val separate = listOf(
            meeting,
            meeting.copy(eventId = 2, begin = meeting.begin + 86400000, end = meeting.end + 86400000),
            meeting.copy(eventId = 3, calendarId = 10),
            meeting.copy(eventId = 4, title = "Another meeting"),
            meeting.copy(eventId = 5, organizer = "someone-else@example.com"),
            meeting.copy(eventId = 6, joinUrl = "https://teams.microsoft.com/l/meetup-join/another"),
            meeting.copy(eventId = 7, end = meeting.end + 60000),
            meeting.copy(eventId = 8, allDay = true),
        )
        assertEquals(separate, CalendarEventDeduplicator.distinct(separate))
    }

    @Test
    fun titleAndTimeAloneNeverMergeUnrelatedEvents() {
        for (event in listOf(meeting.copy(joinUrl = null), meeting.copy(organizer = ""), meeting.copy(isOutlook = false))) {
            val separate = listOf(event, event.copy(eventId = 900))
            assertEquals(separate, CalendarEventDeduplicator.distinct(separate))
        }
    }

    @Test
    fun distinctServerUidsAreNotCollapsedByTheLinkFallback() {
        val first = meeting.copy(uid = "invitation-a")
        val second = meeting.copy(eventId = 900, uid = "invitation-b")
        assertEquals(listOf(first, second), CalendarEventDeduplicator.distinct(listOf(first, second)))
    }

    @Test
    fun matchingServerUidWorksWithoutAJoinLinkButKeepsDifferentOccurrences() {
        val first = meeting.copy(uid = "invitation-a", joinUrl = null)
        val latest = first.copy(eventId = 900, unanswered = true)
        val next = latest.copy(begin = first.begin + 86400000, end = first.end + 86400000)
        assertEquals(listOf(latest, next), CalendarEventDeduplicator.distinct(listOf(first, latest, next)))
    }

    @Test
    fun repeatedProviderRowDoesNotAppearTwice() {
        assertEquals(listOf(meeting), CalendarEventDeduplicator.distinct(listOf(meeting, meeting)))
    }
}
