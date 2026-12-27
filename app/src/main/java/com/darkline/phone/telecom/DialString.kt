package com.darkline.phone.telecom

internal object DialString {
    fun normalize(raw: String): String? {
        if (raw.length !in 1..150) return null
        val number = raw.filterNot { it in " ()-." }
        if (number.length !in 1..80 || number.none { it in '0'..'9' || it == '#' || it == '*' }) return null
        return number.takeIf { it.matches(Regex("""\+?[0-9*#]+([,;][0-9*#,;]+)?""")) }
    }
}

/** Neither numbers passed after a wait/pause (e.g. a PIN), bidi marks nor controls belong in notifications or TTS. */
internal object CallerText {
    fun number(raw: String?, allowed: Boolean): String? =
        if (!allowed) null else clean(raw?.takeWhile { it != ',' && it != ';' }, 100)
    fun clean(raw: String?, limit: Int): String? =
        raw?.take(limit*2)?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }?.trim()?.take(limit)?.takeIf { it.isNotEmpty() }
}
