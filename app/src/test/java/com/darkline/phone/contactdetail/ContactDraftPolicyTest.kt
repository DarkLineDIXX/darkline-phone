// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import org.junit.Assert.*
import org.junit.Test

class ContactDraftPolicyTest {
    private fun row(id:Long,raw:Long,kind:ContactFieldKind,v:String,readOnly:Boolean=false)=
        ContactRow(id,raw,1,kind,readOnly,mapOf(Data.DATA1 to v))
    private fun phone(value:String)=ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to value,Data.DATA2 to Phone.TYPE_MOBILE.toString()))

    @Test fun patchContainsOnlyExplicitChangedColumnsAndStableRow() {
        val original=row(10,100,ContactFieldKind.PHONE,"+12025550100")
        val note=row(11,100,ContactFieldKind.NOTE,"Fixture note")
        val edit=ContactDraftField.from(original).with(Data.DATA1,"+12025550101")
        val plan=ContactDraftPolicy.plan(listOf(original,note),ContactDraft(listOf(edit,ContactDraftField.from(note))))
        assertEquals(listOf(ContactPatch.Change(original,mapOf(Data.DATA1 to "+12025550101"))),plan)
    }
    @Test fun removalRequiresExplicitIdentityAndOtherRawCannotPatch() {
        val p=row(10,100,ContactFieldKind.PHONE,"+12025550100")
        val n=row(11,100,ContactFieldKind.NOTE,"Fixture note")
        val foreign=row(11,200,ContactFieldKind.NOTE,"Other source")
        assertThrows(IllegalArgumentException::class.java){ContactDraftPolicy.plan(listOf(p,n),ContactDraft(listOf(ContactDraftField.from(p))))}
        assertThrows(IllegalArgumentException::class.java){ContactDraftPolicy.plan(listOf(p,n),ContactDraft(listOf(ContactDraftField.from(p),ContactDraftField.from(foreign))))}
        val draft=ContactDraft(listOf(ContactDraftField.from(p),ContactDraftField.from(n))).remove(ContactDraftField.from(n))
        assertEquals(listOf(ContactPatch.Remove(n)),ContactDraftPolicy.plan(listOf(p,n),draft))
    }
    @Test fun readonlyAndLastTelephoneCannotBeAccidentallyChanged() {
        val p=row(10,100,ContactFieldKind.PHONE,"+12025550100",true)
        assertThrows(IllegalArgumentException::class.java){ContactDraftPolicy.plan(listOf(p),ContactDraft(listOf(ContactDraftField.from(p).with(Data.DATA1,"+12025550102"))))}
        assertThrows(IllegalArgumentException::class.java){ContactDraftPolicy.plan(listOf(p),ContactDraft(emptyList(),setOf(p.id)))}
        assertThrows(IllegalArgumentException::class.java){ContactDraftPolicy.plan(emptyList(),ContactDraft(listOf(phone(""))))}
        val unrelated=row(20,100,ContactFieldKind.NOTE,"Fixture note")
        assertTrue(ContactDraftPolicy.plan(listOf(unrelated),ContactDraft(listOf(ContactDraftField.from(unrelated))),otherRawHasPhone=true).isEmpty())
    }
    @Test fun departmentOnlyAndSocialRowAreBothRetainedInPlan() {
        val phone=phone("+12025550188")
        val dept=ContactDraftField.fresh(ContactFieldKind.ORGANIZATION,mapOf(Data.DATA5 to "Warehouse"))
        val social=ContactDraftField.fresh(ContactFieldKind.WEBSITE,mapOf(Data.DATA1 to "https://t.me/fixture_handle",Data.DATA2 to "0",Data.DATA3 to "Telegram"))
        val plan=ContactDraftPolicy.plan(emptyList(),ContactDraft(listOf(phone,dept,social)))
        assertEquals(3,plan.size)
        assertEquals(ContactPatch.Add(ContactFieldKind.ORGANIZATION,mapOf(Data.DATA5 to "Warehouse")),plan[1])
        assertEquals(ContactPatch.Add(ContactFieldKind.WEBSITE,social.values),plan[2])
    }
    @Test fun validatesLinksBirthdayAndNewRowsWithoutChangingLegacyData() {
        assertEquals("https://t.me/fixture_handle",ContactDraftPolicy.safeWebLink("https://t.me/fixture_handle"))
        assertNull(ContactDraftPolicy.safeWebLink("javascript:alert(1)"))
        assertNull(ContactDraftPolicy.safeWebLink("https://name@evil.example/"))
        assertTrue(ContactDraftPolicy.validBirthday("--02-29"))
        assertFalse(ContactDraftPolicy.validBirthday("2025-02-29"))
        assertTrue(ContactDraftPolicy.validBirthday("2024-02-29"))
        val p=row(10,100,ContactFieldKind.PHONE,"+12025550100")
        val legacy=row(11,100,ContactFieldKind.WEBSITE,"old-invalid-provider-format")
        val note=ContactDraftField.fresh(ContactFieldKind.NOTE,mapOf(Data.DATA1 to ""))
        assertEquals(emptyList<ContactPatch>(),ContactDraftPolicy.plan(listOf(p,legacy),ContactDraft(
            listOf(ContactDraftField.from(p),ContactDraftField.from(legacy),note))))
        assertThrows(IllegalArgumentException::class.java){ContactDraftPolicy.plan(listOf(p,legacy),ContactDraft(listOf(ContactDraftField.from(p),
            ContactDraftField.from(legacy).with(Data.DATA1,"file:///data/local/tmp"))))}
    }
}
