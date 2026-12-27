package com.darkline.phone.telecom

import android.app.KeyguardManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import com.darkline.phone.media.MediaPreferences

/** Registers only for an eligible individual incoming call; runs on main looper with telecom callbacks. */
internal class IncomingGestures(private val context:Context,private val callback:(GestureGate.Result)->Unit):SensorEventListener {
    private val sensors=context.getSystemService(SensorManager::class.java)
    private var gate:GestureGate?=null
    fun start() {
        val manager=sensors ?: return
        val prefs=MediaPreferences(context)
        val accelerometer=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val proximity=manager.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        val allowAnswer=prefs.raiseToAnswer && proximity!=null && canAnswer()
        if(!prefs.flipToSilence && !allowAnswer)return
        gate=GestureGate(prefs.flipToSilence,allowAnswer)
        if(!manager.registerListener(this,accelerometer,SensorManager.SENSOR_DELAY_UI)) {close();return}
        if(allowAnswer && proximity!=null) manager.registerListener(this,proximity,SensorManager.SENSOR_DELAY_UI)
    }
    private fun canAnswer()=context.getSystemService(PowerManager::class.java)?.isInteractive==true &&
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked==false
    override fun onAccuracyChanged(sensor:Sensor?, accuracy:Int)=Unit
    override fun onSensorChanged(event:SensorEvent) {
        val now=SystemClock.elapsedRealtime()
        when(event.sensor.type) {
            Sensor.TYPE_PROXIMITY -> gate?.proximity(now,event.values[0]<minOf(5f,event.sensor.maximumRange))
            Sensor.TYPE_ACCELEROMETER -> {
                val result=gate?.motion(now,event.values[0],event.values[1],event.values[2]) ?: return
                val prefs=MediaPreferences(context)
                val allowed=if(result==GestureGate.Result.ANSWER) prefs.raiseToAnswer && canAnswer() else prefs.flipToSilence
                close()
                if(allowed) callback(result)
            }
        }
    }
    fun close() {sensors?.unregisterListener(this);gate=null}
}
