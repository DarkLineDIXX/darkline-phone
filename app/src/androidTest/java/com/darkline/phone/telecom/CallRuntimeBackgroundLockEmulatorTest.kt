// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.role.RoleManager
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.telecom.Call
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Disposable AVD only. External runner supplies sleep + synthetic GSM ingress and
 * remote cancellation; this test never answers, sends SMS or places any call.
 * Markers are explicit handshakes, not proof of a passed stage.
 */
@RunWith(AndroidJUnit4::class)
class CallRuntimeBackgroundLockEmulatorTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    private fun stage(value: String) {
        File(ctx.cacheDir, "prism-c08-stage.txt").writeText("$value\n")
        Log.i("DL_C08", value)
    }
    private fun await(ms: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + ms
        do {
            if (runCatching(condition).getOrDefault(false)) return true
            SystemClock.sleep(250)
        } while (SystemClock.elapsedRealtime() < deadline)
        return false
    }
    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { input ->
            // Drain output without retaining any system content.
            val scratch = ByteArray(256)
            while (input.read(scratch) >= 0) Unit
        }
    }
    private fun keyguardLocked(): Boolean = ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    private fun interactive(): Boolean = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true
    private fun roleOwned(): Boolean = ctx.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true &&
        ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == ctx.packageName
    private fun ringing(): Boolean = Session.stream.value.calls.any { it.state == Call.STATE_RINGING }
    private fun ownOngoingStatus(): StatusBarNotification? = ctx.getSystemService(NotificationManager::class.java)?.activeNotifications
        ?.firstOrNull { it.packageName == ctx.packageName && it.notification.category == Notification.CATEGORY_CALL &&
            it.notification.flags and Notification.FLAG_ONGOING_EVENT != 0 }
    private fun ownOngoingCall(): Notification? = ownOngoingStatus()?.notification

    private val accept = setOf("answer","answer call","accept","accept call","ответить","принять","ответить на звонок")
    private val decline = setOf("decline","decline call","reject","reject call","dismiss","отклонить",
        "отклонить вызов","сбросить","отклонить звонок")
    private fun normalized(value: CharSequence?): String = value?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
    private fun actionFlags(n: Notification?): Pair<Boolean,Boolean> {
        val labels = n?.actions?.map { normalized(it.title) }.orEmpty()
        return labels.any { it in accept } to labels.any { it in decline }
    }

    private fun actionable(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser || !node.isEnabled) return false
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.width() <= 0 || bounds.height() <= 0) return false
        if (node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) return true
        val parent = node.parent ?: return false
        return parent.isVisibleToUser && parent.isEnabled &&
            (parent.isClickable || parent.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
    }

    /** Only return fixed app/system labels; never dump any accessibility text or identity. */
    private fun visibleControls(): String? {
        if (!interactive()) return null
        val roots = runCatching { automation.windows.mapNotNull { it.root } }.getOrDefault(emptyList()) +
            listOfNotNull(automation.rootInActiveWindow)
        for (root in roots) {
            val owner = when (root.packageName?.toString()) {
                ctx.packageName -> "app"
                "com.android.systemui" -> "system"
                else -> continue
            }
            var hasAccept = false
            var hasDecline = false
            val nodes = java.util.ArrayDeque<AccessibilityNodeInfo>()
            nodes.add(root)
            var visited = 0
            while (nodes.isNotEmpty() && visited++ < 300) {
                val node = nodes.removeFirst()
                if (actionable(node)) {
                    val candidates = listOf(normalized(node.text), normalized(node.contentDescription))
                    if (candidates.any { it in accept }) hasAccept = true
                    if (candidates.any { it in decline }) hasDecline = true
                }
                if (hasAccept && hasDecline) return owner
                for (i in 0 until node.childCount.coerceAtMost(50)) node.getChild(i)?.let(nodes::add)
            }
        }
        return null
    }

    @Test fun backgroundLockedIncomingAndRemoteCancel() {
        assumeTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val args = InstrumentationRegistry.getArguments()
        val expectedFsi = args.getString("prism_fsi_expected") ?: "allowed"
        val expectedChannel = args.getString("prism_channel_expected") ?: "usable"
        assumeTrue(expectedFsi in setOf("allowed","denied") &&
            expectedChannel in setOf("usable","muted","blocked"))
        val proof = JSONObject().put("emulator_only", true).put("api", Build.VERSION.SDK_INT)
            .put("expected_fsi", expectedFsi).put("expected_channel", expectedChannel)
        val failures = mutableListOf<String>()
        fun checkProof(ok: Boolean, failure: String) { if (!ok) failures.add(failure) }
        val originalInfo = automation.serviceInfo
        val originalFlags = originalInfo?.flags
        if (originalInfo != null) {
            originalInfo.flags = originalInfo.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = originalInfo
        }

        try {
            val intent = Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                .setData(Uri.fromParts("tel","1",null)) // prefill only
            ActivityScenario.launch<MainActivity>(intent).use {
                shell("input keyevent 3") // HOME; application remains backgrounded
                val gate = CallAlertCapabilities.inspect(ctx)
                val manager = ctx.getSystemService(NotificationManager::class.java)
                val channel = manager?.getNotificationChannel(CallAlertCapabilities.INCOMING_CHANNEL)
                val activeChannel = manager?.getNotificationChannel(CallAlertCapabilities.ACTIVE_CHANNEL)
                proof.put("role_owned", roleOwned()).put("initially_idle", !ringing())
                    .put("channel_importance", gate.incomingImportance ?: JSONObject.NULL)
                    .put("channel_has_sound", channel?.sound != null)
                    .put("active_channel_importance",gate.activeImportance ?: JSONObject.NULL)
                    .put("active_channel_has_sound",activeChannel?.sound != null)
                    .put("dnd_filter_pre_ingress",manager?.currentInterruptionFilter ?: JSONObject.NULL)
                    .put("notification_permission", gate.notificationsEnabled)
                    .put("incoming_usable", gate.incomingUsable)
                    .put("fsi_allowed", gate.fullScreenAllowed)
                    .put("fsi_channel_eligible", gate.incomingFullScreen)
                checkProof(roleOwned(),"DIALER_ROLE_MISSING")
                checkProof(!ringing(),"STARTED_WITH_RINGING_CALL")
                checkProof(gate.fullScreenAllowed == (expectedFsi == "allowed"),"FSI_SETTING_MISMATCH")
                checkProof(when (expectedChannel) {
                    "blocked" -> gate.incomingImportance == NotificationManager.IMPORTANCE_NONE
                    "muted" -> gate.incomingUsable && channel?.sound == null
                    else -> gate.incomingUsable
                },"CHANNEL_SETTING_MISMATCH")

                stage("ready")
                val slept = await(20_000) { !interactive() }
                val lockedBefore = await(4_000) { keyguardLocked() }
                proof.put("noninteractive_pre_ingress", slept).put("keyguard_pre_ingress", lockedBefore)
                checkProof(slept,"SLEEP_NOT_OBSERVED")
                checkProof(lockedBefore,"LOCK_NOT_OBSERVED")
                stage("sleep-observed")
                val incoming = await(30_000) { ringing() }
                proof.put("ringing_observed", incoming)
                checkProof(incoming,"NO_REAL_TELECOM_RINGING")
                val noticeSeen = if (expectedChannel == "blocked") false else await(8_000) { ownOngoingCall() != null }
                val owned = ownOngoingStatus()
                val notice = owned?.notification
                val observation = Session.latestIncoming.value
                val dndSuppressed = observation?.dndSuppressed == true
                val actions = actionFlags(notice)
                val style = notice?.extras?.getString(Notification.EXTRA_TEMPLATE)?.endsWith("CallStyle") == true
                proof.put("owned_call_notification", notice != null)
                    .put("notification_seen", noticeSeen)
                    .put("last_notice_submission",observation?.notification?.name ?: JSONObject.NULL)
                    .put("telecom_dnd_suppressed",observation?.dndSuppressed ?: JSONObject.NULL)
                    .put("dnd_filter_after_ingress",manager?.currentInterruptionFilter ?: JSONObject.NULL)
                    .put("owned_notification_id",owned?.id ?: JSONObject.NULL)
                    .put("owned_category_call",notice?.category == Notification.CATEGORY_CALL)
                    .put("owned_ongoing",notice?.let { it.flags and Notification.FLAG_ONGOING_EVENT != 0 } ?: false)
                    .put("owned_visibility",notice?.visibility ?: JSONObject.NULL)
                    .put("callstyle", style).put("notification_answer", actions.first)
                    .put("notification_decline", actions.second)
                    .put("full_screen_intent_attached", notice?.fullScreenIntent != null)
                    .put("interactive_after_ingress", interactive())
                    .put("keyguard_after_ingress", keyguardLocked())

                var auto: String? = null
                var manual: String? = null
                if (expectedChannel == "blocked") {
                    // The blocked channel is an intentional system restriction, not a successful
                    // visual ingress. Check notification suppression without evading the policy.
                    SystemClock.sleep(1000)
                    checkProof(ownOngoingCall() == null,"BLOCKED_CHANNEL_POSTED")
                    proof.put("visual_ingress", "restricted_by_channel")
                } else {
                    val eligibleFsi = gate.incomingFullScreen && !dndSuppressed
                    checkProof(noticeSeen && actions.first && actions.second,"NO_OWNED_CALL_ACTIONS")
                    // Android may reject native CallStyle when an app is not eligible for FSI
                    // or a compatible foreground service. Denied/passive paths use ordinary
                    // CATEGORY_CALL with actual Answer and Decline actions instead.
                    checkProof(style == eligibleFsi,"CALL_STYLE_ELIGIBILITY_MISMATCH")
                    checkProof((notice?.fullScreenIntent != null) == eligibleFsi,
                        "FULLSCREEN_ATTACHMENT_MISMATCH")
                    var autoInteractiveAtControls: Boolean? = null
                    var autoKeyguardAtControls: Boolean? = null
                    await(6_000) {
                        auto = visibleControls()
                        if (auto != null) {
                            autoInteractiveAtControls = interactive()
                            autoKeyguardAtControls = keyguardLocked()
                        }
                        auto != null
                    }
                    proof.put("auto_interactive_at_controls",autoInteractiveAtControls ?: JSONObject.NULL)
                        .put("auto_keyguard_at_controls",autoKeyguardAtControls ?: JSONObject.NULL)
                    if (auto == null) {
                        // Emulate an ordinary user waking the device. Do not unlock, dismiss
                        // keyguard, grant permissions, or enable a disabled channel.
                        shell("input keyevent 224")
                        await(5_000) { manual = visibleControls(); manual != null }
                        if (manual == null && interactive()) {
                            val metrics = ctx.resources.displayMetrics
                            val x = metrics.widthPixels / 2
                            val y = (metrics.heightPixels * 0.65f).toInt()
                            shell("input swipe $x 2 $x $y 500")
                            await(5_000) { manual = visibleControls(); manual != null }
                        }
                    }
                    val usable = auto != null || manual != null
                    proof.put("visual_ingress", if (usable) "actual_accessibility_controls" else "not_observed")
                        .put("auto_controls_source", auto ?: JSONObject.NULL)
                        .put("manual_controls_source", manual ?: JSONObject.NULL)
                    checkProof(usable,"NO_VISIBLE_USABLE_INCOMING_CONTROLS")
                    if (expectedFsi == "allowed" && eligibleFsi)
                        checkProof(auto != null && autoInteractiveAtControls == true,"AUTO_WAKE_OR_CONTROL_NOT_OBSERVED")
                }

                stage("ingress-observed")
                // External runner cancels modem ingress. Verify actual runtime and ongoing
                // notification clear; no call-control tap or synthetic command substitutes.
                val cleared = await(25_000) { !ringing() && ownOngoingCall() == null }
                proof.put("remote_cancel_cleanup", cleared)
                    .put("ringing_after_cleanup", ringing())
                    .put("ongoing_notification_after_cleanup", ownOngoingCall() != null)
                checkProof(cleared,"REMOTE_CANCEL_NOT_CLEARED")
            }
        } finally {
            if (originalInfo != null && originalFlags != null) {
                originalInfo.flags = originalFlags
                runCatching { automation.serviceInfo = originalInfo }
            }
            proof.put("failures", JSONArray(failures))
            File(ctx.cacheDir,"prism-c08-proof.json").writeText(proof.toString(2))
            stage("done")
        }
        assertTrue("C08 fixed evidence failures: "+failures.joinToString(","),failures.isEmpty())
    }
}
