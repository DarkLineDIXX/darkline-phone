// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.darkline.phone.ui.SpeedDialStore
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.RecordingArchive
import com.darkline.phone.screening.ScreeningAction
import com.darkline.phone.screening.ScreeningDecision
import com.darkline.phone.screening.ScreeningEvent
import com.darkline.phone.screening.ScreeningReason
import com.darkline.phone.screening.ScreeningRule
import com.darkline.phone.screening.ScreeningStore
import com.darkline.phone.screening.ScreeningTarget
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Android storage/Keystore tests: isolated synthetic prefs, files and records only. */
@RunWith(AndroidJUnit4::class)
class BackupRecoveryInstrumentationTest {
    private val target get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun emulatorOnly() {
        assumeTrue("Backup fixtures require a disposable Android emulator",
            Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
    }

    @Test fun v2SettingsRoundTripMergesWithoutCredentialsOrAudit() = synchronized(PhoneBackup) {
        Fixture(target).use { source ->
            Fixture(target).use { destination ->
                val old = MediaPreferences(source.context)
                old.themeMode = "dark"; old.answeringDelaySeconds = 25
                old.recordAll = false; old.recordNumbers = setOf(SOURCE)
                old.answeringExceptions = setOf(SOURCE)
                old.autoRecordSip = true; old.answeringEnabled = true
                old.retentionDays = 3; old.archiveLock = true
                assertTrue(old.prefs.edit().putString("fixture-secret", SECRET).commit())
                assertTrue(ScreeningStore.addRule(source.context, rule("shared", SOURCE, ScreeningAction.REJECT)))
                assertTrue(ScreeningStore.addRule(source.context, rule("incoming-only", AUDIT, ScreeningAction.REJECT)))
                assertTrue(ScreeningStore.setLabel(source.context, SOURCE, "Fixture imported label"))
                ScreeningStore.append(source.context, event(AUDIT, "SOURCE_AUDIT_CANARY"))

                val current = MediaPreferences(destination.context)
                current.themeMode = "light"; current.answeringDelaySeconds = 10
                current.recordAll = true; current.recordNumbers = setOf(DEST)
                current.answeringExceptions = setOf(DEST)
                current.autoRecordSip = true; current.answeringEnabled = true
                current.retentionDays = 10; current.archiveLock = false
                assertTrue(current.prefs.edit().putString("fixture-secret", "DEST_KEEP_CANARY").commit())
                assertTrue(ScreeningStore.addRule(destination.context, rule("shared", SOURCE, ScreeningAction.ALLOW)))
                assertTrue(ScreeningStore.addRule(destination.context, rule("dest-only", DEST, ScreeningAction.REJECT)))
                assertTrue(ScreeningStore.setLabel(destination.context, SOURCE, "Fixture old label"))
                assertTrue(ScreeningStore.setLabel(destination.context, DEST, "Fixture destination label"))
                ScreeningStore.append(destination.context, event(DEST, "DEST_AUDIT_CANARY"))
                val priorAudit = ScreeningStore.snapshot(destination.context).events

                val file = source.sharedFile("settings.dlpb")
                val uri = source.uri(file)
                withSecret { PhoneBackup.export(source.context, uri, it) }
                val clear = withSecret { readV2Manifest(file, it) }
                assertEquals(2, clear.getInt("schema"))
                assertFalse(clear.toString().contains(SECRET))
                assertFalse(clear.toString().contains("SOURCE_AUDIT_CANARY"))
                assertFalse(clear.toString().contains(AUDIT))
                val storedSettings = clear.getJSONObject("media")
                listOf("sip_auto_record", "answering_enabled", "retention_days", "archive_lock",
                    "fixture-secret").forEach { assertFalse(storedSettings.has(it)) }
                assertEquals(0, clear.getJSONArray("recordings").length())
                assertFalse(file.readBytes().toString(Charsets.UTF_8).contains("Fixture imported label"))

                val preview = withSecret { PhoneBackup.preview(destination.context, uri, it) }
                val staged = requireNotNull(preview.stage)
                preview.use {
                    assertTrue(staged.file.isFile)
                    assertEquals("light", current.themeMode)
                    assertEquals(ScreeningAction.ALLOW, ScreeningStore.snapshot(destination.context).rules.first { r -> r.id == "shared" }.action)
                    assertEquals(2, it.ruleCount); assertEquals(1, it.labelCount)
                    assertEquals(0, it.recordingCount)
                    assertEquals(PhoneBackup.RestoreResult(0, 0), PhoneBackup.restore(destination.context, it))
                }
                assertFalse(staged.file.exists()); assertTrue(staged.secret.key.all { it == 0.toByte() })
                assertEquals("dark", current.themeMode); assertEquals(25, current.answeringDelaySeconds)
                assertFalse(current.recordAll)
                assertEquals(setOf(SOURCE, DEST), current.recordNumbers)
                assertEquals(setOf(SOURCE, DEST), current.answeringExceptions)
                assertFalse(current.autoRecordSip); assertFalse(current.answeringEnabled)
                assertEquals(10, current.retentionDays); assertFalse(current.archiveLock)
                assertEquals("DEST_KEEP_CANARY", current.prefs.getString("fixture-secret", null))
                val recovered = ScreeningStore.snapshot(destination.context)
                assertEquals(setOf("shared", "dest-only", "incoming-only"), recovered.rules.map { it.id }.toSet())
                assertFalse(recovered.rules.first { it.id == "incoming-only" }.enabled)
                assertTrue(recovered.rules.first { it.id == "dest-only" }.enabled)
                assertEquals(ScreeningAction.ALLOW, recovered.rules.first { it.id == "shared" }.action)
                assertEquals("Fixture old label", recovered.labels[SOURCE])
                assertEquals("Fixture destination label", recovered.labels[DEST])
                assertEquals(priorAudit, recovered.events)
                assertFalse(PortableBackupRecovery.hasPending(destination.context))
                assertEquals(0L, PortableBackupRecovery.epoch() % 2L)
            }
        }
    }

    @Test fun v3ShortcutsOptInAndRestoreKeepsOccupiedSlots() = synchronized(PhoneBackup) {
        Fixture(target).use { source ->
            Fixture(target).use { destination ->
                val sourceSpeed = SpeedDialStore(source.context)
                val destSpeed = SpeedDialStore(destination.context)
                assertTrue(sourceSpeed.put("2", SOURCE))
                assertTrue(sourceSpeed.put("3", AUDIT))
                assertTrue(destSpeed.put("2", DEST))
                val file = source.sharedFile("speed.dlpb")
                val uri = source.uri(file)
                withSecret { PhoneBackup.exportWithOptions(source.context, uri, it, includeShortcuts = true) }
                assertEquals(3, withSecret { readV2Manifest(file, it) }.getInt("schema"))
                assertFalse(file.readBytes().toString(Charsets.UTF_8).contains(SOURCE))
                withSecret { PhoneBackup.preview(destination.context, uri, it) }.use {
                    assertEquals(2, it.shortcutCount)
                    PhoneBackup.restore(destination.context, it)
                }
                assertEquals(mapOf("2" to DEST), destSpeed.exportPortable())
                withSecret { PhoneBackup.preview(destination.context, uri, it) }.use {
                    PhoneBackup.restoreWithOptions(destination.context, it,
                        options = PhoneBackup.RestoreOptions(importShortcuts = true))
                }
                assertEquals(mapOf("2" to DEST, "3" to AUDIT), destSpeed.exportPortable())
            }
        }
    }

    @Test fun corruptWrongPasswordAndTruncatedContainersNeverApplyOrLeaveStage() = synchronized(PhoneBackup) {
        Fixture(target).use { source ->
            Fixture(target).use { destination ->
                val current = MediaPreferences(destination.context)
                current.themeMode = "amoled"
                assertTrue(ScreeningStore.addRule(destination.context, rule("keep", DEST, ScreeningAction.ALLOW)))
                val beforeRules = ScreeningStore.exportRules(destination.context)
                val original = source.sharedFile("original.dlpb")
                withSecret { PhoneBackup.export(source.context, source.uri(original), it) }
                val bytes = original.readBytes()
                val wrong = "wrong synthetic passphrase".toCharArray()
                try {
                    expectFailure { PhoneBackup.preview(destination.context, source.uri(original), wrong).close() }
                } finally { wrong.fill('\u0000') }
                listOf(
                    bytes.copyOf().apply { this[40] = (this[40].toInt() xor 1).toByte() },
                    bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0x23),
                ).forEachIndexed { index, corrupted ->
                    val bad = source.sharedFile("corrupted-$index.dlpb").also { it.writeBytes(corrupted) }
                    withSecret { password ->
                        expectFailure { PhoneBackup.preview(destination.context, source.uri(bad), password).close() }
                    }
                    assertNoStage(destination.context)
                }
                assertEquals("amoled", current.themeMode)
                assertEquals(beforeRules, ScreeningStore.exportRules(destination.context))
                assertFalse(PortableBackupRecovery.hasPending(destination.context))
                // Restore re-authenticates the private staged copy, not merely its manifest.
                val preview = withSecret { PhoneBackup.preview(destination.context, source.uri(original), it) }
                preview.use {
                    val staged = requireNotNull(it.stage)
                    val modified = staged.file.readBytes()
                    modified[modified.lastIndex] = (modified.last().toInt() xor 1).toByte()
                    staged.file.writeBytes(modified)
                    expectFailure { PhoneBackup.restore(destination.context, it) }
                    assertEquals("amoled", current.themeMode)
                    assertEquals(beforeRules, ScreeningStore.exportRules(destination.context))
                    assertFalse(PortableBackupRecovery.hasPending(destination.context))
                }
                assertNoStage(destination.context)
            }
        }
    }

    @Test fun archiveContainerCanBeRestoredAsSettingsOnlyAndExistingAudioSurvives() = synchronized(PhoneBackup) {
        Fixture(target).use { fixture ->
            val archive = RecordingArchive(fixture.context)
            val wav = syntheticWav()
            val existing = commitAudio(archive, "Synthetic preserved recording", wav)
            val file = fixture.sharedFile("with-audio.dlpb")
            val manifest = JSONObject().put("schema", 2)
                .put("media", JSONObject().put("theme_mode", "dark"))
                .put("rules", ScreeningStore.exportRules(fixture.context))
                .put("recordings", JSONArray().put(JSONObject()
                    .put("id", UUID.randomUUID().toString()).put("displayName", "Synthetic incoming recording")
                    .put("recordedAt", System.currentTimeMillis()).put("durationMs", 1_000)
                    .put("source", "import").put("mimeType", "audio/wav").put("sizeBytes", wav.size).put("favorite", true)))
            withSecret { password -> writeV2(file, manifest, wav, password) }
            withSecret { password ->
                PhoneBackup.preview(fixture.context, fixture.uri(file), password).use { preview ->
                    assertEquals(1, preview.recordingCount); assertEquals(wav.size.toLong(), preview.recordingBytes)
                    // No credential session is faked; omit it intentionally for settings-only import.
                    assertEquals(PhoneBackup.RestoreResult(0, 0), PhoneBackup.restore(fixture.context, preview))
                }
            }
            assertEquals("dark", MediaPreferences(fixture.context).themeMode)
            assertEquals(listOf(existing), archive.listEntries().map { it.id })
            assertArrayEquals(wav, ByteArrayOutputStream().also { archive.export(existing, it) }.toByteArray())
            assertNoStage(fixture.context); assertFalse(PortableBackupRecovery.hasPending(fixture.context))
        }
    }

    @Test fun legacyCallArchivesRemainReadableExportableAndExplicitlyRemovable() = synchronized(PhoneBackup) {
        Fixture(target).use { fixture ->
            val archive = RecordingArchive(fixture.context)
            val wav = syntheticWav()
            val priorCall = commitAudio(archive, "Synthetic legacy call", wav, "sip")
            val priorMessage = commitAudio(archive, "Synthetic legacy message", wav, "answering")
            val priorGreeting = commitAudio(archive, "Synthetic legacy greeting", wav, "greeting")
            val reopened = RecordingArchive(fixture.context)
            val entries = reopened.listEntries().associateBy { it.id }
            assertEquals("sip", entries[priorCall]?.source)
            assertEquals("answering", entries[priorMessage]?.source)
            assertEquals("greeting", entries[priorGreeting]?.source)
            for (id in listOf(priorCall, priorMessage, priorGreeting)) {
                assertArrayEquals(wav, ByteArrayOutputStream().also { reopened.export(id, it) }.toByteArray())
            }
            // Legacy metadata remains readable in backup previews. No authenticated
            // archive session is faked; settings-only restore preserves existing audio.
            val file = fixture.sharedFile("legacy-audio.dlpb")
            val manifest = JSONObject().put("schema", 2)
                .put("media", JSONObject().put("theme_mode", "dark"))
                .put("rules", ScreeningStore.exportRules(fixture.context))
                .put("recordings", JSONArray().put(JSONObject()
                    .put("id", UUID.randomUUID().toString()).put("displayName", "Synthetic legacy archive")
                    .put("recordedAt", System.currentTimeMillis()).put("durationMs", 1_000)
                    .put("source", "sip").put("mimeType", "audio/wav").put("sizeBytes", wav.size).put("favorite", true)))
            withSecret { password -> writeV2(file, manifest, wav, password) }
            withSecret { password ->
                PhoneBackup.preview(fixture.context, fixture.uri(file), password).use { preview ->
                    assertEquals("sip", preview.recordings.single().source)
                    assertEquals(PhoneBackup.RestoreResult(0, 0), PhoneBackup.restore(fixture.context, preview))
                }
            }
            assertEquals(setOf(priorCall, priorMessage, priorGreeting), reopened.listEntries().map { it.id }.toSet())
            assertTrue(reopened.delete(priorCall))
            assertEquals(setOf(priorMessage, priorGreeting), reopened.listEntries().map { it.id }.toSet())
            assertArrayEquals(wav, ByteArrayOutputStream().also { reopened.export(priorMessage, it) }.toByteArray())
        }
    }

    @Test fun archivedMessageStatusPersistsAndOldBackupDefaultsUnread() = synchronized(PhoneBackup) {
        Fixture(target).use { fixture ->
            val archive = RecordingArchive(fixture.context)
            val wav = syntheticWav()
            val file = fixture.sharedFile("synthetic-voicemail.wav").apply { writeBytes(wav) }
            val message = archive.importDocument(fixture.uri(file), asMessage = true)
            val ordinary = archive.importDocument(fixture.uri(file))
            assertEquals("answering", message.source)
            assertEquals("import", ordinary.source)
            assertFalse(message.listened)
            assertFalse(archive.setMessageListened(ordinary.id, true) {})
            assertThrows(IllegalStateException::class.java) {
                archive.setMessageListened(message.id, true) { error("locked") }
            }
            assertFalse(archive.listEntries().single { it.id == message.id }.listened)
            assertTrue(archive.setMessageListened(message.id, true) {})
            val reopened = RecordingArchive(fixture.context)
            assertTrue(reopened.listEntries().single { it.id == message.id }.listened)
            reopened.setFavorite(message.id, true)
            assertTrue(reopened.listEntries().single { it.id == message.id }.listened)
            assertArrayEquals(wav, ByteArrayOutputStream().also { reopened.export(message.id, it) }.toByteArray())
            assertTrue(reopened.setMessageListened(message.id, false) {})
            assertFalse(RecordingArchive(fixture.context).listEntries().single { it.id == message.id }.listened)
            // An optional v2 manifest field carries read state; older exports omit it.
            for (withState in listOf(false, true)) {
                val backup = fixture.sharedFile("message-${withState}.dlpb")
                val item = JSONObject().put("id", UUID.randomUUID().toString()).put("displayName", "Synthetic message")
                    .put("recordedAt", 1_000).put("durationMs", 1_000).put("source", "answering")
                    .put("mimeType", "audio/wav").put("sizeBytes", wav.size).put("favorite", false)
                if (withState) item.put("listened", true)
                val manifest = JSONObject().put("schema", 2)
                    .put("media", JSONObject()).put("rules", ScreeningStore.exportRules(fixture.context))
                    .put("recordings", JSONArray().put(item))
                withSecret { password -> writeV2(backup, manifest, wav, password) }
                withSecret { password ->
                    PhoneBackup.preview(fixture.context, fixture.uri(backup), password).use { preview ->
                        assertEquals(withState, preview.recordings.single().listened)
                    }
                }
            }
            assertTrue(reopened.delete(message.id))
            assertFalse(reopened.setMessageListened(message.id, true) {})
            assertEquals(listOf(ordinary.id), reopened.listEntries().map { it.id })
        }
    }

    @Test fun realJournalRollbackRevertsConfigurationAndOnlyDeletesNewAudio() = synchronized(PhoneBackup) {
        Fixture(target).use { fixture ->
            val ctx = fixture.context
            val prefs = MediaPreferences(ctx)
            prefs.themeMode = "amoled"; prefs.recordNumbers = setOf(DEST)
            prefs.answeringExceptions = setOf(DEST); prefs.autoRecordSip = true; prefs.answeringEnabled = true
            assertTrue(ScreeningStore.addRule(ctx, rule("prior", DEST, ScreeningAction.ALLOW)))
            assertTrue(ScreeningStore.setLabel(ctx, DEST, "Prior fixture label"))
            ScreeningStore.append(ctx, event(DEST, "AUDIT_BEFORE"))
            val originalRules = ScreeningStore.exportRules(ctx)
            val originalNumbers = prefs.exportPortableNumberSets()
            val speed = SpeedDialStore(ctx)
            assertTrue(speed.put("2", DEST))
            val originalShortcuts = speed.exportPortable()

            val audio = RecordingArchive(ctx)
            val wav = syntheticWav()
            val originalRecording = commitAudio(audio, "Original synthetic recording", wav)
            // Model journal-listed, already published fixture; not a positive credential test.
            val newRecording = commitAudio(audio, "Incomplete restore synthetic recording", wav)
            val epochBefore = PortableBackupRecovery.epoch()
            val journal = PortableBackupRecovery.begin(ctx)
            try {
                assertTrue(PortableBackupRecovery.hasPending(ctx))
                assertTrue(PortableBackupRecovery.epoch() > epochBefore)
                assertEquals(1L, PortableBackupRecovery.epoch() % 2L)
                journal.beforePublish(newRecording)
                val keys = setOf("theme_mode", "answering_delay_s", "sip_auto_record", "answering_enabled")
                val old = prefs.prefs.all.filterKeys { it in keys }.filterValues { it != null }.mapValues { it.value!! }
                journal.beforeConfig(PortableBackupRecovery.Configuration(keys, old, originalNumbers, originalRules, originalShortcuts))
                assertTrue(prefs.prefs.edit().putString("theme_mode", "light").putInt("answering_delay_s", 55)
                    .putBoolean("sip_auto_record", false).putBoolean("answering_enabled", false).commit())
                prefs.restorePortableNumberSets(originalNumbers.mapValues { setOf(SOURCE) })
                assertTrue(speed.restorePortableSnapshot(mapOf("2" to SOURCE, "3" to AUDIT)))
                val incomingRules = JSONObject().put("version", 1).put("rules",
                    JSONArray().put(JSONObject().put("id", "new-rule").put("label", "New fixture rule")
                        .put("action", "REJECT").put("target", "EXACT").put("pattern", SOURCE).put("enabled", true)))
                    .put("labels", JSONObject().put(DEST, "Modified label").put(SOURCE, "New label"))
                assertTrue(ScreeningStore.restoreRules(ctx, incomingRules.toString()))
                ScreeningStore.append(ctx, event(SOURCE, "AUDIT_DURING"))
                val audit = ScreeningStore.snapshot(ctx).events
                val crashedEpoch = PortableBackupRecovery.epoch()

                // Real disk-backed Android Keystore journal, left uncommitted.
                assertTrue(PhoneBackup.reconcileInterruptedRestore(ctx))
                assertFalse(PortableBackupRecovery.hasPending(ctx))
                assertEquals(PortableBackupRecovery.RecoveryStatus.IDLE, PortableBackupRecovery.status.value)
                assertEquals(0L, PortableBackupRecovery.epoch() % 2L)
                assertTrue(PortableBackupRecovery.epoch() > crashedEpoch)
                assertEquals("amoled", prefs.themeMode); assertFalse(prefs.prefs.contains("answering_delay_s"))
                assertTrue(prefs.autoRecordSip); assertTrue(prefs.answeringEnabled)
                assertEquals(originalNumbers, prefs.exportPortableNumberSets())
                assertEquals(originalShortcuts, speed.exportPortable())
                assertEquals(originalRules, ScreeningStore.exportRules(ctx))
                assertEquals(audit, ScreeningStore.snapshot(ctx).events)
                assertEquals(listOf(originalRecording), audio.listEntries().map { it.id })
                assertArrayEquals(wav, ByteArrayOutputStream().also { audio.export(originalRecording, it) }.toByteArray())
                assertTrue(PhoneBackup.reconcileInterruptedRestore(ctx)) // idempotent
            } finally { PhoneBackup.reconcileInterruptedRestore(ctx) }
        }
    }

    @Test fun tamperedDeviceJournalPreservedAndCommittedStateSurvives() = synchronized(PhoneBackup) {
        Fixture(target).use { fixture ->
            val ctx = fixture.context
            val media = MediaPreferences(ctx)
            media.themeMode = "light"
            val originalRules = ScreeningStore.exportRules(ctx)
            val journal = PortableBackupRecovery.begin(ctx)
            journal.beforeConfig(PortableBackupRecovery.Configuration(
                setOf("theme_mode"), mapOf("theme_mode" to "light"), null, originalRules))
            assertTrue(media.prefs.edit().putString("theme_mode", "dark").commit())
            val file = File(ctx.noBackupFilesDir, "darkline-portable-restore.journal")
            val authentic = file.readBytes()
            assertFalse(authentic.toString(Charsets.UTF_8).contains("theme_mode"))
            val tampered = authentic.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            file.writeBytes(tampered)
            try {
                assertFalse(PhoneBackup.reconcileInterruptedRestore(ctx))
                assertTrue(PortableBackupRecovery.hasPending(ctx))
                assertEquals(PortableBackupRecovery.RecoveryStatus.FAILED, PortableBackupRecovery.status.value)
                assertArrayEquals(tampered, file.readBytes())
                assertEquals("dark", media.themeMode) // no unauthenticated rollback
                // Repair only our synthetic test file, then verify exact authenticated old state.
                file.writeBytes(authentic)
                assertTrue(PhoneBackup.reconcileInterruptedRestore(ctx))
                assertEquals("light", media.themeMode)
                val committed = PortableBackupRecovery.begin(ctx)
                committed.beforeConfig(PortableBackupRecovery.Configuration(setOf("theme_mode"),
                    mapOf("theme_mode" to "light"), null, originalRules))
                assertTrue(media.prefs.edit().putString("theme_mode", "dark").commit())
                committed.commit()
                assertTrue(PhoneBackup.reconcileInterruptedRestore(ctx))
                assertEquals("dark", media.themeMode)
                assertFalse(PortableBackupRecovery.hasPending(ctx))
            } finally {
                if (file.exists()) { file.writeBytes(authentic); PhoneBackup.reconcileInterruptedRestore(ctx) }
            }
        }
    }

    private fun readV2Manifest(file: File, password: CharArray): JSONObject {
        val secret = file.inputStream().use { BackupStreamCipher.open(it, password) }
        return secret.use {
            file.inputStream().use { source ->
                BackupStreamCipher.reader(source, it).use { plaintext ->
                    val input = DataInputStream(plaintext)
                    val length = input.readInt()
                    assertTrue(length in 1..BackupCipher.maxPayload)
                    val bytes = ByteArray(length).also(input::readFully)
                    try {
                        val json = JSONObject(bytes.toString(Charsets.UTF_8))
                        assertEquals(-1, input.read())
                        json
                    } finally { bytes.fill(0) }
                }
            }
        }
    }

    private fun writeV2(file: File, manifest: JSONObject, audio: ByteArray, password: CharArray) {
        val bytes = manifest.toString().toByteArray()
        try {
            BackupStreamCipher.create(password).use { secret ->
                file.outputStream().use { target ->
                    BackupStreamCipher.writer(target, secret).use { writer ->
                        DataOutputStream(writer).apply { writeInt(bytes.size); write(bytes); write(audio) }
                        writer.finish()
                    }
                }
            }
        } finally { bytes.fill(0) }
    }

    private fun commitAudio(archive: RecordingArchive, name: String, wav: ByteArray, source: String = "import"): String {
        val file = archive.newTemporaryFile("wav")
        return try {
            file.writeBytes(wav)
            archive.commitTemporary(file, name, source = source, mimeType = "audio/wav").id
        } finally { file.delete() }
    }

    private fun syntheticWav(): ByteArray {
        val pcm = ByteArray(16_000 * 2) // one second of synthetic silence, not a call
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeBytes("RIFF"); writeInt(Integer.reverseBytes(36 + pcm.size)); writeBytes("WAVE")
            writeBytes("fmt "); writeInt(Integer.reverseBytes(16))
            writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            writeShort(java.lang.Short.reverseBytes(1.toShort()).toInt())
            writeInt(Integer.reverseBytes(16_000)); writeInt(Integer.reverseBytes(32_000))
            writeShort(java.lang.Short.reverseBytes(2.toShort()).toInt())
            writeShort(java.lang.Short.reverseBytes(16.toShort()).toInt())
            writeBytes("data"); writeInt(Integer.reverseBytes(pcm.size)); write(pcm)
        }
        return bytes.toByteArray()
    }

    private fun rule(id: String, number: String, action: ScreeningAction) =
        ScreeningRule(id, "Synthetic $id", action, ScreeningTarget.EXACT, number)

    private fun event(number: String, label: String) =
        ScreeningEvent(Instant.now(), number, ScreeningDecision(ScreeningAction.ALLOW, ScreeningReason.DEFAULT, null, label))

    private fun assertNoStage(context: Context) =
        assertTrue(File(context.cacheDir, "darkline-backup-stage").listFiles().isNullOrEmpty())

    private fun expectFailure(action: () -> Unit) {
        val error = assertThrows(BackupCipher.InvalidBackup::class.java) { action() }
        assertEquals(BackupCipher.InvalidBackup.Kind.INTEGRITY, error.kind)
    }

    private inline fun <T> withSecret(action: (CharArray) -> T): T {
        val password = "instrumentation-only non-secret passphrase".toCharArray()
        return try { action(password) } finally { password.fill('\u0000') }
    }

    private class Fixture(private val target: Context) : AutoCloseable {
        private val id = UUID.randomUUID().toString()
        private val root = File(target.cacheDir, "darkline-backup-instrumentation-$id").apply { check(mkdir()) }
        private val prefNames = mutableSetOf<String>()
        private val privateData = File(root, "private").apply { check(mkdir()) }
        private val cache = File(root, "cache").apply { check(mkdir()) }
        private val shared = File(File(target.cacheDir, "darkline-updates"), "backup-test-$id").apply { check(mkdirs()) }
        val context: Context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = privateData
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                val fixtureName = "dl.backup.test.$id.$name"
                prefNames.add(fixtureName)
                return target.getSharedPreferences(fixtureName, Context.MODE_PRIVATE)
            }
        }
        fun sharedFile(name: String): File = File(shared, name).also { check(it.createNewFile()) }
        fun uri(file: File): Uri = FileProvider.getUriForFile(target, "${target.packageName}.updates", file)
        override fun close() {
            if (PortableBackupRecovery.hasPending(context)) {
                if (!PhoneBackup.reconcileInterruptedRestore(context)) {
                    // Only our own isolated fixture is discarded even if a failed assertion
                    // left it corrupted. Never remove a real application's pending journal.
                    val file = File(privateData, "darkline-portable-restore.journal")
                    listOf(file, File(file.path + ".new"), File(file.path + ".bak")).forEach(File::delete)
                    PhoneBackup.reconcileInterruptedRestore(context)
                }
            }
            prefNames.forEach { target.deleteSharedPreferences(it) }
            root.deleteRecursively(); shared.deleteRecursively()
        }
    }

    companion object {
        private const val SOURCE = "+12025550101"
        private const val DEST = "+12025550102"
        private const val AUDIT = "+12025550103"
        private const val SECRET = "never-export-synthetic-credential-canary"
    }
}
