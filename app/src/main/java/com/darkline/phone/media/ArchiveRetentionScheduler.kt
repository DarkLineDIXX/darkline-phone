// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** No network, alarm, new SDK dependency or wake-up receiver. Android controls job timing. */
internal object ArchiveRetentionScheduler {
    internal const val periodicJobId = 0x444c5002
    internal const val immediateJobId = 0x444c5003

    fun refresh(context: Context, immediate: Boolean): Boolean = synchronized(retentionPolicyLock) {
        runCatching {
            val app = context.applicationContext
            val days = MediaPreferences(app).retentionDaysOrNull() ?: return@runCatching false
            val jobs = app.getSystemService(JobScheduler::class.java) ?: return@runCatching false
            if (days == 0) {
                jobs.cancel(periodicJobId)
                jobs.cancel(immediateJobId)
                return@runCatching true
            }
            val service = ComponentName(app, ArchiveRetentionJob::class.java)
            val periodic = jobs.getPendingJob(periodicJobId) != null ||
                jobs.schedule(JobInfo.Builder(periodicJobId, service)
                    .setPeriodic(TimeUnit.HOURS.toMillis(6))
                    .setPersisted(true).build()) == JobScheduler.RESULT_SUCCESS
            val prompt = !immediate || jobs.getPendingJob(immediateJobId) != null ||
                jobs.schedule(JobInfo.Builder(immediateJobId, service)
                    .setMinimumLatency(0).setOverrideDeadline(0).build()) == JobScheduler.RESULT_SUCCESS
            periodic && prompt
        }.getOrDefault(false)
    }

    /** Same worker path for actual jobs and isolated Android regression fixtures. */
    internal fun runPass(
        context: Context,
        now: Long = System.currentTimeMillis(),
        active: () -> Boolean = { true },
    ): Boolean = runCatching {
        RecordingArchive(context).prune(now, active)
    }.getOrDefault(false)
}

class ArchiveRetentionJob : JobService() {
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        // A canceled/replaced job must not finish a newer job with the same ID.
        running.remove(params.jobId)?.cancel()
        val task = CoroutineScope(Dispatchers.Main).launch {
            try {
                withContext(Dispatchers.IO) {
                    val worker = currentCoroutineContext()
                    ArchiveRetentionScheduler.runPass(applicationContext, active = { worker.isActive })
                }
            } catch (e: CancellationException) { throw e }
            if (running[params.jobId] === currentCoroutineContext()[Job]) {
                running.remove(params.jobId)
                // The periodic job stays installed; no retry loop while a failed restore is pending.
                jobFinished(params, false)
            }
        }
        running[params.jobId] = task
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        // Retry a stopped one-shot; the periodic job already has another scheduled window.
        return params.jobId == ArchiveRetentionScheduler.immediateJobId &&
            runCatching { (MediaPreferences(this).retentionDaysOrNull() ?: 0) > 0 }.getOrDefault(false)
    }

    override fun onDestroy() {
        running.values.forEach { it.cancel() }
        running.clear()
        super.onDestroy()
    }
}
