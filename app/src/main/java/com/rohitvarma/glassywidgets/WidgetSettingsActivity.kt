package com.rohitvarma.glassywidgets

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.rohitvarma.glassywidgets.tasks.TasksStore
import com.rohitvarma.glassywidgets.tasks.TaskRepeats
import java.time.LocalDate
import kotlin.math.roundToInt

internal enum class WidgetKind(val title: String, val side: CalendarSide) {
    MONTH("Month", CalendarSide.WORK_OR_ALL),
    AGENDA("Work agenda", CalendarSide.WORK),
    TASKS("Personal agenda", CalendarSide.PERSONAL),
    /** Not a calendar widget; its side is never used. */
    LIGHTS("Lights", CalendarSide.WORK_OR_ALL),
}

/** Settings for one widget, opened when it is placed and from the launcher's long-press menu. */
class WidgetSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        // Leaving without saving keeps the widget with its current settings rather than removing it.
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(Activity.RESULT_OK, result)

        val manager = AppWidgetManager.getInstance(this)
        val kind = when (manager.getAppWidgetInfo(widgetId)?.provider?.className) {
            AgendaWidget::class.java.name -> WidgetKind.AGENDA
            TasksWidget::class.java.name -> WidgetKind.TASKS
            LightsWidget::class.java.name -> WidgetKind.LIGHTS
            else -> WidgetKind.MONTH
        }
        enableEdgeToEdge()
        val (widthDp, heightDp) = WidgetSize.of(manager, widgetId)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) {
                SettingsScreen(
                    kind = kind,
                    widgetId = widgetId,
                    initial = if (kind == WidgetKind.LIGHTS) LightsWidget.styleOf(this, widgetId) else WidgetStyleStore.load(this, widgetId),
                    widthDp = widthDp,
                    heightDp = heightDp,
                    onSave = { style ->
                        WidgetStyleStore.save(this, widgetId, style)
                        WidgetUpdater.refreshAll(this)
                        finish()
                    },
                    onCancel = ::finish,
                )
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    kind: WidgetKind,
    widgetId: Int,
    initial: WidgetStyle,
    widthDp: Float,
    heightDp: Float,
    onSave: (WidgetStyle) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    var style by remember { mutableStateOf(initial) }
    var permitted by remember { mutableStateOf(CalendarRepository.hasPermission(context)) }
    // Bumped when Google Tasks connects or syncs, so the preview and list choices refresh.
    var tasksVersion by remember { mutableIntStateOf(0) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        if (granted) WidgetUpdater.refreshAll(context)
    }

    val calendars = rememberCalendars(permitted)

    Column(
        Modifier
            .fillMaxSize()
            .background(Backdrop)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Text(
            kind.title,
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, top = 16.dp, end = 20.dp),
        )
        key(tasksVersion, calendars) { WidgetPreview(kind, widgetId, style, widthDp, heightDp, permitted) }
        val lights = kind == WidgetKind.LIGHTS

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (kind == WidgetKind.TASKS) {
                TasksSettings(style, onChange = { style = it }, onTasksChanged = { tasksVersion++ })
            }
            if (lights) {
                LightsSettings(style, onChange = { style = it }, onLightsChanged = { tasksVersion++ })
            } else if (!permitted) {
                Section("Calendar access", "Needed to read the events Outlook and Google sync to this phone. Nothing is changed or sent anywhere.") {
                    Button(
                        onClick = { askPermission.launch(Manifest.permission.READ_CALENDAR) },
                        colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                    ) { Text("Allow calendar access") }
                }
            } else {
                val selected = CalendarRepository.resolveSelection(calendars, style.calendarIds, kind.side)
                if (kind == WidgetKind.AGENDA && calendars.none { it.isOutlook }) {
                    Section(
                        "Outlook isn't syncing its calendar to this phone",
                        CalendarRepository.OUTLOOK_SYNC_HELP +
                            if (selected.isEmpty()) " Your meetings then appear here by themselves. Until then this widget stays empty; it does not fill up with personal events unless you tick calendars below."
                            else " This widget lists only the calendars you ticked below, so tick the work calendar here once it appears.",
                    ) {}
                }
                Section(
                    "Calendars",
                    when (kind) {
                        WidgetKind.MONTH -> "Days with events from these get dots."
                        WidgetKind.AGENDA -> "Events from these are listed."
                        WidgetKind.TASKS -> "Events from these appear between your tasks, as chips in the calendar's colour."
                        WidgetKind.LIGHTS -> ""
                    },
                ) {
                    calendars.groupBy { "${it.source} · ${it.accountName}" }.forEach { (account, list) ->
                        Text(account, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                        list.forEach { calendar ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = if (calendar.id in selected) selected - calendar.id else selected + calendar.id
                                        style = style.copy(calendarIds = next)
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = calendar.id in selected,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(checkedColor = Color(calendar.color or 0xFF000000.toInt())),
                                    modifier = Modifier.padding(12.dp),
                                )
                                Text(calendar.name, color = Color.White)
                            }
                        }
                    }
                }
            }

            when (kind) {
                WidgetKind.MONTH -> Section("Month") {
                    Text("Week starts on", color = Color.White)
                    Chips(WeekStart.entries, style.weekStart, { it.label }) { style = style.copy(weekStart = it) }
                    Toggle("Week numbers", "Beside each week and in the header", style.weekNumbers) {
                        style = style.copy(weekNumbers = it)
                    }
                }
                WidgetKind.AGENDA -> Section("Agenda") {
                    Text("Look ahead", color = Color.White)
                    Chips(WidgetStyle.AGENDA_DAYS, style.agendaDays, { "$it days" }) { style = style.copy(agendaDays = it) }
                }
                WidgetKind.TASKS -> Unit
                WidgetKind.LIGHTS -> Unit
            }

            Section("Glass") {
                Chips(GlassStyle.entries, style.glass, { it.label }) { style = style.copy(glass = it) }
                if (style.glass != GlassStyle.CLEAR) {
                    LabeledSlider("Translucency", "${(style.opacity * 100).roundToInt()}% solid", style.opacity, 0.1f..1f) {
                        style = style.copy(opacity = it)
                    }
                    LabeledSlider("Frost", if (style.frost < 0.02f) "Off" else "${(style.frost * 100).roundToInt()}%", style.frost, 0f..1f) {
                        style = style.copy(frost = it)
                    }
                }
                LabeledSlider("Corners", "${style.cornerDp.roundToInt()} dp", style.cornerDp, 0f..48f) {
                    style = style.copy(cornerDp = it)
                }
            }

            Section("Accent", if (lights) "Wallpaper tint glass takes this colour." else "Today, the weeks bar, dots, \"Now\" and Join use it.") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    val wallpaper = Color(wallpaperAccent(context))
                    Swatch(
                        Brush.sweepGradient(listOf(wallpaper, Color.White, wallpaper)),
                        selected = style.accent == null,
                    ) { style = style.copy(accent = null) }
                    WidgetStyle.ACCENTS.forEach { argb ->
                        Swatch(Brush.linearGradient(listOf(Color(argb), Color(argb))), selected = style.accent == argb) {
                            style = style.copy(accent = argb)
                        }
                    }
                }
                Text("The first swatch follows your wallpaper.", color = Muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = { style = if (lights) LightsWidget.defaultStyle().copy(lightsDesign = style.lightsDesign, lightsTitle = style.lightsTitle, lightsDimmer = style.lightsDimmer) else WidgetStyle() },
                modifier = Modifier.weight(1f)) { Text("Reset", color = Color.White) }
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel", color = Color.White) }
            Button(
                onClick = { onSave(style) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A0508)),
            ) { Text("Save", fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun Swatch(brush: Brush, selected: Boolean, size: Int = 34, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size.dp)
            .background(brush, CircleShape)
            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Color(0x33FFFFFF), CircleShape)
            .clickable(onClick = onClick),
    )
}

/** The tasks widget's own choices: the Google connection, lists and their colours, and what to show. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TasksSettings(style: WidgetStyle, onChange: (WidgetStyle) -> Unit, onTasksChanged: () -> Unit) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(TasksStore.snapshot(context)) }
    val lists = snapshot.lists
    TasksConnectionSection(onChanged = {
        snapshot = TasksStore.snapshot(context)
        onTasksChanged()
    })
    if (lists.isNotEmpty()) {
        val selected = style.taskListIds ?: lists.map { it.id }.toSet()
        Section("Lists", "Tasks from ticked lists are shown, as chips in the list's colour.") {
            lists.forEachIndexed { index, list ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            val next = if (list.id in selected) selected - list.id else selected + list.id
                            // Every list ticked is the default, which also picks up lists added later.
                            onChange(style.copy(taskListIds = next.takeUnless { it == lists.map { l -> l.id }.toSet() }))
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val color = Color(style.taskListColor(list.id, index))
                    Checkbox(
                        checked = list.id in selected,
                        onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = color, uncheckedColor = color),
                        modifier = Modifier.padding(12.dp),
                    )
                    Text(list.title.ifBlank { "Untitled list" }, color = Color.White)
                }
                // Google Calendar's colours; the list's chips take the one picked here.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                ) {
                    val current = style.taskListColor(list.id, index)
                    WidgetStyle.TASK_COLORS.forEach { (_, argb) ->
                        Swatch(Brush.linearGradient(listOf(Color(argb), Color(argb))), selected = current == argb, size = 26) {
                            onChange(style.copy(taskListColors = style.taskListColors + (list.id to argb)))
                        }
                    }
                }
            }
        }
    }
    Section("Show") {
        Text("Look ahead", color = Color.White)
        Chips(WidgetStyle.AGENDA_DAYS, style.agendaDays, { "$it days" }) { onChange(style.copy(agendaDays = it)) }
        Toggle(
            "Upcoming repeats",
            "Show future copies from repeat wording and estimated monthly bills. Faded rows with ↻ are display-only estimates and keep the task's scheduled day.",
            style.predictRepeats,
        ) {
            onChange(style.copy(predictRepeats = it))
        }
        if (style.predictRepeats) {
            val today = LocalDate.now()
            val estimatedBills = snapshot.tasks
                .filter { it.due != null && (style.taskListIds == null || it.listId in style.taskListIds) }
                .groupBy(TaskRepeats::key).mapValues { (_, tasks) -> tasks.maxBy { it.due!! } }
                .filterValues { task ->
                    val prediction = TaskRepeats.predictionOf(task.title)
                    prediction?.estimated == true && TaskRepeats.isLive(task, prediction.kind, today)
                }
            if (estimatedBills.isNotEmpty()) {
                Text("Monthly bill estimates", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text("Dated bill titles are assumed monthly. Turn off any incorrect guess; actual Google tasks still show.", color = Muted, fontSize = 12.sp)
                estimatedBills.entries.sortedBy { it.value.title.lowercase() }.forEach { (key, task) ->
                    Toggle(task.title, "Estimated from its last scheduled date", key !in style.excludedRepeatTasks) { show ->
                        onChange(style.copy(excludedRepeatTasks = if (show) style.excludedRepeatTasks - key else style.excludedRepeatTasks + key))
                    }
                }
            }
        }
        Toggle("Overdue tasks in Today", "Unfinished tasks from earlier days, marked \"Since Oct 1\"", style.showOverdueTasks) {
            onChange(style.copy(showOverdueTasks = it))
        }
        Toggle("Tasks without a date", "Listed under No date, after the dated days", style.showUndatedTasks) {
            onChange(style.copy(showUndatedTasks = it))
        }
    }
}
