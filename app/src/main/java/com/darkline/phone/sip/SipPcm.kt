package com.darkline.phone.sip

import java.io.File
import java.io.RandomAccessFile

/** Only accept SDK-produced PCM16 WAV with actual audible samples. No audio or path enters diagnostics. */
internal object SipPcm {
    enum class Result { AUDIBLE, MISSING, EMPTY, UNSUPPORTED, TRUNCATED, SILENT, IO_ERROR }
    private data class NativeHeader(val length:Long,val riff:Long,val data:Long,val channels:Int,val rate:Long,val byteRate:Long,val align:Int,val bits:Int)
    private fun nativeHeader(r:RandomAccessFile):NativeHeader? {
        if(r.length() !in 108..536870912L)return null
        fun tag()=ByteArray(4).also(r::readFully).toString(Charsets.US_ASCII)
        fun n32()=Integer.toUnsignedLong(Integer.reverseBytes(r.readInt()))
        fun n16()=java.lang.Short.reverseBytes(r.readShort()).toInt() and 65535
        if(tag()!="RIFF")return null
        val riff=n32()
        if(tag()!="WAVE" || tag()!="fmt " || n32()!=16L || n16()!=1)return null
        val channels=n16();val rate=n32();val byteRate=n32();val align=n16();val bits=n16()
        if(tag()!="data")return null
        val data=n32()
        if(channels !in 1..8 || rate !in 8000..192000 || bits!=16 || align!=2*channels || byteRate!=rate*align)return null
        return NativeHeader(r.length(),riff,data,channels,rate,byteRate,align,bits)
    }
    /**
     * Repair ONLY the known Mediastreamer2 MSFileRec new-file layout after native recording stops.
     * Its WAV writer writes a 44-byte header at offset zero after PCM was written starting at
     * offset zero; the declared data length is the original entire file length and the RIFF
     * size is declared data + 32 (instead of +36). No missing samples are invented or padded.
     * Source: https://github.com/BelledonneCommunications/mediastreamer2/blob/master/src/audiofilters/msfilerec.c
     * The exact paired size signature distinguishes it from an ordinary truncated WAV.
     * Never call on imported audio: this is the SDK-created private temporary file only.
     * The caller MUST still inspect real PCM samples normally after a successful normalization.
     */
    fun normalizeNativeHeader(file:File):Boolean=runCatching {
        if(!file.isFile)return@runCatching false
        RandomAccessFile(file,"rw").use { r ->
            val h=nativeHeader(r)?:return@use false
            val actual=h.length-44L
            if(actual<64 || actual%h.align!=0L || h.riff!=h.data+32L) return@use false
            // MSFileRec's new-file overwrite quirk, or the same RIFF off-by-four with full PCM payload.
            if(h.data!=h.length && h.data!=actual)return@use false
            // Keep the actual bytes untouched; update only the two little-endian size fields.
            r.seek(4);r.writeInt(Integer.reverseBytes((h.length-8).toInt()))
            r.seek(40);r.writeInt(Integer.reverseBytes(actual.toInt()))
            r.fd.sync();true
        }
    }.getOrDefault(false)
    // Only canonical header structural counters, never audio, paths, addresses, or arbitrary byte dumps.
    fun nativeDiagnostics(file:File):String=runCatching {
        RandomAccessFile(file,"r").use{r->nativeHeader(r)?.let { "riff=${it.riff} data=${it.data} rate=${it.rate} channels=${it.channels}" }?:"noncanonical"}
    }.getOrDefault("unreadable")
    fun hasSignal(file:File):Boolean=inspect(file)==Result.AUDIBLE
    fun inspect(file:File):Result=runCatching{
        if(!file.isFile) return@runCatching Result.MISSING
        RandomAccessFile(file,"r").use{r->
            fun tag()=ByteArray(4).also(r::readFully).toString(Charsets.US_ASCII)
            fun n32()=Integer.toUnsignedLong(Integer.reverseBytes(r.readInt()))
            fun n16()=java.lang.Short.reverseBytes(r.readShort()).toInt() and 65535
            if(r.length()<=44) return@use Result.EMPTY
            if(r.length()>536870912L || tag()!="RIFF")return@use Result.UNSUPPORTED
            val declared=n32();if(declared!=r.length()-8)return@use Result.TRUNCATED
            if(tag()!="WAVE")return@use Result.UNSUPPORTED
            var validFormat=false; var frameAlign=0
            var audio=false; var audible=false
            while(r.filePointer+8<=r.length()){
                val chunk=tag();val n=n32();val pos=r.filePointer
                if(n>r.length()-pos || n+n%2>r.length()-pos)return@use Result.TRUNCATED
                if(chunk=="fmt " && n>=16){
                    val encoding=n16();val channels=n16();val rate=n32();val byteRate=n32();val align=n16();val bits=n16()
                    validFormat=encoding==1 && channels in 1..8 && rate in 8000..192000 && bits==16 && align==channels*2 && byteRate==rate*align
                    frameAlign=if(validFormat)align else 0
                }else if(chunk=="data" && validFormat){
                    if(n%frameAlign!=0L)return@use Result.TRUNCATED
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
            if(r.filePointer!=r.length())return@use Result.TRUNCATED
            when{!validFormat->Result.UNSUPPORTED;!audio->Result.EMPTY;audible->Result.AUDIBLE;else->Result.SILENT}
        }
    }.getOrDefault(Result.IO_ERROR)
}
