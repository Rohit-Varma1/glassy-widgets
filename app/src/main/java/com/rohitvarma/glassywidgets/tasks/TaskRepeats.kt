package com.rohitvarma.glassywidgets.tasks

import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal enum class RepeatKind(val label: String, val periodDays: Long) {
    DAILY("Repeats daily", 1),
    WEEKLY("Repeats weekly", 7),
    MONTHLY("Repeats monthly", 31),
}

internal data class RepeatPrediction(val kind: RepeatKind, val estimated: Boolean = false) {
    val label: String get() = if (estimated) "Estimated monthly" else kind.label
}

/**
 * Display-only future copies. The public Tasks API supplies no repeat rule, so use explicit
 * title wording first, then a monthly estimate for dated bill/payment titles. Always anchor
 * to the real task's scheduled date, not the bill deadline mentioned in its title.
 */
internal object TaskRepeats {
    // Plurals too: titles are typed quickly ("due 10th every months").
    private val daily = Regex("""\b(daily|every\s*days?|each\s+days?)\b""")
    private val weekly = Regex("""\b(weekly|every\s+weeks?|each\s+weeks?|every\s+(mon|tues|wednes|thurs|fri|satur|sun)days?)\b""")
    private val monthly = Regex("""\b(monthly|every\s+months?|each\s+months?|every\s+\d{1,2}(st|nd|rd|th))\b""")
    private val bill = Regex("""\b(bills?|payments?|auto[ -]?pay|credit\s+card|store\s+card|rent|mortgage)\b""")
    private val ordinalDay = Regex("""\b([1-9]|[12]\d|3[01])(st|nd|rd|th)\b""")
    private val dueDay = Regex("""\bdue\s+(date\s+)?(on\s+)?(the\s+)?([1-9]|[12]\d|3[01])\b""")
    // A concrete date, one-off wording, or another interval defeats the monthly fallback.
    private val notMonthly = Regex("""\b(once|one[ -](time|off)|annual(ly)?|yearly|quarterly|biweekly|fortnightly|cancel\w*|stop\w*|not\s+monthly|no\s+longer|every\s+\d+\s+(day|week|month|year)s?|jan(uary)?|feb(ruary)?|mar(ch)?|apr(il)?|may|jun(e)?|jul(y)?|aug(ust)?|sep(t(ember)?)?|oct(ober)?|nov(ember)?|dec(ember)?|(?:19|20)\d{2})\b|\b\d{1,4}[/-]\d{1,2}\b""")

    fun predictionOf(title: String): RepeatPrediction? {
        kindOf(title)?.let { return RepeatPrediction(it) }
        val text = title.lowercase()
        return if (bill.containsMatchIn(text) &&
            (ordinalDay.containsMatchIn(text) || dueDay.containsMatchIn(text)) &&
            !notMonthly.containsMatchIn(text)
        ) RepeatPrediction(RepeatKind.MONTHLY, estimated = true) else null
    }

    /** Same identity as the prediction group; survives a new occurrence getting a new API id. */
    fun key(task: TaskItem): String = task.listId + "\n" + task.title.trim().lowercase()
        .split(Regex("\\s+")).joinToString(" ")

    /** One predicted copy, by its group and date, so a copy ticked in the widget stays hidden. */
    fun copyKey(copy: TaskItem): String = key(copy) + "\n" + copy.due

    /** How often a task repeats, going by its title; null when the title doesn't say. */
    fun kindOf(title: String): RepeatKind? {
        val text = title.lowercase()
        return when {
            monthly.containsMatchIn(text) -> RepeatKind.MONTHLY
            weekly.containsMatchIn(text) -> RepeatKind.WEEKLY
            daily.containsMatchIn(text) -> RepeatKind.DAILY
            else -> null
        }
    }

    /**
     * Avoid extrapolating from stale completed tasks. This age limit is a heuristic, not proof
     * that a series stopped. Open tasks keep the existing overdue-task prediction behavior.
     */
    fun isLive(task: TaskItem, kind: RepeatKind, today: LocalDate): Boolean {
        val due = task.due ?: return false
        if (!task.completed) return true
        return ChronoUnit.DAYS.between(due, today) <= kind.periodDays + 4
    }

    /** Dates after [anchor] that fall within [from]..[to]; monthly keeps the anchor's day, clamped to short months. */
    fun upcoming(kind: RepeatKind, anchor: LocalDate, from: LocalDate, to: LocalDate): List<LocalDate> {
        val dates = mutableListOf<LocalDate>()
        var step = 1L
        while (true) {
            val date = when (kind) {
                RepeatKind.DAILY -> anchor.plusDays(step)
                RepeatKind.WEEKLY -> anchor.plusWeeks(step)
                RepeatKind.MONTHLY -> anchor.plusMonths(step)
            }
            if (date.isAfter(to)) break
            if (!date.isBefore(from)) dates += date
            step++
            if (step > 500) break
        }
        return dates
    }
}
