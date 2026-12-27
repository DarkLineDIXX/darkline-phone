// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.app.role.RoleManager
import android.content.Context
import com.darkline.phone.screening.ScreeningAction
import com.darkline.phone.screening.ScreeningPlatform
import com.darkline.phone.screening.ScreeningRule
import com.darkline.phone.screening.ScreeningStore
import com.darkline.phone.screening.ScreeningTarget
import java.util.UUID

internal data class QuickBlock(
    val normalized: String,
    val id: String,
    val exists: Boolean,
    val isActive: Boolean,
)

internal fun Context.readQuickBlock(raw: String): QuickBlock? = runCatching {
    val safe = ScreeningPlatform.normalize(this, raw) ?: return null
    if (ScreeningPlatform.protectNumber(this, safe)) return null
    // Deterministic identifier preserves idempotence across concurrent taps and process restart.
    val id = "quick-" + UUID.nameUUIDFromBytes(safe.toByteArray(Charsets.UTF_8))
    val exists = ScreeningStore.snapshot(this, includeLabels = false).rules.any {
        it.id == id && it.target == ScreeningTarget.EXACT && it.action == ScreeningAction.REJECT && it.pattern == safe
    }
    val isActive = runCatching {
        getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true
    }.getOrDefault(false)
    QuickBlock(safe, id, exists, isActive)
}.getOrNull()

internal fun Context.applyQuickBlock(block: QuickBlock, ruleLabel: String): Boolean = runCatching {
    val current = readQuickBlock(block.normalized) ?: return false
    if (current.id != block.id) return false
    if (current.exists != block.exists) return true // The desired state was reached already.
    if (block.exists) ScreeningStore.deleteRule(this, block.id)
    else ScreeningStore.addRule(
        this,
        ScreeningRule(
            id = block.id,
            label = ruleLabel,
            action = ScreeningAction.REJECT,
            target = ScreeningTarget.EXACT,
            pattern = block.normalized,
        ),
    )
}.getOrDefault(false)
