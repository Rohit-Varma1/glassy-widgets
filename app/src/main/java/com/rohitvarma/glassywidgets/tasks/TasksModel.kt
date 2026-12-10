package com.rohitvarma.glassywidgets.tasks

import com.rohitvarma.glassywidgets.AgendaModel
import com.rohitvarma.glassywidgets.EventInstance
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal sealed interface TaskRow {
    data class Section(val label: String) : TaskRow
    /** [predicted] is set on a display-only copy, not an API task that can be completed. */
    data class Task(
        val task: TaskItem,
        val listTitle: String?,
        val dueLabel: String?,
        val overdue: Boolean,
        val predicted: RepeatPrediction? = null,
    ) : TaskRow
    data class Event(val event: EventInstance, val now: Boolean, val joinable: Boolean) : TaskRow
    data class Message(val text: String) : TaskRow
}

/** The personal agenda: Google Tasks and calendar events merged day by day, like Google Calendar's widget. */
internal object TasksModel {
    /**
     * Today first (unlabelled, as the header names it), then each later day that has a task or an
     * event; empty days are skipped.
     * Within a day: open tasks, all-day events (holidays), then timed events by start. Completed
     * tasks are hidden, but remain available as anchors for future predictions. Open tasks from
     * earlier days sit at the top of Today, with their date, only when [showOverdue] is on.
     */
    fun rows(
        snapshot: TasksSnapshot,
        selectedLists: Set<String>?,
        events: List<EventInstance>,
        today: LocalDate,
        nowMillis: Long,
        days: Int,
        showOverdue: Boolean,
        showUndated: Boolean,
        predictRepeats: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        excludedRepeatTasks: Set<String> = emptySet(),
        doneRepeats: Set<String> = emptySet(),
    ): List<TaskRow> {
        val tasks = snapshot.tasks.filter { selectedLists == null || it.listId in selectedLists }
        val listTitles = snapshot.lists.associate { it.id to it.title }
        val showListNames = tasks.map { it.listId }.distinct().size > 1
        fun taskRow(task: TaskItem, dueLabel: String? = null, overdue: Boolean = false) =
            TaskRow.Task(task, if (showListNames) listTitles[task.listId] else null, dueLabel, overdue)

        val open = tasks.filter { !it.completed }.sortedWith(compareBy<TaskItem>({ it.due }, { it.position }))
        val short = DateTimeFormatter.ofPattern("MMM d", locale)
        val lastDay = today.plusDays(days.coerceAtLeast(1).toLong() - 1)
        val predictions = if (predictRepeats) predictions(tasks, today, lastDay, excludedRepeatTasks, doneRepeats) else emptyMap()

        val rows = mutableListOf<TaskRow>()
        for (offset in 0 until days.coerceAtLeast(1)) {
            val date = today.plusDays(offset.toLong())
            val isToday = offset == 0
            val dayTasks = buildList {
                if (isToday && showOverdue) {
                    open.filter { it.due != null && it.due < today }
                        .forEach { add(taskRow(it, dueLabel = sinceLabel(it.due!!, today, short), overdue = true)) }
                }
                open.filter { it.due == date }.forEach { add(taskRow(it)) }
                predictions[date].orEmpty().forEach { (task, kind) ->
                    add(TaskRow.Task(task, if (showListNames) listTitles[task.listId] else null, null, false, predicted = kind))
                }
            }
            val dayEvents = AgendaModel.eventsOn(events, date, today, nowMillis, zone).map { event ->
                val now = !event.allDay && event.begin <= nowMillis && nowMillis < event.end
                TaskRow.Event(event, now, joinable = isToday && !event.allDay && event.joinUrl != null)
            }
            if (!isToday && dayTasks.isEmpty() && dayEvents.isEmpty()) continue

            // Today needs no label: the widget header already names the day.
            if (!isToday) rows += TaskRow.Section(AgendaModel.dayLabel(date, today, locale))
            if (isToday && dayTasks.isEmpty() && dayEvents.isEmpty()) rows += TaskRow.Message("Nothing today")
            rows += dayTasks
            rows += dayEvents.filter { it.event.allDay }
            rows += dayEvents.filter { !it.event.allDay }
        }

        if (showUndated) {
            val undated = open.filter { it.due == null }
            if (undated.isNotEmpty()) {
                rows += TaskRow.Section("No date")
                undated.forEach { rows += taskRow(it) }
            }
        }
        return rows
    }

    /**
     * Upcoming copies of repeating tasks by date, read from their titles and anchored to each
     * task's latest real copy. A date that already has a real copy of the task gets no prediction,
     * nor does a copy in [doneRepeats]: Google reports a copy ticked ahead of its day only once
     * that day arrives.
     */
    fun predictions(
        tasks: List<TaskItem>,
        today: LocalDate,
        lastDay: LocalDate,
        excludedRepeatTasks: Set<String> = emptySet(),
        doneRepeats: Set<String> = emptySet(),
    ): Map<LocalDate, List<Pair<TaskItem, RepeatPrediction>>> {
        val result = sortedMapOf<LocalDate, MutableList<Pair<TaskItem, RepeatPrediction>>>()
        tasks.filter { it.due != null }
            .groupBy(TaskRepeats::key)
            .forEach { (key, copies) ->
                if (key in excludedRepeatTasks) return@forEach
                val latest = copies.maxBy { it.due!! }
                val prediction = TaskRepeats.predictionOf(latest.title) ?: return@forEach
                if (!TaskRepeats.isLive(latest, prediction.kind, today)) return@forEach
                val realDates = copies.mapNotNull { it.due }.toSet()
                TaskRepeats.upcoming(prediction.kind, latest.due!!, today, lastDay)
                    .filter { it !in realDates }
                    .forEach { date ->
                        val copy = latest.copy(id = "${latest.id}@$date", due = date, completed = false, completedAt = null)
                        if (TaskRepeats.copyKey(copy) in doneRepeats) return@forEach
                        result.getOrPut(date) { mutableListOf() } += copy to prediction
                    }
            }
        return result
    }

    /** The header line: tasks still open today, events still to come today, and overdue tasks when shown. */
    fun summary(
        snapshot: TasksSnapshot,
        selectedLists: Set<String>?,
        today: LocalDate,
        showOverdue: Boolean,
        eventsLeft: Int,
    ): String {
        val open = snapshot.tasks.filter { !it.completed && (selectedLists == null || it.listId in selectedLists) }
        val dueToday = open.count { it.due == today }
        val overdue = if (showOverdue) open.count { it.due != null && it.due < today } else 0
        val parts = buildList {
            if (dueToday > 0) add(if (dueToday == 1) "1 task" else "$dueToday tasks")
            if (eventsLeft > 0) add(if (eventsLeft == 1) "1 event" else "$eventsLeft events")
            if (overdue > 0) add("$overdue overdue")
        }
        return parts.joinToString(" · ").ifEmpty { "All clear today" }
    }

    private fun sinceLabel(due: LocalDate, today: LocalDate, format: DateTimeFormatter): String =
        if (due == today.minusDays(1)) "Since yesterday" else "Since ${format.format(due)}"
}
