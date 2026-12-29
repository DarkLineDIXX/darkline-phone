// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.util.Locale

/** No synthetic overall score: each capability is independently reported. */
internal enum class CapabilityState { READY, ACTION, UNSUPPORTED, UNCHECKED, INFO }

internal object SettingsCapabilityPolicy {
    fun feature(value: Boolean?): CapabilityState = when (value) {
        true -> CapabilityState.READY
        false -> CapabilityState.UNSUPPORTED
        null -> CapabilityState.UNCHECKED
    }

    fun gate(value: Boolean?): CapabilityState = when (value) {
        true -> CapabilityState.READY
        false -> CapabilityState.ACTION
        null -> CapabilityState.UNCHECKED
    }

    // Android NotificationManager.IMPORTANCE_NONE is 0; minimum is 1.
    // Incoming heads-up/FSI need HIGH (4); active notification is useful at LOW (2).
    fun channel(importance: Int?, minimum: Int): CapabilityState = when {
        importance == null || importance < 0 -> CapabilityState.UNCHECKED
        importance >= minimum -> CapabilityState.READY
        else -> CapabilityState.ACTION
    }

    fun matches(query: String, searchable: String): Boolean {
        fun normalized(value: String) = value.lowercase(Locale.ROOT).replace('ё', 'е').trim()
        val words = normalized(query).split(Regex("\\s+")).filter(String::isNotBlank)
        val content = normalized(searchable)
        return words.all(content::contains)
    }
}
