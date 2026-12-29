// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.ContentValues
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.AggregationExceptions
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.ui.ContactNumber
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable Android emulator provider assertions only. No account, network, call or SMS. */
@RunWith(AndroidJUnit4::class)
class ContactProviderAndroidTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get()=context.contentResolver
    private val repo get()=ContactRepository(context)
    private val created=mutableListOf<Long>()
    private val attempted=mutableListOf<String>()
    @Before fun fixture() {
        assertTrue("Disposable AVD required",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue("Read/write contacts granted by CI",repo.canRead()&&repo.canWrite())
    }
    @After fun cleanup() {
        (created+attempted.flatMap(::matchingRaws)).distinct().asReversed().forEach{raw->resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
    }
    private fun rawContactId(raw:Long):Long?=resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),
        arrayOf(RawContacts.CONTACT_ID),null,null,null)?.use{c->if(c.moveToFirst()&&!c.isNull(0))c.getLong(0)else null}
    private fun waitForRaw(raw:Long):Long {
        repeat(30){rawContactId(raw)?.let{return it};Thread.sleep(100)}
        error("Provider aggregation did not complete")
    }
    private fun matchingRaws(number:String):List<Long> =
        resolver.query(Data.CONTENT_URI,arrayOf(Data.RAW_CONTACT_ID),Data.MIMETYPE+"=? AND "+Data.DATA1+"=?",
            arrayOf(Phone.CONTENT_ITEM_TYPE,number),null)!!.use{c->buildList{while(c.moveToNext())add(c.getLong(0))}}
    private fun create(number:String,name:String):Long {
        assertTrue("Synthetic fixture absent before create",matchingRaws(number).isEmpty())
        attempted+=number
        val draft=ContactDraft(listOf(
            ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA2 to name)),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to number,Data.DATA2 to Phone.TYPE_MOBILE.toString()))))
        val result=repo.create(repo.localSource(),draft)
        assertTrue("Synthetic create failed",result is ContactSave.Stored)
        return (result as ContactSave.Stored).rawId.also{created+=it;waitForRaw(it)}
    }
    private fun phone(raw:Long):ContactNumber {
        val id=waitForRaw(raw)
        val key=resolver.query(ContentUris.withAppendedId(Contacts.CONTENT_URI,id),arrayOf(Contacts.LOOKUP_KEY),null,null,null)!!.use{
            assertTrue(it.moveToFirst());it.getString(0)
        }
        return resolver.query(Data.CONTENT_URI,arrayOf(Data._ID,Data.DATA1),Data.RAW_CONTACT_ID+"=? AND "+Data.MIMETYPE+"=?",
            arrayOf(raw.toString(),Phone.CONTENT_ITEM_TYPE),null)!!.use{c->
            assertTrue(c.moveToFirst());ContactNumber(c.getLong(0),id,key,"Synthetic test contact",c.getString(1),null,false)
        }
    }
    private fun load(raw:Long):ContactSnapshot {
        val result=repo.load(phone(raw));assertTrue("Provider read failed",result is ContactRead.Ready)
        return (result as ContactRead.Ready).value
    }
    private fun insert(raw:Long,mime:String,value:String):Long {
        val uri=resolver.insert(Data.CONTENT_URI,ContentValues().apply{
            put(Data.RAW_CONTACT_ID,raw);put(Data.MIMETYPE,mime);put(Data.DATA1,value)
        })
        return ContentUris.parseId(requireNotNull(uri))
    }
    private fun value(id:Long):String?=resolver.query(ContentUris.withAppendedId(Data.CONTENT_URI,id),arrayOf(Data.DATA1),null,null,null)
        ?.use{if(it.moveToFirst())it.getString(0)else null}
    private fun draft(snapshot:ContactSnapshot,raw:RawIdentity)=ContactDraft(snapshot.rowsFor(raw).filter{it.kind!=ContactFieldKind.PHOTO}.map{ContactDraftField.from(it)})

    @Test fun createsEditsSelectedRawAndPreservesUnknownRows(){
        val raw=create("+12025550121","DarkLineSynthetic121A")
        val unknown=insert(raw,"vnd.android.cursor.item/vnd.darkline.synthetic.unknown","synthetic preserved")
        val snapshot=load(raw);val identity=snapshot.raws.single{it.id==raw}
        val original=draft(snapshot,identity)
        val phone=original.fields.single{it.kind==ContactFieldKind.PHONE}
        val changed=original.replace(phone.with(Data.DATA1,"+12025550122")).copy(fields=original.replace(phone.with(Data.DATA1,"+12025550122")).fields+
            ContactDraftField.fresh(ContactFieldKind.NOTE,mapOf(Data.DATA1 to "Synthetic note")))
        assertTrue(repo.update(snapshot,identity,changed) is ContactSave.Stored)
        assertEquals("+12025550122",value(requireNotNull(phone.row).id))
        assertEquals("synthetic preserved",value(unknown))
        val after=load(raw)
        assertEquals(identity.source,after.raws.single{it.id==raw}.source)
        assertTrue(after.rows.any{it.rawId==raw&&it.kind==ContactFieldKind.NOTE&&it.value()=="Synthetic note"})
    }
    @Test fun staleVersionRejectsWithoutPartialWrite(){
        val raw=create("+12025550123","DarkLineSynthetic121B")
        val note=insert(raw,Note.CONTENT_ITEM_TYPE,"Before")
        val snapshot=load(raw);val identity=snapshot.raws.single{it.id==raw}
        val original=draft(snapshot,identity)
        val phone=original.fields.single{it.kind==ContactFieldKind.PHONE}
        // Simulate concurrent user/sync edit after snapshot; old version must not be accepted.
        assertEquals(1,resolver.update(ContentUris.withAppendedId(Data.CONTENT_URI,note),ContentValues().apply{put(Data.DATA1,"Changed independently")},null,null))
        val requested=original.replace(phone.with(Data.DATA1,"+12025550124"))
        assertEquals(ContactSave.Conflict,repo.update(snapshot,identity,requested))
        assertEquals("+12025550123",value(requireNotNull(phone.row).id))
        assertEquals("Changed independently",value(note))
    }
    @Test fun aggregateSourcesRemainSeparateAndSystemStarExplicit(){
        val a=create("+12025550125","DarkLineSynthetic121C")
        val b=create("+12025550126","DarkLineSynthetic121D")
        assertNotEquals(a,b)
        // Test-only explicit fixture aggregation: production never writes aggregation exceptions.
        resolver.update(AggregationExceptions.CONTENT_URI,ContentValues().apply{
            put(AggregationExceptions.TYPE,AggregationExceptions.TYPE_KEEP_TOGETHER)
            put(AggregationExceptions.RAW_CONTACT_ID1,a);put(AggregationExceptions.RAW_CONTACT_ID2,b)
        },null,null)
        repeat(30){if(rawContactId(a)==rawContactId(b))return@repeat;Thread.sleep(100)}
        assertEquals(waitForRaw(a),waitForRaw(b))
        val snapshot=load(a);val raw=snapshot.raws.single{it.id==a}
        assertTrue(snapshot.raws.any{it.id==b})
        val other=phone(b)
        val draft=draft(snapshot,raw)
        val requested=draft.copy(fields=draft.fields+ContactDraftField.fresh(ContactFieldKind.NOTE,mapOf(Data.DATA1 to "Source A only")))
        assertTrue(repo.update(snapshot,raw,requested) is ContactSave.Stored)
        assertEquals("+12025550126",value(other.id))
        val after=load(a)
        assertTrue(after.rows.any{it.rawId==a&&it.kind==ContactFieldKind.NOTE&&it.value()=="Source A only"})
        assertFalse(after.rows.any{it.rawId==b&&it.kind==ContactFieldKind.NOTE&&it.value()=="Source A only"})
        assertFalse(after.starred)
        assertTrue(repo.updateSystemStar(after,true) is ContactSave.Stored)
        assertTrue(load(a).starred)
    }
}
