package com.rohitvarma.glassywidgets

import com.rohitvarma.glassywidgets.tasks.RepeatKind
import com.rohitvarma.glassywidgets.tasks.TaskItem
import com.rohitvarma.glassywidgets.tasks.TaskRow
import com.rohitvarma.glassywidgets.tasks.TasksSnapshot
import com.rohitvarma.glassywidgets.tasks.TaskRepeats
import com.rohitvarma.glassywidgets.tasks.TasksModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class TaskRepeatsTest {
    private val today = LocalDate.of(2026, 10, 2)

    private fun task(title: String, due: LocalDate, completed: Boolean, id: String = title) = TaskItem(
        id = id, listId = "a", title = title, due = due, completed = completed,
        completedAt = if (completed) Instant.parse("${due}T15:00:00Z") else null, position = "1", webViewLink = null,
    )

    @Test
    fun titlesSayHowTheyRepeat() {
        assertEquals(RepeatKind.MONTHLY, TaskRepeats.kindOf("Phone plan data refreshes 9th of every month"))
        assertEquals(RepeatKind.MONTHLY, TaskRepeats.kindOf("Store credit card payment due 10th every month"))
        // A real-world title, plural and all.
        assertEquals(RepeatKind.MONTHLY, TaskRepeats.kindOf("Store credit card payment due 14th every months"))
        assertEquals(RepeatKind.MONTHLY, TaskRepeats.kindOf("Pet insurance deduction every 21st"))
        assertEquals(RepeatKind.MONTHLY, TaskRepeats.kindOf("Car insurance auto pay on 25th every month , on credit card"))
        assertEquals(RepeatKind.DAILY, TaskRepeats.kindOf("Claim galaxy store daily bonus"))
        assertEquals(RepeatKind.WEEKLY, TaskRepeats.kindOf("Take out bins every Tuesday"))
        assertNull(TaskRepeats.kindOf("Pay a utility bill, due date 11th"))
        assertNull(TaskRepeats.kindOf("team offsite 16th august"))
    }

    @Test
    fun monthlyKeepsItsDayAndClampsShortMonths() {
        assertEquals(
            listOf(LocalDate.of(2026, 2, 28), LocalDate.of(2026, 3, 31)),
            TaskRepeats.upcoming(RepeatKind.MONTHLY, LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 31)),
        )
    }

    @Test
    fun predictionsMatchGoogleCalendarForMonthlyBills() {
        val tasks = listOf(
            task("Store credit card payment due 14th every months", LocalDate.of(2026, 9, 11), completed = true),
            task("Phone plan data refreshes 9th of every month", LocalDate.of(2026, 9, 9), completed = false),
            task("Claim galaxy store daily bonus", today, completed = true),
            task("Pay a utility bill, due date 11th", LocalDate.of(2026, 9, 6), completed = true),
            // A completed June copy is too stale to extrapolate from.
            task("Old gym fee every month", LocalDate.of(2026, 6, 3), completed = true),
        )
        val predictions = TasksModel.predictions(tasks, today, today.plusDays(13))
        fun on(day: Int) = predictions[LocalDate.of(2026, 10, day)].orEmpty().map { it.first.title }

        assertTrue("Store credit card payment due 14th every months" in on(11))
        assertTrue("Phone plan data refreshes 9th of every month" in on(9))
        // The daily bonus was ticked today, so its copies start tomorrow and run every day.
        assertTrue("Claim galaxy store daily bonus" !in on(2))
        assertTrue((3..15).all { "Claim galaxy store daily bonus" in on(it) })
        val all = predictions.values.flatten().map { it.first.title }.toSet()
        assertTrue("Pay a utility bill, due date 11th" in on(6))
        assertTrue("Old gym fee every month" !in all)
    }

    @Test
    fun aRealCopyOnTheDayReplacesThePrediction() {
        val tasks = listOf(
            task("Claim galaxy store daily bonus", today, completed = true, id = "t1"),
            task("Claim galaxy store daily bonus", today.plusDays(1), completed = false, id = "t2"),
        )
        val predictions = TasksModel.predictions(tasks, today, today.plusDays(3))
        assertTrue(predictions[today.plusDays(1)].isNullOrEmpty())
        assertEquals(1, predictions[today.plusDays(2)]?.size)
    }

    @Test
    fun datedBillsCanSuggestMonthlyWithoutChangingTheirTitles() {
        listOf(
            "Card payment due 11th",
            "Store cc payment due on 19th",
            "Pay a utility bill, due date 11th",
            "Water auto pay 5th to 7th",
            "pay retail store card 22nd",
            "Internet bill due on the 26",
        ).forEach { title ->
            val prediction = TaskRepeats.predictionOf(title)
            assertEquals(title, RepeatKind.MONTHLY, prediction?.kind)
            assertEquals(title, true, prediction?.estimated)
            assertEquals("Estimated monthly", prediction?.label)
        }
        assertEquals(false, TaskRepeats.predictionOf("Credit card bill every month")?.estimated)
        assertEquals(RepeatKind.WEEKLY, TaskRepeats.predictionOf("Payment due 15th, repeats weekly")?.kind)
    }

    @Test
    fun unrelatedDeadlinesAndSpecificDatesDoNotBecomeMonthlyBills() {
        listOf(
            "Submit form due 15th",
            "team offsite 16th august",
            "Return library books before 8th may",
            "Pay rent", // No day-of-month hint.
            "One-time payment due 15th",
            "Annual insurance payment due 15th",
            "Bill due 15th every 3 months",
            "Cancel payment due 15th",
            "Bill due September 15th",
            "Bill due 15th October 2026",
            "Bill due 15/10",
            "Bill due 32nd",
        ).forEach { title -> assertNull(title, TaskRepeats.predictionOf(title)) }
    }

    @Test
    fun cardBillUsesScheduledEighthNotTheTitleDeadlineOrCompletionDate() {
        val original = task("Card payment due 11th", LocalDate.of(2026, 9, 8), true, "card1")
            .copy(completedAt = Instant.parse("2026-09-06T09:00:00Z"))
        val predictions = TasksModel.predictions(listOf(original), today, today.plusDays(13))
        val (copy, prediction) = predictions.getValue(LocalDate.of(2026, 10, 8)).single()
        assertEquals(setOf(LocalDate.of(2026, 10, 8)), predictions.keys)
        assertEquals(original.title, copy.title)
        assertEquals("card1@2026-10-08", copy.id)
        assertEquals(false, copy.completed)
        assertNull(copy.completedAt)
        assertTrue(prediction.estimated)
        assertEquals(LocalDate.of(2026, 9, 8), original.due)
        assertTrue(original.completed)
    }

    @Test
    fun realBillOccurrenceReplacesEstimateAndExclusionKeepsRealTasks() {
        val old = task("Card payment due 11th", LocalDate.of(2026, 9, 8), true, "old")
        val real = old.copy(id = "new", due = LocalDate.of(2026, 10, 8), completed = false, completedAt = null)
        assertTrue(TasksModel.predictions(listOf(old, real), today, today.plusDays(13)).isEmpty())
        val excluded = setOf(TaskRepeats.key(old))
        assertTrue(TasksModel.predictions(listOf(old), today, today.plusDays(13), excluded).isEmpty())
        assertEquals(TaskRepeats.key(old), TaskRepeats.key(real.copy(title = "  CARD  payment due 11th  ")))
        val rows = TasksModel.rows(
            TasksSnapshot(emptyList(), listOf(old, real), null), null, emptyList(), today,
            Instant.parse("2026-10-02T18:00:00Z").toEpochMilli(), 14, false, false,
            excludedRepeatTasks = excluded,
        ).filterIsInstance<TaskRow.Task>()
        assertEquals(listOf("new"), rows.map { it.task.id })
        assertNull(rows.single().predicted)
    }
}
