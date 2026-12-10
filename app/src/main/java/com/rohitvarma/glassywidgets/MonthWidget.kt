package com.rohitvarma.glassywidgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** Glass month calendar: today, the weeks left, and dots on days that have events. */
class MonthWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WidgetUpdater.refreshAll(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle?) {
        render(context, manager, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        WidgetStyleStore.delete(context, ids)
        MonthOffsetStore.delete(context, ids)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val step = when (intent.action) {
            ACTION_PREV -> -1
            ACTION_NEXT -> 1
            ACTION_TODAY -> 0
            else -> return super.onReceive(context, intent)
        }
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        MonthOffsetStore.set(context, id, if (step == 0) 0 else MonthOffsetStore.get(context, id) + step)
        render(context, AppWidgetManager.getInstance(context), intArrayOf(id))
    }

    companion object {
        private const val ACTION_PREV = "com.rohitvarma.glassywidgets.action.MONTH_PREV"
        private const val ACTION_NEXT = "com.rohitvarma.glassywidgets.action.MONTH_NEXT"
        private const val ACTION_TODAY = "com.rohitvarma.glassywidgets.action.MONTH_TODAY"

        private val ROWS = intArrayOf(R.id.row0, R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5)
        private val WEEK_NUMBERS = intArrayOf(R.id.wn0, R.id.wn1, R.id.wn2, R.id.wn3, R.id.wn4, R.id.wn5)
        private val HEADS = intArrayOf(R.id.h0, R.id.h1, R.id.h2, R.id.h3, R.id.h4, R.id.h5, R.id.h6)
        private val CELLS = arrayOf(
            intArrayOf(R.id.c00, R.id.c01, R.id.c02, R.id.c03, R.id.c04, R.id.c05, R.id.c06),
            intArrayOf(R.id.c10, R.id.c11, R.id.c12, R.id.c13, R.id.c14, R.id.c15, R.id.c16),
            intArrayOf(R.id.c20, R.id.c21, R.id.c22, R.id.c23, R.id.c24, R.id.c25, R.id.c26),
            intArrayOf(R.id.c30, R.id.c31, R.id.c32, R.id.c33, R.id.c34, R.id.c35, R.id.c36),
            intArrayOf(R.id.c40, R.id.c41, R.id.c42, R.id.c43, R.id.c44, R.id.c45, R.id.c46),
            intArrayOf(R.id.c50, R.id.c51, R.id.c52, R.id.c53, R.id.c54, R.id.c55, R.id.c56),
        )

        /** Space taken by everything above the day rows: padding, header, week bar and weekday names. */
        private const val CHROME_HEIGHT_DP = 108f
        private const val WEEK_NUMBER_WIDTH_DP = 22f
        private const val ON_ACCENT = 0xFF121016.toInt()

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, MonthWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        fun refresh(context: Context, widgetId: Int) {
            render(context, AppWidgetManager.getInstance(context), intArrayOf(widgetId))
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            for (id in ids) {
                val (widthDp, heightDp) = WidgetSize.of(manager, id)
                val views = buildViews(context, id, WidgetStyleStore.load(context, id), widthDp, heightDp)
                manager.updateAppWidget(id, views)
            }
        }

        internal fun buildViews(context: Context, widgetId: Int, style: WidgetStyle, widthDp: Float, heightDp: Float): RemoteViews {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val offset = MonthOffsetStore.get(context, widgetId)
            val month = YearMonth.from(today).plusMonths(offset.toLong())
            val weekFields = style.weekStart.weekFields()
            val grid = MonthModel.grid(month, weekFields)
            val accent = style.accentColor(context)
            val density = context.resources.displayMetrics.density
            val locale = Locale.getDefault()

            val calendarIds = CalendarRepository.resolveSelection(context, style.calendarIds, CalendarSide.WORK_OR_ALL)
            val events = CalendarRepository.instances(
                context,
                calendarIds,
                grid.first.atStartOfDay(zone).toInstant().toEpochMilli(),
                grid.last.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            )
            val counts = MonthModel.eventCounts(events, grid, zone)
            val monthEvents = events.count { YearMonth.from(it.startDate(zone)) == month }

            val rowCount = grid.weeks.size
            val cellHeightDp = (heightDp - CHROME_HEIGHT_DP) / rowCount
            val cellWidthDp = (widthDp - 20f - if (style.weekNumbers) WEEK_NUMBER_WIDTH_DP else 0f) / 7f
            val numberSp = (cellHeightDp * 0.42f).coerceIn(11f, 17f)
            val showDots = cellHeightDp >= 30f
            val smallToday = cellHeightDp < 36f || cellWidthDp < 36f

            return RemoteViews(context.packageName, R.layout.widget_month).apply {
                setImageViewBitmap(
                    R.id.glass,
                    GlassBackground.render((widthDp * density).roundToInt(), (heightDp * density).roundToInt(), density, style, accent),
                )

                val title = month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale) +
                    if (month.year != today.year) " ${month.year}" else ""
                setTextViewText(R.id.title, title)
                // Narrow widgets leave the week out of the header; the week column still shows it.
                setTextViewText(R.id.subtitle, MonthModel.subtitle(grid, today, style.weekNumbers && widthDp >= 340f, monthEvents))
                setImageViewBitmap(
                    R.id.weeks_bar,
                    weeksBar(MonthModel.weekProgress(grid, today), ((widthDp - 36f) * density).roundToInt(), density, accent),
                )

                val weekNumberVisibility = if (style.weekNumbers) View.VISIBLE else View.GONE
                setViewVisibility(R.id.wn_head, weekNumberVisibility)
                for (c in 0 until 7) {
                    val day = grid.weeks[0][c].dayOfWeek
                    setTextViewText(HEADS[c], day.getDisplayName(TextStyle.NARROW_STANDALONE, locale))
                }

                for (r in 0 until 6) {
                    if (r >= rowCount) {
                        setViewVisibility(ROWS[r], View.GONE)
                        continue
                    }
                    val week = grid.weeks[r]
                    setViewVisibility(ROWS[r], View.VISIBLE)
                    setInt(ROWS[r], "setBackgroundResource", if (today in week) R.drawable.week_row_bg else 0)
                    setViewVisibility(WEEK_NUMBERS[r], weekNumberVisibility)
                    setTextViewText(WEEK_NUMBERS[r], grid.weekNumbers[r].toString())
                    for (c in 0 until 7) {
                        val date = week[c]
                        val id = CELLS[r][c]
                        val isToday = date == today
                        val inMonth = YearMonth.from(date) == month
                        val textColor = when {
                            isToday -> ON_ACCENT
                            !inMonth -> 0x40FFFFFF
                            date.isBefore(today) -> 0x73FFFFFF
                            else -> 0xF2FFFFFF.toInt()
                        }
                        val dotColor = if (isToday) ON_ACCENT else if (inMonth && !date.isBefore(today)) accent else ColorUtils.setAlphaComponent(accent, 0x80)
                        setTextViewText(id, cellText(date.dayOfMonth, counts[date] ?: 0, showDots, dotColor, textColor))
                        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, numberSp)
                        setTextColor(id, textColor)
                        if (isToday) {
                            setInt(id, "setBackgroundResource", if (smallToday) R.drawable.today_bg_small else R.drawable.today_bg)
                            setColorStateList(id, "setBackgroundTintList", ColorStateList.valueOf(accent))
                        } else {
                            setInt(id, "setBackgroundResource", 0)
                        }
                        setContentDescription(id, "$date, ${counts[date] ?: 0} events")
                        setOnClickPendingIntent(id, OpenActivity.dayIntent(context, widgetId * 100 + r * 7 + c, date))
                    }
                }

                // The title returns to this month; on this month it opens the calendar app.
                setOnClickPendingIntent(
                    R.id.title_area,
                    if (offset != 0) monthIntent(context, widgetId, ACTION_TODAY) else OpenActivity.dayIntent(context, widgetId * 100 + 99, today),
                )
                setOnClickPendingIntent(R.id.prev, monthIntent(context, widgetId, ACTION_PREV))
                setOnClickPendingIntent(R.id.next, monthIntent(context, widgetId, ACTION_NEXT))
            }
        }

        /** The day number with up to three dots under it, one per event. */
        private fun cellText(day: Int, events: Int, showDots: Boolean, dotColor: Int, textColor: Int): CharSequence {
            val text = SpannableStringBuilder(day.toString())
            if (!showDots) {
                // Without room for dots, a busy day shows its number in the accent instead.
                if (events > 0 && textColor != ON_ACCENT) {
                    text.setSpan(ForegroundColorSpan(dotColor), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                return text
            }
            text.append('\n')
            val start = text.length
            // A blank second line on quiet days keeps every number on the same baseline.
            text.append(if (events == 0) " " else List(events.coerceAtMost(3)) { "●" }.joinToString(" "))
            text.setSpan(RelativeSizeSpan(0.42f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(ForegroundColorSpan(dotColor), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return text
        }

        /** One rounded segment per week row, filled as the month passes. */
        private fun weeksBar(progress: List<Float>, widthPx: Int, density: Float, accent: Int): Bitmap {
            val w = widthPx.coerceIn(40, 1600)
            val h = (5 * density).roundToInt().coerceAtLeast(3)
            val bitmap = createBitmap(w, h)
            val canvas = Canvas(bitmap)
            val gap = 4 * density
            val segment = (w - gap * (progress.size - 1)) / progress.size
            val radius = h / 2f
            val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, 255, 255, 255) }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
            progress.forEachIndexed { i, p ->
                val left = i * (segment + gap)
                canvas.drawRoundRect(RectF(left, 0f, left + segment, h.toFloat()), radius, radius, track)
                if (p > 0f) {
                    val filled = (segment * p).coerceAtLeast(h.toFloat())
                    canvas.drawRoundRect(RectF(left, 0f, left + filled, h.toFloat()), radius, radius, fill)
                }
            }
            return bitmap
        }

        private fun monthIntent(context: Context, widgetId: Int, action: String): PendingIntent = PendingIntent.getBroadcast(
            context,
            // The action already tells these apart, so the widget id alone keeps widgets apart.
            widgetId,
            Intent(context, MonthWidget::class.java).setAction(action).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** Which month each widget is showing, relative to today's; it snaps back to today's month the next day. */
internal object MonthOffsetStore {
    private const val PREFS = "month_offset"

    fun get(context: Context, widgetId: Int): Int {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val setOn = p.getLong("w$widgetId.day", Long.MIN_VALUE)
        return if (setOn == LocalDate.now().toEpochDay()) p.getInt("w$widgetId.offset", 0) else 0
    }

    fun set(context: Context, widgetId: Int, offset: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("w$widgetId.offset", offset)
            .putLong("w$widgetId.day", LocalDate.now().toEpochDay())
            .apply()
    }

    fun delete(context: Context, widgetIds: IntArray) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (id in widgetIds) editor.remove("w$id.offset").remove("w$id.day")
        editor.apply()
    }
}

internal object WidgetSize {
    /** The host's portrait size for the widget; rotation stays locked on this phone. */
    fun of(manager: AppWidgetManager, id: Int): Pair<Float, Float> {
        val options = manager.getAppWidgetOptions(id)
        val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        return (if (width > 0) width.toFloat() else 300f) to (if (height > 0) height.toFloat() else 300f)
    }
}
