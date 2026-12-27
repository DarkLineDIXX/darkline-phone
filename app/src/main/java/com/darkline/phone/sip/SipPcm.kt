package com.darkline.phone.sip

import java.io.File
import java.io.RandomAccessFile

/** Only accept SDK-produced PCM16 WAV with actual audible samples. No audio or path enters diagnostics. */
internal object SipPcm {
    enum class Result { AUDIBLE, MISSING, EMPTY, UNSUPPORTED, TRUNCATED, SILENT, IO_ERROR }
    fun hasSignal(file:File):Boolean=inspect(file)==Result.AUDIBLE
    fun inspect(file:File):Result=runCatching{
        if(!file.isFile) return@runCatching Result.MISSING
        RandomAccessFile(file,"r").use{r->
            fun tag()=ByteArray(4).also(r::readFully).toString(Charsets.US_ASCII)
            fun n32()=Integer.toUnsignedLong(Integer.reverseBytes(r.readInt()))
            fun n16()=java.lang.Short.reverseBytes(r.readShort()).toInt() and 65535
            if(r.length()<=44) return@use Result.EMPTY
            if(r.length()>536870912L || tag()!="RIFF")return@use Result.UNSUPPORTED
            val declared=n32();if(declared>r.length()-8)return@use Result.TRUNCATED
            if(tag()!="WAVE")return@use Result.UNSUPPORTED
            var validFormat=false
            var audio=false; var audible=false
            while(r.filePointer+8<=r.length()){
                val chunk=tag();val n=n32();val pos=r.filePointer
                if(n>r.length()-pos)return@use Result.TRUNCATED
                if(chunk=="fmt " && n>=16){
                    val encoding=n16();val channels=n16();val rate=n32();n32();val align=n16();val bits=n16()
                    validFormat=encoding==1 && channels in 1..8 && rate in 8000..192000 && bits==16 && align==channels*2
                }else if(chunk=="data" && validFormat){
                    if(n%2!=0L)return@use Result.TRUNCATED
                    audio=audio||n>0
                    val b=ByteArray(8192);var left=n;var hits=0
                    while(left>=2 && !audible){
                        val size=minOf(left,b.size.toLong()).toInt();r.readFully(b,0,size)
                        var i=0;while(i+1<size){
                            val sample=((b[i].toInt() and 255) or (b[i+1].toInt() shl 8)).toShort().toInt()
                            if(kotlin.math.abs(sample)>24 && ++hits>=32){audible=true;break};i+=2
                        };left-=size
                    }
                }
                r.seek(pos+n+(n%2))
            }
            when{!validFormat->Result.UNSUPPORTED;!audio->Result.EMPTY;audible->Result.AUDIBLE;else->Result.SILENT}
        }
    }.getOrDefault(Result.IO_ERROR)
}
