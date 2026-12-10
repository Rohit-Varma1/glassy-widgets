package com.rohitvarma.glassywidgets

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** One calendar the phone syncs, as Outlook or Google registered it with Android. */
internal data class CalendarInfo(
    val id: Long,
    val name: String,
    val accountName: String,
    val accountType: String,
    val color: Int,
    val visible: Boolean,
) {
    val isOutlook: Boolean get() = accountType.contains("outlook", ignoreCase = true)
    val source: String get() = if (isOutlook) "Outlook" else if (accountType == "com.google") "Google" else accountType
}

/** Which calendars a widget uses until you pick some yourself. */
internal enum class CalendarSide {
    /** Outlook's calendars only. With none synced the widget stays empty and says why: a work agenda never shows personal events by itself. */
    WORK,

    /** Outlook's calendars, or every visible calendar when Outlook syncs none (the month's dots). */
    WORK_OR_ALL,

    /** Everything that is not Outlook's (Google, holidays, family), or every visible calendar when there is nothing else. */
    PERSONAL,
}

/** One occurrence of an event; repeating events produce one per day they happen. */
internal data class EventInstance(
    val eventId: Long,
    val calendarId: Long,
    val title: String,
    val location: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val color: Int,
    val tentative: Boolean,
    /** Invited but not answered yet. */
    val unanswered: Boolean,
    val joinUrl: String?,
    val isOutlook: Boolean,
    val organizer: String = "",
    val uid: String? = null,
) {
    /** All-day events are stored at UTC midnight, so their dates are read in UTC. */
    fun startDate(zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(begin).atZone(if (allDay) ZoneOffset.UTC else zone).toLocalDate()

    /** The last date the event covers; an event ending exactly at midnight does not cover the next day. */
    fun endDate(zone: ZoneId): LocalDate {
        val endZone = if (allDay) ZoneOffset.UTC else zone
        val last = if (end > begin) end - 1 else end
        return Instant.ofEpochMilli(last).atZone(endZone).toLocalDate()
    }
}

internal object CalendarRepository {
    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendars(context: Context): List<CalendarInfo> {
        if (!hasPermission(context)) return emptyList()
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_COLOR,
            CalendarContract.Calendars.VISIBLE,
        )
        val result = mutableListOf<CalendarInfo>()
        runCatching {
            context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    result += CalendarInfo(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty(),
                        accountName = c.getString(2).orEmpty(),
                        accountType = c.getString(3).orEmpty(),
                        color = c.getInt(4),
                        visible = c.getInt(5) == 1,
                    )
                }
            }
        }
        return result.sortedWith(compareBy<CalendarInfo>({ !it.isOutlook }, { it.accountName }, { it.name }))
    }

    /** The calendars a widget uses until you pick; see [CalendarSide]. */
    fun defaultSelection(calendars: List<CalendarInfo>, side: CalendarSide): Set<Long> {
        val visible = calendars.filter { it.visible }
        val picked = when (side) {
            // A work calendar hidden in a calendar app is still the work calendar.
            CalendarSide.WORK -> visible.filter { it.isOutlook }.ifEmpty { calendars.filter { it.isOutlook } }
            CalendarSide.WORK_OR_ALL -> visible.filter { it.isOutlook }.ifEmpty { visible }
            CalendarSide.PERSONAL -> visible.filter { !it.isOutlook }.ifEmpty { visible }
        }
        return picked.map { it.id }.toSet()
    }

    /** [chosen] without calendars that no longer exist, or the default when none of it is left. */
    fun resolveSelection(calendars: List<CalendarInfo>, chosen: Set<Long>?, side: CalendarSide): Set<Long> {
        val picked = chosen?.intersect(calendars.map { it.id }.toSet())
        return if (picked.isNullOrEmpty()) defaultSelection(calendars, side) else picked
    }

    fun resolveSelection(context: Context, chosen: Set<Long>?, side: CalendarSide): Set<Long> =
        resolveSelection(calendars(context), chosen, side)

    /** How to get Outlook's calendar onto the phone, in the words of Outlook's own settings. */
    const val OUTLOOK_SYNC_HELP = "In Outlook: Settings, tap your work account, turn on Sync calendars."

    /**
     * Occurrences overlapping [fromMillis, toMillis) in the given calendars, without the ones
     * you declined. The query window is padded by a day because all-day events sit at UTC midnight.
     */
    fun instances(context: Context, calendarIds: Set<Long>, fromMillis: Long, toMillis: Long): List<EventInstance> {
        if (!hasPermission(context) || calendarIds.isEmpty()) return emptyList()
        val outlookIds = calendars(context).filter { it.isOutlook }.map { it.id }.toSet()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, fromMillis - DAY_MILLIS)
            ContentUris.appendId(it, toMillis + DAY_MILLIS)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.AVAILABILITY,
            CalendarContract.Instances.ORGANIZER,
            CalendarContract.Instances.UID_2445,
        )
        val selection = "${CalendarContract.Instances.CALENDAR_ID} IN (${calendarIds.joinToString(",")})"
        val zone = ZoneId.systemDefault()
        val result = mutableListOf<EventInstance>()
        runCatching {
            context.contentResolver.query(uri, projection, selection, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                while (c.moveToNext()) {
                    val status = c.getInt(9)
                    if (status == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val location = c.getString(3).orEmpty()
                    val description = c.getString(4).orEmpty()
                    val allDay = c.getInt(7) == 1
                    val event = EventInstance(
                        eventId = c.getLong(0),
                        calendarId = c.getLong(1),
                        title = c.getString(2)?.takeIf { it.isNotBlank() } ?: "(No title)",
                        location = location,
                        begin = c.getLong(5),
                        end = c.getLong(6),
                        allDay = allDay,
                        color = c.getInt(8),
                        tentative = status == CalendarContract.Attendees.ATTENDEE_STATUS_TENTATIVE ||
                            c.getInt(10) == CalendarContract.Events.AVAILABILITY_TENTATIVE,
                        unanswered = status == CalendarContract.Attendees.ATTENDEE_STATUS_INVITED,
                        joinUrl = MeetingLinks.find(location) ?: MeetingLinks.find(description),
                        isOutlook = c.getLong(1) in outlookIds,
                        organizer = c.getString(11).orEmpty(),
                        uid = c.getString(12),
                    )
                    // Trim the padding back off, comparing all-day events by date.
                    val overlaps = if (allDay) {
                        val first = Instant.ofEpochMilli(fromMillis).atZone(zone).toLocalDate()
                        val last = Instant.ofEpochMilli(toMillis - 1).atZone(zone).toLocalDate()
                        !event.endDate(zone).isBefore(first) && !event.startDate(zone).isAfter(last)
                    } else {
                        event.end > fromMillis && event.begin < toMillis
                    }
                    if (overlaps) result += event
                }
            }
        }
        return CalendarEventDeduplicator.distinct(result)
    }

    const val DAY_MILLIS = 24 * 60 * 60 * 1000L
}

/** Finds the join link of an online meeting in an event's location or notes. */
internal object MeetingLinks {
    private val patterns = listOf(
        Regex("""https://teams\.microsoft\.com/(?:l/meetup-join|meet)/[^\s<>"'\])]+"""),
        Regex("""https://teams\.live\.com/meet/[^\s<>"'\])]+"""),
        Regex("""https://[\w.-]*zoom\.us/j/[^\s<>"'\])]+"""),
        Regex("""https://meet\.google\.com/[a-z]{3}-[a-z]{4}-[a-z]{3}"""),
        Regex("""https://[\w.-]*webex\.com/[^\s<>"'\])]+"""),
    )

    fun find(text: String): String? {
        if (text.isEmpty()) return null
        for (pattern in patterns) {
            pattern.find(text)?.let { return it.value.trimEnd('.', ',', ';', '>') }
        }
        return null
    }

    fun label(url: String): String = when {
        "teams." in url -> "Teams"
        "zoom.us" in url -> "Zoom"
        "meet.google" in url -> "Meet"
        "webex" in url -> "Webex"
        else -> "Online"
    }
}
