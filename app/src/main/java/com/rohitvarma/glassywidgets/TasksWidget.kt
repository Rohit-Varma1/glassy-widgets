package com.rohitvarma.glassywidgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import com.rohitvarma.glassywidgets.tasks.TaskRepeats
import com.rohitvarma.glassywidgets.tasks.TaskRow
import com.rohitvarma.glassywidgets.tasks.TasksConnection
import com.rohitvarma.glassywidgets.tasks.TasksModel
import com.rohitvarma.glassywidgets.tasks.TasksSnapshot
import com.rohitvarma.glassywidgets.tasks.TasksScheduler
import com.rohitvarma.glassywidgets.tasks.TasksStore
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The personal agenda: Google Tasks and Google calendar events (holidays, family, personal) day by
 * day as coloured chips, like Google Calendar's widget. Tasks tick off right in the widget.
 */
class TasksWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WidgetUpdater.refreshAll(context)
        TasksScheduler.syncNow(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle?) {
        render(context, manager, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        WidgetStyleStore.delete(context, ids)
    }

    override fun onDisabled(context: Context) {
        TasksScheduler.ensurePeriodic(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_SYNC) {
            TasksScheduler.syncNow(context)
        } else {
            super.onReceive(context, intent)
        }
    }

    companion object {
        private const val ACTION_SYNC = "com.rohitvarma.glassywidgets.action.TASKS_SYNC"
        private const val PREVIEW_ROWS = 8

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TasksWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) {
                val (widthDp, heightDp) = WidgetSize.of(manager, id)
                manager.updateAppWidget(id, buildViews(context, id, WidgetStyleStore.load(context, id), widthDp, heightDp))
            }
        }

        internal fun buildViews(
            context: Context,
            widgetId: Int,
            style: WidgetStyle,
            widthDp: Float,
            heightDp: Float,
            preview: Boolean = false,
        ): RemoteViews {
            val accent = style.accentColor(context)
            val density = context.resources.displayMetrics.density
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val nowMillis = System.currentTimeMillis()
            val locale = Locale.getDefault()
            val connection = TasksStore.connection(context)
            // Before Google Tasks is connected, the calendar events still show on their own.
            val snapshot = if (connection == TasksConnection.NONE) TasksSnapshot(emptyList(), emptyList(), null) else TasksStore.snapshot(context)
            val events = CalendarRepository.instances(
                context,
                CalendarRepository.resolveSelection(context, style.calendarIds, CalendarSide.PERSONAL),
                today.atStartOfDay(zone).toInstant().toEpochMilli(),
                today.plusDays(style.agendaDays.toLong()).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
            val rows = TasksModel.rows(
                snapshot, style.taskListIds, events, today, nowMillis,
                style.agendaDays, style.showOverdueTasks, style.showUndatedTasks, style.predictRepeats,
                excludedRepeatTasks = style.excludedRepeatTasks,
                doneRepeats = TasksStore.doneRepeats(context),
            )
            val eventsLeft = AgendaModel.remainingToday(events, today, nowMillis, zone)
            val listIndex = snapshot.lists.withIndex().associate { (i, list) -> list.id to i }
            val colorOf = { listId: String -> style.taskListColor(listId, listIndex[listId] ?: 0) }

            return RemoteViews(context.packageName, R.layout.widget_agenda).apply {
                setImageViewBitmap(
                    R.id.glass,
                    GlassBackground.render((widthDp * density).roundToInt(), (heightDp * density).roundToInt(), density, style, accent),
                )
                setTextViewText(R.id.title, today.dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale))
                val status = when (connection) {
                    TasksConnection.NONE -> "Tasks not connected"
                    TasksConnection.NEEDS_CONSENT -> "Reconnect Google Tasks"
                    TasksConnection.CONNECTED -> TasksModel.summary(snapshot, style.taskListIds, today, style.showOverdueTasks, eventsLeft)
                }
                setTextViewText(R.id.subtitle, "${AgendaModel.headerDate(today, locale)} · $status")
                setColorStateList(R.id.add, "setBackgroundTintList", ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x55)))
                setContentDescription(R.id.add, "New task")
                setOnClickPendingIntent(R.id.add, OpenActivity.tasksAppIntent(context, widgetId))
                // Tapping the title fetches now; Google Tasks has no push, so this beats waiting.
                setOnClickPendingIntent(R.id.title_area, syncIntent(context))

                // Rows always hold Today, so the empty view only flashes while the list loads.
                setTextViewText(R.id.empty, "")

                val items = rows.mapIndexed { index, row ->
                    itemId(index, row) to rowView(context, row, colorOf, locale, tappable = !preview)
                }
                if (preview) {
                    setViewVisibility(R.id.list, View.GONE)
                    setViewVisibility(R.id.inline_list, View.VISIBLE)
                    setViewVisibility(R.id.empty, if (items.isEmpty()) View.VISIBLE else View.GONE)
                    items.take(PREVIEW_ROWS).forEach { (_, view) -> addView(R.id.inline_list, view) }
                } else {
                    setEmptyView(R.id.list, R.id.empty)
                    setPendingIntentTemplate(R.id.list, OpenActivity.template(context, widgetId))
                    val collection = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(4)
                    items.forEach { (id, view) -> collection.addItem(id, view) }
                    @Suppress("DEPRECATION")
                    setRemoteAdapter(R.id.list, collection.build())
                }
            }
        }

        private fun itemId(index: Int, row: TaskRow): Long = when (row) {
            is TaskRow.Section -> row.label.hashCode().toLong() or (1L shl 61)
            is TaskRow.Message -> index.toLong() or (1L shl 62)
            is TaskRow.Task -> (row.task.id.hashCode().toLong() and 0xFFFFFFFFL) or (if (row.predicted != null) 1L shl 59 else 0L)
            is TaskRow.Event -> ((row.event.eventId * 31 + row.event.begin / 60_000) and 0xFFFFFFFFL) or (1L shl 60)
        }

        private fun rowView(
            context: Context,
            row: TaskRow,
            colorOf: (String) -> Int,
            locale: Locale,
            tappable: Boolean,
        ): RemoteViews = when (row) {
            is TaskRow.Section -> RemoteViews(context.packageName, R.layout.item_day).apply {
                setTextViewText(R.id.day, row.label)
            }
            is TaskRow.Message -> RemoteViews(context.packageName, R.layout.item_message).apply {
                setTextViewText(R.id.message, row.text)
            }
            is TaskRow.Task -> taskView(context, row, colorOf(row.task.listId), tappable)
            is TaskRow.Event -> eventChip(context, row, locale, tappable)
        }

        /** A calendar event as a chip in its calendar's colour, matching the task chips. */
        private fun eventChip(context: Context, row: TaskRow.Event, locale: Locale, tappable: Boolean): RemoteViews {
            val event = row.event
            val zone = ZoneId.systemDefault()
            val is24h = DateFormat.is24HourFormat(context)
            val chip = AgendaWidget.opaque(event.color)
            val ink = if (ColorUtils.calculateLuminance(chip) > 0.5) 0xFF1A1A1A.toInt() else Color.WHITE
            val soft = ColorUtils.setAlphaComponent(ink, 0xCC)
            return RemoteViews(context.packageName, R.layout.item_event).apply {
                when {
                    event.allDay -> {
                        setTextViewText(R.id.time, "All day")
                        setTextViewTextSize(R.id.time, TypedValue.COMPLEX_UNIT_SP, 11f)
                        setViewVisibility(R.id.ampm, View.GONE)
                    }
                    row.now -> {
                        setTextViewText(R.id.time, "Now")
                        setTextViewText(R.id.ampm, "until ${AgendaWidget.clock(event.end, zone, is24h, locale, withMarker = true)}")
                    }
                    else -> {
                        setTextViewText(R.id.time, AgendaWidget.clock(event.begin, zone, is24h, locale, withMarker = false))
                        setTextViewText(R.id.ampm, if (is24h) "" else AgendaWidget.marker(event.begin, zone, locale))
                    }
                }
                setTextColor(R.id.time, ink)
                setTextColor(R.id.ampm, soft)
                setViewVisibility(R.id.bar, View.GONE)
                setTextViewText(R.id.event_title, event.title)
                setTextColor(R.id.event_title, ink)
                val meta = buildList {
                    if (event.unanswered) add("Not answered") else if (event.tentative) add("Tentative")
                    if (!row.now) AgendaModel.duration(event)?.let(::add)
                    AgendaModel.place(event)?.let(::add)
                }
                setTextViewText(R.id.meta, meta.joinToString(" · "))
                setViewVisibility(R.id.meta, if (meta.isEmpty()) View.GONE else View.VISIBLE)
                setTextColor(R.id.meta, soft)
                setColorStateList(R.id.card, "setBackgroundTintList", ColorStateList.valueOf(ColorUtils.setAlphaComponent(chip, 0xE6)))
                if (row.joinable) {
                    setViewVisibility(R.id.join, View.VISIBLE)
                    setColorStateList(R.id.join, "setBackgroundTintList", ColorStateList.valueOf(ink))
                    setTextColor(R.id.join, chip)
                    if (tappable) setOnClickFillInIntent(R.id.join, OpenActivity.joinFillIn(event.joinUrl!!))
                } else {
                    setViewVisibility(R.id.join, View.GONE)
                }
                if (tappable) setOnClickFillInIntent(R.id.card, OpenActivity.eventFillIn(event))
                setContentDescription(R.id.card, event.title)
            }
        }

        /**
         * A filled chip in the list's colour, with dark text on light colours such as Banana.
         * The model hides completed tasks; display-only future copies are faded.
         */
        private fun taskView(context: Context, row: TaskRow.Task, chip: Int, tappable: Boolean): RemoteViews {
            val task = row.task
            val ink = if (ColorUtils.calculateLuminance(chip) > 0.5) 0xFF1A1A1A.toInt() else Color.WHITE
            return RemoteViews(context.packageName, R.layout.item_task).apply {
                if (row.predicted != null) {
                    // This display-only copy has no API task to tick; draw it fainter with ↻,
                    // which hides it here, and open its day in Google Calendar from the row.
                    setImageViewResource(R.id.check, R.drawable.ic_task_repeat)
                    setInt(R.id.check, "setBackgroundResource", 0)
                    setColorStateList(R.id.check, "setImageTintList", ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 0xCC)))
                    setTextViewText(R.id.task_title, task.title)
                    setTextColor(R.id.task_title, ColorUtils.setAlphaComponent(ink, 0xE6))
                } else {
                    setImageViewResource(R.id.check, R.drawable.ic_task_open)
                    setInt(R.id.check, "setBackgroundResource", 0)
                    setColorStateList(R.id.check, "setImageTintList", ColorStateList.valueOf(ink))
                    setTextViewText(R.id.task_title, task.title)
                    setTextColor(R.id.task_title, ink)
                }
                val meta = listOfNotNull(row.dueLabel, row.predicted?.label, row.listTitle).joinToString(" · ")
                setTextViewText(R.id.task_meta, meta)
                setViewVisibility(R.id.task_meta, if (meta.isEmpty()) View.GONE else View.VISIBLE)
                // "Since Oct 1" on a task carried into Today reads at full strength.
                setTextColor(R.id.task_meta, if (row.overdue) ink else ColorUtils.setAlphaComponent(ink, 0xCC))
                setColorStateList(
                    R.id.card,
                    "setBackgroundTintList",
                    ColorStateList.valueOf(
                        ColorUtils.setAlphaComponent(chip, if (row.predicted != null) 0x8C else 0xE6),
                    ),
                )
                setContentDescription(
                    R.id.check,
                    when {
                        row.predicted != null -> "Hide ${task.title}, ${row.predicted.label.lowercase()}, as done"
                        else -> "Mark ${task.title} done"
                    },
                )
                if (tappable) {
                    if (row.predicted == null) {
                        setOnClickFillInIntent(R.id.check, OpenActivity.taskToggleFillIn(task.id, true))
                        setOnClickFillInIntent(R.id.card, OpenActivity.taskOpenFillIn(task.webViewLink))
                    } else {
                        // Its link is the older copy it was predicted from, often already ticked.
                        // Google keeps a copy ticked ahead of its day to itself until that day.
                        setOnClickFillInIntent(R.id.check, OpenActivity.repeatDoneFillIn(TaskRepeats.copyKey(task)))
                        setOnClickFillInIntent(R.id.card, OpenActivity.taskDayFillIn(task.due!!))
                    }
                }
            }
        }

        private fun syncIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, TasksWidget::class.java).setAction(ACTION_SYNC),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
