// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object UpdateScheduler {
    private const val jobId = 0x444c5001
    private const val prefs = "darkline_update"
    private const val autoCheck = "auto_check"
    private const val lastNotified = "last_notified_release"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).getBoolean(autoCheck, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().putBoolean(autoCheck, enabled).apply()
        ensureScheduled(context)
    }

    fun ensureScheduled(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!enabled(context)) {
            scheduler.cancel(jobId)
            return
        }
        if (scheduler.getPendingJob(jobId) == null) {
            scheduler.schedule(
                JobInfo.Builder(jobId, ComponentName(context, UpdateCheckJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(TimeUnit.HOURS.toMillis(12))
                    .build(),
            )
        }
    }

    internal fun alreadyNotified(context: Context, tag: String): Boolean =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).getString(lastNotified, null) == tag

    internal fun notified(context: Context, tag: String) {
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().putString(lastNotified, tag).apply()
    }
}

class UpdateCheckJob : JobService() {
    private var active: Job? = null
    private val channel = "darkline_updates"

    override fun onStartJob(params: JobParameters): Boolean {
        if (!canNotify() || !UpdateScheduler.enabled(this)) return false
        active?.cancel()
        active = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val candidate = withContext(Dispatchers.IO) {
                    val context = this@UpdateCheckJob
                    val release = UpdateClient.latestRelease()
                    if (release == null) {
                        UpdateHistory.completed(context, CheckOutcome.NO_STABLE)
                        return@withContext null
                    }
                    val installed = UpdateClient.installedVersion(context) ?: throw UpdateClient.Failure(UpdateClient.FailureKind.VERSION)
                    val latest = ReleaseVersion.parse(release.tag) ?: throw UpdateClient.Failure(UpdateClient.FailureKind.VERSION)
                    UpdateHistory.completed(context, if (latest > installed) CheckOutcome.AVAILABLE else CheckOutcome.CURRENT)
                    release.takeIf { latest > installed && it.apk != null && (it.apk.digest != null || it.checksumAsset != null) }
                }
                if (candidate != null && canNotify() && UpdateScheduler.enabled(this@UpdateCheckJob) &&
                    !UpdateScheduler.alreadyNotified(this@UpdateCheckJob, candidate.tag)) {
                    // Failed notification handoff must not rewrite a completed metadata check as failed.
                    runCatching {
                        notifyRelease(candidate.tag)
                        UpdateScheduler.notified(this@UpdateCheckJob, candidate.tag)
                    }
                }
                jobFinished(params, false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.IO) { UpdateHistory.completed(this@UpdateCheckJob, CheckOutcome.ERROR) }
                // Periodic checks can retry on their next scheduled run; failures never interrupt calls.
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        active?.cancel()
        active = null
        return false
    }

    override fun onDestroy() {
        active?.cancel()
        super.onDestroy()
    }

    private fun canNotify(): Boolean {
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        return manager.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun notifyRelease(tag: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val ru = resources.configuration.locales[0].language == "ru"
        val title = if (ru) "Доступно обновление DarkLine Phone" else "DarkLine Phone update available"
        manager.createNotificationChannel(NotificationChannel(
            channel, if (ru) "Обновления" else "Updates", NotificationManager.IMPORTANCE_DEFAULT,
        ))
        val launch = PendingIntent.getActivity(this, 1, Intent(this, UpdateActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(tag)
            .setContentIntent(launch)
            .setAutoCancel(true)
            .build()
        manager.notify(0x444c5002, notification)
    }
}
