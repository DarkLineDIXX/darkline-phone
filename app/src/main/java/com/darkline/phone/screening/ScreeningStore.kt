package com.darkline.phone.screening

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.darkline.phone.data.PortableBackupRecovery
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted local rule and audit store. All calls perform blocking I/O; use a worker thread. */
object ScreeningStore {
    private const val PREFS = "darkline_screening_secure"
    private const val RULES = "rules_v1"
    private const val EVENTS = "events_v1"
    private const val PAUSE = "pause_v1"
    private const val LABELS = "labels_v1"
    private const val PROVIDER_LABELS = "twilio_cache_v1"
    private const val MAX_CACHED_LABELS = 100
    private const val CACHE_SECONDS = 24 * 60 * 60L
    internal const val MAX_LABELS = 250
    private const val ALIAS = "DarkLinePhone.SCREENING.AES.v1"
    private const val MAX_RULE_BYTES = 256_000
    private const val MAX_EVENT_BYTES = 1_200_000
    private val lock = Any()
    private val ruleRollback = RawPreferenceRollback()
    private val policyEpoch = AtomicLong(0L)

    internal fun isPolicyCurrent(epoch: Long): Boolean = epoch % 2L == 0L && policyEpoch.get() == epoch

    private fun mutatePolicy(change: () -> Boolean): Boolean {
        policyEpoch.incrementAndGet() // odd while the encrypted rule/pause transaction is unsettled
        return try { change() } finally { policyEpoch.incrementAndGet() }
    }

    data class Snapshot(
        val rules: List<ScreeningRule>,
        val events: List<ScreeningEvent>,
        val labels: Map<String, String> = emptyMap(),
        val pause: ScreeningPause? = null,
        val policyRevision: String? = null,
        val policyEpoch: Long = 0L,
    )

    fun snapshot(context: Context, includeLabels: Boolean = true): Snapshot = synchronized(lock) {
        val rules = loadRules(context)
        val pause = loadPause(context)
        val revision = MessageDigest.getInstance("SHA-256").digest(
            (rulesToJson(rules) + "\n" + (pause?.expiresWallMs ?: 0L)).toByteArray(Charsets.UTF_8),
        ).joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }
        Snapshot(rules, loadEvents(context), if (includeLabels) loadLabels(context) else emptyMap(),
            pause, revision, policyEpoch.get())
    }

    internal fun bootCount(context: Context): Int? = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
    }.getOrNull()

    internal fun isPaused(context: Context, pause: ScreeningPause?): Boolean =
        pause?.isActive(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount(context)) == true

    fun pause(context: Context, minutes: Int): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        loadPause(context) // never silently replace unreadable policy state
        val pause = ScreeningPause.start(minutes, System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount(context))
        val json = JSONObject().put("started", pause.startedWallMs).put("expires", pause.expiresWallMs)
            .put("startedElapsed", pause.startedElapsedMs).put("expiresElapsed", pause.expiresElapsedMs)
        pause.bootCount?.let { json.put("bootCount", it) }
        mutatePolicy { write(context, PAUSE, json.toString()) }
    }

    fun resume(context: Context): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        loadPause(context)
        mutatePolicy { replacePreferences(context, mapOf(PAUSE to null)) }
    }

    private fun loadPause(context: Context): ScreeningPause? =
        read(context, PAUSE, 4096)?.let { raw ->
            val json = JSONObject(raw)
            ScreeningPause(json.getLong("started"), json.getLong("expires"),
                json.getLong("startedElapsed"), json.getLong("expiresElapsed"),
                if (json.has("bootCount")) json.getInt("bootCount") else null)
        }

    fun addRule(context: Context, rule: ScreeningRule): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        val existing = loadRules(context)
        if (!usable(rule) || existing.size >= RuleEngine.MAX_RULES || existing.any { it.id == rule.id }) return false
        saveRules(context, existing + rule)
    }

    fun updateRule(context: Context, rule: ScreeningRule): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        val existing = loadRules(context)
        if (!usable(rule) || existing.none { it.id == rule.id }) return false
        saveRules(context, existing.map { if (it.id == rule.id) rule else it })
    }

    fun deleteRule(context: Context, id: String): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        saveRules(context, loadRules(context).filterNot { it.id == id })
    }

    fun moveRule(context: Context, id: String, delta: Int): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        val list = loadRules(context).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val destination = i + delta
        if (i !in list.indices || destination !in list.indices) return false
        list.add(destination, list.removeAt(i))
        saveRules(context, list)
    }

    fun append(context: Context, event: ScreeningEvent) = synchronized(lock) {
        val cutoff = Instant.now().minusSeconds(30 * 24 * 60 * 60L)
        val data = (loadEvents(context) + event).filter { !it.at.isBefore(cutoff) }
            .sortedBy { it.at }.takeLast(RuleEngine.MAX_EVENTS)
        val array = JSONArray()
        data.forEach {
            val o = JSONObject().put("at", it.at.toEpochMilli())
                .put("action", it.decision.action.name)
                .put("reason", it.decision.reason.name)
            it.number?.let { value -> o.put("number", value) }
            it.decision.ruleId?.let { value -> o.put("ruleId", value) }
            it.decision.ruleLabel?.let { value -> o.put("ruleLabel", value) }
            it.decisionId?.let { value -> o.put("decisionId", value) }
            it.policyRevision?.let { value -> o.put("policyRevision", value) }
            it.contactStatus?.let { value -> o.put("contactStatus", value.name) }
            it.accountKnown?.let { value -> o.put("accountKnown", value) }
            it.priorObserved?.let { value -> o.put("priorObserved", value) }
            it.response?.let { value -> o.put("response", value.name) }
            it.latency?.let { value -> o.put("latency", value.name) }
            array.put(o)
        }
        write(context, EVENTS, array.toString())
    }

    fun clearEvents(context: Context): Boolean = synchronized(lock) {
        write(context, EVENTS, "[]")
    }

    /** Explicit user exception, not a remote reputation claim. Never delete broader rules. */
    fun allowExact(context: Context, number: String, label: String): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        val canonical = RuleEngine.normalizePattern(ScreeningTarget.EXACT, number) ?: return false
        require(label.isNotBlank() && label.length <= 80)
        val existing = loadRules(context)
        val duplicate = existing.firstOrNull { it.isAllowlist && it.target == ScreeningTarget.EXACT &&
            RuleEngine.normalizePattern(it.target, it.pattern) == canonical }
        if (duplicate != null) {
            if (duplicate.enabled) return true
            return saveRules(context, existing.map { if (it.id == duplicate.id) it.copy(enabled = true) else it })
        }
        if (existing.size >= RuleEngine.MAX_RULES) return false
        val newRule = ScreeningRule(java.util.UUID.randomUUID().toString(), label, ScreeningAction.ALLOW,
            ScreeningTarget.EXACT, canonical)
        saveRules(context, existing + newRule)
    }

    /** Conservative explanation for Android's own blocked row; no match is an unknown rule,
     * not proof another service rejected it. Never correlate private/hidden numbers. */
    internal fun explanationForBlocked(context: Context, raw: String?, timestampMs: Long): ScreeningEvent? =
        synchronized(lock) {
            runCatching {
                val normalized = ScreeningPlatform.normalize(context, raw) ?: return null
                uniqueSubmittedBlock(loadEvents(context), normalized, Instant.ofEpochMilli(timestampMs))
            }.getOrNull()
        }

    data class RestoreDiff(
        val currentRules: Int,
        val newRules: Int,
        val matchingRuleIds: Int,
        val changedRuleIds: Int,
        val currentLabels: Int,
        val newLabels: Int,
        val matchingLabels: Int,
        val mergeFits: Boolean,
    )

    internal enum class RestoreMode { KEEP_CURRENT, MERGE_DORMANT, REPLACE_DORMANT }

    /** Read-only diff based on authenticated incoming payload and current local state. */
    internal fun previewRestore(context: Context, payload: String): RestoreDiff = synchronized(lock) {
        val (incoming, incomingLabels) = backupFromJson(payload)
        val old = loadRules(context).associateBy { it.id }
        val labels = loadLabels(context)
        val collisions = incoming.count { it.id in old }
        val newLabels = incomingLabels.keys.count { it !in labels }
        RestoreDiff(old.size, incoming.size - collisions, collisions,
            incoming.count { old.containsKey(it.id) && old[it.id] != it },
            labels.size, newLabels, incomingLabels.size - newLabels,
            old.size + incoming.size - collisions <= RuleEngine.MAX_RULES &&
                labels.size + newLabels <= MAX_LABELS)
    }

    /** A portable import is never an instruction to activate a new blocking policy.
     * Merge preserves exact existing rules/labels on collision. Replacement is explicit
     * and every imported rule starts disabled; the user may inspect/enable it later.
     * The historical audit is preserved in every mode. */
    internal fun restoreRulesSafely(context: Context, payload: String, mode: RestoreMode): Boolean =
        synchronized(lock) {
            val (incoming, incomingLabels) = backupFromJson(payload)
            if (mode == RestoreMode.KEEP_CURRENT) return true
            val (rules, labels) = when (mode) {
                RestoreMode.MERGE_DORMANT -> {
                    val existing = loadRules(context)
                    val ids = existing.mapTo(hashSetOf()) { it.id }
                    (existing + incoming.filter { it.id !in ids }.map { it.copy(enabled = false) }) to
                        (incomingLabels + loadLabels(context))
                }
                RestoreMode.REPLACE_DORMANT -> incoming.map { it.copy(enabled = false) } to incomingLabels
                RestoreMode.KEEP_CURRENT -> error("Handled above")
            }
            if (rules.size > RuleEngine.MAX_RULES || labels.size > MAX_LABELS) return false
            replaceRuleData(context, rules, labels)
        }

    /** Export rules and user-authored labels; the call audit stays out of backups. */
    fun exportRules(context: Context): String = synchronized(lock) {
        JSONObject().put("version", 1)
            .put("rules", JSONArray(rulesToJson(loadRules(context))))
            .put("labels", JSONObject(loadLabels(context))).toString()
    }

    fun validateRules(payload: String): Boolean = runCatching { backupFromJson(payload) }.isSuccess

    /** Merge once by stable rule ID and canonical exact/mask label key; preserve the current audit. */
    fun restoreRules(context: Context, payload: String): Boolean = synchronized(lock) {
        val (incoming, incomingLabels) = backupFromJson(payload)
        val byId = LinkedHashMap<String, ScreeningRule>()
        loadRules(context).forEach { byId[it.id] = it }
        incoming.forEach { byId[it.id] = it }
        val labels = loadLabels(context) + incomingLabels
        if (byId.size > RuleEngine.MAX_RULES || labels.size > MAX_LABELS) return false
        replaceRuleData(context, byId.values.toList(), labels)
    }

    /** Exact replacement for the local authenticated portable-restore recovery journal only. */
    internal fun restorePortableSnapshot(context: Context, payload: String): Boolean = synchronized(lock) {
        require(payload.trimStart().startsWith("{")) // legacy rule arrays do not encode labels
        val (rules, labels) = backupFromJson(payload)
        replaceRuleData(context, rules, labels)
    }

    private fun replaceRuleData(context: Context, rules: List<ScreeningRule>, labels: Map<String, String>): Boolean =
        mutatePolicy {
            replacePreferences(context, mapOf(
                RULES to encoded(RULES, rulesToJson(rules)),
                LABELS to encoded(LABELS, JSONObject(labels).toString()),
            ))
        }

    private fun replacePreferences(context: Context, replacement: Map<String, String?>): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return ruleRollback.replace(replacement, { prefs.getString(it, null) }) { values ->
            val edit = prefs.edit()
            values.forEach { (key, value) ->
                if (value == null) edit.remove(key) else edit.putString(key, value)
            }
            edit.commit()
        }
    }

    private fun backupFromJson(payload: String): Pair<List<ScreeningRule>, Map<String, String>> {
        require(payload.length <= 2L * MAX_RULE_BYTES)
        if (payload.trimStart().startsWith("[")) return rulesFromJson(payload) to emptyMap()
        val o = JSONObject(payload)
        require(o.get("version") == 1)
        return rulesFromJson(o.getJSONArray("rules").toString()) to labelsFromJson(o.getJSONObject("labels"))
    }

    internal fun allLabels(context: Context): Map<String, String> = synchronized(lock) { loadLabels(context) }

    internal fun lookupLabel(context: Context, number: String): String? = synchronized(lock) {
        CallerLabelIndex(loadLabels(context)).lookup(number)
    }

    fun setLabel(context: Context, number: String, label: String): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        if (!CallerLabelPolicy.validKey(number) || !CallerLabelPolicy.validLabel(label)) return false
        val labels = loadLabels(context).toMutableMap()
        if (number !in labels && labels.size >= MAX_LABELS) return false
        labels[number] = label.trim()
        write(context, LABELS, JSONObject(labels).toString())
    }

    fun removeLabel(context: Context, number: String): Boolean = synchronized(lock) {
        if (PortableBackupRecovery.hasPending(context)) return false
        val updated = loadLabels(context).toMutableMap().apply { remove(number) }
        write(context, LABELS, JSONObject(updated).toString())
    }

    private fun loadLabels(context: Context): Map<String, String> =
        labelsFromJson(JSONObject(read(context, LABELS, MAX_RULE_BYTES) ?: "{}"))

    private fun labelsFromJson(json: JSONObject): Map<String, String> {
        require(json.length() <= MAX_LABELS)
        return json.keys().asSequence().associateWith { key ->
            require(CallerLabelPolicy.validKey(key))
            (json.get(key) as? String ?: error("Invalid label")).also { require(CallerLabelPolicy.validLabel(it)) }
        }
    }

    internal fun providerLabel(context: Context, number: String): ProviderCallerLabel? = synchronized(lock) {
        loadProviderCache(context)[number]
    }

    /** Save only a result the user has elected to keep. Never backs up or triggers a lookup. */
    internal fun saveProviderLabel(context: Context, number: String, name: String, lookedUpAt: Instant): Boolean = synchronized(lock) {
        if (TwilioLookup.canonicalUsNumber(number) != number || name.isBlank() || name.length > 80 ||
            !isFresh(lookedUpAt, Instant.now())) return false
        val labels = loadProviderCache(context) + (number to ProviderCallerLabel(name, TWILIO_CNAM, lookedUpAt))
        val json = JSONObject()
        labels.entries.sortedByDescending { it.value.lookedUpAt }.take(MAX_CACHED_LABELS).forEach { (key, label) ->
            json.put(key, JSONObject().put("name", label.name).put("at", label.lookedUpAt.toEpochMilli()))
        }
        write(context, PROVIDER_LABELS, json.toString())
    }

    internal fun clearProviderLabels(context: Context): Boolean = synchronized(lock) {
        replacePreferences(context, mapOf(PROVIDER_LABELS to null))
    }

    private fun loadProviderCache(context: Context): Map<String, ProviderCallerLabel> {
        val json = JSONObject(read(context, PROVIDER_LABELS, MAX_RULE_BYTES) ?: "{}")
        require(json.length() <= MAX_CACHED_LABELS)
        val now = Instant.now()
        return buildMap {
            json.keys().forEach { number ->
                val value = json.getJSONObject(number)
                val at = Instant.ofEpochMilli(value.getLong("at"))
                if (isFresh(at, now) && RuleEngine.compactNumber(number) == number) {
                    val name = value.getString("name")
                    if (name.isNotBlank() && name.length <= 80) put(number, ProviderCallerLabel(name, TWILIO_CNAM, at))
                }
            }
        }
    }

    private fun isFresh(at: Instant, now: Instant): Boolean =
        !at.isAfter(now) && at.isAfter(now.minusSeconds(CACHE_SECONDS))

    private fun usable(rule: ScreeningRule): Boolean =
        rule.id.length in 1..80 && rule.label.length in 1..80 &&
            RuleEngine.normalizePattern(rule.target, rule.pattern) != null &&
            (rule.accountKey == null || rule.accountKey.length in 1..512) &&
            (rule.schedule == null || rule.schedule.days.isNotEmpty()) &&
            // Catch-all silencing/rejection must have a limiting condition.
            (rule.target != ScreeningTarget.ANY || rule.action == ScreeningAction.ALLOW ||
                rule.schedule != null || rule.accountKey != null || rule.frequency != null)

    private fun loadRules(context: Context): List<ScreeningRule> = rulesFromJson(
        read(context, RULES, MAX_RULE_BYTES) ?: "[]",
    )

    private fun saveRules(context: Context, rules: List<ScreeningRule>): Boolean =
        mutatePolicy { write(context, RULES, rulesToJson(rules)) }

    private fun rulesToJson(list: List<ScreeningRule>): String {
        val array = JSONArray()
        list.forEach { rule ->
            val o = JSONObject().put("id", rule.id).put("label", rule.label)
                .put("action", rule.action.name).put("target", rule.target.name)
                .put("pattern", rule.pattern).put("enabled", rule.enabled)
            rule.accountKey?.let { o.put("account", it) }
            rule.schedule?.let { schedule ->
                o.put("schedule", JSONObject().put("start", schedule.start.toString()).put("end", schedule.end.toString())
                    .put("days", JSONArray(schedule.days.map(DayOfWeek::getValue))))
            }
            rule.frequency?.let { o.put("frequency", JSONObject().put("count", it.count).put("minutes", it.windowMinutes)) }
            array.put(o)
        }
        return array.toString()
    }

    private fun rulesFromJson(json: String): List<ScreeningRule> {
        require(json.length <= MAX_RULE_BYTES)
        val data = JSONArray(json)
        require(data.length() <= RuleEngine.MAX_RULES)
        return (0 until data.length()).map { i ->
            val o = data.getJSONObject(i)
            // An explicitly supplied malformed restriction must be rejected, never
            // silently dropped: otherwise an imported scoped reject becomes unrestricted.
            val schedule = if (o.has("schedule")) o.getJSONObject("schedule").let { s ->
                val days = s.getJSONArray("days")
                require(days.length() in 1..7)
                CallSchedule(
                    (0 until days.length()).map { DayOfWeek.of(days.get(it) as? Int ?: error("Invalid day")) }.toSet(),
                    LocalTime.parse(s.get("start") as? String ?: error("Invalid start time")),
                    LocalTime.parse(s.get("end") as? String ?: error("Invalid end time")),
                )
            } else null
            val frequency = if (o.has("frequency")) o.getJSONObject("frequency").let {
                FrequencyLimit(it.get("count") as? Int ?: error("Invalid count"),
                    it.get("minutes") as? Int ?: error("Invalid window"))
            } else null
            fun requiredString(key: String): String = o.get(key) as? String ?: error("Invalid rule field")
            val target = ScreeningTarget.valueOf(requiredString("target"))
            ScreeningRule(
                id = requiredString("id"),
                label = requiredString("label"),
                action = ScreeningAction.valueOf(requiredString("action")),
                target = target,
                pattern = requireNotNull(RuleEngine.normalizePattern(target,
                    if (o.has("pattern")) requiredString("pattern") else "")),
                enabled = if (o.has("enabled")) o.get("enabled") as? Boolean ?: error("Invalid enabled state") else true,
                schedule = schedule,
                accountKey = if (o.has("account")) requiredString("account") else null,
                frequency = frequency,
            ).also { require(usable(it)) }
        }.also { require(it.distinctBy(ScreeningRule::id).size == it.size) }
    }

    private fun loadEvents(context: Context): List<ScreeningEvent> {
        val json = read(context, EVENTS, MAX_EVENT_BYTES) ?: return emptyList()
        val array = JSONArray(json)
        require(array.length() <= RuleEngine.MAX_EVENTS)
        val cutoff = Instant.now().minusSeconds(30 * 24 * 60 * 60L)
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ScreeningEvent(
                at = Instant.ofEpochMilli(o.getLong("at")),
                number = o.optString("number").ifEmpty { null },
                decision = ScreeningDecision(
                    action = ScreeningAction.valueOf(o.getString("action")),
                    reason = ScreeningReason.valueOf(o.getString("reason")),
                    ruleId = o.optString("ruleId").ifEmpty { null },
                    ruleLabel = o.optString("ruleLabel").ifEmpty { null },
                ),
                decisionId = o.optString("decisionId").ifEmpty { null }?.also {
                    require(java.util.UUID.fromString(it).toString() == it)
                },
                policyRevision = o.optString("policyRevision").ifEmpty { null }?.also {
                    require(it.matches(Regex("[0-9a-f]{64}")))
                },
                contactStatus = if (o.has("contactStatus")) ContactStatus.valueOf(o.getString("contactStatus")) else null,
                accountKnown = if (o.has("accountKnown")) o.getBoolean("accountKnown") else null,
                priorObserved = if (o.has("priorObserved")) o.getInt("priorObserved").also { require(it in 0..RuleEngine.MAX_EVENTS) } else null,
                response = if (o.has("response")) ScreeningResponse.valueOf(o.getString("response")) else null,
                latency = if (o.has("latency")) ScreeningLatency.valueOf(o.getString("latency")) else null,
            )
        }.filter { !it.at.isBefore(cutoff) }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null)
        if (existing != null) return existing as SecretKey
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    private fun write(context: Context, pref: String, value: String): Boolean =
        // Even an audit/cache edit writes the whole SharedPreferences memory map.
        // Restore any uncertain prior rule rollback values before that map is persisted.
        replacePreferences(context, mapOf(pref to encoded(pref, value)))

    private fun encoded(pref: String, value: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(pref.toByteArray(Charsets.UTF_8))
        require(c.iv.size == 12)
        val data = c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(data, Base64.NO_WRAP)
    }

    private fun read(context: Context, pref: String, maxBytes: Int): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val b64 = ruleRollback.read(pref) { prefs.getString(it, null) } ?: return null
        require(b64.length <= 2L * maxBytes)
        val data = Base64.decode(b64, Base64.NO_WRAP)
        require(data.size in 29..(maxBytes + 28))
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        val existing = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null)
            as? SecretKey ?: error("Screening key unavailable")
        c.init(Cipher.DECRYPT_MODE, existing, GCMParameterSpec(128, data.copyOfRange(0, 12)))
        c.updateAAD(pref.toByteArray(Charsets.UTF_8))
        return c.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8)
    }
}
