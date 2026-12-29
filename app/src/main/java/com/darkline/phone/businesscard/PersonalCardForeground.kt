// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * MainActivity foreground-only card availability. No service starts or NFC payload until
 * the user explicitly saved a non-empty sharing selection. A reader may copy the card
 * while ready; physical NFC transfer is not authenticated or guaranteed.
 */
internal object PersonalCardForeground {
    private val epoch = AtomicLong()
    private var controller: WeakReference<Controller>? = null
    private val mutableReady = MutableStateFlow(false)
    val ready: StateFlow<Boolean> get() = mutableReady

    fun attach(activity: ComponentActivity) {
        val instance = Controller(activity)
        controller?.get()?.dispose()
        controller = WeakReference(instance)
        activity.lifecycle.addObserver(instance)
    }

    /** Editor owns manual read/share while visible; no concurrent automatic HCE preferred service. */
    fun suspendAutomatic(activity: android.app.Activity?, suspended: Boolean) {
        controller?.get()?.takeIf { it.owns(activity) }?.setSuspended(suspended)
    }

    /** Called from profile IO on both sides of a write, immediately drop the old bytes. */
    fun invalidate() {
        epoch.incrementAndGet()
        CardNfcSession.stop()
        mutableReady.value = false
    }

    private class Controller(private val activity: ComponentActivity) : DefaultLifecycleObserver {
        private val nfc = CardNfc(activity)
        private var job: Job? = null
        @Volatile private var resumed = false
        @Volatile private var focused = false
        @Volatile private var suspended = false
        private var activeEpoch = -1L
        // Negative eligibility is cached only for the current foreground lifecycle and
        // unchanged card revision. No decrypted card/URL text is retained by this cache.
        private var absentEpoch = -1L
        private var observer: ViewTreeObserver? = null
        private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { value ->
            focused = value
            if (!value) stopAuto()
        }

        fun owns(candidate: android.app.Activity?) = candidate === activity
        private fun allowed() = resumed && focused && !suspended &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            activity.hasWindowFocus() && safeCardExchange(activity)
        private fun stopAuto() {
            if (activeEpoch != -1L) nfc.stop()
            activeEpoch = -1L
            mutableReady.value = false
        }

        fun setSuspended(value: Boolean) {
            suspended = value
            if (value) stopAuto()
        }

        override fun onResume(owner: LifecycleOwner) {
            resumed = true
            absentEpoch = -1L
            focused = activity.hasWindowFocus()
            observer = activity.window.decorView.viewTreeObserver.also { it.addOnWindowFocusChangeListener(focusListener) }
            job?.cancel()
            job = activity.lifecycleScope.launch {
                while (isActive && resumed) {
                    if (!allowed() || !nfc.canSend) stopAuto()
                    else {
                        val currentEpoch = epoch.get()
                        if (absentEpoch != currentEpoch && (activeEpoch != currentEpoch || CardNfcSession.active() == null)) {
                            stopAuto()
                            val snapshot = withContext(Dispatchers.IO) {
                                runCatching {
                                    CardStorage.loadProfile(activity.applicationContext).takeIf { it.shareConfigured && it.autoNfcEnabled }?.vcard()
                                }.getOrNull()
                            }
                            if (allowed() && currentEpoch == epoch.get()) {
                                if (snapshot == null) {
                                    // Empty, disabled, unconfigured or unreadable: fail closed.
                                    // Profile writes invalidate the epoch on both sides; resume
                                    // rechecks even unchanged data (e.g. after device unlock).
                                    absentEpoch = currentEpoch
                                } else if (nfc.startSend(snapshot) { allowed() && epoch.get() == currentEpoch }) {
                                    activeEpoch = currentEpoch
                                    mutableReady.value = true
                                }
                            }
                        }
                    }
                    delay(750)
                }
            }
        }
        override fun onPause(owner: LifecycleOwner) {
            resumed = false
            absentEpoch = -1L
            focused = false
            observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListener)
            observer = null
            job?.cancel()
            job = null
            stopAuto()
        }
        override fun onDestroy(owner: LifecycleOwner) { dispose() }
        fun dispose() {
            onPause(activity)
            activity.lifecycle.removeObserver(this)
            if (controller?.get() === this) controller = null
        }
    }
}
