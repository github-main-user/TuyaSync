package app.tuyasync.core

data class ColourPreset(val hue: Int, val saturation: Int, val whiteMix: Int) {
    constructor(colour: Hsv, whiteMix: Int) : this(colour.hue, colour.saturation, whiteMix)

    fun colourAt(brightness: Int) = Hsv(hue, saturation, brightness)

    fun encode() = "${colourAt(1000).encode()}:$whiteMix"

    companion object {
        fun decode(text: String): ColourPreset? {
            val colour = Hsv.decode(text.substringBefore(':')) ?: return null
            val mix = text.substringAfter(':', "0").toIntOrNull()?.takeIf { it in 0..1000 } ?: return null
            return ColourPreset(colour, mix)
        }
    }
}
