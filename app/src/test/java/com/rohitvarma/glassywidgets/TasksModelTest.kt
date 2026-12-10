package com.rohitvarma.glassywidgets

import com.rohitvarma.glassywidgets.tasks.TaskItem
import com.rohitvarma.glassywidgets.tasks.TaskListInfo
import com.rohitvarma.glassywidgets.tasks.TaskRepeats
import com.rohitvarma.glassywidgets.tasks.TaskRow
import com.rohitvarma.glassywidgets.tasks.TasksApi
import com.rohitvarma.glassywidgets.tasks.TasksModel
import com.rohitvarma.glassywidgets.tasks.TasksSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class TasksModelTest {
    private val zone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 10, 2)
    private val lists = listOf(TaskListInfo("a", "My Tasks"), TaskListInfo("b", "Bills"))

    private fun task(id: String, due: LocalDate?, list: String = "a", completedAt: Instant? = null) = TaskItem(
        id = id, listId = list, title = "Task $id", due = due, completed = completedAt != null,
        completedAt = completedAt, position = id, webViewLink = null,
    )

    private val now = today.atTime(11, 0).atZone(zone).toInstant().toEpochMilli()

    private fun labels(rows: List<TaskRow>) = rows.map {
        when (it) {
            is TaskRow.Section -> "[${it.label}]"
            is TaskRow.Task -> it.task.id + (it.dueLabel?.let { d -> "($d)" } ?: "")
            is TaskRow.Event -> "@" + it.event.title + (if (it.now) "(now)" else "")
            is TaskRow.Message -> "<${it.text}>"
        }
    }

    private fun event(title: String, date: LocalDate, hour: Int?, minutes: Long = 60) = EventInstance(
        eventId = title.hashCode().toLong(), calendarId = 6, title = title, location = "",
        begin = if (hour == null) date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        else date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli(),
        end = if (hour == null) date.plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        else date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli() + minutes * 60_000,
        allDay = hour == null, color = 0, tentative = false, unanswered = false, joinUrl = null, isOutlook = false,
    )

    private fun rows(snapshot: TasksSnapshot, lists: Set<String>?, events: List<EventInstance> = emptyList(), days: Int = 14, overdue: Boolean = false, undated: Boolean = false) =
        TasksModel.rows(snapshot, lists, events, today, now, days, overdue, undated, predictRepeats = false, zone = zone, locale = Locale.US)

    @Test
    fun emptyDaysAreSkippedAndOverdueIsOptional() {
        val tickedThisMorning = today.atTime(9, 0).atZone(zone).toInstant()
        val snapshot = TasksSnapshot(
            lists,
            listOf(
                task("old", today.minusDays(1)),
                task("today", today),
                task("done", today.minusDays(3), completedAt = tickedThisMorning),
                task("tomorrow", today.plusDays(1)),
                task("monday", LocalDate.of(2026, 10, 5)),
                task("later", today.plusDays(20)),
                task("undated", null),
            ),
            Instant.now(),
        )
        assertEquals(
            listOf("today", "[Tomorrow · Sat, Oct 3]", "tomorrow", "[Mon, Oct 5]", "monday"),
            labels(rows(snapshot, setOf("a"))),
        )
        assertEquals(
            listOf("old(Since yesterday)", "today"),
            labels(rows(snapshot, setOf("a"), days = 1, overdue = true)),
        )
        assertEquals("1 task · 2 events", TasksModel.summary(snapshot, setOf("a"), today, showOverdue = false, eventsLeft = 2))
        assertEquals("1 task · 1 overdue", TasksModel.summary(snapshot, setOf("a"), today, showOverdue = true, eventsLeft = 0))
    }

    @Test
    fun eventsMergeWithTasksDayByDay() {
        val snapshot = TasksSnapshot(lists, listOf(task("bill", today), task("done", today, completedAt = today.atTime(8, 0).atZone(zone).toInstant())), Instant.now())
        val events = listOf(
            event("Standup", today, 9),                // finished before 11:00, dropped
            event("Lunch", today, 10, minutes = 120),  // on now
            event("Gandhi Jayanti", today, null),      // all-day holiday
            event("Dinner", today.plusDays(3), 19),
        )
        assertEquals(
            listOf("bill", "@Gandhi Jayanti", "@Lunch(now)", "[Mon, Oct 5]", "@Dinner"),
            labels(rows(snapshot, null, events)),
        )
    }

    @Test
    fun anEmptyTodaySaysSoAndUndatedShowsWhenAsked() {
        val snapshot = TasksSnapshot(lists, listOf(task("undated", null)), Instant.now())
        assertEquals(listOf("<Nothing today>", "[No date]", "undated"), labels(rows(snapshot, null, undated = true)))
        assertEquals("All clear today", TasksModel.summary(snapshot, null, today, showOverdue = true, eventsLeft = 0))
    }

    @Test
    fun listNamesShowOnlyWhenSeveralListsAreMixed() {
        val snapshot = TasksSnapshot(lists, listOf(task("a1", today), task("b1", today, list = "b")), Instant.now())
        assertEquals(listOf("My Tasks", "Bills"), rows(snapshot, null).filterIsInstance<TaskRow.Task>().map { it.listTitle })
        assertTrue(rows(snapshot, setOf("b")).filterIsInstance<TaskRow.Task>().all { it.listTitle == null })
    }

    @Test
    fun googleTaskJsonParsesDateOnlyDue() {
        val json = JSONObject(
            """{"id":"t1","title":" Pay bill ","status":"completed","due":"2026-10-02T00:00:00.000Z",
               "completed":"2026-10-02T13:05:00.000Z","position":"00001","webViewLink":"https://tasks.google.com/task/t1"}""",
        )
        val task = TasksApi.parseTask(json, "a")
        assertEquals("Pay bill", task.title)
        assertEquals(today, task.due)
        assertTrue(task.completed)
        assertEquals("https://tasks.google.com/task/t1", task.webViewLink)
    }

    @Test
    fun completingTasksRemovesThemRegardlessOfScheduledDate() {
        val open = listOf(task("today", today), task("future", today.plusDays(1)), task("undated", null))
        val completed = open.map { it.copy(completed = true, completedAt = Instant.ofEpochMilli(now)) }
        assertEquals(3, rows(TasksSnapshot(lists, open, null), null, undated = true).filterIsInstance<TaskRow.Task>().size)
        assertEquals(listOf("<Nothing today>"), labels(rows(TasksSnapshot(lists, completed, null), null, overdue = true, undated = true)))
    }

    @Test
    fun aCompletedDailyTaskStaysHiddenButStillAnchorsFutureRows() {
        val completed = task("bonus", today, completedAt = Instant.ofEpochMilli(now)).copy(title = "Claim galaxy store daily bonus")
        val result = TasksModel.rows(TasksSnapshot(lists, listOf(completed), null), null, emptyList(), today, now, 3, false, false, zone = zone)
        assertEquals(TaskRow.Message("Nothing today"), result.first())
        val tasks = result.filterIsInstance<TaskRow.Task>()
        assertEquals(listOf(today.plusDays(1), today.plusDays(2)), tasks.map { it.task.due })
        assertTrue(tasks.all { !it.task.completed && it.predicted != null })
    }

    @Test
    fun aPredictedCopyTickedInTheWidgetIsHiddenButLaterCopiesStay() {
        val paid = task("card1", today.minusDays(24), completedAt = Instant.ofEpochMilli(now)).copy(title = "Card payment due 11th")
        val snapshot = TasksSnapshot(lists, listOf(paid), null)
        fun dues(done: Set<String>) = TasksModel.rows(snapshot, null, emptyList(), today, now, 60, false, false, zone = zone, doneRepeats = done)
            .filterIsInstance<TaskRow.Task>().map { it.task.due }
        val october = LocalDate.of(2026, 10, 8)
        assertEquals(listOf(october, october.plusMonths(1)), dues(emptySet()))
        val copy = TasksModel.predictions(snapshot.tasks, today, october).getValue(october).single().first
        assertEquals(listOf(october.plusMonths(1)), dues(setOf(TaskRepeats.copyKey(copy))))
    }
}
