package app.tuyasync.android

import android.content.Context
import app.tuyasync.core.ColourPreset
import app.tuyasync.core.Hsv
import app.tuyasync.core.LightState
import app.tuyasync.core.MusicMode
import app.tuyasync.core.ScenePreset
import app.tuyasync.core.SceneStop
import app.tuyasync.core.ScreenResponse
import app.tuyasync.core.ScreenStyle
import app.tuyasync.core.WhiteMusic
import app.tuyasync.core.WhitePreset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The phone's own choices: saved colours, scenes, and how each live mode behaves. */
class Prefs(context: Context) {
    private val prefs = context.getSharedPreferences("tuyasync", Context.MODE_PRIVATE)

    var lastPower: Boolean?
        get() = if (prefs.contains("lastPower")) prefs.getBoolean("lastPower", false) else lastLight?.on
        set(value) {
            val edit = prefs.edit()
            if (value == null) edit.remove("lastPower") else edit.putBoolean("lastPower", value)
            edit.apply()
        }

    var lastLight: LightState?
        get() = prefs.getString("lastLight", null)?.let {
            runCatching { Json.decodeFromString<LightState>(it) }.getOrNull()
        }
        set(value) {
            val snapshot = value?.let { Json.encodeToString(it.copy(countdownSeconds = 0)) }
            prefs.edit().putString("lastLight", snapshot).apply()
        }

    var whiteMix: Int
        get() = prefs.getInt("whiteMix", 0)
        set(value) = prefs.edit().putInt("whiteMix", value).apply()

    val whitePresets: List<WhitePreset>
        get() = WhitePreset.defaults.mapIndexed { index, preset ->
            WhitePreset(
                prefs.getInt("whiteBrightness$index", preset.brightness),
                prefs.getInt("whiteTemperature$index", preset.temperature),
                prefs.getInt("whiteRgb$index", 0).takeIf { it in 1..99 },
            )
        }

    fun saveWhitePreset(index: Int, preset: WhitePreset) {
        prefs.edit().putInt("whiteBrightness$index", preset.brightness)
            .putInt("whiteTemperature$index", preset.temperature)
            .putInt("whiteRgb$index", preset.rgbPercent ?: 0).apply()
    }

    val dimWhite: WhitePreset?
        get() = prefs.getInt("dimPercent", 0).takeIf { it in 1..99 }?.let {
            WhitePreset(10, prefs.getInt("dimTemperature", 500), it)
        }

    val previousColour: Hsv
        get() = Hsv.decode(prefs.getString("previousColour", "").orEmpty()) ?: Hsv(0, 1000, 1000)

    fun rememberDimWhite(preset: WhitePreset?, colour: Hsv) {
        val percent = preset?.rgbPercent
        if (percent == null) {
            if (prefs.contains("dimPercent")) prefs.edit().remove("dimPercent").apply()
            return
        }
        prefs.edit().putInt("dimPercent", percent)
            .putInt("dimTemperature", preset.temperature)
            .putString("previousColour", colour.encode()).apply()
    }

    var savedColours: List<ColourPreset>
        get() = prefs.getString("saved", "").orEmpty().split(",").mapNotNull { ColourPreset.decode(it.trim()) }
        set(value) = prefs.edit().putString("saved", value.take(MAX_SAVED).joinToString(",") { it.encode() }).apply()

    var lastScene: String?
        get() = prefs.getString("scene", null)
        set(value) = prefs.edit().putString("scene", value).apply()

    var sceneLevel: Int
        get() = prefs.getInt("sceneLevel", 1000)
        set(value) = prefs.edit().putInt("sceneLevel", value).apply()

    /** When the light's countdown should end, in wall-clock millis (the light only reports seconds left). */
    var timerEndsAt: Long
        get() = prefs.getLong("timerEnds", 0L)
        set(value) = prefs.edit().putLong("timerEnds", value).apply()

    var live: LiveSettings
        get() = LiveSettings(
            style = enumOr(prefs.getString("screenStyle", null), ScreenStyle.RICH),
            response = enumOr(prefs.getString("screenResponse", null), ScreenResponse.BALANCED),
            bars = prefs.getBoolean("screenBars", true),
            level = prefs.getInt("liveLevel", 1000),
            whiteMusic = WhiteMusic(
                mode = enumOr(prefs.getString("musicMode", null), MusicMode.MELODY),
                melodyGain = prefs.getInt("musicMelodyGain", 100),
                minimum = prefs.getInt("musicMinimum", 50),
                maximum = prefs.getInt("musicMaximum", 1000),
                temperature = prefs.getInt("musicTemperature", 400),
                bass = prefs.getInt("musicBass", 100),
                decayMs = prefs.getInt("musicDecay", 200),
            ),
            source = enumOr(prefs.getString("musicSource", null), AudioSource.MIC),
            artColours = prefs.getInt("artColours", 2).coerceIn(1, 3),
            pulse = prefs.getBoolean("artPulse", false),
        )
        set(value) = prefs.edit()
            .putString("musicMode", value.whiteMusic.mode.name)
            .putInt("musicMelodyGain", value.whiteMusic.melodyGain)
            .putInt("musicMinimum", value.whiteMusic.minimum).putInt("musicMaximum", value.whiteMusic.maximum)
            .putInt("musicTemperature", value.whiteMusic.temperature).putInt("musicBass", value.whiteMusic.bass)
            .putInt("musicDecay", value.whiteMusic.decayMs)
            .putString("screenStyle", value.style.name).putString("screenResponse", value.response.name)
            .putBoolean("screenBars", value.bars).putInt("liveLevel", value.level)
            .putString("musicSource", value.source.name).putInt("artColours", value.artColours).putBoolean("artPulse", value.pulse)
            .apply()

    /** Scenes made on the phone. */
    var customScenes: List<ScenePreset>
        get() = runCatching {
            Json.parseToJsonElement(prefs.getString("customScenes", "[]") ?: "[]").jsonArray.map { item ->
                val o = item.jsonObject
                ScenePreset(o.getValue("name").jsonPrimitive.content, o.getValue("stops").jsonArray.map { s ->
                    val stop = s.jsonArray
                    SceneStop(
                        stop[0].jsonPrimitive.content.toInt(), stop[1].jsonPrimitive.content.toInt(), stop[2].jsonPrimitive.content.toInt(),
                        stop[3].jsonPrimitive.content.toInt(), stop[4].jsonPrimitive.double,
                    )
                })
            }
        }.getOrDefault(emptyList())
        set(value) {
            val json = buildJsonArray {
                value.forEach { scene ->
                    add(buildJsonObject {
                        put("name", scene.name)
                        put("stops", JsonArray(scene.stops.map { JsonArray(listOf(JsonPrimitive(it.r), JsonPrimitive(it.g), JsonPrimitive(it.b), JsonPrimitive(it.brightness), JsonPrimitive(it.transitionSeconds))) }))
                    })
                }
            }
            prefs.edit().putString("customScenes", json.toString()).apply()
        }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        runCatching { enumValueOf<E>(name ?: "") }.getOrDefault(default)

    companion object {
        const val MAX_SAVED = 16
    }
}

