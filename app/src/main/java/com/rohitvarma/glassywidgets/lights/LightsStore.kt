package com.rohitvarma.glassywidgets.lights

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The lights widget's memory, in the app's private storage. The Govee key never leaves it except to Govee. */
internal class LightsStore(context: Context) : LightsRepo {
    private val prefs = context.applicationContext.getSharedPreferences("lights", Context.MODE_PRIVATE)

    override var key: String?
        get() = prefs.getString("key", null)
        set(value) = prefs.edit().apply { if (value.isNullOrBlank()) remove("key") else putString("key", value.trim()) }.apply()

    override var devices: List<LightDevice>
        get() = array("devices").map {
            LightDevice(
                it.getString("sku"), it.getString("id"), it.getString("name"),
                it.getBoolean("rgb"), it.getBoolean("kelvin"), it.getBoolean("brightness"), it.getInt("min"), it.getInt("max"),
            )
        }
        set(value) = put("devices", JSONArray(value.map {
            JSONObject().put("sku", it.sku).put("id", it.id).put("name", it.name).put("rgb", it.canRgb)
                .put("kelvin", it.canKelvin).put("brightness", it.canBrightness).put("min", it.kelvinMin).put("max", it.kelvinMax)
        }))

    override var roomOf: Map<String, String>
        get() = obj("rooms").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }
        set(value) = put("rooms", JSONObject(value))

    override var specs: Map<String, LookSpec>
        get() = obj("specs").let { o ->
            o.keys().asSequence().associateWith { k ->
                val s = o.getJSONObject(k)
                LookSpec(s.intOrNull("rgb"), s.intOrNull("kelvin"), s.intOrNull("brightness"))
            }
        }
        set(value) = put("specs", JSONObject().apply {
            value.forEach { (k, s) -> put(k, JSONObject().putOpt("rgb", s.rgb).putOpt("kelvin", s.kelvin).putOpt("brightness", s.brightness)) }
        })

    override var states: Map<String, LightState>
        get() = obj("states").let { o ->
            o.keys().asSequence().associateWith { k ->
                val s = o.getJSONObject(k)
                LightState(
                    if (s.has("online")) s.getBoolean("online") else null,
                    if (s.has("on")) s.getBoolean("on") else null,
                    s.intOrNull("rgb"), s.intOrNull("kelvin"), s.intOrNull("brightness"),
                )
            }
        }
        set(value) = put("states", JSONObject().apply {
            value.forEach { (k, s) ->
                put(k, JSONObject().putOpt("online", s.online).putOpt("on", s.on).putOpt("rgb", s.rgb).putOpt("kelvin", s.kelvin).putOpt("brightness", s.brightness))
            }
        })

    override var message: String?
        get() = prefs.getString("message", null)
        set(value) = prefs.edit().apply { if (value == null) remove("message") else putString("message", value) }.apply()

    override var lastLook: Map<String, LightMode>
        get() = obj("lastLook").let { o ->
            o.keys().asSequence().mapNotNull { k -> LightMode.entries.firstOrNull { it.name == o.getString(k) }?.let { k to it } }.toMap()
        }
        set(value) = put("lastLook", JSONObject(value.mapValues { it.value.name }))

    /** The room picked in a Night house widget; null picks the first room. */
    fun selectedRoom(widgetId: Int): String? = prefs.getString("selected.$widgetId", null)

    fun selectRoom(widgetId: Int, room: String) = prefs.edit().putString("selected.$widgetId", room).apply()

    /** Room page: the room whose dimmer this widget has open; null shows all rooms. */
    fun pageRoom(widgetId: Int): String? = prefs.getString("page.$widgetId", null)

    fun openPage(widgetId: Int, room: String?) = prefs.edit().apply { if (room == null) remove("page.$widgetId") else putString("page.$widgetId", room) }.apply()

    fun forget(widgetIds: IntArray) = prefs.edit().apply { widgetIds.forEach { remove("selected.$it").remove("page.$it") } }.apply()

    // commit, not apply: a tap's change must be on record before the next tap reads it.
    private fun put(name: String, value: Any) {
        prefs.edit().putString(name, value.toString()).commit()
    }

    private fun obj(name: String) = runCatching { JSONObject(prefs.getString(name, null) ?: "{}") }.getOrDefault(JSONObject())

    private fun array(name: String): List<JSONObject> = runCatching {
        val a = JSONArray(prefs.getString(name, null) ?: "[]")
        (0 until a.length()).map(a::getJSONObject)
    }.getOrDefault(emptyList())

    private fun JSONObject.intOrNull(name: String): Int? = if (has(name)) getInt(name) else null
}
