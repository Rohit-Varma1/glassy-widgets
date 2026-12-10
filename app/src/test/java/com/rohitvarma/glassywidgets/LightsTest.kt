package com.rohitvarma.glassywidgets

import com.rohitvarma.glassywidgets.lights.GoveeApi
import com.rohitvarma.glassywidgets.lights.GoveeException
import com.rohitvarma.glassywidgets.lights.GoveeGateway
import com.rohitvarma.glassywidgets.lights.LightCommand
import com.rohitvarma.glassywidgets.lights.LightDevice
import com.rohitvarma.glassywidgets.lights.LightMode
import com.rohitvarma.glassywidgets.lights.LightState
import com.rohitvarma.glassywidgets.lights.LightsEngine
import com.rohitvarma.glassywidgets.lights.LightsModel
import com.rohitvarma.glassywidgets.lights.LightsRepo
import com.rohitvarma.glassywidgets.lights.LookSpec
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Collections

private class MemoryRepo : LightsRepo {
    override var key: String? = "k"
    override var devices: List<LightDevice> = emptyList()
    override var roomOf: Map<String, String> = emptyMap()
    override var specs: Map<String, LookSpec> = emptyMap()
    override var states: Map<String, LightState> = emptyMap()
    override var message: String? = null
    override var lastLook: Map<String, LightMode> = emptyMap()
}

/** Bulbs that behave like Govee H6008s, with switches for the ways Govee can fail. */
private class FakeGovee(names: List<String>) : GoveeGateway {
    val bulbs = names.mapIndexed { i, n -> LightDevice("H6008", "id$i", n, canRgb = true, canKelvin = true, canBrightness = true) }
    val real = bulbs.associate { it.id to LightState(online = true, on = false, rgb = 0xFF0000, kelvin = 0, brightness = 40) }.toMutableMap()
    val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var failAll: GoveeException? = null
    val failIds = mutableSetOf<String>()

    override fun devices(key: String): List<LightDevice> {
        failAll?.let { throw it }
        return bulbs
    }

    override fun state(key: String, device: LightDevice): LightState {
        failAll?.let { throw it }
        if (device.id in failIds) throw GoveeException(GoveeException.Kind.OTHER, "Govee answered 500")
        return synchronized(real) { real.getValue(device.id) }
    }

    override fun control(key: String, device: LightDevice, command: LightCommand) {
        failAll?.let { throw it }
        if (device.id in failIds) throw GoveeException(GoveeException.Kind.OTHER, "Govee answered 500")
        calls += "${device.name}:${command.instance}=${command.value}"
        synchronized(real) {
            val s = real.getValue(device.id)
            real[device.id] = when (command.instance) {
                "powerSwitch" -> s.copy(on = command.value == 1)
                "colorRgb" -> s.copy(rgb = command.value, kelvin = 0)
                "colorTemperatureK" -> s.copy(kelvin = command.value, rgb = 0)
                else -> s.copy(brightness = command.value)
            }
        }
    }
}

class LightsTest {
    private val sampleNames = listOf(
        "Bedroom lamp A", "bedroom lamp B", "kitchen pendant A", "kitchen pendant B",
        "Guest lamp A", "Guest lamp B", "Living room A", "Living Room B",
    )

    private fun home(): Triple<MemoryRepo, FakeGovee, LightsEngine> {
        val repo = MemoryRepo()
        val govee = FakeGovee(sampleNames)
        val engine = LightsEngine(repo, govee)
        engine.refresh()
        return Triple(repo, govee, engine)
    }

    private fun LightsEngine.tap(room: String?, mode: LightMode) = begin(room, mode)!!.also(::send)

    private fun LightsEngine.mode(room: String) = statuses().first { it.name == room }.mode

    @Test
    fun bulbsLandInTheirRoomsInOrder() {
        val (_, _, engine) = home()
        assertEquals(listOf("Living room", "Master", "Guest", "Kitchen"), engine.rooms().map { it.first })
        assertEquals(listOf("Bedroom lamp A", "bedroom lamp B"), engine.rooms()[1].second.map { it.name })
        assertTrue(engine.rooms().all { it.second.size == 2 })
        assertEquals("Guest", LightsModel.guessRoom("Guest bedroom lamp"))
        assertEquals("Other", LightsModel.guessRoom("Floor lamp"))
    }

    @Test
    fun groupsAndSensorsAreNotLights() {
        val group = JSONObject("""{"sku":"SameModeGroup","device":1234567,"deviceName":"Guest group","capabilities":[{"type":"devices.capabilities.on_off","instance":"powerSwitch"}]}""")
        assertNull(GoveeApi.parseDevice(group))
        val bulb = JSONObject(
            """{"sku":"H6008","device":"AA","deviceName":"Guest lamp A","type":"devices.types.light","capabilities":[
            {"type":"devices.capabilities.on_off","instance":"powerSwitch"},
            {"type":"devices.capabilities.range","instance":"brightness"},
            {"type":"devices.capabilities.color_setting","instance":"colorRgb"},
            {"type":"devices.capabilities.color_setting","instance":"colorTemperatureK","parameters":{"range":{"min":2700,"max":6500}}}]}""",
        )
        assertEquals(LightDevice("H6008", "AA", "Guest lamp A", true, true, true, 2700, 6500), GoveeApi.parseDevice(bulb))
    }

    @Test
    fun aLookSwitchesEveryLightOfThatRoomOnAndOnlyThatRoom() {
        val (_, govee, engine) = home()
        engine.tap("Master", LightMode.RED)
        assertEquals(
            setOf("Bedroom lamp A:powerSwitch=1", "Bedroom lamp A:colorRgb=16711680", "bedroom lamp B:powerSwitch=1", "bedroom lamp B:colorRgb=16711680"),
            govee.calls.toSet(),
        )
        // Power goes before the colour for each bulb.
        assertTrue(govee.calls.indexOf("Bedroom lamp A:powerSwitch=1") < govee.calls.indexOf("Bedroom lamp A:colorRgb=16711680"))
        assertEquals(LightMode.RED, engine.mode("Master"))
        assertEquals(LightMode.OFF, engine.mode("Guest"))
        engine.refresh()
        assertEquals("what Govee reports is read as the same look", LightMode.RED, engine.mode("Master"))
    }

    @Test
    fun regularUsesColourTemperatureAndIsRecognisedAfterARefresh() {
        val (_, govee, engine) = home()
        engine.tap("Kitchen", LightMode.REGULAR)
        assertTrue("kitchen pendant A:colorTemperatureK=4000" in govee.calls)
        engine.refresh()
        assertEquals(LightMode.REGULAR, engine.mode("Kitchen"))
        engine.tap("Kitchen", LightMode.YELLOW)
        engine.refresh()
        assertEquals(LightMode.YELLOW, engine.mode("Kitchen"))
    }

    @Test
    fun offAndAllOff() {
        val (_, govee, engine) = home()
        engine.tap("Master", LightMode.RED)
        engine.tap("Kitchen", LightMode.YELLOW)
        govee.calls.clear()
        engine.tap("Master", LightMode.OFF)
        assertEquals(setOf("Bedroom lamp A:powerSwitch=0", "bedroom lamp B:powerSwitch=0"), govee.calls.toSet())
        assertEquals(LightMode.YELLOW, engine.mode("Kitchen"))
        engine.tap(null, LightMode.OFF)
        assertTrue(engine.statuses().all { it.mode == LightMode.OFF })
        assertTrue(govee.real.values.none { it.on == true })
    }

    @Test
    fun theWidgetShowsTheTapBeforeGoveeAnswers() {
        val (_, govee, engine) = home()
        val change = engine.begin("Guest", LightMode.YELLOW)!!
        assertTrue(govee.calls.isEmpty())
        assertEquals(LightMode.YELLOW, engine.mode("Guest"))
        engine.send(change)
        assertEquals(LightMode.YELLOW, engine.mode("Guest"))
    }

    @Test
    fun withNoConnectionTheRoomGoesBackAndSaysSo() {
        val (repo, govee, engine) = home()
        engine.tap("Guest", LightMode.RED)
        govee.failAll = GoveeException(GoveeException.Kind.NO_CONNECTION, "Couldn't reach Govee")
        engine.tap("Guest", LightMode.OFF)
        assertEquals(LightMode.RED, engine.mode("Guest"))
        assertEquals("Couldn't reach Govee", repo.message)
        govee.failAll = null
        engine.tap("Guest", LightMode.OFF)
        assertNull("the message clears once something works", repo.message)
        assertEquals(LightMode.OFF, engine.mode("Guest"))
    }

    @Test
    fun oneFailingLightIsNamedAndTheOtherStillChanges() {
        val (repo, govee, engine) = home()
        govee.failIds += "id5" // Guest lamp B
        engine.tap("Guest", LightMode.RED)
        assertEquals("Guest: 1 of 2 lights didn't answer", repo.message)
        assertEquals(true, repo.states.getValue("id4").on)
        assertEquals(false, repo.states.getValue("id5").on)
        assertEquals("Mixed", engine.statuses().first { it.name == "Guest" }.label)
    }

    @Test
    fun refusedKeyAndTooManyRequestsAreSaidPlainly() {
        val (repo, govee, engine) = home()
        govee.failAll = GoveeException(GoveeException.Kind.KEY_REFUSED, "Govee refused the key")
        engine.tap("Guest", LightMode.RED)
        assertEquals("Govee refused the key", repo.message)
        engine.refresh(reloadDevices = true)
        assertEquals("Govee refused the key", repo.message)
        assertEquals("the saved lights stay listed", 8, repo.devices.size)
        govee.failAll = GoveeException(GoveeException.Kind.TOO_MANY, "Govee says too many requests; try again in a minute")
        val before = govee.calls.size
        engine.tap("Guest", LightMode.RED)
        assertEquals("Govee says too many requests; try again in a minute", repo.message)
        assertEquals("nothing is retried", before, govee.calls.size)
    }

    @Test
    fun aLaterTapIsNotUndoneByAnEarlierFailure() {
        val (_, govee, engine) = home()
        val red = engine.begin("Guest", LightMode.RED)!!
        val off = engine.begin("Guest", LightMode.OFF)!!
        govee.failAll = GoveeException(GoveeException.Kind.NO_CONNECTION, "x")
        engine.send(red)
        govee.failAll = null
        engine.send(off)
        assertEquals(LightMode.OFF, engine.mode("Guest"))
        assertTrue(govee.real.getValue("id4").on == false)
    }

    @Test
    fun aTileTappedOffComesBackInTheLookItHad() {
        val (_, _, engine) = home()
        engine.tap("Kitchen", LightMode.YELLOW)
        engine.send(engine.beginToggle("Kitchen")!!)
        assertEquals(LightMode.OFF, engine.mode("Kitchen"))
        engine.send(engine.beginToggle("Kitchen")!!)
        assertEquals(LightMode.YELLOW, engine.mode("Kitchen"))
        // A room never touched from the widget comes on as Regular.
        engine.send(engine.beginToggle("Guest")!!)
        assertEquals(LightMode.REGULAR, engine.mode("Guest"))
    }

    @Test
    fun aSavedLookReplaysEachRoomsOwnBrightness() {
        val (repo, govee, engine) = home()
        // Example reading: bedroom red at 35%, kitchen red at 65%.
        for (id in listOf("id0", "id1")) govee.real[id] = LightState(true, true, 0xFF0000, 0, 35)
        for (id in listOf("id2", "id3")) govee.real[id] = LightState(true, true, 0xFF0000, 0, 65)
        engine.refresh()
        assertEquals(listOf("Master", "Kitchen"), engine.capture(LightMode.RED))
        assertEquals(LookSpec(rgb = 0xFF0000, brightness = 35), repo.specs[LightsModel.specKey("id0", LightMode.RED)])
        engine.tap("Master", LightMode.REGULAR)
        engine.tap("Kitchen", LightMode.OFF)
        govee.calls.clear()
        engine.tap("Master", LightMode.RED)
        engine.tap("Kitchen", LightMode.RED)
        assertTrue("Bedroom lamp A:brightness=35" in govee.calls)
        assertTrue("kitchen pendant B:brightness=65" in govee.calls)
        // Rooms that were off when saving keep the default red and their own brightness.
        govee.calls.clear()
        engine.tap("Guest", LightMode.RED)
        assertTrue(govee.calls.none { it.contains("brightness") })
    }

    @Test
    fun aSavedWarmWhiteIsSavedAsColourTemperature() {
        val (repo, govee, engine) = home()
        for (id in listOf("id6", "id7")) govee.real[id] = LightState(true, true, 0, 2700, 100)
        engine.refresh()
        assertEquals("On", engine.statuses().first { it.name == "Living room" }.label)
        engine.capture(LightMode.YELLOW)
        assertEquals(LookSpec(kelvin = 2700, brightness = 100), repo.specs[LightsModel.specKey("id6", LightMode.YELLOW)])
        assertEquals(LightMode.YELLOW, engine.mode("Living room"))
    }

    @Test
    fun changesMadeElsewhereShowAfterARefresh() {
        val (_, govee, engine) = home()
        govee.real["id6"] = LightState(true, true, 0x0000FF, 0, 80)
        govee.real["id7"] = LightState(true, true, 0x0000FF, 0, 80)
        govee.real["id4"] = LightState(true, true, 0xFF0000, 0, 40)
        engine.refresh()
        val living = engine.statuses().first { it.name == "Living room" }
        assertEquals("On", living.label)
        assertEquals(0xFF0000FF.toInt(), living.color)
        assertEquals("Mixed", engine.statuses().first { it.name == "Guest" }.label)
        // An unplugged bulb doesn't decide the room.
        govee.real["id5"] = LightState(online = false, on = false, rgb = 0, kelvin = 0, brightness = 40)
        engine.refresh()
        assertEquals(LightMode.RED, engine.mode("Guest"))
    }

    @Test
    fun movingAndHidingLights() {
        val (repo, _, engine) = home()
        repo.roomOf = mapOf("id2" to "Dining", "id3" to LightsModel.HIDDEN)
        assertEquals(listOf("Living room", "Master", "Guest", "Dining"), engine.rooms().map { it.first })
        engine.refresh(reloadDevices = true)
        assertEquals("the choice survives a reload", listOf("Living room", "Master", "Guest", "Dining"), engine.rooms().map { it.first })
    }

    private fun LightsEngine.level(room: String) = statuses().first { it.name == room }.brightness

    @Test
    fun aLevelChangeSendsOnlyBrightnessToTheLitLightsOfThatRoom() {
        val (_, govee, engine) = home()
        engine.tap("Master", LightMode.RED)
        engine.tap("Kitchen", LightMode.RED)
        govee.calls.clear()
        engine.beginBrightness("Master", 30)!!.also(engine::send)
        assertEquals(setOf("Bedroom lamp A:brightness=30", "bedroom lamp B:brightness=30"), govee.calls.toSet())
        assertEquals(30, engine.level("Master"))
        assertEquals(40, engine.level("Kitchen"))
        assertEquals("still red", LightMode.RED, engine.mode("Master"))
        engine.refresh()
        assertEquals(30, engine.level("Master"))
    }

    @Test
    fun tapAgainWalksDownAndBackToFull() {
        val (_, _, engine) = home()
        engine.tap("Guest", LightMode.YELLOW) // bulbs start at 40%
        val seen = (1..5).map {
            engine.beginStep("Guest")!!.also(engine::send)
            engine.level("Guest")
        }
        assertEquals("from 40: the next step below, then round", listOf(30, 10, 100, 60, 30), seen)
    }

    @Test
    fun theLevelIsRememberedPerRoomAndPerLook() {
        val (_, govee, engine) = home()
        engine.tap("Master", LightMode.RED)
        engine.tap("Kitchen", LightMode.RED)
        engine.beginBrightness("Master", 30)!!.also(engine::send)
        engine.tap("Master", LightMode.REGULAR)
        engine.beginBrightness("Master", 100)!!.also(engine::send)
        govee.calls.clear()
        engine.tap("Master", LightMode.RED)
        assertTrue("red comes back at 30: ${govee.calls}", "Bedroom lamp A:brightness=30" in govee.calls)
        assertEquals(30, engine.level("Master"))
        engine.tap("Master", LightMode.REGULAR)
        assertEquals(100, engine.level("Master"))
        govee.calls.clear()
        engine.tap("Kitchen", LightMode.OFF)
        engine.tap("Kitchen", LightMode.RED)
        assertTrue("the kitchen's red keeps its own level", govee.calls.none { it.contains("brightness") })
    }

    @Test
    fun aLevelOnADarkRoomSwitchesItOnInItsLastLook() {
        val (_, govee, engine) = home()
        engine.beginBrightness("Guest", 50)!!.also(engine::send)
        assertEquals(LightMode.REGULAR, engine.mode("Guest"))
        assertEquals(50, engine.level("Guest"))
        assertTrue("Guest lamp A:brightness=50" in govee.calls)
        engine.tap("Guest", LightMode.YELLOW)
        engine.tap("Guest", LightMode.OFF)
        assertNull("an off room shows no level", engine.level("Guest"))
        engine.beginBrightness("Guest", 75)!!.also(engine::send)
        assertEquals(LightMode.YELLOW, engine.mode("Guest"))
        assertEquals(75, engine.level("Guest"))
    }

    @Test
    fun aFailedLevelGoesBackAndSaysSo() {
        val (repo, govee, engine) = home()
        engine.tap("Guest", LightMode.RED)
        govee.failAll = GoveeException(GoveeException.Kind.NO_CONNECTION, "Couldn't reach Govee")
        engine.beginBrightness("Guest", 10)!!.also(engine::send)
        assertEquals(40, engine.level("Guest"))
        assertEquals("Couldn't reach Govee", repo.message)
        // Changed in the Govee app meanwhile: shown after a refresh.
        govee.failAll = null
        govee.real["id4"] = govee.real.getValue("id4").copy(brightness = 85)
        govee.real["id5"] = govee.real.getValue("id5").copy(brightness = 85)
        engine.refresh()
        assertEquals(85, engine.level("Guest"))
    }

    @Test
    fun noKeyDoesNothing() {
        val repo = MemoryRepo().apply { key = null }
        val govee = FakeGovee(sampleNames)
        val engine = LightsEngine(repo, govee)
        engine.refresh()
        assertTrue(repo.devices.isEmpty())
        assertNull(engine.begin("Guest", LightMode.RED))
    }

    /** The real client against a local stand-in speaking Govee's documented JSON. */
    @Test
    fun theClientSpeaksGoveesProtocol() {
        val seen = Collections.synchronizedList(mutableListOf<String>())
        var status = 200
        var body = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            seen += "${exchange.requestMethod} ${exchange.requestURI.path} key=${exchange.requestHeaders.getFirst("Govee-API-Key")} ${exchange.requestBody.readBytes().decodeToString()}"
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val api = GoveeApi("http://127.0.0.1:${server.address.port}")
            body = """{"code":200,"message":"success","data":[
                {"sku":"H6008","device":"AB:CD","deviceName":"Bedroom lamp A","type":"devices.types.light","capabilities":[
                 {"type":"devices.capabilities.on_off","instance":"powerSwitch"},{"type":"devices.capabilities.range","instance":"brightness"},
                 {"type":"devices.capabilities.color_setting","instance":"colorRgb"},
                 {"type":"devices.capabilities.color_setting","instance":"colorTemperatureK","parameters":{"range":{"min":2000,"max":9000}}}]},
                {"sku":"SameModeGroup","device":1234567,"deviceName":"Guest group","capabilities":[{"type":"devices.capabilities.on_off","instance":"powerSwitch"}]}]}"""
            val bulb = api.devices("secret").single()
            assertEquals("Bedroom lamp A", bulb.name)
            assertTrue(seen.last().startsWith("GET /router/api/v1/user/devices key=secret"))

            body = """{"requestId":"x","msg":"success","code":200,"payload":{"sku":"H6008","device":"AB:CD","capabilities":[
                {"type":"devices.capabilities.online","instance":"online","state":{"value":true}},
                {"type":"devices.capabilities.on_off","instance":"powerSwitch","state":{"value":1}},
                {"type":"devices.capabilities.range","instance":"brightness","state":{"value":20}},
                {"type":"devices.capabilities.color_setting","instance":"colorRgb","state":{"value":16711680}},
                {"type":"devices.capabilities.color_setting","instance":"colorTemperatureK","state":{"value":0}}]}}"""
            assertEquals(LightState(true, true, 0xFF0000, 0, 20), api.state("secret", bulb))

            body = """{"requestId":"x","msg":"success","code":200}"""
            api.control("secret", bulb, LightCommand.rgb(0xFF0000))
            val sent = JSONObject(seen.last().substringAfter("key=secret "))
            assertTrue(seen.last().startsWith("POST /router/api/v1/device/control"))
            assertEquals("H6008", sent.getJSONObject("payload").getString("sku"))
            assertEquals("AB:CD", sent.getJSONObject("payload").getString("device"))
            val capability = sent.getJSONObject("payload").getJSONObject("capability")
            assertEquals("devices.capabilities.color_setting", capability.getString("type"))
            assertEquals("colorRgb", capability.getString("instance"))
            assertEquals(16711680, capability.getInt("value"))

            fun kindOf(block: () -> Unit) = try {
                block()
                fail("expected a failure")
                null
            } catch (e: GoveeException) {
                e.kind
            }
            status = 401
            body = """{"code":401,"message":"Unauthorized"}"""
            assertEquals(GoveeException.Kind.KEY_REFUSED, kindOf { api.devices("bad") })
            status = 429
            assertEquals(GoveeException.Kind.TOO_MANY, kindOf { api.control("secret", bulb, LightCommand.power(true)) })
            status = 200
            body = """{"code":400,"msg":"Parameter value out of range"}"""
            assertEquals(GoveeException.Kind.OTHER, kindOf { api.control("secret", bulb, LightCommand.power(true)) })
        } finally {
            server.stop(0)
        }
        assertEquals(GoveeException.Kind.NO_CONNECTION, try {
            GoveeApi("http://127.0.0.1:1").devices("secret")
            null
        } catch (e: GoveeException) {
            e.kind
        })
    }
}
