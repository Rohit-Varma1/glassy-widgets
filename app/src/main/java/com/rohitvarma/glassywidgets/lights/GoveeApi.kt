package com.rohitvarma.glassywidgets.lights

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal class GoveeException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { KEY_REFUSED, TOO_MANY, NO_CONNECTION, OTHER }
}

/** What the widget needs from Govee; faked in tests. Blocking: call off the main thread. */
internal interface GoveeGateway {
    fun devices(key: String): List<LightDevice>
    fun state(key: String, device: LightDevice): LightState
    fun control(key: String, device: LightDevice, command: LightCommand)
}

/** Govee's public developer service, reached with the personal key Govee emails on request. */
internal class GoveeApi(private val baseUrl: String = "https://openapi.api.govee.com") : GoveeGateway {
    override fun devices(key: String): List<LightDevice> {
        val root = call("GET", key, "/router/api/v1/user/devices", null)
        val data = root.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { parseDevice(data.getJSONObject(it)) }
    }

    override fun state(key: String, device: LightDevice): LightState {
        val root = call("POST", key, "/router/api/v1/device/state", payload(device))
        val caps = root.optJSONObject("payload")?.optJSONArray("capabilities") ?: return LightState()
        var state = LightState()
        for (i in 0 until caps.length()) {
            val cap = caps.getJSONObject(i)
            val value = cap.optJSONObject("state")?.opt("value")
            state = when (cap.optString("instance")) {
                "online" -> state.copy(online = value as? Boolean)
                "powerSwitch" -> state.copy(on = (value as? Number)?.let { it.toInt() == 1 })
                "brightness" -> state.copy(brightness = (value as? Number)?.toInt())
                "colorRgb" -> state.copy(rgb = (value as? Number)?.toInt())
                "colorTemperatureK" -> state.copy(kelvin = (value as? Number)?.toInt())
                else -> state
            }
        }
        return state
    }

    override fun control(key: String, device: LightDevice, command: LightCommand) {
        val payload = payload(device).put(
            "capability",
            JSONObject().put("type", command.type).put("instance", command.instance).put("value", command.value),
        )
        call("POST", key, "/router/api/v1/device/control", payload)
    }

    private fun payload(device: LightDevice) = JSONObject().put("sku", device.sku).put("device", device.id)

    private fun call(method: String, key: String, path: String, payload: JSONObject?): JSONObject {
        val connection = try {
            (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 4_000
                readTimeout = 6_000
                setRequestProperty("Govee-API-Key", key)
                setRequestProperty("Content-Type", "application/json")
                if (payload != null) {
                    doOutput = true
                    val body = JSONObject().put("requestId", UUID.randomUUID().toString()).put("payload", payload)
                    outputStream.use { it.write(body.toString().toByteArray()) }
                }
            }
        } catch (e: IOException) {
            throw GoveeException(GoveeException.Kind.NO_CONNECTION, "Couldn't reach Govee")
        }
        try {
            val status = try {
                connection.responseCode
            } catch (e: IOException) {
                throw GoveeException(GoveeException.Kind.NO_CONNECTION, "Couldn't reach Govee")
            }
            val text = runCatching { (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.readText() }
                .getOrNull().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            // Govee also reports failures as HTTP 200 with its own code in the body.
            val code = json?.optInt("code", status)?.takeIf { status in 200..299 } ?: status
            val detail = json?.let { it.optString("msg").ifBlank { it.optString("message") } }.orEmpty()
            when {
                code == 401 || code == 403 -> throw GoveeException(GoveeException.Kind.KEY_REFUSED, "Govee refused the key")
                code == 429 -> throw GoveeException(GoveeException.Kind.TOO_MANY, "Govee says too many requests; try again in a minute")
                code !in 200..299 -> throw GoveeException(GoveeException.Kind.OTHER, "Govee answered $code${if (detail.isBlank()) "" else ": $detail"}")
            }
            return json ?: throw GoveeException(GoveeException.Kind.OTHER, "Govee sent an answer that couldn't be read")
        } finally {
            connection.disconnect()
        }
    }

    internal companion object {
        /** Lights only: Govee also lists its app groups ("SameModeGroup"), sensors and appliances. */
        fun parseDevice(json: JSONObject): LightDevice? {
            if (json.optString("type") != "devices.types.light") return null
            val caps = json.optJSONArray("capabilities") ?: return null
            var power = false
            var rgb = false
            var kelvin = false
            var brightness = false
            var min = 2000
            var max = 9000
            for (i in 0 until caps.length()) {
                val cap = caps.getJSONObject(i)
                when (cap.optString("instance")) {
                    "powerSwitch" -> power = true
                    "colorRgb" -> rgb = true
                    "brightness" -> brightness = true
                    "colorTemperatureK" -> {
                        kelvin = true
                        cap.optJSONObject("parameters")?.optJSONObject("range")?.let {
                            min = it.optInt("min", min)
                            max = it.optInt("max", max)
                        }
                    }
                }
            }
            if (!power) return null
            val id = json.optString("device")
            return LightDevice(json.optString("sku"), id, json.optString("deviceName").ifBlank { id }, rgb, kelvin, brightness, min, max)
        }
    }
}
