package com.rohitvarma.glassywidgets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rohitvarma.glassywidgets.lights.LightMode
import com.rohitvarma.glassywidgets.lights.LightsDesign
import com.rohitvarma.glassywidgets.lights.LightsDimmer
import com.rohitvarma.glassywidgets.lights.LightsModel
import com.rohitvarma.glassywidgets.lights.LightsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The lights widget's own choices. The look and title belong to this widget and are kept by Save;
 * the Govee key, rooms and saved looks are shared by every lights widget and apply at once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LightsSettings(style: WidgetStyle, onChange: (WidgetStyle) -> Unit, onLightsChanged: () -> Unit) {
    val context = LocalContext.current
    val store = remember { LightsStore(context) }
    val scope = rememberCoroutineScope()
    // Bumped after anything shared changes, to read it again from the store.
    var version by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun changed() {
        version++
        onLightsChanged()
        LightsWidget.refresh(context)
    }

    /** Runs Govee work off the main thread, then shows [done]'s line. */
    fun govee(work: () -> String?) {
        if (busy) return
        busy = true
        note = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(work) }
            busy = false
            note = result.getOrElse { "Something went wrong: ${it.message}" } ?: store.message
            changed()
        }
    }

    // Opening the settings is a good moment to catch up with changes made elsewhere.
    LaunchedEffect(Unit) {
        if (!store.key.isNullOrBlank()) govee {
            LightsWidget.engine(context).refresh(reloadDevices = true)
            null
        }
    }

    Section("Look") {
        Chips(LightsDesign.entries, style.lightsDesign, { it.label }) { onChange(style.copy(lightsDesign = it)) }
        Text("Brightness", color = Color.White)
        Chips(LightsDimmer.entries, style.lightsDimmer, { it.label }) { onChange(style.copy(lightsDimmer = it)) }
        Text(
            style.lightsDimmer.detail + " The level is remembered per room and colour. Where the widget is too small for a bar or sun button, tapping the lit colour steps it instead.",
            color = Muted, fontSize = 12.sp,
        )
        OutlinedTextField(
            value = style.lightsTitle,
            onValueChange = { onChange(style.copy(lightsTitle = it.take(30))) },
            label = { Text("Title") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    val devices = remember(version) { store.devices }
    val savedKey = remember(version) { store.key }
    Section(
        "Govee",
        "The widget talks to Govee with your personal key (Govee Home → profile → gear → Apply for API Key; it arrives by email). " +
            "The key stays on this phone and is sent only to Govee.",
    ) {
        var typed by remember { mutableStateOf("") }
        if (!savedKey.isNullOrBlank()) {
            Text("Key saved, ending in ${savedKey.takeLast(4)} · ${devices.size} lights found", color = Color.White)
        }
        OutlinedTextField(
            value = typed,
            onValueChange = { typed = it.trim() },
            label = { Text(if (savedKey.isNullOrBlank()) "Paste your Govee key" else "Paste a new key to replace it") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy && (typed.isNotBlank() || !savedKey.isNullOrBlank()),
                onClick = {
                    val previous = store.key
                    if (typed.isNotBlank()) store.key = typed
                    govee {
                        LightsWidget.engine(context).refresh(reloadDevices = true)
                        val problem = store.message
                        if (problem == null) {
                            typed = ""
                            "Found ${store.devices.size} lights in ${LightsModel.rooms(store.devices, store.roomOf).size} rooms."
                        } else {
                            // A key Govee refuses is not kept over one that worked.
                            if (problem.contains("refused") && previous != null) store.key = previous
                            problem
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF1A0508)),
            ) { Text(if (busy) "Asking Govee…" else if (typed.isNotBlank()) "Save key and load lights" else "Load lights again") }
        }
        note?.let { Text(it, color = Accent, fontSize = 13.sp) }
    }

    if (devices.isNotEmpty()) {
        val roomOf = remember(version) { store.roomOf }
        val rooms = (LightsModel.ROOM_ORDER + devices.map { roomOf[it.id] ?: LightsModel.guessRoom(it.name) }).distinct().filter { it != LightsModel.HIDDEN }
        Section("Rooms", "Each light was put in a room by its Govee name. Change one here, or hide it from the widget.") {
            devices.forEach { device ->
                val current = roomOf[device.id] ?: LightsModel.guessRoom(device.name)
                Column(Modifier.padding(top = 4.dp)) {
                    Text(device.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Chips(rooms + LightsModel.HIDDEN, current, { if (it == LightsModel.HIDDEN) "Hidden" else it }) { picked ->
                        store.roomOf = store.roomOf + (device.id to picked)
                        changed()
                    }
                }
            }
        }

        val specs = remember(version) { store.specs }
        Section(
            "Your looks",
            "Regular, Red and Yellow start as plain white, red and yellow at whatever brightness a light has. To use your own: " +
                "set rooms the way you like with your Govee or Google Home buttons, then save that here. Rooms that are off are left as they were.",
        ) {
            LightMode.LOOKS.forEach { mode ->
                val own = LightsModel.rooms(devices, roomOf).mapNotNull { (room, lights) ->
                    val saved = lights.mapNotNull { specs[LightsModel.specKey(it.id, mode)] }
                    if (saved.isEmpty()) null else room + (saved.first().brightness?.let { " $it%" } ?: "")
                }
                Text(
                    "${mode.label}: " + if (own.isEmpty()) "standard in every room" else "your own in ${own.joinToString(", ")}",
                    color = Muted, fontSize = 12.sp,
                )
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        govee {
                            val engine = LightsWidget.engine(context)
                            engine.refresh()
                            if (store.message != null) return@govee "Nothing saved: ${store.message}"
                            val saved = engine.capture(mode)
                            if (saved.isEmpty()) "Nothing saved: no room is on right now." else "Saved ${mode.label} for ${saved.joinToString(", ")}."
                        }
                    },
                ) { Text("Save what's on now as ${mode.label}", color = Color.White) }
            }
            if (specs.isNotEmpty()) {
                OutlinedButton(enabled = !busy, onClick = {
                    store.specs = emptyMap()
                    note = "Looks are back to standard."
                    changed()
                }) { Text("Back to standard looks", color = Color.White) }
            }
            note?.let { Text(it, color = Accent, fontSize = 13.sp) }
        }
    }
}
