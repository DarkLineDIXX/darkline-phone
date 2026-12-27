package com.darkline.phone.sip

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File

class SipUnitTest {
    @Test fun staleActionsCannotAffectReplacementCall(){for(action in listOf("sip.accept","sip.end","sip.record","sip.route","sip.dtmf","sip.mute","sip.hold")) {
        assertFalse(action,SipActionGuard.permits(action,"new","old"));assertTrue(action,SipActionGuard.permits(action,"new","new"))
    }}
    @Test fun liveActionsNeverAcceptMissingIdentity(){assertFalse(SipActionGuard.permits("sip.end",null,null));assertFalse(SipActionGuard.permits("sip.accept","new",null));assertFalse(SipActionGuard.permits("sip.record",null,"stale"))}
    @Test fun registrationAndDialStaySeparateFromCallTokens(){for(a in listOf("sip.start","sip.stop","sip.dial"))assertTrue(SipActionGuard.permits(a,null,null));assertFalse(SipActionGuard.permits("other","a","a"))}
    @Test fun acceptsProviderAccountAndPhoneExtension(){assertEquals("sip:+998710000000@pbx.example:5061",SipAddress.target("+998710000000","pbx.example:5061"))}
    @Test fun explicitDestinationOverridesDefaultDomain(){assertEquals("sip:sales@pbx.example",SipAddress.target("sip:sales@pbx.example","local.invalid"))}
    @Test fun noHeaderOrParameterInjection(){for(s in listOf("110@pbx.example;transport=udp","bob%0d%0a","bob?x=1","sip:alice@a@b","12\r\nVia:evil")) assertNull(s,SipAddress.target(s,"example.com"))}
    @Test fun respectsPortBounds(){assertTrue(SipAddress.host("10.10.0.1:65000"));for(s in listOf("test:0","test:65536","test:bad","test:","::1","x..test"))assertFalse(s,SipAddress.host(s))}
    @Test fun acceptsBracketedIpv6(){assertTrue(SipAddress.host("[2001:db8::1]:5061"));assertFalse(SipAddress.host("[not-v6]:123"))}
    @Test fun localSipPermissionClassification(){
        for(host in listOf("10.0.2.2:15060","192.168.1.3","172.16.0.1","172.31.255.255","127.0.0.1:5060","169.254.4.5","localhost","office-pbx","pbx.local","phone.home.arpa","[::1]","[fd00::3]:5061","[fe80::1]")) assertTrue(host,SipAddress.localHost(host))
        for(host in listOf("sip.provider.com:5061","203.0.113.10","172.32.0.1","172.15.0.1","100.64.0.1","[2001:db8::1]:5061","","broken:port")) assertFalse(host,SipAddress.localHost(host))
    }
    private fun wave(amplitude:Int, act:(File)->Unit){
        val f=File.createTempFile("darkline-wav-", ".wav")
        try{val samples=800;val b=ByteBuffer.allocate(samples*2+44).order(ByteOrder.LITTLE_ENDIAN)
            fun tag(t:String){b.put(t.toByteArray())}
            tag("RIFF");b.putInt(samples*2+36);tag("WAVE");tag("fmt ");b.putInt(16);b.putShort(1);b.putShort(1)
            b.putInt(8000);b.putInt(16000);b.putShort(2);b.putShort(16);tag("data");b.putInt(samples*2);repeat(samples){b.putShort((if(it%2==0)amplitude else -amplitude).toShort())}
            f.writeBytes(b.array());act(f)
        }finally{f.delete()}
    }
    @Test fun acceptsAudiblePcm(){wave(3200){assertTrue(SipPcm.hasSignal(it))}}
    @Test fun silentRecordingIsNotSuccess(){wave(0){assertEquals(SipPcm.Result.SILENT,SipPcm.inspect(it));assertFalse(SipPcm.hasSignal(it))}}
    @Test fun truncatedWaveIsNotSuccess(){wave(2000){f->f.writeBytes(f.readBytes().copyOf(46));assertEquals(SipPcm.Result.TRUNCATED,SipPcm.inspect(f));assertFalse(SipPcm.hasSignal(f))}}
    @Test fun emptyMissingAndMalformedRecordingsStayDistinct(){wave(2000){f->
        val bytes=f.readBytes();f.writeBytes(bytes.copyOf(44));assertEquals(SipPcm.Result.EMPTY,SipPcm.inspect(f))
        bytes[0]=0;f.writeBytes(bytes);assertEquals(SipPcm.Result.UNSUPPORTED,SipPcm.inspect(f))
        f.delete();assertEquals(SipPcm.Result.MISSING,SipPcm.inspect(f))
    }}
    @Test fun nativeRecorderOverwriteHeaderCanBeNormalizedWithoutInventingAudio(){wave(3200){f->
        val bytes=f.readBytes();val actual=bytes.size-44
        val hdr=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(4,bytes.size+32);hdr.putInt(40,bytes.size);f.writeBytes(bytes)
        assertEquals(SipPcm.Result.TRUNCATED,SipPcm.inspect(f))
        assertTrue(SipPcm.normalizeNativeHeader(f));assertTrue(SipPcm.hasSignal(f))
        val fixed=f.readBytes();val fixedHdr=ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(bytes.size,fixed.size);assertEquals(fixed.size-8,fixedHdr.getInt(4));assertEquals(actual,fixedHdr.getInt(40))
        assertArrayEquals(bytes.copyOfRange(44,bytes.size),fixed.copyOfRange(44,fixed.size))
    }}
    @Test fun nativeRiffOffByFourPreservesCompletePcmAndSilenceStillFails(){wave(0){f->
        val bytes=f.readBytes();ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4,bytes.size-12);f.writeBytes(bytes)
        assertTrue(SipPcm.normalizeNativeHeader(f));assertEquals(SipPcm.Result.SILENT,SipPcm.inspect(f))
        assertArrayEquals(bytes.copyOfRange(44,bytes.size),f.readBytes().copyOfRange(44,bytes.size))
    }}
    @Test fun ordinaryTruncatedWaveIsNeverNormalized(){wave(3200){f->
        val bytes=f.readBytes();f.writeBytes(bytes.copyOf(bytes.size-44));assertFalse(SipPcm.normalizeNativeHeader(f));assertFalse(SipPcm.hasSignal(f))
    }}
    @Test fun malformedNativeSizesAndFormatAreNeverNormalized(){wave(3200){f->
        val bytes=f.readBytes();val hdr=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(4,bytes.size+32);hdr.putInt(40,bytes.size);hdr.putInt(28,1);f.writeBytes(bytes)
        assertFalse(SipPcm.normalizeNativeHeader(f));assertFalse(SipPcm.hasSignal(f))
    }}

    @Test fun oneSidedPlausibleSizeMismatchIsNotTheNativeQuirk(){wave(3200){f->
        val bytes=f.readBytes();ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(40,bytes.size);f.writeBytes(bytes)
        assertEquals(SipPcm.Result.TRUNCATED,SipPcm.inspect(f));assertFalse(SipPcm.normalizeNativeHeader(f));assertArrayEquals(bytes,f.readBytes())
    }}

}
