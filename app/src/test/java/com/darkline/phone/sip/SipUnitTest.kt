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
    @Test fun silentRecordingIsNotSuccess(){wave(0){assertFalse(SipPcm.hasSignal(it))}}
    @Test fun truncatedWaveIsNotSuccess(){wave(2000){f->f.writeBytes(f.readBytes().copyOf(46));assertFalse(SipPcm.hasSignal(f))}}
}
