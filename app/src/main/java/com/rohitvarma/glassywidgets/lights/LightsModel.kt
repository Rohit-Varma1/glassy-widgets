package com.rohitvarma.glassywidgets.lights

import kotlin.math.abs

/** The four things a room can be told to do, as on Rohit's old Govee and Google Home buttons. */
internal enum class LightMode(val label: String, val color: Int) {
    REGULAR("Regular", 0xFFFFE2B0.toInt()),
    RED("Red", 0xFFFF2D45.toInt()),
    YELLOW("Yellow", 0xFFFFC400.toInt()),
    OFF("Off", 0xFF5D5873.toInt()),
    ;

    companion object {
        val LOOKS = listOf(REGULAR, RED, YELLOW)
    }
}

internal data class LightDevice(
    val sku: String,
    val id: String,
    val name: String,
    val canRgb: Boolean,
    val canKelvin: Boolean,
    val canBrightness: Boolean,
    val kelvinMin: Int = 2000,
    val kelvinMax: Int = 9000,
)

/** What Govee last reported for a light, or what the widget last set. Null means not known. */
internal data class LightState(
    val online: Boolean? = null,
    val on: Boolean? = null,
    val rgb: Int? = null,
    val kelvin: Int? = null,
    val brightness: Int? = null,
)

/** One look for one light. [kelvin] wins over [rgb]; a null [brightness] leaves the brightness alone. */
internal data class LookSpec(val rgb: Int? = null, val kelvin: Int? = null, val brightness: Int? = null)

internal data class LightCommand(val type: String, val instance: String, val value: Int) {
    companion object {
        fun power(on: Boolean) = LightCommand("devices.capabilities.on_off", "powerSwitch", if (on) 1 else 0)
        fun rgb(value: Int) = LightCommand("devices.capabilities.color_setting", "colorRgb", value and 0xFFFFFF)
        fun kelvin(value: Int) = LightCommand("devices.capabilities.color_setting", "colorTemperatureK", value)
        fun brightness(value: Int) = LightCommand("devices.capabilities.range", "brightness", value.coerceIn(1, 100))
    }
}

/** How one room should be drawn. */
internal data class RoomStatus(
    val name: String,
    /** The look every reachable light shares, [LightMode.OFF] when all are off, null when it is none of them. */
    val mode: LightMode?,
    val label: String,
    /** The colour to glow in; meaningless when off. */
    val color: Int,
    val lights: Int,
    /** The level of the room's first lit light, 1 to 100; null when off or not known. */
    val brightness: Int? = null,
)

internal object LightsModel {
    const val HIDDEN = ""
    val ROOM_ORDER = listOf("Living room", "Master", "Guest", "Kitchen")

    private val ROOM_WORDS = listOf(
        "living" to "Living room",
        "lounge" to "Living room",
        "master" to "Master",
        // Two master-bedroom bulbs named "Bedroom lamp A" and "bedroom lamp B" in Govee.
        "bedroom" to "Master",
        "guest" to "Guest",
        "kitchen" to "Kitchen",
        "dining" to "Dining",
        "office" to "Office",
        "bath" to "Bathroom",
        "hall" to "Hallway",
        "garage" to "Garage",
    )

    val DEFAULT_SPECS = mapOf(
        LightMode.REGULAR to LookSpec(kelvin = 4000),
        LightMode.RED to LookSpec(rgb = 0xFF0000),
        LightMode.YELLOW to LookSpec(rgb = 0xFFC400),
    )

    /** The room a light's Govee name points at; "Other" when it names none. "Guest" beats "bedroom" in "Guest bedroom". */
    fun guessRoom(deviceName: String): String {
        val lower = deviceName.lowercase()
        if ("guest" in lower) return "Guest"
        return ROOM_WORDS.firstOrNull { it.first in lower }?.second ?: "Other"
    }

    /** Rooms in display order with their lights; hidden lights are left out. */
    fun rooms(devices: List<LightDevice>, roomOf: Map<String, String>): List<Pair<String, List<LightDevice>>> {
        val grouped = devices.groupBy { roomOf[it.id] ?: guessRoom(it.name) }.filterKeys { it != HIDDEN }
        return grouped.entries
            .sortedWith(compareBy({ ROOM_ORDER.indexOf(it.key).let { i -> if (i < 0) ROOM_ORDER.size else i } }, { it.key.lowercase() }))
            .map { it.key to it.value }
    }

    fun spec(device: LightDevice, mode: LightMode, saved: Map<String, LookSpec>): LookSpec =
        saved[specKey(device.id, mode)] ?: DEFAULT_SPECS.getValue(mode)

    fun specKey(deviceId: String, mode: LightMode) = "$deviceId|${mode.name}"

    /** The calls that put [device] into [mode]: power first, since a colour sent to a dark bulb may not light it. */
    fun commands(device: LightDevice, mode: LightMode, saved: Map<String, LookSpec>): List<LightCommand> {
        if (mode == LightMode.OFF) return listOf(LightCommand.power(false))
        val spec = spec(device, mode, saved)
        return buildList {
            add(LightCommand.power(true))
            when {
                spec.kelvin != null && device.canKelvin -> add(LightCommand.kelvin(spec.kelvin.coerceIn(device.kelvinMin, device.kelvinMax)))
                spec.kelvin != null && device.canRgb -> add(LightCommand.rgb(kelvinToRgb(spec.kelvin)))
                spec.rgb != null && device.canRgb -> add(LightCommand.rgb(spec.rgb))
            }
            if (spec.brightness != null && device.canBrightness) add(LightCommand.brightness(spec.brightness))
        }
    }

    /** The state a light is in once [commands] for [mode] have gone through. */
    fun stateAfter(device: LightDevice, mode: LightMode, saved: Map<String, LookSpec>, before: LightState?): LightState {
        if (mode == LightMode.OFF) return (before ?: LightState()).copy(on = false)
        val spec = spec(device, mode, saved)
        val kelvin = spec.kelvin?.takeIf { device.canKelvin }?.coerceIn(device.kelvinMin, device.kelvinMax)
        return LightState(
            online = before?.online,
            on = true,
            rgb = if (kelvin != null) 0 else (spec.rgb ?: spec.kelvin?.let(::kelvinToRgb) ?: before?.rgb),
            kelvin = kelvin ?: 0,
            brightness = spec.brightness ?: before?.brightness,
        )
    }

    /** Which look a light is showing; brightness is not part of it. Null when on in some other colour or unknown. */
    fun modeOf(device: LightDevice, state: LightState?, saved: Map<String, LookSpec>): LightMode? {
        if (state?.on == null) return null
        if (state.on == false) return LightMode.OFF
        val kelvin = state.kelvin ?: 0
        return LightMode.LOOKS.firstOrNull { mode ->
            val spec = spec(device, mode, saved)
            when {
                spec.kelvin != null && device.canKelvin -> kelvin > 0 && abs(kelvin - spec.kelvin) <= 150
                kelvin > 0 -> false
                else -> (spec.rgb ?: spec.kelvin?.let(::kelvinToRgb))?.let { state.rgb != null && rgbDistance(it, state.rgb) <= 24 } ?: false
            }
        }
    }

    fun colorOf(state: LightState?): Int {
        val kelvin = state?.kelvin ?: 0
        val rgb = if (kelvin > 0) kelvinToRgb(kelvin) else state?.rgb ?: 0xFFE2B0
        return 0xFF000000.toInt() or (if (rgb == 0) 0xFFE2B0 else rgb)
    }

    fun roomStatus(name: String, lights: List<LightDevice>, states: Map<String, LightState>, saved: Map<String, LookSpec>): RoomStatus {
        // A light Govee reports as unreachable says nothing about the room, unless every light is.
        val reachable = lights.filter { states[it.id]?.online != false }.ifEmpty { lights }
        val modes = reachable.map { modeOf(it, states[it.id], saved) }
        val known = reachable.filter { states[it.id]?.on != null }
        val firstOn = reachable.firstOrNull { states[it.id]?.on == true }
        val common = modes.distinct().singleOrNull()
        val level = firstOn?.let { states[it.id]?.brightness }?.coerceIn(1, 100)
        return when {
            lights.all { states[it.id]?.online == false } -> RoomStatus(name, LightMode.OFF, "Offline", LightMode.OFF.color, lights.size)
            known.isEmpty() -> RoomStatus(name, null, "Not known yet", LightMode.OFF.color, lights.size)
            common != null -> RoomStatus(name, common, common.label, common.color, lights.size, level)
            firstOn == null -> RoomStatus(name, null, "Not known yet", LightMode.OFF.color, lights.size)
            // All on in the same colour, just not one of the three looks.
            reachable.all { states[it.id]?.on == true } && reachable.map { colorOf(states[it.id]) }.distinct().size == 1 ->
                RoomStatus(name, null, "On", colorOf(states[firstOn.id]), lights.size, level)
            else -> RoomStatus(name, null, "Mixed", modeOf(firstOn, states[firstOn.id], saved)?.color ?: colorOf(states[firstOn.id]), lights.size, level)
        }
    }

    private fun rgbDistance(a: Int, b: Int): Int =
        maxOf(abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)), abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)), abs((a and 0xFF) - (b and 0xFF)))

    /** Tanner Helland's approximation, good enough to tint a glow. */
    fun kelvinToRgb(kelvin: Int): Int {
        val t = kelvin.coerceIn(1000, 12000) / 100.0
        val r = if (t <= 66) 255.0 else 329.698727446 * Math.pow(t - 60, -0.1332047592)
        val g = if (t <= 66) 99.4708025861 * Math.log(t) - 161.1195681661 else 288.1221695283 * Math.pow(t - 60, -0.0755148492)
        val b = if (t >= 66) 255.0 else if (t <= 19) 0.0 else 138.5177312231 * Math.log(t - 10) - 305.0447927307
        fun c(v: Double) = v.coerceIn(0.0, 255.0).toInt()
        return (c(r) shl 16) or (c(g) shl 8) or c(b)
    }
}
