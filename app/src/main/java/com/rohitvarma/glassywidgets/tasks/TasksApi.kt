package com.rohitvarma.glassywidgets.tasks

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate

internal data class TaskListInfo(val id: String, val title: String)

internal data class TaskItem(
    val id: String,
    val listId: String,
    val title: String,
    /** Google Tasks keeps dates only; the time part of `due` is always midnight UTC. */
    val due: LocalDate?,
    val completed: Boolean,
    val completedAt: Instant?,
    val position: String,
    val webViewLink: String?,
)

internal class TasksApiException(val statusCode: Int, message: String) : IOException(message)

/**
 * The few Google Tasks REST calls the widget needs, over plain HTTPS. Adapted from Alarmy's
 * GoogleTasksRestGateway; blocking, so call it off the main thread.
 */
internal object TasksApi {
    private const val BASE_URL = "https://tasks.googleapis.com/tasks/v1"

    fun lists(token: String): List<TaskListInfo> {
        val result = mutableListOf<TaskListInfo>()
        var page: String? = null
        do {
            val root = JSONObject(get(token, "/users/@me/lists?maxResults=100" + pageParam(page)))
            root.optJSONArray("items").forEachObject {
                result += TaskListInfo(it.getString("id"), it.optString("title"))
            }
            page = root.optStringOrNull("nextPageToken")
        } while (page != null)
        return result
    }

    /** Open tasks plus the ones finished since [completedSince]. */
    fun tasks(token: String, listId: String, completedSince: Instant): List<TaskItem> {
        val open = pages(token, "/lists/${encode(listId)}/tasks?maxResults=100&showCompleted=false", listId)
        val done = pages(
            token,
            "/lists/${encode(listId)}/tasks?maxResults=100&showCompleted=true&showHidden=true&completedMin=${encode(completedSince.toString())}",
            listId,
        ).filter { it.completed }
        return (open + done).distinctBy { it.id }.filter { it.title.isNotBlank() }
    }

    private fun pages(token: String, path: String, listId: String): List<TaskItem> {
        val result = mutableListOf<TaskItem>()
        var page: String? = null
        do {
            val root = JSONObject(get(token, path + pageParam(page)))
            root.optJSONArray("items").forEachObject { result += parseTask(it, listId) }
            page = root.optStringOrNull("nextPageToken")
        } while (page != null)
        return result
    }

    fun setCompleted(token: String, listId: String, taskId: String, completed: Boolean) {
        val body = JSONObject().apply {
            put("status", if (completed) "completed" else "needsAction")
            // Reopening needs the completion time cleared too.
            if (!completed) put("completed", JSONObject.NULL)
        }
        request("PATCH", token, "/lists/${encode(listId)}/tasks/${encode(taskId)}", body)
    }

    internal fun parseTask(json: JSONObject, listId: String) = TaskItem(
        id = json.getString("id"),
        listId = listId,
        title = json.optString("title").trim(),
        due = json.optStringOrNull("due")?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
        completed = json.optString("status") == "completed",
        completedAt = json.optStringOrNull("completed")?.let { runCatching { Instant.parse(it) }.getOrNull() },
        position = json.optString("position"),
        webViewLink = json.optStringOrNull("webViewLink"),
    )

    private fun get(token: String, path: String): String = request("GET", token, path, null)

    private fun request(method: String, token: String, path: String, body: JSONObject?): String {
        val connection = (URL(BASE_URL + path).openConnection() as HttpURLConnection).apply {
            // HttpURLConnection has no PATCH; Google accepts the override header instead.
            requestMethod = if (method == "PATCH") "POST" else method
            if (method == "PATCH") setRequestProperty("X-HTTP-Method-Override", "PATCH")
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.bufferedWriter(StandardCharsets.UTF_8).use { it.write(body.toString()) }
            }
            val status = connection.responseCode
            val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw TasksApiException(status, "Google Tasks $method failed with HTTP $status")
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun pageParam(page: String?) = if (page == null) "" else "&pageToken=${encode(page)}"

    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}

internal inline fun JSONArray?.forEachObject(action: (JSONObject) -> Unit) {
    if (this == null) return
    for (i in 0 until length()) optJSONObject(i)?.let(action)
}

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
