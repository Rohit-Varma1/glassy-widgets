package com.rohitvarma.glassywidgets

import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarSelectionTest {
    private fun cal(id: Long, type: String, visible: Boolean = true) =
        CalendarInfo(id, "c$id", "account", type, 0, visible)

    private val outlook = "com.microsoft.office.outlook.USER_ACCOUNT"

    /** The Pixel: Outlook syncs its calendars next to Google's. */
    private val pixel = listOf(cal(1, "com.google"), cal(2, "LOCAL"), cal(9, outlook), cal(10, outlook))

    /** The Fold on 2026-11-28: Outlook installed, its calendar sync off, only personal calendars. */
    private val fold = listOf(cal(1, "LOCAL"), cal(3, "com.osp.app.signin"), cal(6, "com.google"), cal(10, "com.google", visible = false))

    @Test fun workAgendaUsesOnlyOutlook() {
        assertEquals(setOf(9L, 10L), CalendarRepository.resolveSelection(pixel, null, CalendarSide.WORK))
    }

    @Test fun workAgendaNeverFallsBackToPersonalCalendars() {
        assertEquals(emptySet<Long>(), CalendarRepository.resolveSelection(fold, null, CalendarSide.WORK))
        // A pick whose calendars are gone (Outlook sync switched off, ids recreated) is not replaced by personal ones.
        assertEquals(emptySet<Long>(), CalendarRepository.resolveSelection(fold, setOf(9L, 12L), CalendarSide.WORK))
        // Unticking the last calendar behaves the same.
        assertEquals(emptySet<Long>(), CalendarRepository.resolveSelection(fold, emptySet(), CalendarSide.WORK))
    }

    @Test fun workAgendaKeepsADeliberatePick() {
        assertEquals(setOf(6L), CalendarRepository.resolveSelection(fold, setOf(6L), CalendarSide.WORK))
        assertEquals(setOf(1L, 9L), CalendarRepository.resolveSelection(pixel, setOf(1L, 9L, 77L), CalendarSide.WORK))
    }

    @Test fun workAgendaUsesAHiddenOutlookCalendarRatherThanNothing() {
        assertEquals(setOf(9L), CalendarRepository.resolveSelection(listOf(cal(1, "com.google"), cal(9, outlook, visible = false)), null, CalendarSide.WORK))
        assertEquals(setOf(10L), CalendarRepository.resolveSelection(listOf(cal(9, outlook, visible = false), cal(10, outlook)), null, CalendarSide.WORK))
    }

    @Test fun monthKeepsItsFallbackToEveryVisibleCalendar() {
        assertEquals(setOf(9L, 10L), CalendarRepository.resolveSelection(pixel, null, CalendarSide.WORK_OR_ALL))
        assertEquals(setOf(1L, 3L, 6L), CalendarRepository.resolveSelection(fold, null, CalendarSide.WORK_OR_ALL))
    }

    @Test fun personalAgendaIsUnchanged() {
        assertEquals(setOf(1L, 2L), CalendarRepository.resolveSelection(pixel, null, CalendarSide.PERSONAL))
        assertEquals(setOf(1L, 3L, 6L), CalendarRepository.resolveSelection(fold, null, CalendarSide.PERSONAL))
        assertEquals(setOf(9L), CalendarRepository.resolveSelection(listOf(cal(9, outlook)), null, CalendarSide.PERSONAL))
    }
}
