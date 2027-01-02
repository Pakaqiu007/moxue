package com.allient.folio

/** Restricted physics and siunitx notation. Never evaluate TeX or discard an unknown unit. */
internal object CoachPhysics {
    private val units = mapOf(
        "metre" to "m", "meter" to "m", "second" to "s", "kelvin" to "K", "gram" to "g",
        "kilogram" to "kg", "ampere" to "A", "mole" to "mol", "candela" to "cd", "steradian" to "sr",
        "radian" to "rad", "volt" to "V", "watt" to "W", "joule" to "J", "ohm" to "Ω",
        "farad" to "F", "coulomb" to "C", "hertz" to "Hz", "newton" to "N", "pascal" to "Pa",
        "lux" to "lx", "tesla" to "T", "weber" to "Wb", "henry" to "H", "siemens" to "S",
        "electronvolt" to "eV", "minute" to "min", "hour" to "h", "litre" to "L", "liter" to "L",
        "day" to "d", "decibel" to "dB", "percent" to "%", "degreeCelsius" to "°C", "celsius" to "°C",
        "degree" to "°", "angstrom" to "Å", "secondarc" to "″", "kilo" to "k", "mega" to "M",
        "giga" to "G", "tera" to "T", "milli" to "m", "micro" to "μ", "centi" to "c",
        "deci" to "d", "nano" to "n", "pico" to "p", "femto" to "f", "per" to "/",
        "squared" to "^{2}", "cubed" to "^{3}", "kg" to "kg", "km" to "km", "cm" to "cm",
        "mm" to "mm", "ms" to "ms", "mA" to "mA", "kHz" to "kHz", "Hz" to "Hz",
        "kV" to "kV", "eV" to "eV", "MeV" to "MeV", "nm" to "nm", "mV" to "mV",
        "uF" to "μF", "g" to "g", "m" to "m", "s" to "s", "A" to "A",
        "V" to "V", "N" to "N", "J" to "J", "W" to "W", "T" to "T",
        "K" to "K", "F" to "F", "C" to "C", "Pa" to "Pa", "mol" to "mol",
    )
    private val prefixes = setOf("kilo","mega","giga","tera","milli","micro","centi","deci","nano","pico","femto")
    private val token = Regex("""\\([A-Za-z]+)""")
    private val exponential = Regex("""([+\-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+))\s*[eE]\s*([+\-]?[0-9]+)""")
    fun number(raw: String): String {
        val match = exponential.matchEntire(raw.trim()) ?: return raw
        return match.groupValues[1] + " × 10^{" + match.groupValues[2] + "}"
    }

    fun unit(value: String): String = buildString {
        var last = 0
        var join = true
        for (m in token.findAll(value)) {
            val before = value.substring(last,m.range.first)
            append(before)
            val cmd = m.groupValues[1]
            val next = units[cmd]
            if (next == null) {
                append(m.value)
            } else {
                if (!join && before.isEmpty() && cmd !in setOf("per","squared","cubed")) append(' ')
                append(next)
            }
            join = cmd in prefixes || cmd == "per"
            last = m.range.last + 1
        }
        append(value.substring(last))
    }
}
