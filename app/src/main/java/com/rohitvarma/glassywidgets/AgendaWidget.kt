package com.rohitvarma.glassywidgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** Glass agenda of the coming days' work meetings, with a Join button for online ones. */
class AgendaWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WidgetUpdater.refreshAll(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle?) {
        render(context, manager, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        WidgetStyleStore.delete(context, ids)
    }

    companion object {
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, AgendaWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        fun refresh(context: Context, widgetId: Int) {
            render(context, AppWidgetManager.getInstance(context), intArrayOf(widgetId))
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) {
                val (widthDp, heightDp) = WidgetSize.of(manager, id)
                manager.updateAppWidget(id, buildViews(context, id, WidgetStyleStore.load(context, id), widthDp, heightDp))
            }
        }

        /** Rows a preview stacks directly; more than fit would only be clipped. */
        private const val PREVIEW_ROWS = 8

        /**
         * [preview] is for the app's own screens: Android only fills widget lists inside a widget
         * host, so previews stack the same rows in a plain column instead.
         */
        internal fun buildViews(
            context: Context,
            widgetId: Int,
            style: WidgetStyle,
            widthDp: Float,
            heightDp: Float,
            preview: Boolean = false,
        ): RemoteViews {
            val zone = ZoneId.systemDefault()
            val nowMillis = System.currentTimeMillis()
            val today = LocalDate.now(zone)
            val accent = style.accentColor(context)
            val density = context.resources.displayMetrics.density
            val locale = Locale.getDefault()
            val permitted = CalendarRepository.hasPermission(context)

            val selection = CalendarRepository.resolveSelection(context, style.calendarIds, CalendarSide.WORK)
            // Outlook hands this phone no calendar and none was picked: say so instead of "Nothing on today".
            val noWorkCalendar = permitted && selection.isEmpty()

            val events = CalendarRepository.instances(
                context,
                selection,
                // From midnight, so a finished day reads "Nothing else today" rather than "Nothing on today".
                today.atStartOfDay(zone).toInstant().toEpochMilli(),
                today.plusDays(style.agendaDays.toLong()).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
            val rows = if (permitted && !noWorkCalendar) AgendaModel.rows(events, today, nowMillis, zone, style.agendaDays) else emptyList()
            val left = AgendaModel.remainingToday(events, today, nowMillis, zone)

            return RemoteViews(context.packageName, R.layout.widget_agenda).apply {
                setImageViewBitmap(
                    R.id.glass,
                    GlassBackground.render((widthDp * density).roundToInt(), (heightDp * density).roundToInt(), density, style, accent),
                )
                setTextViewText(R.id.title, today.dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, locale))
                val status = when {
                    !permitted -> "Calendar access needed"
                    noWorkCalendar -> "No Outlook"
                    left == 0 -> "Free for the rest of the day"
                    else -> "$left left today"
                }
                setTextViewText(R.id.subtitle, "${AgendaModel.headerDate(today, locale)} · $status")
                setColorStateList(R.id.add, "setBackgroundTintList", ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x55)))

                setOnClickPendingIntent(R.id.title_area, OpenActivity.calendarAppIntent(context, widgetId))
                setOnClickPendingIntent(R.id.add, OpenActivity.newEventIntent(context, widgetId))

                if (!permitted) {
                    setTextViewText(R.id.empty, "Tap to let Glassy Widgets read your calendars")
                    setOnClickPendingIntent(R.id.empty, OpenActivity.mainIntent(context, widgetId))
                } else if (noWorkCalendar) {
                    setTextViewText(R.id.empty, "Outlook isn't syncing its calendar to this phone.\n${CalendarRepository.OUTLOOK_SYNC_HELP}")
                    setOnClickPendingIntent(R.id.empty, OpenActivity.calendarAppIntent(context, widgetId))
                } else {
                    setTextViewText(R.id.empty, "Nothing scheduled")
                }
                val items = rows.mapIndexed { index, row -> itemId(index, row) to rowView(context, row, accent, locale, preview) }
                if (preview) {
                    setViewVisibility(R.id.list, View.GONE)
                    setViewVisibility(R.id.inline_list, View.VISIBLE)
                    setViewVisibility(R.id.empty, if (items.isEmpty()) View.VISIBLE else View.GONE)
                    items.take(PREVIEW_ROWS).forEach { (_, view) -> addView(R.id.inline_list, view) }
                } else {
                    setEmptyView(R.id.list, R.id.empty)
                    setPendingIntentTemplate(R.id.list, OpenActivity.template(context, widgetId))
                    val collection = RemoteViews.RemoteCollectionItems.Builder()
                        .setHasStableIds(true)
                        .setViewTypeCount(3)
                    items.forEach { (id, view) -> collection.addItem(id, view) }
                    @Suppress("DEPRECATION")
                    setRemoteAdapter(R.id.list, collection.build())
                }
            }
        }

        private fun itemId(index: Int, row: AgendaRow): Long = when (row) {
            is AgendaRow.Message -> index.toLong() or (1L shl 62)
            is AgendaRow.Day -> row.date.toEpochDay() or (1L shl 61)
            is AgendaRow.Event -> (row.event.eventId * 31 + row.event.begin / 60_000) * 7 + row.date.toEpochDay()
        }

        private fun rowView(context: Context, row: AgendaRow, accent: Int, locale: Locale, preview: Boolean): RemoteViews = when (row) {
            is AgendaRow.Message -> RemoteViews(context.packageName, R.layout.item_message).apply {
                setTextViewText(R.id.message, row.text)
            }
            is AgendaRow.Day -> RemoteViews(context.packageName, R.layout.item_day).apply {
                setTextViewText(R.id.day, row.label)
            }
            is AgendaRow.Event -> eventView(context, row, accent, locale, tappable = !preview)
        }

        /** [tappable] rows carry their tap targets; previews outside a widget list cannot. */
        private fun eventView(context: Context, row: AgendaRow.Event, accent: Int, locale: Locale, tappable: Boolean): RemoteViews {
            val event = row.event
            val zone = ZoneId.systemDefault()
            val is24h = DateFormat.is24HourFormat(context)
            return RemoteViews(context.packageName, R.layout.item_event).apply {
                // Time column: start time, or "Now" while it is on, or "All day".
                when {
                    event.allDay -> {
                        setTextViewText(R.id.time, "All day")
                        setTextViewTextSize(R.id.time, android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
                        setViewVisibility(R.id.ampm, View.GONE)
                    }
                    row.now -> {
                        setTextViewText(R.id.time, "Now")
                        setTextColor(R.id.time, accent)
                        setTextViewText(R.id.ampm, "until ${clock(event.end, zone, is24h, locale, withMarker = true)}")
                    }
                    event.begin < row.date.atStartOfDay(zone).toInstant().toEpochMilli() -> {
                        setTextViewText(R.id.time, "Cont.")
                        setTextViewText(R.id.ampm, "")
                    }
                    else -> {
                        setTextViewText(R.id.time, clock(event.begin, zone, is24h, locale, withMarker = false))
                        setTextViewText(R.id.ampm, if (is24h) "" else marker(event.begin, zone, locale))
                    }
                }

                setInt(R.id.bar, "setColorFilter", opaque(event.color))
                setTextViewText(R.id.event_title, event.title)

                val meta = buildList {
                    if (event.unanswered) add("Not answered") else if (event.tentative) add("Tentative")
                    if (!row.now) AgendaModel.duration(event)?.let(::add)
                    AgendaModel.place(event)?.let(::add)
                }
                setTextViewText(R.id.meta, meta.joinToString(" · "))
                setViewVisibility(R.id.meta, if (meta.isEmpty()) View.GONE else View.VISIBLE)
                val dim = event.tentative || event.unanswered
                setTextColor(R.id.event_title, if (dim) 0xB3FFFFFF.toInt() else Color.WHITE)

                setColorStateList(
                    R.id.card,
                    "setBackgroundTintList",
                    ColorStateList.valueOf(if (row.now) ColorUtils.setAlphaComponent(accent, 0x3D) else 0x14FFFFFF),
                )

                if (row.joinable) {
                    setViewVisibility(R.id.join, View.VISIBLE)
                    setColorStateList(R.id.join, "setBackgroundTintList", ColorStateList.valueOf(if (row.now) accent else ColorUtils.setAlphaComponent(accent, 0xCC)))
                    if (tappable) setOnClickFillInIntent(R.id.join, OpenActivity.joinFillIn(event.joinUrl!!))
                } else {
                    setViewVisibility(R.id.join, View.GONE)
                }
                if (tappable) setOnClickFillInIntent(R.id.card, OpenActivity.eventFillIn(event))
                setContentDescription(R.id.card, "${event.title}, ${if (event.allDay) "all day" else clock(event.begin, zone, is24h, locale, true)}")
            }
        }

        internal fun clock(millis: Long, zone: ZoneId, is24h: Boolean, locale: Locale, withMarker: Boolean): String {
            val time = Instant.ofEpochMilli(millis).atZone(zone)
            val pattern = when {
                is24h -> "H:mm"
                withMarker -> "h:mm a"
                else -> "h:mm"
            }
            return DateTimeFormatter.ofPattern(pattern, locale).format(time)
        }

        internal fun marker(millis: Long, zone: ZoneId, locale: Locale): String =
            DateTimeFormatter.ofPattern("a", locale).format(Instant.ofEpochMilli(millis).atZone(zone))

        internal fun opaque(color: Int): Int = if (Color.alpha(color) == 0) 0xFF7CC6FF.toInt() else color or 0xFF000000.toInt()
    }
}
