package com.rohitvarma.glassywidgets.lights

import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Everything the lights widget remembers; SharedPreferences on the phone, a plain object in tests. */
internal interface LightsRepo {
    var key: String?
    var devices: List<LightDevice>
    /** A light's room when it was chosen by hand; [LightsModel.HIDDEN] hides the light. */
    var roomOf: Map<String, String>
    /** Saved looks, keyed by [LightsModel.specKey]. */
    var specs: Map<String, LookSpec>
    var states: Map<String, LightState>
    /** A problem to show on the widget until the next thing works. */
    var message: String?
    /** The look each room last had, for switching a tile back on. */
    var lastLook: Map<String, LightMode>
}

/** A change shown on the widget before Govee has confirmed it; [send] it off the main thread. */
internal class PendingChange(
    val label: String,
    val lights: List<LightDevice>,
    val before: Map<String, LightState?>,
    val shown: Map<String, LightState>,
    /** What to send to each light, in order. */
    val commands: Map<String, List<LightCommand>>,
)

/**
 * Turns taps into Govee calls. A tap shows at once ([begin]) and is sent afterwards ([send]); when
 * a light can't be changed it goes back to what it showed, unless a later tap already changed it.
 */
internal class LightsEngine(private val repo: LightsRepo, private val gateway: GoveeGateway, private val onChanged: () -> Unit = {}) {
    fun rooms() = LightsModel.rooms(repo.devices, repo.roomOf)

    fun statuses(): List<RoomStatus> = rooms().map { (name, lights) -> LightsModel.roomStatus(name, lights, repo.states, repo.specs) }

    /** [room] null means every shown room. */
    fun begin(room: String?, mode: LightMode): PendingChange? = synchronized(LOCK) {
        val rooms = rooms().filter { room == null || it.first == room }
        val lights = rooms.flatMap { it.second }
        if (lights.isEmpty()) return@synchronized null
        val states = repo.states
        val shown = lights.associate { it.id to LightsModel.stateAfter(it, mode, repo.specs, states[it.id]) }
        // What to bring back when a tile is tapped on again: the look each room is leaving.
        val leaving = rooms.mapNotNull { (name, roomLights) ->
            LightsModel.roomStatus(name, roomLights, states, repo.specs).mode?.takeIf { it != LightMode.OFF }?.let { name to it }
        }
        repo.lastLook = repo.lastLook + leaving + if (mode != LightMode.OFF) rooms.map { it.first to mode } else emptyList()
        repo.states = states + shown
        onChanged()
        val specs = repo.specs
        PendingChange(room ?: "All off", lights, lights.associate { it.id to states[it.id] }, shown, lights.associate { it.id to LightsModel.commands(it, mode, specs) })
    }

    /**
     * Sets a room's brightness. Lights that are on get only the new level, and the level is kept
     * as that look's brightness for those lights, so the look comes back as it was left. A room
     * that is off comes on at this level in the look it last had.
     */
    fun beginBrightness(room: String, level: Int): PendingChange? = synchronized(LOCK) {
        val lights = rooms().firstOrNull { it.first == room }?.second ?: return@synchronized null
        val percent = level.coerceIn(1, 100)
        val states = repo.states
        val saved = repo.specs.toMutableMap()
        fun remember(light: LightDevice, mode: LightMode) {
            val key = LightsModel.specKey(light.id, mode)
            saved[key] = (saved[key] ?: LightsModel.DEFAULT_SPECS.getValue(mode)).copy(brightness = percent)
        }
        val lit = lights.filter { states[it.id]?.on == true && it.canBrightness }
        if (lit.isEmpty()) {
            val mode = repo.lastLook[room] ?: LightMode.REGULAR
            lights.forEach { remember(it, mode) }
            repo.specs = saved
            return@synchronized begin(room, mode)
        }
        for (light in lit) LightsModel.modeOf(light, states[light.id], repo.specs)?.takeIf { it != LightMode.OFF }?.let { remember(light, it) }
        repo.specs = saved
        val shown = lit.associate { it.id to states.getValue(it.id).copy(brightness = percent) }
        repo.states = states + shown
        onChanged()
        PendingChange(room, lit, lit.associate { it.id to states[it.id] }, shown, lit.associate { it.id to listOf(LightCommand.brightness(percent)) })
    }

    /** "Tap again": the next step down, and from the lowest back to full. */
    fun beginStep(room: String): PendingChange? {
        val now = statuses().firstOrNull { it.name == room }?.brightness ?: 100
        return beginBrightness(room, STEPS.firstOrNull { it < now } ?: STEPS.first())
    }

    /** Off when the room is on in any way, otherwise back to the look it last had. */
    fun beginToggle(room: String): PendingChange? {
        val status = statuses().firstOrNull { it.name == room } ?: return null
        val anyOn = rooms().first { it.first == room }.second.any { repo.states[it.id]?.on == true }
        return begin(room, if (anyOn || (status.mode != null && status.mode != LightMode.OFF)) LightMode.OFF else repo.lastLook[room] ?: LightMode.REGULAR)
    }

    fun send(change: PendingChange) {
        val key = repo.key
        val failures = if (key.isNullOrBlank()) {
            change.lights.associate { it.id to GoveeException(GoveeException.Kind.KEY_REFUSED, "No Govee key saved") }
        } else {
            inParallel(change.lights) { light ->
                try {
                    change.commands[light.id].orEmpty().forEach { gateway.control(key, light, it) }
                    null
                } catch (e: GoveeException) {
                    e
                }
            }.filterValues { it != null }.mapValues { it.value!! }
        }
        if (failures.isNotEmpty()) synchronized(LOCK) {
            val states = repo.states.toMutableMap()
            for (id in failures.keys) {
                // Only undo what this tap showed; a later tap on the same light stands.
                if (states[id] == change.shown[id]) change.before[id]?.let { states[id] = it } ?: states.remove(id)
            }
            repo.states = states
        }
        repo.message = when {
            failures.isEmpty() -> null
            failures.size == change.lights.size -> when (failures.values.first().kind) {
                GoveeException.Kind.NO_CONNECTION -> "Couldn't reach Govee"
                else -> failures.values.first().message
            }
            else -> "${change.label}: ${failures.size} of ${change.lights.size} lights didn't answer"
        }
        onChanged()
    }

    /** Reads every light's state again, and the list of lights when [reloadDevices] or none is known. */
    fun refresh(reloadDevices: Boolean = false) {
        val key = repo.key
        if (key.isNullOrBlank()) return
        try {
            if (reloadDevices || repo.devices.isEmpty()) repo.devices = gateway.devices(key)
        } catch (e: GoveeException) {
            repo.message = if (e.kind == GoveeException.Kind.NO_CONNECTION) "Couldn't reach Govee" else e.message
            onChanged()
            return
        }
        val shown = rooms().flatMap { it.second }
        val before = repo.states
        val results = inParallel(shown) { light ->
            try {
                gateway.state(key, light)
            } catch (e: GoveeException) {
                e
            }
        }
        val fresh = results.filterValues { it is LightState }.mapValues { it.value as LightState }
        val error = results.values.filterIsInstance<GoveeException>().firstOrNull()
        // A light changed by a tap while its state was being read keeps what the tap showed.
        synchronized(LOCK) {
            val now = repo.states
            repo.states = now + fresh.filterKeys { now[it] == before[it] }
        }
        repo.message = when {
            error == null -> null
            fresh.isEmpty() && error.kind == GoveeException.Kind.NO_CONNECTION -> "Couldn't reach Govee"
            fresh.isEmpty() -> error.message
            else -> "${results.size - fresh.size} of ${results.size} lights didn't answer"
        }
        onChanged()
    }

    /**
     * Saves what each lit light shows now (colour and brightness, as last read from Govee) as its
     * [mode]. Returns the rooms it was saved for; rooms that are off keep what they had.
     */
    fun capture(mode: LightMode): List<String> {
        val states = repo.states
        val saved = repo.specs.toMutableMap()
        val rooms = mutableListOf<String>()
        for ((name, lights) in rooms()) {
            val lit = lights.filter { states[it.id]?.on == true }
            for (light in lit) {
                val state = states.getValue(light.id)
                val kelvin = state.kelvin?.takeIf { it > 0 }
                saved[LightsModel.specKey(light.id, mode)] = LookSpec(
                    rgb = if (kelvin == null) state.rgb else null,
                    kelvin = kelvin,
                    brightness = state.brightness,
                )
            }
            if (lit.isNotEmpty()) rooms += name
        }
        repo.specs = saved
        onChanged()
        return rooms
    }

    companion object {
        /** The levels "Tap again" walks through. */
        val STEPS = listOf(100, 60, 30, 10)

        /** Taps arrive on the main thread while answers arrive on a worker; both rewrite the saved states. */
        private val LOCK = Any()
    }

    private fun <T> inParallel(lights: List<LightDevice>, work: (LightDevice) -> T): Map<String, T> {
        if (lights.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(lights.size.coerceAtMost(8))
        try {
            return lights.map { light -> light.id to pool.submit(Callable { work(light) }) }.associate { it.first to it.second.get() }
        } finally {
            pool.shutdown()
        }
    }
}
