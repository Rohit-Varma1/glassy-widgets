package com.rohitvarma.glassywidgets.tasks

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rohitvarma.glassywidgets.TasksWidget
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

internal enum class SyncResult { OK, NOT_CONNECTED, NEEDS_CONSENT, RETRY, FAILED }

/** Pushes pending ticks to Google, then fetches open tasks and recent completed prediction anchors. */
internal object TasksSync {
    private const val TAG = "GlassyTasks"
    private const val HISTORY_DAYS = 400L

    suspend fun refresh(context: Context): SyncResult {
        val account = TasksStore.account(context) ?: return SyncResult.NOT_CONNECTED
        val token = try {
            when (val auth = TasksAuth.authorize(context, account)) {
                is TasksAuthorization.Granted -> auth.accessToken
                is TasksAuthorization.ConsentRequired -> {
                    TasksStore.setNeedsConsent(context, true)
                    TasksWidget.refresh(context)
                    return SyncResult.NEEDS_CONSENT
                }
            }
        } catch (error: Exception) {
            // Status codes only; never log accounts or tokens.
            Log.w(TAG, "Authorization failed: ${error.javaClass.simpleName} ${(error as? com.google.android.gms.common.api.ApiException)?.statusCode ?: ""}")
            return if (error is IOException) SyncResult.RETRY else SyncResult.FAILED
        }
        TasksStore.setNeedsConsent(context, false)

        return try {
            pushTicks(context, token)
            val lists = TasksApi.lists(token)
            // Completed tasks stay hidden in the widget, but their scheduled dates can anchor
            // title-based repeat estimates. The API does not expose actual repeat rules.
            val since = LocalDate.now().minusDays(HISTORY_DAYS).atStartOfDay(ZoneId.systemDefault()).toInstant()
            val tasks = lists.flatMap { TasksApi.tasks(token, it.id, since) }
            TasksStore.save(context, lists, tasks)
            TasksWidget.refresh(context)
            Log.i(TAG, "Synced ${tasks.size} tasks in ${lists.size} lists")
            SyncResult.OK
        } catch (error: TasksApiException) {
            Log.w(TAG, "Google Tasks HTTP ${error.statusCode}")
            if (error.statusCode == 401) TasksStore.setNeedsConsent(context, true)
            TasksWidget.refresh(context)
            if (error.statusCode == 429 || error.statusCode >= 500) SyncResult.RETRY else SyncResult.FAILED
        } catch (error: IOException) {
            Log.w(TAG, "Network error: ${error.javaClass.simpleName}")
            SyncResult.RETRY
        }
    }

    /** Sends each tick made in the widget; a tick stays shown locally until Google has it. */
    private fun pushTicks(context: Context, token: String) {
        val tasks = TasksStore.snapshot(context).tasks.associateBy { it.id }
        for ((taskId, completed) in TasksStore.overrides(context)) {
            val task = tasks[taskId]
            if (task == null) {
                TasksStore.setOverride(context, taskId, null)
                continue
            }
            try {
                TasksApi.setCompleted(token, task.listId, taskId, completed)
                TasksStore.setOverride(context, taskId, null)
            } catch (error: TasksApiException) {
                // Deleted or moved in the Tasks app meanwhile: drop the tick rather than retry forever.
                if (error.statusCode == 404 || error.statusCode == 400) TasksStore.setOverride(context, taskId, null) else throw error
            }
        }
    }
}

class TasksSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when (TasksSync.refresh(applicationContext)) {
        SyncResult.RETRY -> if (runAttemptCount < 5) Result.retry() else Result.failure()
        else -> Result.success()
    }
}

internal object TasksScheduler {
    private const val PERIODIC = "google-tasks-periodic"
    private const val NOW = "google-tasks-now"

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Keeps the 15-minute refresh running only while a tasks widget exists and an account is connected. */
    fun ensurePeriodic(context: Context) {
        val work = WorkManager.getInstance(context)
        if (!hasTasksWidget(context) || TasksStore.account(context) == null) {
            work.cancelUniqueWork(PERIODIC)
            return
        }
        work.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<TasksSyncWorker>(15, TimeUnit.MINUTES).setConstraints(network).build(),
        )
    }

    /** A refresh as soon as the network allows, used after a tick, a tap on the header, or connecting. */
    fun syncNow(context: Context) {
        if (TasksStore.account(context) == null) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            NOW,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<TasksSyncWorker>()
                .setConstraints(network)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build(),
        )
    }

    private fun hasTasksWidget(context: Context): Boolean = AppWidgetManager.getInstance(context)
        .getAppWidgetIds(ComponentName(context, TasksWidget::class.java)).isNotEmpty()
}
