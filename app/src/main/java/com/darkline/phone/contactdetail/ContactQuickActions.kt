// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticsActivity
import com.darkline.phone.telecom.tr
import com.darkline.phone.ui.prismShell

internal object ContactQuickActionDispatcher {
    fun event(target: ContactQuickTarget) = if(target.channel == ContactQuickChannel.EMAIL)
        DiagnosticEvent.CONTACT_EMAIL_OPEN else DiagnosticEvent.CONTACT_SOCIAL_OPEN

    fun intent(target: ContactQuickTarget): Intent? {
        if (!ContactQuickLinkPolicy.valid(target)) return null
        return when(target.channel) {
            ContactQuickChannel.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", target.value, null))
            else -> Intent(Intent.ACTION_VIEW, Uri.parse(target.value))
        }
    }

    /** Existing Android handoff opens the app or browser; no automatic calls or sends. */
    fun open(target: ContactQuickTarget, launch: (Intent) -> Boolean): Boolean {
        val trace = DiagnosticRuntime.operation(event(target))
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        val intent = intent(target) ?: run {
            trace.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, DiagnosticReason.INCOMPATIBLE)
            return false
        }
        trace.mark(DiagnosticStage.DISPATCH, DiagnosticOutcome.BEGIN)
        return try {
            launch(intent).also { ok ->
                trace.mark(DiagnosticStage.RESULT, if(ok) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED,
                    if(ok) null else DiagnosticReason.NOT_AVAILABLE)
            }
        } catch (error: RuntimeException) {
            trace.mark(DiagnosticStage.RESULT, DiagnosticOutcome.FAILED, DiagnosticReason.START_FAILED, failure = error)
            false
        }
    }
}

private fun ContactQuickGroup.label(context: Context): String = customLabel ?: channel.service?.display
    ?: context.tr("Email", "Почта")

/** A small separate component; do not increase PhoneHome composition capture pressure. */
@Composable internal fun ContactQuickActions(groups: List<ContactQuickGroup>, enabled: Boolean, launch: (Intent) -> Boolean) {
    if (groups.isEmpty()) return
    val context = LocalContext.current
    var choosing by remember(groups) { mutableStateOf<ContactQuickGroup?>(null) }
    var failed by remember(groups) { mutableStateOf<ContactQuickTarget?>(null) }
    fun open(target: ContactQuickTarget) {
        if (!enabled) return
        if (!ContactQuickActionDispatcher.open(target, launch)) failed = target
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=16.dp).testTag("portrait_quick_actions")) {
        val columns = when {
            maxWidth >= 285.dp && fontScale <= 1.3f -> 3
            maxWidth >= 170.dp && fontScale <= 1.7f -> 2
            else -> 1
        }
        val height = (64f + (fontScale - 1f).coerceIn(0f, 2f) * 28f).dp
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            groups.withIndex().toList().chunked(columns).forEach { chunk ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    chunk.forEach { (index, group) ->
                        val label = group.label(context)
                        val accessibility = if(group.targets.size == 1) label else
                            label + " · " + context.tr("Choose address", "Выбрать адрес")
                        val tag = "portrait_quick_" + group.channel.name +
                            if(group.channel == ContactQuickChannel.CUSTOM) "_$index" else ""
                        Surface(onClick = {
                            if(group.targets.size == 1) open(group.targets.single()) else choosing = group
                        }, enabled=enabled, modifier=Modifier.weight(1f).height(height).testTag(tag)
                            .semantics { contentDescription = accessibility },
                            color=MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor=MaterialTheme.colorScheme.onSurface,
                            shape=RoundedCornerShape(19.dp),
                            border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.64f))) {
                            Column(Modifier.fillMaxSize().prismShell().padding(horizontal=4.dp,vertical=4.dp),
                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                QuickChannelIcon(group.channel)
                                Spacer(Modifier.height(4.dp))
                                Text(label,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Medium,
                                    maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                    repeat(columns-chunk.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    choosing?.let { group ->
        AlertDialog(onDismissRequest={choosing=null},modifier=Modifier.testTag("portrait_quick_chooser"),
            title={Text(context.tr("Choose address","Выберите адрес") + " · " + group.label(context))},
            text={Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState())) {
                group.targets.forEachIndexed { i,target ->
                    TextButton(onClick={choosing=null;open(target)},enabled=enabled,
                        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("portrait_quick_choice_$i")) {
                        Text(target.value,Modifier.fillMaxWidth())
                    }
                    if(i<group.targets.lastIndex) HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                }
            }},
            confirmButton={TextButton({choosing=null}){Text(context.tr("Cancel","Отмена"))}})
    }
    failed?.let { target ->
        AlertDialog(onDismissRequest={failed=null},modifier=Modifier.testTag("portrait_quick_failure"),
            title={Text(context.tr("Contact","Контакт"))},
            text={Text(context.tr("No compatible system application.","Нет совместимого системного приложения."))},
            confirmButton={TextButton({failed=null}){Text(context.tr("OK","ОК"))}},
            dismissButton={TextButton({
                failed=null
                DiagnosticsActivity.openContactChannelError(context, target.channel == ContactQuickChannel.EMAIL)
            },modifier=Modifier.testTag("portrait_quick_report")){Text(stringResource(com.darkline.phone.R.string.diagnostics_report_action))}})
    }
}

@Composable private fun QuickChannelIcon(channel: ContactQuickChannel) {
    val tint=MaterialTheme.colorScheme.primary
    // Monochrome original vector marks match the Prism palette. Labels remain visible.
    val letters=when(channel) {
        ContactQuickChannel.FACEBOOK -> "f"
        ContactQuickChannel.LINKEDIN -> "in"
        ContactQuickChannel.GITHUB -> "GH"
        else -> null
    }
    if(letters!=null) {
        Box(Modifier.size(22.dp),contentAlignment=Alignment.Center) {
            Text(letters,color=tint,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,maxLines=1)
        }
        return
    }
    Canvas(Modifier.size(22.dp)) {
        val s=size.width/24f
        fun o(x:Float,y:Float)=Offset(x*s,y*s)
        fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(tint,o(x1,y1),o(x2,y2),1.6f*s,StrokeCap.Round)
        fun rect(x:Float,y:Float,w:Float,h:Float,r:Float)=drawRoundRect(tint,o(x,y),Size(w*s,h*s),CornerRadius(r*s),style=Stroke(1.6f*s))
        fun circle(x:Float,y:Float,r:Float)=drawCircle(tint,r*s,o(x,y),style=Stroke(1.6f*s))
        fun path(vararg points:Pair<Float,Float>,close:Boolean=false) {
            val p=Path().apply { points.firstOrNull()?.let{moveTo(it.first*s,it.second*s)}
                points.drop(1).forEach{lineTo(it.first*s,it.second*s)};if(close)this.close() }
            drawPath(p,tint,style=Stroke(1.6f*s,cap=StrokeCap.Round))
        }
        when(channel) {
            ContactQuickChannel.TELEGRAM -> {
                path(2f to 11f,22f to 3f,18f to 21f,11f to 15f,7f to 18f,8f to 13f,2f to 11f,close=true)
                line(8f,13f,18f,7f)
            }
            ContactQuickChannel.WHATSAPP -> {
                circle(12f,11f,9f);path(5f to 18f,3f to 22f,8f to 20f)
                path(8f to 7f,7f to 9f,8f to 13f,12f to 16f,15f to 16f,17f to 14f,14f to 12f)
            }
            ContactQuickChannel.INSTAGRAM -> {
                rect(3f,3f,18f,18f,5f);circle(12f,12f,4f);drawCircle(tint,1.2f*s,o(17f,7f))
            }
            ContactQuickChannel.X -> { line(4f,4f,20f,20f);line(20f,4f,4f,20f) }
            ContactQuickChannel.TIKTOK -> {
                line(13f,4f,13f,16f);path(13f to 5f,16f to 8f,20f to 9f);circle(9f,17f,4f)
            }
            ContactQuickChannel.YOUTUBE -> {
                rect(2f,5f,20f,14f,4f);path(10f to 9f,16f to 12f,10f to 15f,close=true)
            }
            ContactQuickChannel.EMAIL -> {rect(2f,5f,20f,14f,3f);path(3f to 7f,12f to 13f,21f to 7f)}
            ContactQuickChannel.CUSTOM -> {
                rect(3f,8f,11f,6f,3f);rect(10f,10f,11f,6f,3f);line(9f,12f,15f,12f)
            }
            else -> Unit
        }
    }
}
