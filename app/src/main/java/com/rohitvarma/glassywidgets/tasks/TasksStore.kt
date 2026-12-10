package com.rohitvarma.glassywidgets.tasks

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate

internal enum class TasksConnection {
    /** No Google account chosen yet. */
    NONE,
    CONNECTED,
    /** Google wants the permission confirmed again, which only the app's screen can ask. */
    NEEDS_CONSENT,
}

internal data class TasksSnapshot(
    val lists: List<TaskListInfo>,
    val tasks: List<TaskItem>,
    val fetchedAt: Instant?,
)

/**
 * The connected account and the last tasks fetched from Google. Widgets draw only from here, so
 * they never wait on the network; ticks show at once through local overrides until Google agrees.
 */
internal object TasksStore {
    private const val PREFS = "google_tasks"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_NEEDS_CONSENT = "needsConsent"
    private const val KEY_OVERRIDES = "overrides"
    private const val KEY_DONE_REPEATS = "doneRepeats"
    private const val CACHE_FILE = "google_tasks.json"

    fun account(context: Context): String? = prefs(context).getString(KEY_ACCOUNT, null)

    fun connection(context: Context): TasksConnection = when {
        account(context) == null -> TasksConnection.NONE
        prefs(context).getBoolean(KEY_NEEDS_CONSENT, false) -> TasksConnection.NEEDS_CONSENT
        else -> TasksConnection.CONNECTED
    }

    fun connect(context: Context, accountEmail: String) {
        val previous = account(context)
        prefs(context).edit().putString(KEY_ACCOUNT, accountEmail).putBoolean(KEY_NEEDS_CONSENT, false).apply()
        if (previous != accountEmail) clearCache(context)
    }

    fun setNeedsConsent(context: Context, needs: Boolean) {
        prefs(context).edit().putBoolean(KEY_NEEDS_CONSENT, needs).apply()
    }

    fun disconnect(context: Context) {
        prefs(context).edit().clear().apply()
        clearCache(context)
    }

    /** The cached snapshot with any not-yet-confirmed ticks applied. */
    fun snapshot(context: Context): TasksSnapshot {
        val raw = runCatching { JSONObject(cacheFile(context).readText()) }.getOrNull()
            ?: return TasksSnapshot(emptyList(), emptyList(), null)
        val overrides = overrides(context)
        val lists = mutableListOf<TaskListInfo>()
        raw.optJSONArray("lists").forEachObject { lists += TaskListInfo(it.getString("id"), it.optString("title")) }
        val tasks = mutableListOf<TaskItem>()
        raw.optJSONArray("tasks").forEachObject { json ->
            val task = TaskItem(
                id = json.getString("id"),
                listId = json.getString("listId"),
                title = json.optString("title"),
                due = json.optStringOrNull("due")?.let(LocalDate::parse),
                completed = json.optBoolean("completed"),
                completedAt = json.optStringOrNull("completedAt")?.let(Instant::parse),
                position = json.optString("position"),
                webViewLink = json.optStringOrNull("webViewLink"),
            )
            val override = overrides[task.id]
            tasks += if (override == null) task else task.copy(completed = override, completedAt = if (override) Instant.now() else null)
        }
        return TasksSnapshot(lists, tasks, raw.optStringOrNull("fetchedAt")?.let(Instant::parse))
    }

    fun save(context: Context, lists: List<TaskListInfo>, tasks: List<TaskItem>) {
        val json = JSONObject().apply {
            put("fetchedAt", Instant.now().toString())
            put("lists", JSONArray().apply { lists.forEach { put(JSONObject().put("id", it.id).put("title", it.title)) } })
            put("tasks", JSONArray().apply {
                tasks.forEach { t ->
                    put(JSONObject().apply {
                        put("id", t.id)
                        put("listId", t.listId)
                        put("title", t.title)
                        put("due", t.due?.toString() ?: JSONObject.NULL)
                        put("completed", t.completed)
                        put("completedAt", t.completedAt?.toString() ?: JSONObject.NULL)
                        put("position", t.position)
                        put("webViewLink", t.webViewLink ?: JSONObject.NULL)
                    })
                }
            })
        }
        val file = cacheFile(context)
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(json.toString())
        temp.renameTo(file)
    }

    /** A tick the widget shows straight away, before Google has confirmed it. */
    fun setOverride(context: Context, taskId: String, completed: Boolean?) {
        val map = overrides(context).toMutableMap()
        if (completed == null) map.remove(taskId) else map[taskId] = completed
        prefs(context).edit().putString(KEY_OVERRIDES, JSONObject(map as Map<*, *>).toString()).apply()
    }

    fun overrides(context: Context): Map<String, Boolean> {
        val json = runCatching { JSONObject(prefs(context).getString(KEY_OVERRIDES, "{}")!!) }.getOrNull() ?: return emptyMap()
        return json.keys().asSequence().associateWith { json.getBoolean(it) }
    }

    /**
     * Predicted copies ticked in the widget, as [TaskRepeats.copyKey]. Google cannot be told: a
     * future copy of a repeating task has no API id. Past dates are dropped as they go by.
     */
    fun doneRepeats(context: Context): Set<String> = prefs(context).getStringSet(KEY_DONE_REPEATS, null).orEmpty().toSet()

    fun setRepeatDone(context: Context, copyKey: String) {
        val today = LocalDate.now().toString()
        val kept = doneRepeats(context).filter { it.substringAfterLast('\n') >= today }
        prefs(context).edit().putStringSet(KEY_DONE_REPEATS, (kept + copyKey).toSet()).apply()
    }

    private fun clearCache(context: Context) {
        cacheFile(context).delete()
        prefs(context).edit().remove(KEY_OVERRIDES).apply()
    }

    private fun cacheFile(context: Context) = File(context.noBackupFilesDir, CACHE_FILE)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
