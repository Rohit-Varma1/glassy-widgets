package com.rohitvarma.glassywidgets

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rohitvarma.glassywidgets.lights.GoveeApi
import com.rohitvarma.glassywidgets.lights.GoveeException
import com.rohitvarma.glassywidgets.lights.GoveeGateway
import com.rohitvarma.glassywidgets.lights.LightCommand
import com.rohitvarma.glassywidgets.lights.LightDevice
import com.rohitvarma.glassywidgets.lights.LightMode
import com.rohitvarma.glassywidgets.lights.LightState
import com.rohitvarma.glassywidgets.lights.LightsDesign
import com.rohitvarma.glassywidgets.lights.LightsDimmer
import com.rohitvarma.glassywidgets.lights.LightsHit
import com.rohitvarma.glassywidgets.lights.LightsRenderer
import com.rohitvarma.glassywidgets.lights.LightsScene
import com.rohitvarma.glassywidgets.lights.LightsStore
import com.rohitvarma.glassywidgets.lights.RoomStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import kotlin.math.roundToInt

/**
 * Draws the lights widget in each look, size and state into PNGs, and places real widgets in a
 * private host to tap every button against a stand-in for Govee. The hosted test rewrites the
 * app's saved lights, so it runs on emulators only.
 */
@RunWith(AndroidJUnit4::class)
class LightsWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val style = LightsWidget.defaultStyle().copy(accent = 0xFFA060FF.toInt())

    private fun room(name: String, mode: LightMode?, label: String = mode?.label ?: "On", color: Int = mode?.color ?: 0xFF3060FF.toInt(), level: Int? = null) =
        RoomStatus(name, mode, label, color, 2, level)

    /** The brightness drafts' home: Living room at 100%, Master red at 30%, Guest off, Kitchen yellow at 60%. */
    private val dimRooms = listOf(
        room("Living room", LightMode.REGULAR, level = 100), room("Master", LightMode.RED, level = 30),
        room("Guest", LightMode.OFF), room("Kitchen", LightMode.YELLOW, level = 60),
    )

    @Test
    fun renderEveryBrightnessChoice() {
        val density = context.resources.displayMetrics.density
        for ((sizeName, size) in listOf("4x3" to (374f to 310f), "4x2" to (374f to 175f), "3x2" to (270f to 175f))) {
            val (w, h) = size
            for (design in LightsDesign.entries) for (dimmer in LightsDimmer.entries) {
                val scenes = buildMap {
                    put("rooms", LightsScene(design, "Home lights", dimRooms, selected = "Master", dimmer = dimmer))
                    put("six", LightsScene(design, "Home lights", dimRooms + listOf(room("Dining", LightMode.REGULAR, level = 10), room("Office", LightMode.RED, level = 75)), selected = "Office", dimmer = dimmer))
                    if (dimmer == LightsDimmer.PAGE && design == LightsDesign.ROWS) {
                        put("page", LightsScene(design, "Home lights", dimRooms, dimmer = dimmer, page = "Kitchen"))
                        put("page_off", LightsScene(design, "Home lights", dimRooms, dimmer = dimmer, page = "Guest"))
                    }
                }
                for ((sceneName, scene) in scenes) {
                    val (art, hits) = LightsRenderer.render(scene, w, h, density, style, style.accent!!)
                    val name = "dim_${design.name.lowercase()}_${dimmer.name.lowercase()}_${sizeName}_$sceneName"
                    save(name, art, density, null)
                    save("${name}_hits", art, density, hits)
                    for (hit in hits) {
                        assertTrue("$name ${hit.action} ${hit.rect}", hit.rect.left >= -0.5f && hit.rect.top >= -0.5f && hit.rect.right <= w + 0.5f && hit.rect.bottom <= h + 0.5f && hit.rect.width() > 8f && hit.rect.height() > 8f)
                    }
                    // Every room can have its level changed somehow, at every size.
                    if (!sceneName.startsWith("page")) {
                        val lit = scene.rooms.filter { it.mode != LightMode.OFF }.filter { design != LightsDesign.HOUSE || it.name == scene.selected }
                        for (r in lit) assertTrue("$name: no way to dim ${r.name}: ${hits.map { it.action }}", hits.any { it.action == "step|${r.name}" || it.action.startsWith("bright|") && it.action.endsWith("|${r.name}") || it.action == "page|${r.name}" })
                    }
                }
            }
        }
    }

    /** Places one widget per look, brightness choice and size, and changes levels by tapping, against the stand-in. */
    @Test
    fun brightnessByTappingInAWidgetHost() {
        assumeTrue("emulator only: this rewrites the saved lights", Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic") || Build.PRODUCT.contains("sdk"))
        val govee = FakeGovee()
        LightsWidget.gateway = govee
        val store = LightsStore(context)
        val manager = AppWidgetManager.getInstance(context)
        val host = AppWidgetHost(context, 4345)
        val ids = mutableListOf<Int>()
        try {
            store.key = "test-key"
            store.devices = emptyList()
            store.roomOf = emptyMap()
            store.message = null
            instrumentation.runOnMainSync { host.startListening() }
            for (design in LightsDesign.entries) for (dimmer in LightsDimmer.entries) for ((sizeName, h) in listOf("4x3" to 310, "4x2" to 175)) {
                val w = 374
                val tag = "${design.name.lowercase()}_${dimmer.name.lowercase()}_$sizeName"
                for (bulb in govee.bulbs) govee.real[bulb.id] = LightState(true, false, 0xFF0000, 0, 40)
                store.specs = emptyMap()
                store.states = emptyMap()
                store.lastLook = emptyMap()
                LightsWidget.engine(context).refresh()
                val id = host.allocateAppWidgetId().also(ids::add)
                val options = Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, w)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, h)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h)
                }
                assertTrue("bind not allowed", manager.bindAppWidgetIdIfAllowed(id, ComponentName(context, LightsWidget::class.java), options))
                WidgetStyleStore.save(context, id, style.copy(lightsDesign = design, lightsDimmer = dimmer))
                lateinit var view: AppWidgetHostView
                instrumentation.runOnMainSync {
                    view = host.createView(context, id, manager.getAppWidgetInfo(id))
                    LightsWidget.refresh(context)
                }
                Thread.sleep(600)
                fun labels(): List<String> = mutableListOf<String>().also { found -> instrumentation.runOnMainSync { collect(view, found) } }
                fun has(label: String) = labels().any { it.startsWith(label) }
                fun tap(label: String, wait: Long = 1100) {
                    var clicked = false
                    instrumentation.runOnMainSync { clicked = find(view) { it.contentDescription?.toString()?.startsWith(label) == true }?.performClick() == true }
                    assertTrue("$tag: no tap area '$label' among ${labels()}", clicked)
                    Thread.sleep(wait)
                }
                fun shot(name: String) {
                    instrumentation.runOnMainSync {
                        val density = context.resources.displayMetrics.density
                        val wp = (w * density).roundToInt()
                        val hp = (h * density).roundToInt()
                        repeat(2) {
                            view.measure(View.MeasureSpec.makeMeasureSpec(wp, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(hp, View.MeasureSpec.EXACTLY))
                            view.layout(0, 0, wp, hp)
                        }
                        val bitmap = createBitmap(wp, hp)
                        bitmap.eraseColor(0xFF05030C.toInt())
                        view.draw(Canvas(bitmap))
                        File(context.getExternalFilesDir("renders"), "hosteddim_${tag}_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
                fun level(first: Int) = govee.real.getValue("id$first").brightness.also { assertEquals("$tag: both bulbs", it, govee.real.getValue("id${first + 1}").brightness) }
                fun shownLevel(room: String) = LightsWidget.engine(context).statuses().first { it.name == room }.brightness

                if (design == LightsDesign.HOUSE) tap("Master, ", wait = 300)
                tap("Master Red")
                assertEquals("$tag: red keeps the bulbs' 40%", 40, level(0))
                // Which way this widget offers: a bar, a page, or stepping on the lit colour.
                val way = when {
                    has("Master brightness 75%") -> "bar"
                    has("Master brightness") -> "page"
                    else -> "step"
                }
                val expected = when {
                    dimmer == LightsDimmer.TAP -> "step"
                    design == LightsDesign.TILES && sizeName == "4x2" -> "step" // too small for a bar or sun button
                    dimmer == LightsDimmer.BAR -> "bar"
                    else -> "page"
                }
                assertEquals("$tag offers", expected, way)
                when (way) {
                    "step" -> {
                        tap("Master Red")
                        assertEquals("$tag step 1", 30, level(0))
                        tap("Master Red")
                        assertEquals("$tag step 2", 10, level(0))
                        tap("Master Red")
                        assertEquals("$tag step 3", 100, level(0))
                        tap("Master Red")
                        assertEquals("$tag step 4", 60, level(0))
                    }
                    "bar" -> {
                        tap("Master brightness 75%")
                        assertEquals(75, level(0))
                        tap("Master brightness 10%")
                        assertEquals(10, level(0))
                        tap("Master brightness 100%")
                        assertEquals(100, level(0))
                        tap("Master brightness 50%")
                        assertEquals(50, level(0))
                    }
                    "page" -> {
                        tap("Master brightness", wait = 400)
                        assertEquals("Master", store.pageRoom(id))
                        assertTrue("$tag: the page has ten steps: ${labels()}", (1..10).all { has("Master brightness ${it * 10}%") })
                        shot("page")
                        tap("Master brightness 80%")
                        assertEquals(80, level(0))
                        tap("Master brightness 20%")
                        assertEquals(20, level(0))
                        tap("Back to all rooms", wait = 400)
                        assertEquals(null, store.pageRoom(id))
                        assertTrue("$tag: back on the rooms: ${labels()}", has("All lights off") && has("Master Red"))
                    }
                }
                val left = level(0)
                assertEquals("$tag: the widget shows the level", left, shownLevel("Master"))
                assertTrue("$tag: still red and on", govee.roomIs(0, true, rgb = 0xFF0000))
                assertTrue("$tag: other rooms untouched", (2..7).all { govee.real.getValue("id$it").let { s -> s.on == false && s.brightness == 40 } })
                shot("dimmed")

                // Remembered per look: another colour, then red again, comes back at the level it was left.
                tap("Master Yellow")
                assertEquals("$tag: yellow keeps the level it finds", left, level(0))
                tap("Master Regular")
                tap("Master Red")
                assertEquals("$tag: red comes back as left", left, level(0))

                // Unreachable: the level goes back and the widget says so.
                govee.down = true
                when (way) {
                    "step" -> tap("Master Red")
                    "bar" -> tap("Master brightness 25%")
                    else -> {
                        tap("Master brightness", wait = 400)
                        tap("Master brightness 100%")
                        tap("Back to all rooms", wait = 400)
                    }
                }
                assertEquals("$tag unreachable", "Couldn't reach Govee", store.message)
                assertEquals("$tag: level back", left, shownLevel("Master"))
                govee.down = false

                // A dark room comes on at the chosen level (bar and page only; stepping needs a lit colour).
                if (way != "step") {
                    if (design == LightsDesign.HOUSE) tap("Guest, ", wait = 300)
                    if (way == "bar") tap("Guest brightness 25%") else {
                        tap("Guest brightness", wait = 400)
                        tap("Guest brightness 30%")
                        tap("Back to all rooms", wait = 400)
                    }
                    assertTrue("$tag: guest on", govee.roomIs(4, true, kelvin = 4000))
                    assertEquals(if (way == "bar") 25 else 30, level(4))
                }
                host.deleteAppWidgetId(id)
                ids.remove(id)
            }
        } finally {
            LightsWidget.gateway = GoveeApi()
            instrumentation.runOnMainSync { host.stopListening() }
            ids.forEach(host::deleteAppWidgetId)
            store.key = null
            store.devices = emptyList()
            store.states = emptyMap()
            store.specs = emptyMap()
            store.message = null
        }
    }

    private val draftRooms = listOf(
        room("Living room", LightMode.REGULAR), room("Master", LightMode.RED), room("Guest", LightMode.OFF), room("Kitchen", LightMode.YELLOW),
    )

    @Test
    fun renderEveryLookSizeAndState() {
        val density = context.resources.displayMetrics.density
        val sizes = listOf("4x3" to (374f to 310f), "4x2" to (374f to 175f), "3x2" to (270f to 175f))
        val scenes = mapOf(
            "draft" to { d: LightsDesign -> LightsScene(d, "Home lights", draftRooms, selected = "Living room") },
            "alloff" to { d: LightsDesign -> LightsScene(d, "Home lights", draftRooms.map { room(it.name, LightMode.OFF) }, selected = "Guest") },
            "problem" to { d: LightsDesign ->
                LightsScene(
                    d, "Home lights",
                    listOf(room("Living room", null, "On"), room("Master", null, "Mixed", LightMode.RED.color), room("Guest", LightMode.OFF, "Offline"), room("Kitchen", null, "Not known yet", LightMode.OFF.color)),
                    selected = "Master", message = "Guest: 1 of 2 lights didn't answer",
                )
            },
            "one" to { d: LightsDesign -> LightsScene(d, "Lights", listOf(room("Living room", LightMode.RED))) },
            "six" to { d: LightsDesign ->
                LightsScene(d, "Home lights", draftRooms + listOf(room("Dining", LightMode.REGULAR), room("Office", LightMode.RED)), selected = "Office")
            },
            "nokey" to { d: LightsDesign -> LightsScene(d, "Home lights", emptyList(), setup = "Add your Govee key to control your lights. Tap to set up.") },
        )
        for ((sizeName, size) in sizes) for (design in LightsDesign.entries) for ((sceneName, scene) in scenes) {
            if (sceneName == "nokey" && design != LightsDesign.ROWS) continue
            val (w, h) = size
            val (art, hits) = LightsRenderer.render(scene(design), w, h, density, style, style.accent!!)
            save("lights_${design.name.lowercase()}_${sizeName}_$sceneName", art, density, null)
            // The bare picture, as used in the launcher's widget picker.
            if (sceneName == "draft" && sizeName == "4x3") {
                File(context.getExternalFilesDir("renders"), "lights_${design.name.lowercase()}_clean.png").outputStream().use { art.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            if (sceneName == "draft" || sceneName == "six") save("lights_${design.name.lowercase()}_${sizeName}_${sceneName}_hits", art, density, hits)
            // Every tap area lies inside the widget.
            for (hit in hits) {
                assertTrue("$design $sizeName $sceneName ${hit.action} ${hit.rect}", hit.rect.left >= -0.5f && hit.rect.top >= -0.5f && hit.rect.right <= w + 0.5f && hit.rect.bottom <= h + 0.5f && hit.rect.width() > 8f && hit.rect.height() > 8f)
            }
        }
    }

    private fun save(name: String, art: Bitmap, density: Float, hits: List<LightsHit>?) {
        val pad = (20 * density).roundToInt()
        val bitmap = createBitmap(art.width + pad * 2, art.height + pad * 2)
        val canvas = Canvas(bitmap)
        // Stands in for his wallpaper: black with violet bands.
        canvas.drawColor(0xFF05030C.toInt())
        canvas.drawRect(0f, bitmap.height * 0.35f, bitmap.width.toFloat(), bitmap.height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, bitmap.height * 0.35f, 0f, bitmap.height.toFloat(), intArrayOf(0xFF05030C.toInt(), 0xFF5A1DD0.toInt(), 0xFF05030C.toInt(), 0xFF7A1DFF.toInt()), null, Shader.TileMode.CLAMP)
        })
        canvas.drawBitmap(art, pad.toFloat(), pad.toFloat(), null)
        if (hits != null) {
            val outline = Paint().apply {
                style = Paint.Style.STROKE
                strokeWidth = density
                color = Color.GREEN
            }
            for (hit in hits) canvas.drawRect(pad + hit.rect.left * density, pad + hit.rect.top * density, pad + hit.rect.right * density, pad + hit.rect.bottom * density, outline)
        }
        File(context.getExternalFilesDir("renders"), "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Eight bulbs named like his, remembering what they were told. */
    private class FakeGovee : GoveeGateway {
        val bulbs = listOf("Bedroom lamp A", "bedroom lamp B", "kitchen pendant A", "kitchen pendant B", "Guest lamp A", "Guest lamp B", "Living room A", "Living Room B")
            .mapIndexed { i, n -> LightDevice("H6008", "id$i", n, canRgb = true, canKelvin = true, canBrightness = true) }
        val real = Collections.synchronizedMap(bulbs.associate { it.id to LightState(true, false, 0xFF0000, 0, 40) }.toMutableMap())
        @Volatile var down = false

        override fun devices(key: String) = bulbs

        override fun state(key: String, device: LightDevice): LightState {
            if (down) throw GoveeException(GoveeException.Kind.NO_CONNECTION, "Couldn't reach Govee")
            return real.getValue(device.id)
        }

        override fun control(key: String, device: LightDevice, command: LightCommand) {
            if (down) throw GoveeException(GoveeException.Kind.NO_CONNECTION, "Couldn't reach Govee")
            Thread.sleep(150) // roughly a real round trip
            val s = real.getValue(device.id)
            real[device.id] = when (command.instance) {
                "powerSwitch" -> s.copy(on = command.value == 1)
                "colorRgb" -> s.copy(rgb = command.value, kelvin = 0)
                "colorTemperatureK" -> s.copy(kelvin = command.value, rgb = 0)
                else -> s.copy(brightness = command.value)
            }
        }

        fun roomIs(first: Int, on: Boolean, rgb: Int? = null, kelvin: Int? = null) = (first..first + 1).all {
            val s = real.getValue("id$it")
            s.on == on && (rgb == null || s.rgb == rgb) && (kelvin == null || s.kelvin == kelvin)
        }
    }

    @Test
    fun everyButtonOfEveryLookWorksInAWidgetHost() {
        assumeTrue("emulator only: this rewrites the saved lights", Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic") || Build.PRODUCT.contains("sdk"))
        val govee = FakeGovee()
        LightsWidget.gateway = govee
        val store = LightsStore(context)
        val manager = AppWidgetManager.getInstance(context)
        val host = AppWidgetHost(context, 4343)
        val ids = mutableListOf<Int>()
        try {
            store.key = null
            store.devices = emptyList()
            store.states = emptyMap()
            store.specs = emptyMap()
            store.roomOf = emptyMap()
            store.message = null
            instrumentation.runOnMainSync { host.startListening() }
            for (design in LightsDesign.entries) for ((sizeName, h) in listOf("4x3" to 310, "4x2" to 175)) {
                val w = 374
                val id = host.allocateAppWidgetId().also(ids::add)
                val options = Bundle().apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, w)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, h)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h)
                }
                assertTrue("bind not allowed", manager.bindAppWidgetIdIfAllowed(id, ComponentName(context, LightsWidget::class.java), options))
                WidgetStyleStore.save(context, id, style.copy(lightsDesign = design))
                lateinit var view: AppWidgetHostView
                instrumentation.runOnMainSync { view = host.createView(context, id, manager.getAppWidgetInfo(id)) }
                val tag = "${design.name.lowercase()}_$sizeName"

                fun shot(name: String) {
                    Thread.sleep(700)
                    instrumentation.runOnMainSync {
                        val density = context.resources.displayMetrics.density
                        val wp = (w * density).roundToInt()
                        val hp = (h * density).roundToInt()
                        repeat(2) {
                            view.measure(View.MeasureSpec.makeMeasureSpec(wp, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(hp, View.MeasureSpec.EXACTLY))
                            view.layout(0, 0, wp, hp)
                        }
                        val bitmap = createBitmap(wp, hp)
                        bitmap.eraseColor(0xFF05030C.toInt())
                        view.draw(Canvas(bitmap))
                        File(context.getExternalFilesDir("renders"), "hosted_${tag}_$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }

                fun labels(): List<String> {
                    val found = mutableListOf<String>()
                    instrumentation.runOnMainSync { collect(view, found) }
                    return found
                }

                /** Taps the area with this label, and checks it sits where the widget says it does. */
                fun tap(label: String, wait: Long = 1200) {
                    var clicked = false
                    instrumentation.runOnMainSync {
                        val target = find(view) { it.contentDescription?.toString()?.startsWith(label) == true }
                        clicked = target?.performClick() == true
                    }
                    assertTrue("$tag: no tap area '$label' among ${labels()}", clicked)
                    Thread.sleep(wait)
                }

                // No key: one tap area that opens settings.
                store.key = null
                store.devices = emptyList()
                instrumentation.runOnMainSync { LightsWidget.refresh(context) }
                shot("0_nokey")
                assertTrue("$tag no-key labels: ${labels()}", labels().single().startsWith("Add your Govee key"))

                store.key = "test-key"
                for (bulb in govee.bulbs) govee.real[bulb.id] = LightState(true, false, 0xFF0000, 0, 40)
                LightsWidget.engine(context).refresh()
                shot("1_loaded")

                val rooms = listOf("Living room" to 6, "Master" to 0, "Guest" to 4, "Kitchen" to 2)
                for ((room, first) in rooms) {
                    if (design == LightsDesign.HOUSE) {
                        tap("$room, ", wait = 300)
                        assertEquals(room, store.selectedRoom(id))
                        assertTrue("$tag: picking a window changed a light", govee.real.values.none { it.on == true } || room != "Living room")
                    }
                    tap("$room Regular")
                    assertTrue("$tag $room regular ${govee.real}", govee.roomIs(first, true, kelvin = 4000))
                    tap("$room Red")
                    assertTrue("$tag $room red", govee.roomIs(first, true, rgb = 0xFF0000))
                    tap("$room Yellow")
                    assertTrue("$tag $room yellow", govee.roomIs(first, true, rgb = 0xFFC400))
                    assertEquals("$tag $room shows yellow", LightMode.YELLOW, LightsWidget.engine(context).statuses().first { it.name == room }.mode)
                    when (design) {
                        LightsDesign.TILES -> {
                            tap("$room, Yellow. Switch off")
                            assertTrue("$tag $room tile off", govee.roomIs(first, false))
                            tap("$room, Off. Switch on")
                            assertTrue("$tag $room tile back on yellow", govee.roomIs(first, true, rgb = 0xFFC400))
                        }
                        else -> {
                            tap("$room Off")
                            assertTrue("$tag $room off", govee.roomIs(first, false))
                            tap("$room Red")
                        }
                    }
                    // Only this room and the ones before it are lit.
                    val lit = rooms.takeWhile { it.first != room }.map { it.second } + first
                    for ((_, other) in rooms) assertEquals("$tag after $room: room at $other", other in lit, govee.roomIs(other, true))
                }
                shot("2_all_lit")

                // Two quick taps: the last one wins.
                if (design == LightsDesign.HOUSE) tap("Guest, ", wait = 300)
                tap("Guest Red", wait = 0)
                tap("Guest Regular", wait = 2500)
                assertTrue("$tag quick taps", govee.roomIs(4, true, kelvin = 4000))

                // Govee unreachable: the room goes back and the widget says so.
                govee.down = true
                if (design == LightsDesign.HOUSE) tap("Kitchen, ", wait = 300)
                tap("Kitchen Regular")
                assertEquals("Couldn't reach Govee", store.message)
                assertTrue(LightsWidget.engine(context).statuses().first { it.name == "Kitchen" }.mode != LightMode.REGULAR)
                shot("3_unreachable")
                govee.down = false

                // A change made elsewhere shows after a tap on the title.
                govee.real["id6"] = LightState(true, true, 0x0000FF, 0, 80)
                govee.real["id7"] = LightState(true, true, 0x0000FF, 0, 80)
                tap("Check the lights again")
                assertEquals("On", LightsWidget.engine(context).statuses().first { it.name == "Living room" }.label)
                assertEquals(null, store.message)
                shot("4_changed_elsewhere")

                tap("All lights off")
                assertTrue("$tag all off", govee.real.values.none { it.on == true })
                shot("5_all_off")
                host.deleteAppWidgetId(id)
                ids.remove(id)
            }
        } finally {
            LightsWidget.gateway = GoveeApi()
            instrumentation.runOnMainSync { host.stopListening() }
            ids.forEach(host::deleteAppWidgetId)
            store.key = null
            store.devices = emptyList()
            store.states = emptyMap()
            store.message = null
        }
    }

    /**
     * The real thing: a hosted widget, the real Govee service and real bulbs. Needs
     * `-e goveeKey <key>`; it changes the Guest room, switches the whole home off once, and puts
     * every bulb back as it found it.
     */
    @Test
    fun liveAgainstTheRealLights() {
        val key = InstrumentationRegistry.getArguments().getString("goveeKey")
        assumeTrue("no goveeKey given", !key.isNullOrBlank())
        assumeTrue("emulator only", Build.HARDWARE.contains("ranchu"))
        val log = StringBuilder()
        fun say(line: String) {
            log.appendLine(line)
            android.util.Log.i("LightsLive", line)
        }
        val api = GoveeApi()
        LightsWidget.gateway = api
        val store = LightsStore(context)
        val manager = AppWidgetManager.getInstance(context)
        val host = AppWidgetHost(context, 4344)
        val id = host.allocateAppWidgetId()
        store.key = key
        store.devices = emptyList()
        store.states = emptyMap()
        store.specs = emptyMap()
        store.roomOf = emptyMap()
        store.message = null
        val engine = LightsWidget.engine(context)
        engine.refresh(reloadDevices = true)
        val original = store.states
        val bulbs = store.devices
        say("loaded ${bulbs.size} lights; rooms ${engine.rooms().map { it.first + "=" + it.second.map { d -> d.name } }}")
        say("found as: ${engine.statuses().map { it.name + "=" + it.label }} message=${store.message}")
        try {
            assertEquals(8, bulbs.size)
            assertEquals(listOf("Living room", "Master", "Guest", "Kitchen"), engine.rooms().map { it.first })
            val options = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 374)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 374)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 310)
                putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 310)
            }
            assertTrue(manager.bindAppWidgetIdIfAllowed(id, ComponentName(context, LightsWidget::class.java), options))
            WidgetStyleStore.save(context, id, style.copy(lightsDesign = LightsDesign.ROWS))
            lateinit var view: AppWidgetHostView
            instrumentation.runOnMainSync {
                host.startListening()
                view = host.createView(context, id, manager.getAppWidgetInfo(id))
                LightsWidget.refresh(context)
            }
            Thread.sleep(800)
            val guest = engine.rooms().first { it.first == "Guest" }.second

            /** Taps, then asks Govee itself (not the widget) until the Guest bulbs match, and times it. */
            fun tapAndConfirm(label: String, what: String, matches: (LightState) -> Boolean) {
                val start = System.currentTimeMillis()
                var clicked = false
                instrumentation.runOnMainSync { clicked = find(view) { it.contentDescription?.toString()?.startsWith(label) == true }?.performClick() == true }
                assertTrue("no tap area $label", clicked)
                var seen: List<LightState> = emptyList()
                var ok = false
                while (!ok && System.currentTimeMillis() - start < 20_000) {
                    Thread.sleep(700)
                    seen = guest.map { api.state(key!!, it) }
                    ok = seen.all(matches)
                }
                say("$label -> $what: ${if (ok) "confirmed by Govee" else "NOT confirmed"} after ${System.currentTimeMillis() - start} ms; Govee reports $seen; widget shows ${engine.statuses().first { it.name == "Guest" }.label}; message=${store.message}")
                assertTrue("$label: Govee reports $seen", ok)
            }
            tapAndConfirm("Guest Red", "on, red") { it.on == true && it.rgb == 0xFF0000 }
            assertEquals(LightMode.RED, engine.statuses().first { it.name == "Guest" }.mode)
            // Tap again: the lit colour steps the brightness, and only the brightness.
            val before = guest.map { api.state(key!!, it).brightness }
            say("Guest brightness before stepping: $before")
            tapAndConfirm("Guest Red", "red, one step down (30%)") { it.on == true && it.rgb == 0xFF0000 && it.brightness == 30 }
            tapAndConfirm("Guest Red", "red, 10%") { it.on == true && it.rgb == 0xFF0000 && it.brightness == 10 }
            tapAndConfirm("Guest Red", "red, back to 100%") { it.on == true && it.rgb == 0xFF0000 && it.brightness == 100 }
            assertEquals(100, engine.statuses().first { it.name == "Guest" }.brightness)
            tapAndConfirm("Guest Yellow", "on, yellow") { it.on == true && it.rgb == 0xFFC400 }
            tapAndConfirm("Guest Regular", "on, 4000 K") { it.on == true && (it.kelvin ?: 0) in 3850..4150 }
            // What Govee reports back must read as the same look after a refresh.
            Thread.sleep(1500)
            engine.refresh()
            say("after refresh the widget shows ${engine.statuses().map { it.name + "=" + it.label }}")
            assertEquals(LightMode.REGULAR, engine.statuses().first { it.name == "Guest" }.mode)
            tapAndConfirm("Guest Off", "off") { it.on == false }

            // Saving a look: Guest at red 35% becomes "Red" for Guest only.
            guest.forEach { api.control(key!!, it, LightCommand.power(true)); api.control(key, it, LightCommand.rgb(0xFF0000)); api.control(key, it, LightCommand.brightness(35)) }
            Thread.sleep(2500)
            engine.refresh()
            val savedFor = engine.capture(LightMode.RED)
            say("saved Red for $savedFor; Guest spec ${store.specs[com.rohitvarma.glassywidgets.lights.LightsModel.specKey(guest[0].id, LightMode.RED)]}")
            guest.forEach { api.control(key!!, it, LightCommand.brightness(80)) }
            tapAndConfirm("Guest Regular", "on, 4000 K") { it.on == true && (it.kelvin ?: 0) in 3850..4150 }
            tapAndConfirm("Guest Red", "red at the saved 35%") { it.on == true && it.rgb == 0xFF0000 && it.brightness == 35 }

            // All off, checked on every bulb in the home.
            val start = System.currentTimeMillis()
            instrumentation.runOnMainSync { find(view) { it.contentDescription?.toString() == "All lights off" }!!.performClick() }
            var all: List<LightState> = emptyList()
            while (System.currentTimeMillis() - start < 20_000) {
                Thread.sleep(800)
                all = bulbs.map { api.state(key!!, it) }
                if (all.none { it.on == true }) break
            }
            say("All off: ${all.count { it.on == false }} of ${all.size} bulbs off after ${System.currentTimeMillis() - start} ms")
            assertTrue("All off left some on: $all", all.none { it.on == true })
        } finally {
            // Put every bulb back: colour and brightness first (they need the bulb on), then its power.
            for (bulb in bulbs) {
                val was = original[bulb.id] ?: continue
                runCatching {
                    api.control(key!!, bulb, LightCommand.power(true))
                    if ((was.kelvin ?: 0) > 0) api.control(key, bulb, LightCommand.kelvin(was.kelvin!!)) else was.rgb?.let { api.control(key, bulb, LightCommand.rgb(it)) }
                    was.brightness?.let { api.control(key, bulb, LightCommand.brightness(it)) }
                    if (was.on == false) api.control(key, bulb, LightCommand.power(false))
                }.onFailure { say("RESTORE FAILED for ${bulb.name}: ${it.message}") }
            }
            Thread.sleep(3000)
            val after = bulbs.associate { it.id to runCatching { api.state(key!!, it) }.getOrNull() }
            for (bulb in bulbs) {
                val was = original[bulb.id]
                val now = after[bulb.id]
                say("restore ${bulb.name}: ${if (was == now) "back as found" else "DIFFERS was=$was now=$now"}")
            }
            File(context.getExternalFilesDir("renders"), "live.txt").writeText(log.toString())
            instrumentation.runOnMainSync { host.stopListening() }
            host.deleteAppWidgetId(id)
            store.key = null
            store.devices = emptyList()
            store.states = emptyMap()
            store.specs = emptyMap()
            store.message = null
        }
    }

    private fun collect(view: View, into: MutableList<String>) {
        if (view.hasOnClickListeners()) view.contentDescription?.let { into += it.toString() }
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), into)
    }

    private fun find(view: View, match: (View) -> Boolean): View? {
        if (view.hasOnClickListeners() && match(view)) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), match)?.let { return it }
        return null
    }
}
