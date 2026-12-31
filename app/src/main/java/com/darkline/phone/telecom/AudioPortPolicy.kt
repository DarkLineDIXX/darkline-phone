// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.CallEndpoint
import androidx.annotation.RequiresApi
import com.darkline.phone.diagnostics.DiagnosticRoute

internal enum class AudioPortKind(val diagnosticRoute: DiagnosticRoute) {
    EARPIECE(DiagnosticRoute.EARPIECE), SPEAKER(DiagnosticRoute.SPEAKER),
    WIRED(DiagnosticRoute.WIRED), BLUETOOTH(DiagnosticRoute.BLUETOOTH),
    STREAMING(DiagnosticRoute.UNKNOWN), UNKNOWN(DiagnosticRoute.UNKNOWN);

    companion object {
        @RequiresApi(34)
        fun fromEndpointType(type: Int): AudioPortKind = when (type) {
            CallEndpoint.TYPE_EARPIECE -> EARPIECE
            CallEndpoint.TYPE_SPEAKER -> SPEAKER
            CallEndpoint.TYPE_WIRED_HEADSET -> WIRED
            CallEndpoint.TYPE_BLUETOOTH -> BLUETOOTH
            CallEndpoint.TYPE_STREAMING -> STREAMING
            else -> UNKNOWN
        }
    }
}

internal object AudioPortPolicy {
    fun label(kind: AudioPortKind, russian: Boolean, endpointName: String? = null): String = when (kind) {
        AudioPortKind.EARPIECE -> if (russian) "Телефон" else "Phone"
        AudioPortKind.SPEAKER -> if (russian) "Громкая связь" else "Speakerphone"
        AudioPortKind.WIRED -> if (russian) "Гарнитура" else "Headset"
        AudioPortKind.BLUETOOTH -> bluetoothLabel(endpointName)
        AudioPortKind.STREAMING -> if (russian) "Трансляция звука" else "Streaming audio"
        AudioPortKind.UNKNOWN -> if (russian) "Другой выход звука" else "Other audio output"
    }

    fun bluetoothLabel(endpointName: String?): String =
        CallerText.clean(endpointName, 80)?.takeUnless { it.equals("Bluetooth", ignoreCase = true) }
            ?.let { "Bluetooth · $it" } ?: "Bluetooth"

    /** Null means present the real chooser instead of guessing a route. */
    fun toggleTarget(snapshot: LiveSnapshot): String? {
        if (snapshot.availability != CallAvailability.Ready || snapshot.routePending != null) return null
        val ports = snapshot.ports
        if (ports.size != 2 || ports.map { it.kind }.toSet() !=
            setOf(AudioPortKind.EARPIECE, AudioPortKind.SPEAKER) || ports.map { it.key }.toSet().size != 2) return null
        val selected = snapshot.selectedPort ?: return null
        if (ports.none { it.key == selected }) return null
        return ports.single { it.key != selected }.key
    }
}
