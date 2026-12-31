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
    /** The current Telecom presentation is authoritative. Contact resolution may enrich an
     * allowed address, but neither a failed lookup nor an unavailable contact can suppress it.
     * Never recover an address/name from a prior Call.Details when presentation is restricted. */
    fun identity(presentation: CallerPresentation, rawAddress: String?, knownName: String?,
                 networkName: String?, networkNameAllowed: Boolean): CallerIdentity {
        if (presentation != CallerPresentation.Allowed) return CallerIdentity(null,null,null)
        val number = number(rawAddress, true)
        val contact = clean(knownName,120)
        return CallerIdentity(number, contact ?: clean(networkName.takeIf { networkNameAllowed },120), contact)
    }
    fun lookupAddress(raw: String?, scheme: String?): String? =
        raw?.takeIf { scheme == "tel" && it.matches(Regex("[+0-9 ()-]{5,40}")) &&
            it.count { c -> c in '0'..'9' } in 5..15 }

    fun number(raw: String?, allowed: Boolean): String? =
        if (!allowed) null else clean(raw?.takeWhile { it != ',' && it != ';' }, 100)
    fun clean(raw: String?, limit: Int): String? =
        raw?.take(limit*2)?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }?.trim()?.take(limit)?.takeIf { it.isNotEmpty() }
}

internal data class CallerIdentity(val number: String?, val name: String?, val knownContactName: String?)
