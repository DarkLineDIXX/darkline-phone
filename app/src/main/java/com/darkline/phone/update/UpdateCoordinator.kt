// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason

import android.content.Context
import android.content.Intent
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class CheckOutcome { AVAILABLE, CURRENT, NO_STABLE, ERROR }
internal data class UpdateCheckRecord(val time: Long, val outcome: CheckOutcome)

/** Records only the actual completed GitHub check, without storing network URLs or user identifiers. */
internal object UpdateHistory {
    private const val PREFS = "darkline_update_history"
    @Synchronized fun read(context: Context): UpdateCheckRecord? = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val t = prefs.getLong("checked_at", 0L)
        val outcome = CheckOutcome.entries.singleOrNull { it.name == prefs.getString("outcome", null) }
        if (t > 0 && outcome != null) UpdateCheckRecord(t, outcome) else null
    }.getOrNull()

    @Synchronized fun completed(context: Context, outcome: CheckOutcome): UpdateCheckRecord {
        val record = UpdateCheckRecord(System.currentTimeMillis(), outcome)
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong("checked_at", record.time).putString("outcome", record.outcome.name).apply()
        }
        DiagnosticRuntime.operation(DiagnosticEvent.UPDATE_CHECK).mark(DiagnosticStage.RESULT,
            if (outcome == CheckOutcome.ERROR) DiagnosticOutcome.FAILED else DiagnosticOutcome.OK,
            if (outcome == CheckOutcome.ERROR) DiagnosticReason.UNKNOWN else null,
            capability = outcome == CheckOutcome.AVAILABLE)
        return record
    }
}

internal enum class UpdatePhase {
    Restoring, Idle, Checking, Available, Current, NoStable, Downloading, Verifying,
    Verified, Cancelling, Removing, Permission, PreparingInstaller, InstallerHandoff, CheckError, DownloadError, InstallError
}
internal enum class UpdateNotice { NONE, CANCELLED, CACHE_INVALID, CACHE_NOT_SAVED, VERIFIED, INSTALL_PERMISSION, INSTALLER_HANDOFF, REMOVE_FAILED }

internal data class UpdateScreenState(
    val phase: UpdatePhase = UpdatePhase.Restoring,
    val release: UpdateClient.Release? = null,
    val verified: UpdateClient.VerifiedApk? = null,
    val progress: Int = -1,
    val lastCheck: UpdateCheckRecord? = null,
    val failure: UpdateClient.FailureKind? = null,
    val notice: UpdateNotice = UpdateNotice.NONE,
) {
    val busy: Boolean get() = phase in setOf(UpdatePhase.Restoring, UpdatePhase.Checking,
        UpdatePhase.Downloading, UpdatePhase.Verifying, UpdatePhase.Cancelling, UpdatePhase.Removing, UpdatePhase.PreparingInstaller)
    val cancellable: Boolean get() = phase == UpdatePhase.Checking || phase == UpdatePhase.Downloading || phase == UpdatePhase.Verifying
}

private data class CachedUpdate(val name: String, val hash: String, val tag: String)
private object UpdateCacheRecord {
    private const val PREFS = "darkline_update_cached"
    fun hasLocator(context: Context): Boolean = runCatching {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.contains("name") || prefs.contains("hash") || prefs.contains("tag")
    }.getOrDefault(true)

    fun read(context: Context): CachedUpdate? = runCatching {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val record = CachedUpdate(
            p.getString("name", null) ?: return null,
            p.getString("hash", null) ?: return null,
            p.getString("tag", null) ?: return null,
        )
        record.takeIf { UpdateCachePolicy.validDescriptor(it.name, it.hash, it.tag) }
    }.getOrNull()

    fun save(context: Context, verified: UpdateClient.VerifiedApk): Boolean = runCatching {
        require(UpdateCachePolicy.validDescriptor(verified.file.name, verified.sha256, verified.tag))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("name", verified.file.name).putString("hash", verified.sha256).putString("tag", verified.tag).commit()
    }.getOrDefault(false)

    fun clear(context: Context) {
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit() }
    }
}

/**
 * One process-local coordinator for both update entry points. User-initiated operations
 * survive rotation and navigation, but no WorkManager/foreground service/alarm is added.
 * A killed process never restarts a download. Verified cache locators are revalidated
 * before presenting a restored APK; a persisted flag can never authorize installation.
 * All public UI mutation methods are called on the main thread.
 */
internal object UpdateCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(UpdateScreenState())
    val state = mutableState.asStateFlow()
    private var operation: Job? = null
    private var generation = 0L
    private var initialized = false

    fun prepare(context: Context, requestCheck: Boolean) {
        val app = context.applicationContext
        if (initialized) {
            readHistory(app)
            if (requestCheck && !mutableState.value.busy && mutableState.value.verified == null) check(app)
            return
        }
        initialized = true
        mutableState.value = UpdateScreenState(phase = UpdatePhase.Restoring)
        val token = ++generation
        operation = scope.launch {
            var restored: UpdateClient.VerifiedApk? = null
            var invalid = false
            var history: UpdateCheckRecord? = null
            try {
                withContext(Dispatchers.IO) {
                    history = UpdateHistory.read(app)
                    val descriptor = UpdateCacheRecord.read(app)
                    invalid = descriptor == null && UpdateCacheRecord.hasLocator(app)
                    if (descriptor != null) {
                        restored = runCatching {
                            UpdateClient.restoreVerified(app, descriptor.name, descriptor.hash, descriptor.tag)
                        }.getOrNull()
                        invalid = restored == null
                    }
                    if (restored == null) UpdateCacheRecord.clear(app)
                    // No operation is running while this initial cleanup takes place.
                    runCatching { UpdateClient.removeOrphanedStages(app, restored?.file?.name) }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                invalid = true
            }
            if (token != generation) return@launch
            mutableState.value = UpdateScreenState(
                phase = if (restored == null) UpdatePhase.Idle else UpdatePhase.Verified,
                verified = restored, lastCheck = history,
                notice = if (invalid) UpdateNotice.CACHE_INVALID else if (restored != null) UpdateNotice.VERIFIED else UpdateNotice.NONE,
            )
            // Notification tap is explicit permission to check metadata, never to download.
            if (requestCheck && restored == null) check(app)
        }
    }

    fun readHistory(context: Context) {
        val app = context.applicationContext
        val expectedGeneration = generation
        val expectedRecord = mutableState.value.lastCheck
        scope.launch {
            val record = withContext(Dispatchers.IO) { UpdateHistory.read(app) }
            // Do not let a slow read overwrite a newer completed check. A clock rollback
            // must not suppress the latest actual check written to the local record.
            val current = mutableState.value
            if (record != null && generation == expectedGeneration && current.lastCheck == expectedRecord)
                mutableState.value = current.copy(lastCheck = record)
        }
    }

    fun check(context: Context) {
        val app = context.applicationContext
        val current = mutableState.value
        if (!initialized || current.busy || current.verified != null) return
        val token = ++generation
        mutableState.value = current.copy(phase = UpdatePhase.Checking, release = null, failure = null,
            progress = -1, notice = UpdateNotice.NONE)
        operation = scope.launch {
            try {
                val (latest, installed) = withContext(Dispatchers.IO) {
                    UpdateClient.latestRelease() to (UpdateClient.installedVersion(app) ?: throw UpdateClient.Failure(UpdateClient.FailureKind.VERSION))
                }
                val phase = if (latest == null) UpdatePhase.NoStable
                else {
                    val candidate = ReleaseVersion.parse(latest.tag) ?: throw UpdateClient.Failure(UpdateClient.FailureKind.VERSION)
                    if (candidate > installed) UpdatePhase.Available else UpdatePhase.Current
                }
                val result = when(phase) {
                    UpdatePhase.NoStable -> CheckOutcome.NO_STABLE
                    UpdatePhase.Available -> CheckOutcome.AVAILABLE
                    else -> CheckOutcome.CURRENT
                }
                val record = withContext(Dispatchers.IO) { UpdateHistory.completed(app, result) }
                if (token == generation)
                    mutableState.value = mutableState.value.copy(phase = phase, release = latest.takeIf { phase == UpdatePhase.Available },
                        lastCheck = record, notice = UpdateNotice.NONE)
            } catch (cancel: CancellationException) {
                if (token == generation) mutableState.value = mutableState.value.copy(phase = UpdatePhase.Idle, notice = UpdateNotice.CANCELLED)
                throw cancel
            } catch (e: Exception) {
                val record = withContext(Dispatchers.IO) { UpdateHistory.completed(app, CheckOutcome.ERROR) }
                if (token == generation) mutableState.value = mutableState.value.copy(phase = UpdatePhase.CheckError,
                    lastCheck = record, failure = (e as? UpdateClient.Failure)?.kind)
            } finally {
                if (token == generation && mutableState.value.phase == UpdatePhase.Cancelling)
                    mutableState.value = mutableState.value.copy(phase = UpdatePhase.Idle, notice = UpdateNotice.CANCELLED)
            }
        }
    }

    fun download(context: Context) {
        val app = context.applicationContext
        val current = mutableState.value
        val release = current.release ?: return
        val asset = release.apk ?: return
        if (current.busy || current.verified != null || (asset.digest == null && release.checksumAsset == null)) return
        val token = ++generation
        mutableState.value = current.copy(phase = UpdatePhase.Downloading, progress = 0, failure = null, notice = UpdateNotice.NONE)
        operation = scope.launch {
            val staged = AtomicReference<UpdateClient.VerifiedApk?>(null)
            try {
                val (result, persisted) = withContext(Dispatchers.IO) {
                    val job = coroutineContext
                    val verified = UpdateClient.downloadAndVerify(app, release, { percentage ->
                        scope.launch {
                            if (token == generation && mutableState.value.phase == UpdatePhase.Downloading)
                                mutableState.value = mutableState.value.copy(progress = percentage.coerceIn(0, 100))
                        }
                    }, { job.ensureActive() }, {
                        scope.launch {
                            if (token == generation && mutableState.value.phase == UpdatePhase.Downloading)
                                mutableState.value = mutableState.value.copy(phase = UpdatePhase.Verifying, progress = -1)
                        }
                    })
                    staged.set(verified)
                    job.ensureActive()
                    verified to UpdateCacheRecord.save(app, verified)
                }
                if (token == generation) mutableState.value = mutableState.value.copy(phase = UpdatePhase.Verified,
                    verified = result, progress = -1, notice = if (persisted) UpdateNotice.VERIFIED else UpdateNotice.CACHE_NOT_SAVED)
            } catch (cancel: CancellationException) {
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) {
                        staged.get()?.let { runCatching { UpdateClient.removeCached(app, it) } }
                        UpdateCacheRecord.clear(app)
                        runCatching { UpdateClient.removeOrphanedStages(app, null) }
                    }
                }
                if (token == generation) mutableState.value = mutableState.value.copy(phase = UpdatePhase.Available,
                    progress = -1, notice = UpdateNotice.CANCELLED)
                throw cancel
            } catch (e: Exception) {
                withContext(Dispatchers.IO) {
                    staged.get()?.let { runCatching { UpdateClient.removeCached(app, it) } }
                    UpdateCacheRecord.clear(app)
                }
                if (token == generation) mutableState.value = mutableState.value.copy(phase = UpdatePhase.DownloadError,
                    progress = -1, failure = (e as? UpdateClient.Failure)?.kind)
            } finally {
                if (token == generation && mutableState.value.phase == UpdatePhase.Cancelling)
                    mutableState.value = mutableState.value.copy(phase = UpdatePhase.Available, progress = -1, notice = UpdateNotice.CANCELLED)
            }
        }
    }

    fun cancel() {
        val current = mutableState.value
        if (!current.cancellable) return
        mutableState.value = current.copy(phase = UpdatePhase.Cancelling)
        operation?.cancel()
    }

    fun discard(context: Context) {
        val app = context.applicationContext
        val current = mutableState.value
        val verified = current.verified ?: return
        if (current.busy) return
        val token = ++generation
        mutableState.value = current.copy(phase = UpdatePhase.Removing, notice = UpdateNotice.NONE)
        operation = scope.launch {
            val removed = withContext(Dispatchers.IO) {
                runCatching { UpdateClient.removeCached(app, verified) }.getOrDefault(false).also {
                    if (it) UpdateCacheRecord.clear(app)
                }
            }
            if (token == generation) mutableState.value = mutableState.value.copy(
                phase = if (!removed) UpdatePhase.Verified else if (current.release != null) UpdatePhase.Available else UpdatePhase.Idle,
                verified = if (removed) null else verified, notice = if (removed) UpdateNotice.NONE else UpdateNotice.REMOVE_FAILED)
        }
    }

    fun markPermissionRequired() {
        val current = mutableState.value
        if (!current.busy && current.verified != null)
            mutableState.value = current.copy(phase = UpdatePhase.Permission, notice = UpdateNotice.INSTALL_PERMISSION)
    }

    fun observeInstallPermission(allowed: Boolean) {
        val current = mutableState.value
        if (allowed && current.phase == UpdatePhase.Permission && current.verified != null)
            mutableState.value = current.copy(phase = UpdatePhase.Verified, notice = UpdateNotice.VERIFIED)
    }

    // Installer preparation is bound to the explicit button's UI coroutine. If the
    // screen is destroyed, verification is cancelled and the next press is required.
    suspend fun prepareInstaller(context: Context): Intent? {
        val app = context.applicationContext
        val current = mutableState.value
        val verified = current.verified ?: return null
        if (current.busy) return null
        val trace = DiagnosticRuntime.operation(DiagnosticEvent.UPDATE_PREPARE_INSTALL)
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        if (!runCatching { app.packageManager.canRequestPackageInstalls() }.getOrDefault(false)) {
            trace.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, DiagnosticReason.PERMISSION)
            markPermissionRequired()
            return null
        }
        mutableState.value = current.copy(phase = UpdatePhase.PreparingInstaller, notice = UpdateNotice.NONE, failure = null)
        return try {
            withContext(Dispatchers.IO) { UpdateClient.installerIntent(app, verified) }.also {
                trace.mark(DiagnosticStage.VERIFY, DiagnosticOutcome.OK)
            }
        } catch (cancel: CancellationException) {
            trace.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED)
            mutableState.value = mutableState.value.copy(phase = UpdatePhase.Verified, notice = UpdateNotice.CANCELLED)
            throw cancel
        } catch (e: Exception) {
            trace.mark(DiagnosticStage.VERIFY, DiagnosticOutcome.FAILED, DiagnosticReason.UNKNOWN)
            withContext(NonCancellable) { withContext(Dispatchers.IO) {
                runCatching { UpdateClient.removeCached(app, verified) }
                UpdateCacheRecord.clear(app)
            } }
            mutableState.value = mutableState.value.copy(phase = UpdatePhase.InstallError,
                verified = null, failure = (e as? UpdateClient.Failure)?.kind)
            null
        }
    }

    fun installerHandoff(opened: Boolean) {
        val current = mutableState.value
        if (current.phase != UpdatePhase.PreparingInstaller) return
        DiagnosticRuntime.operation(DiagnosticEvent.UPDATE_PREPARE_INSTALL).mark(DiagnosticStage.DISPATCH,
            if (opened) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED, if (opened) null else DiagnosticReason.START_FAILED)
        // Launching Android's installer is not proof of installation. Verified file
        // remains available so the user can retry a cancelled installer.
        mutableState.value = current.copy(phase = if (opened) UpdatePhase.InstallerHandoff else UpdatePhase.InstallError,
            notice = if (opened) UpdateNotice.INSTALLER_HANDOFF else UpdateNotice.NONE)
    }

    fun abandonPreparedInstaller() {
        val current = mutableState.value
        if (current.phase == UpdatePhase.PreparingInstaller)
            mutableState.value = current.copy(phase = UpdatePhase.Verified, notice = UpdateNotice.CANCELLED)
    }
}
