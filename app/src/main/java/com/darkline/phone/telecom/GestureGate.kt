package com.darkline.phone.telecom

import kotlin.math.abs
import kotlin.math.sqrt

/** One shot; monotonic milliseconds, acceleration in m/s². Never infer intent from near alone. */
internal class GestureGate(private val flip:Boolean, private val answer:Boolean) {
    enum class Result { SILENCE, ANSWER }
    private var flatSince:Long?=null
    private var armed=false
    private var lifted:Long?=null
    private var farSeen=false
    private var near=false
    private var uprightBeforeNear=false
    private var upright=false
    private var nearSince:Long?=null
    private var downSince:Long?=null
    private var fired=false
    fun proximity(now:Long,isNear:Boolean) {
        if(!isNear) {farSeen=true;nearSince=null;uprightBeforeNear=false}
        if(isNear && !near) {nearSince=now;uprightBeforeNear=armed && lifted!=null && upright && farSeen}
        near=isNear
    }
    fun motion(now:Long,x:Float,y:Float,z:Float): Result? {
        if(fired)return null
        val magnitude=sqrt(x*x+y*y+z*z)
        if(!magnitude.isFinite() || magnitude !in 6.8f..13.8f) return null
        val flat=z>8.2f && abs(x)<4.2f && abs(y)<4.2f
        upright=abs(z)<6.0f && y>5.5f
        if (flat && !near) {
            if(flatSince==null) flatSince=now
            if(now-flatSince!! >= 450) {armed=true;lifted=null;downSince=null;uprightBeforeNear=false}
        } else {
            flatSince=null
            if(armed && lifted==null) lifted=now
        }
        val left=lifted ?: return null
        if(now-left > 3500) {armed=false;lifted=null;downSince=null;return null}
        if(!armed)return null
        if(flip && z < -8.2f) {
            if(downSince==null) downSince=now
            if(now-downSince!! >= 400) {fired=true;return Result.SILENCE}
        } else downSince=null
        if(answer && upright && near && farSeen && uprightBeforeNear && nearSince?.let { now-it >= 450 }==true) {
            fired=true;return Result.ANSWER
        }
        return null
    }
}
