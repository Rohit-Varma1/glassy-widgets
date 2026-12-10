package com.rohitvarma.glassywidgets

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import com.rohitvarma.glassywidgets.tasks.TasksScheduler
import com.rohitvarma.glassywidgets.tasks.TasksStore
import java.time.LocalDate
import java.time.ZoneId

/**
 * Invisible hop between a widget tap and the app that should open. Widget list rows can only
 * carry one shared tap target, so each row adds what it is and this decides where it goes:
 * work events and days open in Outlook, other events in Google Calendar, join links in Teams,
 * tasks in Google Tasks, predicted repeats in Google Calendar on their day; a task's tick
 * completes it, and a predicted repeat's ↻ hides that copy, without opening anything.
 */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent.extras
        val target = when (extras?.getString(EXTRA_KIND)) {
            KIND_DAY -> calendarIntent(timeIntent(extras.getLong(EXTRA_MILLIS)), OUTLOOK)
            // Outlook cannot open its own synced events from another app ("Could not find Outlook
            // account for ownerAccount"), so work events open Outlook's calendar at their start.
            KIND_EVENT -> if (extras.getBoolean(EXTRA_OUTLOOK)) {
                calendarIntent(timeIntent(extras.getLong(EXTRA_BEGIN)), OUTLOOK)
            } else calendarIntent(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, extras.getLong(EXTRA_EVENT_ID)), "vnd.android.cursor.item/event")
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, extras.getLong(EXTRA_BEGIN))
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, extras.getLong(EXTRA_END)),
                if (extras.getBoolean(EXTRA_OUTLOOK)) OUTLOOK else GOOGLE_CALENDAR,
            )
            KIND_JOIN -> Intent(Intent.ACTION_VIEW, Uri.parse(extras.getString(EXTRA_URL)))
            KIND_NEW -> calendarIntent(Intent(Intent.ACTION_INSERT).setDataAndType(CalendarContract.Events.CONTENT_URI, "vnd.android.cursor.dir/event"), OUTLOOK)
            KIND_TASK_TOGGLE -> {
                // Hide the completed row at once, then let the sync tell Google; nothing opens.
                val taskId = extras.getString(EXTRA_TASK_ID)
                if (taskId != null) {
                    TasksStore.setOverride(this, taskId, extras.getBoolean(EXTRA_COMPLETED))
                    TasksWidget.refresh(this)
                    TasksScheduler.syncNow(this)
                }
                null
            }
            KIND_REPEAT_DONE -> {
                // A future copy has no API id to tick, so this only hides it in the widget.
                extras.getString(EXTRA_REPEAT)?.let {
                    TasksStore.setRepeatDone(this, it)
                    TasksWidget.refresh(this)
                }
                null
            }
            KIND_TASK_OPEN -> extras.getString(EXTRA_URL)
                ?.let { calendarIntent(Intent(Intent.ACTION_VIEW, Uri.parse(it)), GOOGLE_TASKS) }
                ?: packageManager.getLaunchIntentForPackage(GOOGLE_TASKS)
            // The API never returns future copies of a repeating task, and neither app can open one
            // by link, so its source link is an older, often ticked, copy. Google Calendar's day
            // shows the real upcoming copy instead; exact_day opens Day even from Month view,
            // as Google's own month widget does, without changing the saved view.
            KIND_TASK_DAY -> timeIntent(extras.getLong(EXTRA_MILLIS)).setPackage(GOOGLE_CALENDAR)
                .putExtra("exact_day", true)
                .takeIf { it.resolveActivity(packageManager) != null }
                ?: packageManager.getLaunchIntentForPackage(GOOGLE_TASKS)
            KIND_TASKS_APP -> packageManager.getLaunchIntentForPackage(GOOGLE_TASKS)
            KIND_APP -> packageManager.getLaunchIntentForPackage(OUTLOOK)
                ?: packageManager.getLaunchIntentForPackage(GOOGLE_CALENDAR)
            else -> Intent(this, MainActivity::class.java)
        }
        if (target != null) {
            try {
                startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                // Fall back to whatever app can handle it when the preferred one cannot.
                runCatching { startActivity(target.setPackage(null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
        finish()
    }

    /** The calendar app's day view at [millis]. */
    private fun timeIntent(millis: Long): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(
        CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath(millis.toString()).build(),
        "time/epoch",
    )

    /** Prefers [preferred] when it is installed and handles the intent; otherwise lets Android choose. */
    private fun calendarIntent(intent: Intent, preferred: String): Intent {
        val withPackage = Intent(intent).setPackage(preferred)
        return if (withPackage.resolveActivity(packageManager) != null) withPackage else intent
    }

    companion object {
        private const val OUTLOOK = "com.microsoft.office.outlook"
        private const val GOOGLE_CALENDAR = "com.google.android.calendar"
        private const val GOOGLE_TASKS = "com.google.android.apps.tasks"

        private const val EXTRA_KIND = "kind"
        private const val EXTRA_MILLIS = "millis"
        private const val EXTRA_EVENT_ID = "eventId"
        private const val EXTRA_BEGIN = "begin"
        private const val EXTRA_END = "end"
        private const val EXTRA_OUTLOOK = "outlook"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TASK_ID = "taskId"
        private const val EXTRA_COMPLETED = "completed"
        private const val EXTRA_REPEAT = "repeat"

        private const val KIND_DAY = "day"
        private const val KIND_EVENT = "event"
        private const val KIND_JOIN = "join"
        private const val KIND_NEW = "new"
        private const val KIND_APP = "app"
        private const val KIND_MAIN = "main"
        private const val KIND_TASK_TOGGLE = "taskToggle"
        private const val KIND_TASK_OPEN = "taskOpen"
        private const val KIND_REPEAT_DONE = "repeatDone"
        private const val KIND_TASK_DAY = "taskDay"
        private const val KIND_TASKS_APP = "tasksApp"

        /** Request codes: each widget gets a block of 100 so its taps never overwrite another's. */
        private fun activity(context: Context, requestCode: Int, extras: Intent.() -> Unit): PendingIntent =
            PendingIntent.getActivity(
                context,
                requestCode,
                Intent(context, OpenActivity::class.java).apply(extras),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        fun dayIntent(context: Context, requestCode: Int, date: LocalDate): PendingIntent = activity(context, requestCode) {
            putExtra(EXTRA_KIND, KIND_DAY)
            putExtra(EXTRA_MILLIS, morning(date))
        }

        // Mid-morning lands on the right day whatever time zone the calendar app thinks in.
        private fun morning(date: LocalDate): Long = date.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        fun calendarAppIntent(context: Context, widgetId: Int): PendingIntent =
            activity(context, widgetId * 100 + 96) { putExtra(EXTRA_KIND, KIND_APP) }

        fun newEventIntent(context: Context, widgetId: Int): PendingIntent =
            activity(context, widgetId * 100 + 97) { putExtra(EXTRA_KIND, KIND_NEW) }

        fun tasksAppIntent(context: Context, widgetId: Int): PendingIntent =
            activity(context, widgetId * 100 + 94) { putExtra(EXTRA_KIND, KIND_TASKS_APP) }

        fun mainIntent(context: Context, widgetId: Int): PendingIntent =
            activity(context, widgetId * 100 + 98) { putExtra(EXTRA_KIND, KIND_MAIN) }

        /** The shared tap target for agenda rows; mutable so each row can add what it is. */
        fun template(context: Context, widgetId: Int): PendingIntent = PendingIntent.getActivity(
            context,
            widgetId * 100 + 95,
            Intent(context, OpenActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

        internal fun eventFillIn(event: EventInstance): Intent = Intent()
            .putExtra(EXTRA_KIND, KIND_EVENT)
            .putExtra(EXTRA_EVENT_ID, event.eventId)
            .putExtra(EXTRA_BEGIN, event.begin)
            .putExtra(EXTRA_END, event.end)
            .putExtra(EXTRA_OUTLOOK, event.isOutlook)

        fun taskToggleFillIn(taskId: String, completed: Boolean): Intent = Intent()
            .putExtra(EXTRA_KIND, KIND_TASK_TOGGLE)
            .putExtra(EXTRA_TASK_ID, taskId)
            .putExtra(EXTRA_COMPLETED, completed)

        fun taskOpenFillIn(url: String?): Intent = Intent()
            .putExtra(EXTRA_KIND, KIND_TASK_OPEN)
            .putExtra(EXTRA_URL, url)

        /** A predicted repeat: Google Calendar on [date], where the real upcoming copy is. */
        fun taskDayFillIn(date: LocalDate): Intent = Intent()
            .putExtra(EXTRA_KIND, KIND_TASK_DAY)
            .putExtra(EXTRA_MILLIS, morning(date))

        /** A predicted repeat's ↻: hides that one copy, for when it was ticked early in Google. */
        fun repeatDoneFillIn(copyKey: String): Intent = Intent()
            .putExtra(EXTRA_KIND, KIND_REPEAT_DONE)
            .putExtra(EXTRA_REPEAT, copyKey)

        fun joinFillIn(url: String): Intent = Intent()
            .putExtra(EXTRA_KIND, KIND_JOIN)
            .putExtra(EXTRA_URL, url)
    }
}
