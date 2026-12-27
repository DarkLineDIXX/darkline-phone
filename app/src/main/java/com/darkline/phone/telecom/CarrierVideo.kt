package com.darkline.phone.telecom

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** Telecom's vendor VideoCall owns the media; never open a camera or intercept frames ourselves. */
@Composable internal fun CarrierVideo(call:LiveCall) {
    val c=LocalContext.current
    val v=Session.service?.videoProvider(call.id) ?: return
    var useCamera by remember(call.id) { mutableStateOf(false) }
    var error by remember(call.id) { mutableStateOf(false) }
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        useCamera=granted; error=!granted
    }
    key(call.id,v) {
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(VideoProfile.isReceptionEnabled(call.videoState)) {
                VideoPane(v,null,false,Modifier.fillMaxWidth().height(172.dp)) {error=true}
            }
            if(VideoProfile.isTransmissionEnabled(call.videoState)) {
                if(useCamera) {
                    val cameraId=remember(v,useCamera) {
                        runCatching {
                            val cm=c.getSystemService(CameraManager::class.java) ?: return@runCatching null
                            cm.cameraIdList.find { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING)==CameraCharacteristics.LENS_FACING_FRONT } ?: cm.cameraIdList.firstOrNull()
                        }.getOrNull()
                    }
                    if(cameraId!=null) VideoPane(v,cameraId,true,Modifier.size(112.dp,84.dp)) {error=true}
                    else Text(c.tr("No camera available","Камера недоступна"))
                }
                OutlinedButton({
                    if(useCamera) useCamera=false
                    else if(c.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) { error=false;useCamera=true }
                    else camera.launch(Manifest.permission.CAMERA)
                }) {Text(if(useCamera)c.tr("Turn camera off","Выключить камеру") else c.tr("Turn camera on","Включить камеру"))}
            }
            if(error) Text(c.tr("Video unavailable; audio remains active","Видео недоступно; аудиосвязь сохраняется"))
        }
    }
}

@Composable private fun VideoPane(provider:InCallService.VideoCall, camera:String?, local:Boolean, modifier:Modifier, onError:()->Unit) {
    val context=LocalContext.current
    val render=remember(provider,local,camera) { TelecomTexture(context,provider,camera,local,onError) }
    AndroidView(factory={render},modifier=modifier.background(Color.Black))
    DisposableEffect(render) { onDispose { render.close() } }
}

private class TelecomTexture(
    context:Context,private val video:InCallService.VideoCall,private val camera:String?,
    private val local:Boolean,private val problem:()->Unit
): TextureView(context),TextureView.SurfaceTextureListener {
    private var current:Surface?=null
    private var closed=false
    init {surfaceTextureListener=this}
    private fun attach(t:SurfaceTexture) {
        if(closed || current!=null || windowVisibility!=VISIBLE) return
        val s=Surface(t);current=s
        runCatching {
            @Suppress("DEPRECATION") val rotation=context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
            video.setDeviceOrientation(when(rotation){Surface.ROTATION_90->90; Surface.ROTATION_180->180; Surface.ROTATION_270->270; else->0})
            if(local){video.setCamera(camera);video.setPreviewSurface(s)} else video.setDisplaySurface(s)
        }.onFailure { detachSurface();problem() }
    }
    private fun detachSurface() {
        val s=current ?: return
        runCatching { if(local){video.setPreviewSurface(null);video.setCamera(null)} else video.setDisplaySurface(null) }
        s.release();current=null
    }
    override fun onSurfaceTextureAvailable(t:SurfaceTexture,width:Int,height:Int){attach(t)}
    override fun onSurfaceTextureSizeChanged(t:SurfaceTexture,width:Int,height:Int)=Unit
    override fun onSurfaceTextureUpdated(t:SurfaceTexture)=Unit
    override fun onSurfaceTextureDestroyed(t:SurfaceTexture):Boolean {detachSurface();return true}
    override fun onWindowVisibilityChanged(vis:Int){super.onWindowVisibilityChanged(vis);if(vis!=VISIBLE)detachSurface() else surfaceTexture?.let(::attach)}
    fun close(){closed=true;detachSurface();surfaceTextureListener=null}
}
