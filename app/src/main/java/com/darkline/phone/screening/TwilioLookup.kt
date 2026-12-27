package com.darkline.phone.screening

import com.google.i18n.phonenumbers.PhoneNumberUtil
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/**
 * Explicit lookups only. Never invoked by the call screening service, background jobs,
 * Contacts lookup, or acquisition of the screening role.
 * Contract: https://www.twilio.com/docs/lookup/v2-api/caller-name
 */
internal object TwilioLookup {
    private val keyFormat = Regex("SK[0-9a-fA-F]{32}")
    private val usFormat = Regex("\\+1[2-9][0-9]{9}")
    private val numbers = PhoneNumberUtil.getInstance()

    sealed class Result {
        data class Found(val name: String, val kind: Kind) : Result()
        data object NoResult : Result()
        data object UnsupportedNumber : Result()
        data object CredentialsRejected : Result()
        data object Throttled : Result()
        data object Unavailable : Result()
    }

    enum class Kind { BUSINESS, CONSUMER, UNKNOWN }

    fun credentialsValid(sid: String, secret: String): Boolean =
        keyFormat.matches(sid) && secret.length in 16..128 && secret.all { it in '!'..'~' }

    /** CNAM is available only to US-carrier-owned numbers; +1 alone is insufficient. */
    fun canonicalUsNumber(raw: String): String? = runCatching {
        val compact = RuleEngine.compactNumber(raw) ?: return null
        if (!usFormat.matches(compact)) return null
        val parsed = numbers.parse(compact, "US")
        if (!numbers.isValidNumberForRegion(parsed, "US")) return null
        numbers.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164)
    }.getOrNull()

    /** The UI shows a per-query confirmation before invoking this method on an I/O thread. */
    fun query(raw: String, sid: String, secret: String): Result {
        val e164 = canonicalUsNumber(raw) ?: return Result.UnsupportedNumber
        if (!credentialsValid(sid, secret)) return Result.CredentialsRejected

        return runCatching {
            // e164 was restricted to +1 and ASCII digits; no user-provided host or redirects.
            val uri = URI.create("https://lookups.twilio.com/v2/PhoneNumbers/%2B" +
                e164.removePrefix("+") + "?Fields=caller_name")
            val conn = uri.toURL().openConnection() as HttpsURLConnection
            val started = System.nanoTime()
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 4_000
                conn.readTimeout = 4_000
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString("$sid:$secret".toByteArray(Charsets.UTF_8)))
                when (conn.responseCode) {
                    200 -> {
                        val body = conn.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val chunk = ByteArray(4096)
                            while (true) {
                                require(System.nanoTime() - started < 8_000_000_000L)
                                val bytes = input.read(chunk)
                                if (bytes == -1) break
                                require(output.size() + bytes <= 65_536)
                                output.write(chunk, 0, bytes)
                            }
                            output.toString(Charsets.UTF_8.name())
                        }
                        parseResult(e164, body)
                    }
                    401, 403 -> Result.CredentialsRejected
                    404 -> Result.NoResult
                    429 -> Result.Throttled
                    else -> Result.Unavailable
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(Result.Unavailable)
    }

    internal fun parseResult(expectedNumber: String, body: String): Result = runCatching {
        val json = JSONObject(body)
        if (json.optString("phone_number") != expectedNumber) return Result.Unavailable
        if (json.optString("country_code") != "US") return Result.UnsupportedNumber
        if (!json.optBoolean("valid", false)) return Result.NoResult
        val entry = json.optJSONObject("caller_name") ?: return Result.NoResult
        if (!entry.isNull("error_code")) return Result.Unavailable
        // Strip non-printing and bidi-format chars before rendering an untrusted external label.
        val name = (entry.opt("caller_name") as? String)
            ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            ?.trim()?.take(80)?.takeIf { it.isNotBlank() } ?: return Result.NoResult
        val kind = when (entry.optString("caller_type")) {
            "BUSINESS" -> Kind.BUSINESS
            "CONSUMER" -> Kind.CONSUMER
            else -> Kind.UNKNOWN
        }
        Result.Found(name, kind)
    }.getOrDefault(Result.Unavailable)
}
