package com.rohitvarma.glassywidgets

import android.app.WallpaperManager
import android.content.Context
import androidx.core.graphics.ColorUtils
import com.rohitvarma.glassywidgets.lights.LightsDesign
import com.rohitvarma.glassywidgets.lights.LightsDimmer
import java.time.temporal.WeekFields
import java.util.Locale

internal enum class GlassStyle(val label: String) {
    SMOKED("Smoked"),
    FROSTED("Frosted"),
    WALLPAPER("Wallpaper tint"),
    CLEAR("No glass"),
}

internal enum class WeekStart(val label: String) {
    LOCALE("Phone default"),
    SUNDAY("Sunday"),
    MONDAY("Monday"),
    ;

    /** Sunday weeks count from the week holding 1 January; Monday weeks follow ISO numbering. */
    fun weekFields(): WeekFields = when (this) {
        LOCALE -> WeekFields.of(Locale.getDefault())
        SUNDAY -> WeekFields.SUNDAY_START
        MONDAY -> WeekFields.ISO
    }
}

/** Per-widget look and content, chosen from the widget's settings screen. */
internal data class WidgetStyle(
    val glass: GlassStyle = GlassStyle.SMOKED,
    /** How much the glass hides the wallpaper, 0 (barely there) to 1 (solid). */
    val opacity: Float = 0.7f,
    /** Milky veil and grain that read as frosted glass; widgets cannot blur the wallpaper. */
    val frost: Float = 0.2f,
    val cornerDp: Float = 28f,
    /** Null follows the wallpaper's Material You accent. */
    val accent: Int? = null,
    /** Null means the default: every calendar Outlook syncs. */
    val calendarIds: Set<Long>? = null,
    val weekStart: WeekStart = WeekStart.LOCALE,
    val weekNumbers: Boolean = true,
    val agendaDays: Int = 14,
    /** Google Tasks lists to show; null shows every list. */
    val taskListIds: Set<String>? = null,
    /** Also list open tasks that have no due date. */
    val showUndatedTasks: Boolean = false,
    /** Open tasks from earlier days shown at the top of Today; off, as old ones can bury today's. */
    val showOverdueTasks: Boolean = false,
    /** Display-only upcoming copies from repeat wording or dated bill titles. */
    val predictRepeats: Boolean = true,
    /** Prediction groups hidden in this widget; real Google tasks remain visible. */
    val excludedRepeatTasks: Set<String> = emptySet(),
    /** Chip colour per Google Tasks list; lists not in here take [TASK_COLORS] in order. */
    val taskListColors: Map<String, Int> = emptyMap(),
    /** Which of the three looks a lights widget draws. */
    val lightsDesign: LightsDesign = LightsDesign.ROWS,
    /** The lights widget's heading. */
    val lightsTitle: String = "Home lights",
    /** How a lights widget changes brightness. */
    val lightsDimmer: LightsDimmer = LightsDimmer.TAP,
) {
    /** A list's chip colour: the chosen one, or the palette colour for its position. */
    fun taskListColor(listId: String, listIndex: Int): Int =
        taskListColors[listId] ?: TASK_COLORS[listIndex.mod(TASK_COLORS.size)].second

    companion object {
        val ACCENTS = listOf(
            0xFFFF4D6D.toInt(), // blood moon red
            0xFF7CC6FF.toInt(), // ice blue
            0xFF5EF0A6.toInt(), // mint
            0xFFFFB86B.toInt(), // amber
            0xFFC792FF.toInt(), // violet
            0xFFFFFFFF.toInt(), // white
        )
        val AGENDA_DAYS = listOf(3, 7, 14, 30)

        /** Google Calendar's event colours, Flamingo first as on the Calendar widget's tasks. */
        val TASK_COLORS = listOf(
            "Flamingo" to 0xFFE67C73.toInt(),
            "Peacock" to 0xFF039BE5.toInt(),
            "Sage" to 0xFF33B679.toInt(),
            "Grape" to 0xFF8E24AA.toInt(),
            "Tangerine" to 0xFFF4511E.toInt(),
            "Banana" to 0xFFF6BF26.toInt(),
            "Tomato" to 0xFFD50000.toInt(),
            "Basil" to 0xFF0B8043.toInt(),
            "Blueberry" to 0xFF3F51B5.toInt(),
            "Lavender" to 0xFF7986CB.toInt(),
            "Graphite" to 0xFF616161.toInt(),
        )
    }
}

internal object WidgetStyleStore {
    private const val PREFS = "widget_style"

    fun load(context: Context, widgetId: Int): WidgetStyle {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val k = "w$widgetId."
        val d = WidgetStyle()
        return WidgetStyle(
            glass = enumOr(p.getString(k + "glass", null), d.glass),
            opacity = p.getFloat(k + "opacity", d.opacity),
            frost = p.getFloat(k + "frost", d.frost),
            cornerDp = p.getFloat(k + "corner", d.cornerDp),
            accent = if (p.contains(k + "accent")) p.getInt(k + "accent", 0) else null,
            calendarIds = p.getStringSet(k + "calendars", null)?.mapNotNull { it.toLongOrNull() }?.toSet(),
            weekStart = enumOr(p.getString(k + "weekStart", null), d.weekStart),
            weekNumbers = p.getBoolean(k + "weekNumbers", d.weekNumbers),
            agendaDays = p.getInt(k + "agendaDays", d.agendaDays),
            taskListIds = p.getStringSet(k + "taskLists", null)?.toSet(),
            showUndatedTasks = p.getBoolean(k + "undated", d.showUndatedTasks),
            showOverdueTasks = p.getBoolean(k + "overdue", d.showOverdueTasks),
            predictRepeats = p.getBoolean(k + "repeats", d.predictRepeats),
            excludedRepeatTasks = p.getStringSet(k + "excludedRepeats", null).orEmpty().toSet(),
            taskListColors = p.getStringSet(k + "taskColors", null).orEmpty().mapNotNull { entry ->
                val split = entry.lastIndexOf('|')
                if (split <= 0) null else entry.substring(split + 1).toIntOrNull()?.let { entry.substring(0, split) to it }
            }.toMap(),
            lightsDesign = enumOr(p.getString(k + "lightsDesign", null), d.lightsDesign),
            lightsTitle = p.getString(k + "lightsTitle", null) ?: d.lightsTitle,
            lightsDimmer = enumOr(p.getString(k + "lightsDimmer", null), d.lightsDimmer),
        )
    }

    /** Whether this widget was ever customized. */
    fun has(context: Context, widgetId: Int): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains("w$widgetId.glass")

    fun save(context: Context, widgetId: Int, style: WidgetStyle) {
        val k = "w$widgetId."
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putString(k + "glass", style.glass.name)
            putFloat(k + "opacity", style.opacity)
            putFloat(k + "frost", style.frost)
            putFloat(k + "corner", style.cornerDp)
            if (style.accent == null) remove(k + "accent") else putInt(k + "accent", style.accent)
            if (style.calendarIds == null) remove(k + "calendars")
            else putStringSet(k + "calendars", style.calendarIds.map { it.toString() }.toSet())
            putString(k + "weekStart", style.weekStart.name)
            putBoolean(k + "weekNumbers", style.weekNumbers)
            putInt(k + "agendaDays", style.agendaDays)
            if (style.taskListIds == null) remove(k + "taskLists") else putStringSet(k + "taskLists", style.taskListIds)
            putBoolean(k + "undated", style.showUndatedTasks)
            putBoolean(k + "overdue", style.showOverdueTasks)
            putBoolean(k + "repeats", style.predictRepeats)
            putStringSet(k + "excludedRepeats", style.excludedRepeatTasks)
            putStringSet(k + "taskColors", style.taskListColors.map { (id, color) -> "$id|$color" }.toSet())
            putString(k + "lightsDesign", style.lightsDesign.name)
            putString(k + "lightsTitle", style.lightsTitle)
            putString(k + "lightsDimmer", style.lightsDimmer.name)
        }.apply()
    }

    fun delete(context: Context, widgetIds: IntArray) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        for (id in widgetIds) {
            prefs.all.keys.filter { it.startsWith("w$id.") }.forEach(editor::remove)
        }
        editor.apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback
}

/**
 * A vivid colour from the wallpaper. Material You's accent turns grey on a mostly black
 * wallpaper, so the wallpaper's own colours are tried next, then blood moon red.
 */
internal fun wallpaperAccent(context: Context): Int {
    val candidates = buildList {
        runCatching { context.getColor(android.R.color.system_accent1_300) }.getOrNull()?.let(::add)
        runCatching { WallpaperManager.getInstance(context).getWallpaperColors(WallpaperManager.FLAG_SYSTEM) }.getOrNull()?.let { colors ->
            listOfNotNull(colors.primaryColor, colors.secondaryColor, colors.tertiaryColor).forEach { add(it.toArgb()) }
        }
    }
    for (color in candidates) {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        if (hsl[1] >= 0.35f && hsl[2] in 0.12f..0.9f) {
            // Lift dark wallpaper colours so they read on smoked glass.
            hsl[2] = hsl[2].coerceIn(0.58f, 0.72f)
            hsl[1] = hsl[1].coerceAtLeast(0.6f)
            return ColorUtils.HSLToColor(hsl)
        }
    }
    return WidgetStyle.ACCENTS.first()
}

internal fun WidgetStyle.accentColor(context: Context): Int = accent ?: wallpaperAccent(context)
