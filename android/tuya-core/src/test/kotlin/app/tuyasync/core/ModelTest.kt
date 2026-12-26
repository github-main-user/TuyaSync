package app.tuyasync.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModelTest {
    @Test
    fun `restart keeps cached brightness until the lamp reports a new level`() {
        val saved = LightState(true, WorkMode.COLOUR, 280, 320, Hsv(240, 870, 160))
        val cached = Json.decodeFromString<LightState>(Json.encodeToString(saved))
        assertEquals(saved, LightState.from(emptyMap(), cached))
        val off = LightState.from(mapOf(Dp.SWITCH to JsonPrimitive(false)), cached)
        assertEquals(saved.copy(on = false), off)
        val fresh = LightState.from(mapOf(Dp.WORK_MODE to JsonPrimitive("white"), Dp.BRIGHTNESS to JsonPrimitive(410)), off)
        assertEquals(off.copy(mode = WorkMode.WHITE, brightness = 410), fresh)
    }

    @Test
    fun `saved colours keep white independently of RGB brightness`() {
        val green = Hsv(120, 1000, 640)
        val mixed = ColourPreset(green, 30)
        val plain = ColourPreset(green, 0)
        assertEquals(plain, ColourPreset.decode(green.encode()))
        assertEquals(mixed, ColourPreset.decode(mixed.encode()))
        assertEquals(green.copy(value = 250), mixed.colourAt(250))
        assertEquals(mixed, ColourPreset(green.copy(value = 250), 30))
        assertEquals(listOf(plain), listOf(plain, mixed) - mixed)
        assertEquals(null, ColourPreset.decode("${green.encode()}:1001"))
    }

    @Test
    fun `returning to a pure colour clears both white fields at the same RGB brightness`() {
        val pure = ColourPreset(120, 1000, 0)
        val mixed = pure.copy(whiteMix = 10)
        val writes = listOf(pure, mixed, pure).map { preset ->
            Ds22000.colour(preset.colourAt(640), preset.whiteMix)
        }
        assertEquals(writes.first(), writes.last())
        assertEquals(JsonPrimitive("0007803e80280000a01f4"), writes[1][Dp.CONTROL])
        assertEquals(JsonPrimitive("0007803e8028000000000"), writes.last()[Dp.CONTROL])
        assertEquals(JsonPrimitive("007803e80280"), writes.last()[Dp.COLOUR])
    }

    @Test
    fun `white slider changes channels exactly at one percent`() {
        val minimum = WhitePreset.fromPosition(0f, 1000)
        assertEquals("0.01%", minimum.label)
        assertEquals(Ds22000.colour(Hsv(0, 0, 10)), minimum.command())
        assertEquals("0.99%", WhitePreset.fromPosition(0.19999f, 500).label)
        val boundary = WhitePreset.fromPosition(0.2f, 500)
        assertEquals("1%", boundary.label)
        assertEquals(Ds22000.white(10, 500), boundary.command())
        assertEquals(Ds22000.white(1000, 500), WhitePreset.fromPosition(1f, 500).command())
    }

    @Test
    fun `white presets round trip across both slider ranges`() {
        val presets = (1..99).map { WhitePreset(10, 300, it) } + (10..1000).map { WhitePreset(it, 300) }
        for (preset in presets) assertEquals(preset, WhitePreset.fromPosition(preset.position, preset.temperature))
    }

    @Test
    fun `dim white tracks temperature and recognises only its own RGB echo`() {
        val preset = WhitePreset(10, 0, 50)
        assertEquals("0.50%", preset.label)
        assertEquals(Hsv(35, 400, 500), preset.dimColour)
        assertEquals(Hsv(0, 0, 500), preset.copy(temperature = 1000).dimColour)
        val old = Hsv(180, 1000, 750)
        val echo = LightState(mode = WorkMode.COLOUR, colour = requireNotNull(preset.dimColour))
        val restored = echo.restoreDimWhite(preset, old)
        assertEquals(preset, restored.white)
        assertEquals(WorkMode.WHITE, restored.mode)
        assertEquals(old, restored.colour)
        assertEquals(echo, echo.restoreDimWhite(preset.copy(rgbPercent = 20), old))
    }

    @Test
    fun `reads the desktop share code`() {
        // Output of screensync.phone_share.share_payload for a saved profile.
        val text = """{"format":"tuyasync-light-profile","version":2,"profile":{"profile_id":"abc","name":"Desk batten",""" +
            """"device_id":"bf1234567890abcdefgh","ip_address":"192.168.1.40","protocol":3.5,"local_key":"0123456789abcdef"}}"""
        assertEquals(
            LightProfile("Desk batten", "bf1234567890abcdefgh", "0123456789abcdef", "192.168.1.40", "3.5"),
            ShareCode.parse(text),
        )
    }

    @Test
    fun `round trips a profile and rejects bad input`() {
        val profile = LightProfile("Batten", "bf00", "0123456789abcdef", "", "3.4")
        assertEquals(profile, ShareCode.parse(profile.toJson().toString()))
        assertFailsWith<IllegalArgumentException> { ShareCode.parse("hello") }
        assertFailsWith<IllegalArgumentException> { ShareCode.parse("""{"format":"other","version":2}""") }
        assertFailsWith<IllegalArgumentException> { LightProfile("x", "bf00", "short") }
    }

    @Test
    fun `parses light state from data points`() {
        val state = LightState.from(mapOf(
            "20" to JsonPrimitive(true), "21" to JsonPrimitive("white"), "22" to JsonPrimitive(640),
            "23" to JsonPrimitive(120), "24" to JsonPrimitive("007803e801f4"),
        ))
        assertEquals(LightState(true, WorkMode.WHITE, 640, 120, Hsv(120, 1000, 500)), state)
    }

    @Test
    fun `clamps writes to the light's ranges`() {
        assertEquals(
            mapOf("21" to JsonPrimitive("white"), "22" to JsonPrimitive(10), "23" to JsonPrimitive(1000)),
            Ds22000.white(0, 4000),
        )
        assertEquals(mapOf("21" to JsonPrimitive("colour"), "24" to JsonPrimitive("016803e8000a")), Ds22000.colour(Hsv(360, 1000, 0)))
    }
}

class QuickControlTest {
    @Test
    fun `plays a scene the way the desktop does`() {
        val writes = Ds22000.playScene(Scenes.BUILTIN[0], 800)
        assertEquals(listOf("20", "21", "25", "21"), writes.map { it.keys.single() })
        assertEquals(JsonPrimitive("colour"), writes[1]["21"])
        assertEquals(JsonPrimitive(Scenes.encode(Scenes.BUILTIN[0], 1, 800)), writes[2]["25"])
        assertEquals(JsonPrimitive("scene"), writes[3]["21"])
    }

    @Test
    fun `hsv converts back to rgb`() {
        assertEquals(Triple(255, 0, 0), Hsv.toRgb(Hsv(0, 1000, 1000)))
        assertEquals(Triple(0, 255, 0), Hsv.toRgb(Hsv(120, 1000, 1000)))
        assertEquals(Triple(255, 255, 255), Hsv.toRgb(Hsv(200, 0, 1000)))
    }

    @Test
    fun `music engine steps colour on beats and follows loudness`() {
        val engine = MusicEngine(listOf(Triple(255, 0, 0), Triple(0, 0, 255)))
        val quiet = ShortArray(512) { (if (it % 2 == 0) 200 else -200).toShort() }
        val loud = ShortArray(512) { (if (it % 2 == 0) 20000 else -20000).toShort() }
        var t = 0L
        repeat(20) { engine.process(quiet, quiet.size, t); t += 50 }
        val hit = engine.process(loud, loud.size, t)
        assert(hit.beat)
        assertEquals(Triple(0, 0, 255), Triple(hit.r, hit.g, hit.b))
        assert(hit.level > 0.5)
        val after = engine.process(quiet, quiet.size, t + 50)
        assert(!after.beat)
    }
}
