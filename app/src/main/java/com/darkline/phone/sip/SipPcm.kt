package com.darkline.phone.sip

import java.io.File
import java.io.RandomAccessFile

/** Only accept SDK-produced, decoded PCM WAV with an audible signal. Never claims both speakers spoke. */
internal object SipPcm {
    fun hasSignal(file:File):Boolean=runCatching{
        RandomAccessFile(file,"r").use{r->
            fun tag()=ByteArray(4).also(r::readFully).toString(Charsets.US_ASCII)
            fun n32()=Integer.toUnsignedLong(Integer.reverseBytes(r.readInt()))
            fun n16()=java.lang.Short.reverseBytes(r.readShort()).toInt() and 65535
            if(r.length() !in 45..536870912L || tag()!="RIFF")return@use false
            n32();if(tag()!="WAVE")return@use false
            var validFormat=false
            while(r.filePointer+8<=r.length()){
                val chunk=tag();val n=n32();val pos=r.filePointer
                if(n>r.length()-pos)return@use false
                if(chunk=="fmt " && n>=16){
                    val encoding=n16();val channels=n16();val rate=n32();n32();n16();val bits=n16()
                    validFormat=encoding==1 && channels in 1..8 && rate in 8000..192000 && bits==16
                }else if(chunk=="data" && validFormat){
                    val b=ByteArray(8192);var left=n-(n%2);var hits=0
                    while(left>=2){
                        val size=minOf(left,b.size.toLong()).toInt();r.readFully(b,0,size)
                        var i=0;while(i+1<size){
                            val sample=((b[i].toInt() and 255) or (b[i+1].toInt() shl 8)).toShort().toInt()
                            if(kotlin.math.abs(sample)>24 && ++hits>=32)return@use true
                            i+=2
                        };left-=size
                    }
                }
                r.seek(pos+n+(n%2))
            };false
        }
    }.getOrDefault(false)
}
