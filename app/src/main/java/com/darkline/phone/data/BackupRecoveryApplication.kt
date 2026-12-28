// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.app.Application

/** Also recover when Android starts this process directly for an incoming call. */
class BackupRecoveryApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Optional local diagnostics must not prevent Telecom or backup recovery from starting.
        runCatching { com.darkline.phone.diagnostics.DiagnosticRuntime.install(this) }
        // Never delay Telecom initialization on disk or Android Keystore work. While the
        // durable journal is present, screening fails open and automatic media work is paused.
        Thread({
            runCatching { PhoneBackup.reconcileInterruptedRestore(applicationContext) }
            // Best effort: a failed journal recovery still prevents every deletion.
            com.darkline.phone.media.ArchiveRetentionScheduler.refresh(applicationContext, immediate = true)
        }, "darkline-backup-recovery").apply { isDaemon = true }.start()
    }
}
