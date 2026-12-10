package com.rohitvarma.glassywidgets

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import com.rohitvarma.glassywidgets.tasks.TasksScheduler
import java.time.LocalDate
import java.time.ZoneId

/**
 * Keeps the widgets current. They redraw when a calendar changes, at midnight (which also moves
 * tasks between Today and Overdue), and when a meeting starts or ends, so "Now" and Join stay
 * right without polling. Google Tasks has no push, so tasks are fetched every 15 minutes.
 */
internal object WidgetUpdater {
    private const val ACTION_TICK = "com.rohitvarma.glassywidgets.action.TICK"

    /** Never wake up for event boundaries more often than this. */
    private const val MIN_GAP_MILLIS = 30_000L

    fun refreshAll(context: Context) {
        MonthWidget.refresh(context)
        AgendaWidget.refresh(context)
        TasksWidget.refresh(context)
        LightsWidget.refresh(context)
        scheduleNext(context)
        CalendarChangeJob.schedule(context)
        TasksScheduler.ensurePeriodic(context)
    }

    private fun hasWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        return listOf(MonthWidget::class.java, AgendaWidget::class.java, TasksWidget::class.java).any {
            manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty()
        }
    }

    /** Sets one alarm for the next midnight or the next start or end of a shown event, whichever is first. */
    fun scheduleNext(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val pending = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, RefreshReceiver::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (!hasWidgets(context)) {
            alarms.cancel(pending)
            return
        }
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val midnight = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() + 1_000

        val manager = AppWidgetManager.getInstance(context)
        val calendarIds = (
            manager.getAppWidgetIds(ComponentName(context, AgendaWidget::class.java))
                .flatMap { CalendarRepository.resolveSelection(context, WidgetStyleStore.load(context, it).calendarIds, CalendarSide.WORK) } +
                manager.getAppWidgetIds(ComponentName(context, TasksWidget::class.java))
                    .flatMap { CalendarRepository.resolveSelection(context, WidgetStyleStore.load(context, it).calendarIds, CalendarSide.PERSONAL) }
            ).toSet()
        val nextBoundary = CalendarRepository.instances(context, calendarIds, now, midnight)
            .filter { !it.allDay }
            .flatMap { listOf(it.begin, it.end) }
            .filter { it > now }
            .minOrNull()

        val at = minOf(midnight, nextBoundary ?: midnight).coerceAtLeast(now + MIN_GAP_MILLIS)
        // RTC (not RTC_WAKEUP): a sleeping phone is not woken; the widget catches up when the screen comes on.
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExact(AlarmManager.RTC, at, pending)
        } else {
            alarms.setWindow(AlarmManager.RTC, at, 60_000L, pending)
        }
    }
}

/** Alarm ticks plus the clock, time zone and language changes that move every date on the widgets. */
class RefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        WidgetUpdater.refreshAll(context)
    }
}

/** Runs whenever anything in the phone's calendar storage changes, such as an Outlook sync. */
class CalendarChangeJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        MonthWidget.refresh(this)
        AgendaWidget.refresh(this)
        TasksWidget.refresh(this)
        WidgetUpdater.scheduleNext(this)
        // Content triggers fire once; watch again after this job has finished.
        Handler(Looper.getMainLooper()).post { schedule(applicationContext) }
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val JOB_ID = 4201

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!CalendarRepository.hasPermission(context)) return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, CalendarChangeJob::class.java))
                .addTriggerContentUri(JobInfo.TriggerContentUri(CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                // Let a sync settle so one Outlook refresh redraws once, not once per event.
                .setTriggerContentUpdateDelay(2_000)
                .setTriggerContentMaxDelay(15_000)
                .build()
            scheduler.schedule(job)
        }
    }
}
