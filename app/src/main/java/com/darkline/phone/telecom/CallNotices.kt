package com.darkline.phone.telecom

import android.app.*
import android.content.*
import android.net.Uri
import android.os.Build
import android.telecom.Call

internal class CallNotices(private val c: Context) {
    private val nm=c.getSystemService(NotificationManager::class.java)
    private var last: LiveCall? = null
    private var lastChannel: String? = null
    fun render(call: LiveCall?) {
        val nm = nm ?: return
        if (call == null) { nm.cancel(1909); last=null; lastChannel=null; return }
        if (last==call) return
        val ringing=call.state==Call.STATE_RINGING
        val channel=if(ringing) "incoming-calls-v1" else "active-calls-v1"
        nm.createNotificationChannel(NotificationChannel(channel,if(ringing)c.tr("Incoming calls","Входящие вызовы") else c.tr("Active calls","Активные вызовы"),
            if(ringing) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null,null); enableVibration(false); lockscreenVisibility=Notification.VISIBILITY_PRIVATE
        })
        // Switching channel requires re-posting rather than updating an existing notification.
        if(lastChannel!=null && channel!=lastChannel) nm.cancel(1909)
        last=call; lastChannel=channel
        val posted = runCatching {
            nm.notify(1909, buildNotification(call, channel))
            nm.areNotificationsEnabled() && nm.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
        }.getOrDefault(false)
        // A user-disabled notification may remove all means of answering; try the system-permitted in-call UI.
        if(ringing && !posted) runCatching { c.startActivity(InCallActivity.intent(c,false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /**
     * Notification visibility is also controlled by the user/system. Never pass caller
     * identifiers to Notification extras or CallStyle Person: VISIBILITY_PRIVATE can
     * still expose full content on a lockscreen where sensitive content is allowed.
     * The unlocked in-call Activity shows caller details separately.
     */
    internal fun buildNotification(call: LiveCall, channel: String): Notification {
        val ringing = call.state == Call.STATE_RINGING
        val genericIdentity = c.tr("Phone call", "Телефонный вызов")
        val open = PendingIntent.getActivity(c, 1909, InCallActivity.intent(c,false), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val privateVersion=Notification.Builder(c,channel)
            .setSmallIcon(android.R.drawable.sym_action_call).setContentTitle("DarkLine Phone")
            .setContentText(callState(c,call.state)).build()
        val b=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(genericIdentity).setContentText(callState(c,call.state))
            .setCategory(Notification.CATEGORY_CALL).setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(privateVersion)
            .setOnlyAlertOnce(true).setOngoing(true).setLocalOnly(true)
        val end=action(call.id,if(ringing)"reject" else "end")
        val answer=action(call.id,"answer")
        if(Build.VERSION.SDK_INT>=31) {
            val who=Person.Builder().setName(genericIdentity).build()
            b.setStyle(if(ringing) Notification.CallStyle.forIncomingCall(who,end,answer) else Notification.CallStyle.forOngoingCall(who,end))
        } else {
            if(ringing) b.addAction(Notification.Action.Builder(null,c.tr("Answer","Ответить"),answer).build())
            b.addAction(Notification.Action.Builder(null,if(ringing)c.tr("Decline","Отклонить") else c.tr("End","Завершить"),end).build())
        }
        if(ringing) b.setFullScreenIntent(open,true)
        if(call.state==Call.STATE_ACTIVE && call.since>0) b.setWhen(call.since).setUsesChronometer(true).setShowWhen(true)
        return b.build()
    }
    private fun action(id:String, verb:String): PendingIntent {
        val intent=Intent(c,CallActionReceiver::class.java).setAction(verb)
            .setData(Uri.Builder().scheme("darkline-local").authority("call").appendPath(id).build())
        return PendingIntent.getBroadcast(c,0,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

class CallActionReceiver: BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val verb=intent.action ?: return
        if(verb !in setOf("answer","reject","end")) return
        val id=intent.data?.takeIf { it.scheme=="darkline-local" && it.authority=="call" }?.lastPathSegment ?: return
        Session.service?.apply(id,verb)
    }
}
