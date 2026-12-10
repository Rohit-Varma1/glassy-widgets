package com.rohitvarma.glassywidgets

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rohitvarma.glassywidgets.tasks.TasksScheduler

/** Grants calendar access and offers to pin each widget; the widgets themselves do the rest. */
class MainActivity : ComponentActivity() {
    /** Bumped on every return to the app so previews pick up settings saved meanwhile. */
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent)) { HomeScreen(resumes) }
        }
    }

    override fun onResume() {
        super.onResume()
        WidgetUpdater.refreshAll(this)
        TasksScheduler.syncNow(this)
        resumes++
    }
}

/**
 * [resumes] rebuilds only the widget cards on return to the app. Rebuilding the whole screen would
 * also cancel a Google Tasks connection that is waiting on the account picker or consent screen.
 */
@Composable
private fun HomeScreen(resumes: Int) {
    val context = LocalContext.current
    var permitted by remember { mutableStateOf(CalendarRepository.hasPermission(context)) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        if (granted) WidgetUpdater.refreshAll(context)
    }
    val calendars = rememberCalendars(permitted, resumes)
    val manager = remember { AppWidgetManager.getInstance(context) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Backdrop)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Glassy Widgets", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(4.dp))

        Section(
            "Calendar access",
            if (permitted) {
                val outlook = calendars.count { it.isOutlook }
                "Reading ${calendars.size} calendars synced to this phone, $outlook of them from Outlook. Nothing is changed or sent anywhere."
            } else {
                "The widgets read the meetings Outlook and Google already sync to this phone. Nothing is changed or sent anywhere."
            },
        ) {
            if (!permitted) {
                Button(
                    onClick = { askPermission.launch(Manifest.permission.READ_CALENDAR) },
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black),
                ) { Text("Allow calendar access") }
            } else if (calendars.none { it.isOutlook }) {
                Text("Outlook isn't syncing its calendar to this phone. Work agenda lists only Outlook's calendars unless you pick others, so it has nothing to show. ${CalendarRepository.OUTLOOK_SYNC_HELP}", color = Muted, fontSize = 12.sp)
            }
        }

        key(resumes, calendars) {
            WidgetCard(manager, WidgetKind.MONTH, "The month with today, weeks left and dots on busy days.", MonthWidget::class.java, permitted)
            WidgetCard(manager, WidgetKind.AGENDA, "Upcoming Outlook meetings with Join buttons for Teams.", AgendaWidget::class.java, permitted)
        }

        var tasksVersion by remember { mutableIntStateOf(0) }
        TasksConnectionSection(onChanged = { tasksVersion++ })
        key(tasksVersion, resumes) {
            WidgetCard(manager, WidgetKind.TASKS, "Google Tasks and your personal calendars day by day, like Google Calendar's widget; tick tasks off right in it.", TasksWidget::class.java, permitted)
        }

        key(resumes) {
            WidgetCard(manager, WidgetKind.LIGHTS, "Your Govee lights room by room: Regular, Red, Yellow or Off with one tap. Three looks; the Govee key and rooms are in Customize.", LightsWidget::class.java, permitted)
        }

        Section("Tips") {
            Text("Customize each widget here: glass, translucency, accent, calendars and more. Panels that only move widgets on long-press, like GestureControl's, have no other way in.", color = Muted, fontSize = 13.sp)
            Text("In the month widget, tap the month name to come back to today, and any day to open it in Outlook.", color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun WidgetCard(manager: AppWidgetManager, kind: WidgetKind, detail: String, provider: Class<*>, permitted: Boolean) {
    val context = LocalContext.current
    val component = ComponentName(context, provider)
    val placed = manager.getAppWidgetIds(component)
    Section(kind.title, detail) {
        if (placed.isEmpty()) {
            // A sample at a typical four-by-three size with default settings; id 0 is never a real widget.
            WidgetPreview(kind, 0, if (kind == WidgetKind.LIGHTS) LightsWidget.defaultStyle() else WidgetStyle(), 340f, if (kind == WidgetKind.MONTH) 330f else 300f, permitted)
        }
        // Each placed widget as it looks now, at its real size, with a way into its settings.
        placed.forEachIndexed { index, id ->
            val (widthDp, heightDp) = WidgetSize.of(manager, id)
            WidgetPreview(kind, id, if (kind == WidgetKind.LIGHTS) LightsWidget.styleOf(context, id) else WidgetStyleStore.load(context, id), widthDp, heightDp, permitted)
            Button(
                onClick = {
                    context.startActivity(
                        Intent(context, WidgetSettingsActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A0508)),
            ) { Text(if (placed.size > 1) "Customize ${kind.title.lowercase()} ${index + 1}" else "Customize") }
        }
        if (manager.isRequestPinAppWidgetSupported) {
            OutlinedButton(onClick = { manager.requestPinAppWidget(component, null, null) }) {
                Text(if (placed.isEmpty()) "Add to home screen" else "Add another to home screen", color = Color.White)
            }
        }
    }
}
