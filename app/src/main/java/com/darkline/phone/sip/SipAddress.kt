package com.darkline.phone.sip

/** Narrow input grammar: never allow user-controlled SIP headers, parameters or multiple destinations. */
internal object SipAddress {
    private val user = Regex("[A-Za-z0-9+_*~.!%-]{1,128}")
    private val label = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    fun user(value: String) = user.matches(value) && '%' !in value
    fun host(value: String): Boolean {
        if(value.length !in 1..253) return false
        val host: String
        val port: String?
        if(value.startsWith('[')) {
            val end = value.indexOf(']')
            if(end < 2) return false
            host = value.substring(1,end)
            if(!host.contains(':') || !host.matches(Regex("[0-9A-Fa-f:.]{2,45}"))) return false
            // This lexical check forces numeric-only parsing; no network DNS lookups.
            if(runCatching { java.net.InetAddress.getByName(host) }.isFailure) return false
            val tail = value.substring(end+1)
            if(tail.isNotEmpty() && !tail.startsWith(':')) return false
            port = if(tail.isEmpty()) null else tail.substring(1)
        } else {
            host = value.substringBefore(':')
            if(!host.split('.').all { label.matches(it) }) return false
            port = if(':' in value) value.substringAfter(':') else null
        }
        return port == null || (port.matches(Regex("[0-9]{1,5}")) && port.toInt() in 1..65535)
    }
    fun target(input: String, domain: String): String? {
        val cleaned = input.trim().removePrefix("sip:")
        val pieces = cleaned.split('@')
        if(pieces.size !in 1..2 || !user(pieces.first())) return null
        val destHost = pieces.getOrNull(1) ?: domain
        return if(host(destHost)) "sip:${pieces.first()}@$destHost" else null
    }
}
