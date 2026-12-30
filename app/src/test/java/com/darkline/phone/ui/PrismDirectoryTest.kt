// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class PrismDirectoryTest {
    private val mobile=ContactNumber(40,4,"fixture","Алексей Примеров","+12025550140",null,true,accountName="one@example.invalid",accountType="com.google")
    private val work=mobile.copy(id=41,number="+12025550141",accountName="two@example.invalid")
    private val other=mobile.copy(id=42,contactId=5,name="Борис",number="+12025550142",starred=false,accountName=null,accountType=null)
    @Test fun workSearchOrAccountNeverRoutesToOtherSource(){
        val result=prismContactDirectory(listOf(mobile,work,other),listOf(work),"US",Locale("ru"),false,true,false,true)
        assertEquals(work,result.sections.getValue("А").single())
        assertTrue(result.favorites.isEmpty())
        assertTrue(matchesDirectoryAccount(other,LOCAL_DIRECTORY_ACCOUNT))
        assertTrue(matchesDirectoryAccount(work,work.accountName))
        assertFalse(matchesDirectoryAccount(mobile,work.accountName))
        assertTrue(matchesDirectoryAccount(other.copy(accountName="device",accountType="system"),LOCAL_DIRECTORY_ACCOUNT,"device","system"))
    }
    @Test fun reversibleExactDuplicatesAndFullAlphabet(){
        val clone=other.copy(id=43,contactId=6)
        val same=listOf(mobile,work,other,clone)
        fun render(hide:Boolean,search:Boolean=false)=prismContactDirectory(same,same,"US",Locale("ru"),hide,search,false,true)
        assertEquals(3,render(false).count)
        assertEquals(2,render(true).count)
        assertEquals(1,render(true).duplicateCount)
        assertEquals(3,render(true,true).count)
        assertEquals(3,render(false).count)
        assertEquals(listOf("А","Б"),render(true).sections.keys.toList())
        assertEquals(mobile,render(true).favorites.single())
        assertEquals(4,same.size)
    }
}
