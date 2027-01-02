// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.Manifest
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentUris
import android.content.Context
import android.content.OperationApplicationException
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.*
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import com.darkline.phone.ui.ContactNumber
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.ui.dialString
import java.net.URI
import java.time.LocalDate
import java.time.MonthDay
import java.util.UUID

/** Contact snapshots are only loaded for a selected aggregate; never logged or persisted. */
internal data class ContactSource(val name:String?,val type:String?,val dataSet:String?=null) {
    init { require((name==null)==(type==null)) }
}
internal data class RawIdentity(val id:Long,val contactId:Long,val version:Long,val source:ContactSource,
    val readOnly:Boolean,val starred:Boolean)
internal enum class ContactFieldKind(val mime:String,val columns:Set<String>) {
    NAME(StructuredName.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2,Data.DATA3,Data.DATA4,Data.DATA5,Data.DATA6)),
    PHONE(Phone.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2,Data.DATA3)),
    EMAIL(Email.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2,Data.DATA3)),
    WEBSITE(Website.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2,Data.DATA3)),
    NOTE(Note.CONTENT_ITEM_TYPE,setOf(Data.DATA1)),
    ORGANIZATION(Organization.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2,Data.DATA4,Data.DATA5)),
    ADDRESS(StructuredPostal.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2,Data.DATA3)),
    BIRTHDAY(Event.CONTENT_ITEM_TYPE,setOf(Data.DATA1,Data.DATA2)),
    PHOTO(Photo.CONTENT_ITEM_TYPE,emptySet())
}
internal data class ContactRow(val id:Long,val rawId:Long,val version:Long,val kind:ContactFieldKind,
    val readOnly:Boolean,val values:Map<String,String?>) {
    fun value(column:String=Data.DATA1)=values[column].orEmpty()
}
internal data class ContactSnapshot(val id:Long,val lookup:String,val updated:Long,val name:String,val photo:String?,
    val starred:Boolean,val selectedRawId:Long,val raws:List<RawIdentity>,val rows:List<ContactRow>) {
    fun rowsFor(raw:RawIdentity)=rows.filter{it.rawId==raw.id}
    fun editableRaws()=raws.filterNot{it.readOnly}
}
internal data class ContactDraftField(val key:String,val row:ContactRow?,val kind:ContactFieldKind,val values:Map<String,String?>) {
    fun value(column:String=Data.DATA1)=values[column].orEmpty()
    fun with(column:String,value:String?):ContactDraftField {
        require(column in kind.columns);return copy(values=values+(column to value))
    }
    companion object {
        fun from(row:ContactRow)=ContactDraftField("row-"+row.id,row,row.kind,row.values)
        fun fresh(kind:ContactFieldKind,values:Map<String,String?> = emptyMap()):ContactDraftField {
            require(kind!=ContactFieldKind.PHOTO && values.keys.all{it in kind.columns})
            return ContactDraftField(UUID.randomUUID().toString(),null,kind,values)
        }
    }
}
internal sealed interface ContactPhotoChange {
    data object Keep:ContactPhotoChange
    data object Remove:ContactPhotoChange
    class Replace(val jpeg:ByteArray):ContactPhotoChange
}
internal data class ContactDraft(val fields:List<ContactDraftField>,val removed:Set<Long> = emptySet(),
    val photo:ContactPhotoChange=ContactPhotoChange.Keep) {
    fun replace(field:ContactDraftField)=copy(fields=fields.map{if(it.key==field.key)field else it})
    fun remove(field:ContactDraftField):ContactDraft {
        require(field.row?.readOnly!=true)
        return copy(fields=fields.filterNot{it.key==field.key},removed=field.row?.let{removed+it.id}?:removed)
    }
}
internal sealed interface ContactPatch {
    data class Add(val kind:ContactFieldKind,val values:Map<String,String?>):ContactPatch
    data class Change(val row:ContactRow,val values:Map<String,String?>):ContactPatch
    data class Remove(val row:ContactRow):ContactPatch
}
internal object ContactDraftPolicy {
    const val MAX_FIELDS=64
    const val MAX_PHOTO_BYTES=250_000
    fun safeWebLink(text:String):String?=runCatching{
        val value=text.trim()
        require(value.length in 1..2048 && value.none{it.isISOControl()||it.isWhitespace()})
        val uri=URI(value)
        require(uri.scheme?.lowercase() in setOf("https","http") && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo==null && uri.port in -1..65535)
        value
    }.getOrNull()
    fun safeEmail(text:String):String? {
        val clean=text.trim()
        return clean.takeIf{it.length in 3..254 && it.count{c->c=='@'}==1 &&
            it.substringBefore('@').isNotBlank() && it.substringAfter('@').contains('.') &&
            it.none{c->c.isISOControl()||c.isWhitespace()||c in "<>,"}}
    }
    fun validBirthday(text:String)=runCatching{
        if(text.matches(Regex("--\\d{2}-\\d{2}")))MonthDay.parse(text)
        else {require(text.matches(Regex("\\d{4}-\\d{2}-\\d{2}")));LocalDate.parse(text)}
        true
    }.getOrDefault(false)
    private fun blank(f:ContactDraftField)=when(f.kind) {
        ContactFieldKind.NAME->f.kind.columns.all{f.value(it).isBlank()}
        ContactFieldKind.ORGANIZATION->listOf(Data.DATA1,Data.DATA4,Data.DATA5).all{f.value(it).isBlank()}
        else->f.value().isBlank()
    }
    private fun validate(f:ContactDraftField,patch:Map<String,String?>) {
        require(patch.isNotEmpty() && patch.keys.all{it in f.kind.columns})
        require(patch.values.filterNotNull().all{it.length<=4096 && it.none{c->c=='\u0000'}})
        if(Data.DATA1 in patch && f.value().isNotBlank()) when(f.kind) {
            ContactFieldKind.PHONE->require(dialString(f.value())!=null)
            ContactFieldKind.EMAIL->require(safeEmail(f.value())!=null)
            ContactFieldKind.WEBSITE->require(safeWebLink(f.value())!=null)
            ContactFieldKind.BIRTHDAY->require(validBirthday(f.value()))
            else->Unit
        }
        if(f.kind==ContactFieldKind.BIRTHDAY) require(f.value(Data.DATA2).toIntOrNull()==Event.TYPE_BIRTHDAY)
        if(Data.DATA2 in patch && f.kind in setOf(ContactFieldKind.PHONE,ContactFieldKind.EMAIL,ContactFieldKind.WEBSITE,ContactFieldKind.ADDRESS,ContactFieldKind.ORGANIZATION))
            require(f.value(Data.DATA2).toIntOrNull()?.let{it in 0..99}==true)
    }
    /** Absence is not deletion. Require explicit IDs and patch only changed known columns.
     * Invalid preexisting data is preserved unless the user edits the invalid value. */
    fun plan(baseline:List<ContactRow>,draft:ContactDraft,otherRawHasPhone:Boolean=false):List<ContactPatch> {
        require(draft.fields.size<=MAX_FIELDS && draft.removed.size<=MAX_FIELDS && baseline.size<=MAX_FIELDS)
        require(baseline.map{it.id}.distinct().size==baseline.size)
        require(draft.fields.map{it.key}.distinct().size==draft.fields.size)
        val base=baseline.associateBy{it.id}
        val represented=draft.fields.mapNotNull{it.row?.id}
        require(represented.distinct().size==represented.size && represented.none{it in draft.removed})
        require((represented.toSet()+draft.removed)==baseline.filter{it.kind!=ContactFieldKind.PHOTO}.map{it.id}.toSet())
        val changes=mutableListOf<ContactPatch>()
        for(id in draft.removed) {
            val row=requireNotNull(base[id]);require(!row.readOnly && row.kind!=ContactFieldKind.PHOTO)
            changes+=ContactPatch.Remove(row)
        }
        for(f in draft.fields) {
            require(f.kind!=ContactFieldKind.PHOTO && f.values.keys.all{it in f.kind.columns})
            val old=f.row
            if(old==null) {
                if(blank(f))continue
                val patch=f.values.filterValues{it!=null && it.isNotBlank()}
                validate(f,patch);changes+=ContactPatch.Add(f.kind,patch)
            } else {
                require(old==base[old.id] && f.kind==old.kind)
                val patch=f.kind.columns.filter{f.values[it]!=old.values[it]}.associateWith{f.values[it]}
                if(patch.isEmpty())continue
                require(!old.readOnly && !blank(f));validate(f,patch);changes+=ContactPatch.Change(old,patch)
            }
        }
        require(otherRawHasPhone||draft.fields.any{it.kind==ContactFieldKind.PHONE && dialString(it.value())!=null})
        if(draft.photo is ContactPhotoChange.Replace)require(draft.photo.jpeg.size in 1..MAX_PHOTO_BYTES)
        if(draft.photo !is ContactPhotoChange.Keep)require(baseline.count{it.kind==ContactFieldKind.PHOTO}<=1 &&
            baseline.none{it.kind==ContactFieldKind.PHOTO && it.readOnly})
        val editedBytes=changes.sumOf{patch->when(patch){
            is ContactPatch.Add->patch.values.values.filterNotNull().sumOf{it.toByteArray(Charsets.UTF_8).size}
            is ContactPatch.Change->patch.values.values.filterNotNull().sumOf{it.toByteArray(Charsets.UTF_8).size}
            is ContactPatch.Remove->0
        }}
        require(editedBytes<=180_000)
        return changes
    }
}
internal sealed interface ContactRead {
    data class Ready(val value:ContactSnapshot):ContactRead
    data object NotAvailable:ContactRead
    data object Permission:ContactRead
}
internal enum class ContactCreateFailure { WRITE_REJECTED, INSERT_RESULT, ACCOUNT_READBACK, PHONE_READBACK, NAME_READBACK }
internal sealed interface ContactSave {
    data class Stored(val rawId:Long):ContactSave
    /** Core contact exists; these optional groups were not fully verified. Never recreate it. */
    data class Partial(val rawId:Long,val unconfirmed:Set<ContactFieldKind>):ContactSave
    data object Unchanged:ContactSave
    data object Permission:ContactSave
    data object Invalid:ContactSave
    data object Conflict:ContactSave
    /** A provider/Binder exception after submission may not prove rollback. Don't retry blindly. */
    data object Uncertain:ContactSave
    /** A create may already exist. The editor must not offer another Save. */
    data class CreationUnconfirmed(val stage:ContactCreateFailure):ContactSave
}
internal class ContactRepository(private val context:Context,
    private val testCreateQuery:((Uri,Array<String>,String?,Array<String>?)->Cursor?)?=null,
    private val testCreateBatch:((ArrayList<ContentProviderOperation>)->Array<ContentProviderResult>)?=null) {
    private val resolver get()=context.contentResolver
    fun canRead()=context.checkSelfPermission(Manifest.permission.READ_CONTACTS)==PackageManager.PERMISSION_GRANTED
    fun canWrite()=context.checkSelfPermission(Manifest.permission.WRITE_CONTACTS)==PackageManager.PERMISSION_GRANTED
    fun localSource()=if(Build.VERSION.SDK_INT>=30)ContactSource(RawContacts.getLocalAccountName(context),RawContacts.getLocalAccountType(context))
        else ContactSource(null,null)
    /** Android O+ exposes only accounts made visible by user selection. No token or GET_ACCOUNTS. */
    @SuppressLint("MissingPermission")
    fun selectedGoogleSource(name:String?,type:String?):ContactSource? {
        if(type!="com.google"||name.isNullOrBlank()||name.length>512||name.any{it.isISOControl()})return null
        return runCatching{AccountManager.get(context).getAccountsByType(type).singleOrNull{it.name==name}
            ?.let{ContactSource(it.name,it.type)}}.getOrNull()
    }
    private fun Cursor.s(column:String):String?=getColumnIndexOrThrow(column).let{if(isNull(it))null else getString(it)}
    private fun Cursor.l(column:String):Long=getColumnIndexOrThrow(column).let{require(!isNull(it));getLong(it)}
    private fun Cursor.b(column:String)=l(column)!=0L
    private fun photoUri(value:String?)=value?.takeIf{it.length<=2048 && Uri.parse(it).scheme=="content" && Uri.parse(it).authority==ContactsContract.AUTHORITY}
    /** AOSP query projection maps omit its read-only columns on many Android versions,
     * although both flags are used in provider write WHERE guards. Request only IDs of
     * rows explicitly matching flag=0. Unsupported/missing predicates fail closed to
     * read-only; a permission revocation continues to produce the Permission result.
     * No flag is ever inferred from account type or missing cursor columns.
     * The atomic write batch independently rechecks raw and row flag/version/identity. */
    private fun writableIds(uri:Uri,idColumn:String,selection:String,args:Array<String>,limit:Int):Set<Long> = try {
        resolver.query(uri,arrayOf(idColumn),selection,args,null)?.use { cursor->
            buildSet<Long>{while(cursor.moveToNext()){require(size<limit);add(cursor.l(idColumn))}}
        }?:emptySet()
    }catch(error:SecurityException){throw error}
    catch(_:Exception){emptySet()}
    private data class Header(val id:Long,val lookup:String,val updated:Long,val display:String,val photo:String?,val starred:Boolean)

    fun load(contact:ContactNumber):ContactRead {
        if(!canRead())return ContactRead.Permission
        return try {
            val key=contact.lookupKey?.takeIf{it.isNotBlank()&&it.length<=2048}?:return ContactRead.NotAvailable
            val uri=Contacts.getLookupUri(contact.contactId,key)?:return ContactRead.NotAvailable
            val resolved=Contacts.lookupContact(resolver,uri)?:return ContactRead.NotAvailable
            val header=resolver.query(resolved,arrayOf(Contacts._ID,Contacts.LOOKUP_KEY,Contacts.CONTACT_LAST_UPDATED_TIMESTAMP,
                Contacts.DISPLAY_NAME_PRIMARY,Contacts.PHOTO_URI,Contacts.STARRED,Contacts.IS_USER_PROFILE),null,null,null)?.use{c->
                if(!c.moveToFirst()||c.b(Contacts.IS_USER_PROFILE))null else Header(c.l(Contacts._ID),requireNotNull(c.s(Contacts.LOOKUP_KEY)),
                    c.l(Contacts.CONTACT_LAST_UPDATED_TIMESTAMP),c.s(Contacts.DISPLAY_NAME_PRIMARY).orEmpty(),photoUri(c.s(Contacts.PHOTO_URI)),c.b(Contacts.STARRED))
            }?:return ContactRead.NotAvailable
            // Independent stable telephone row binds a lookup to the same intended contact.
            val selectedRaw=resolver.query(Data.CONTENT_URI,arrayOf(Data.RAW_CONTACT_ID,Data.DATA1),
                Data._ID+"=? AND "+Data.CONTACT_ID+"=? AND "+Data.MIMETYPE+"=?",
                arrayOf(contact.id.toString(),header.id.toString(),Phone.CONTENT_ITEM_TYPE),null)?.use{c->
                if(!c.moveToFirst()||c.s(Data.DATA1)?.trim()!=contact.number)null else c.l(Data.RAW_CONTACT_ID)
            }?:return ContactRead.NotAvailable
            val rawColumns=arrayOf(RawContacts._ID,RawContacts.CONTACT_ID,RawContacts.VERSION,RawContacts.ACCOUNT_NAME,
                RawContacts.ACCOUNT_TYPE,RawContacts.DATA_SET,
                RawContacts.RAW_CONTACT_IS_USER_PROFILE,RawContacts.DELETED,RawContacts.STARRED)
            val rawWhere=RawContacts.CONTACT_ID+"=? AND "+RawContacts.DELETED+"=0"
            val rawArgs=arrayOf(header.id.toString())
            val writableRaws=writableIds(RawContacts.CONTENT_URI,RawContacts._ID,
                rawWhere+" AND "+RawContacts.RAW_CONTACT_IS_READ_ONLY+"=0 AND "+RawContacts.RAW_CONTACT_IS_USER_PROFILE+"=0",rawArgs,64)
            val raws=resolver.query(RawContacts.CONTENT_URI,rawColumns,rawWhere,rawArgs,RawContacts._ID)?.use{c->buildList<RawIdentity>{
                while(c.moveToNext()){
                    require(!c.b(RawContacts.RAW_CONTACT_IS_USER_PROFILE)&&size<64)
                    add(RawIdentity(c.l(RawContacts._ID),c.l(RawContacts.CONTACT_ID),c.l(RawContacts.VERSION),
                        ContactSource(c.s(RawContacts.ACCOUNT_NAME),c.s(RawContacts.ACCOUNT_TYPE),c.s(RawContacts.DATA_SET)),
                        c.l(RawContacts._ID) !in writableRaws,c.b(RawContacts.STARRED)))
                }
            }}?:return ContactRead.NotAvailable
            if(raws.none{it.id==selectedRaw})return ContactRead.NotAvailable
            val rawIds=raws.map{it.id}.toSet()
            val cols=arrayOf(Data._ID,Data.RAW_CONTACT_ID,Data.DATA_VERSION,Data.MIMETYPE,
                Data.DATA1,Data.DATA2,Data.DATA3,Data.DATA4,Data.DATA5,Data.DATA6)
            val mimes=ContactFieldKind.entries.map{it.mime}.distinct()
            val inClause=mimes.joinToString(","){"?"}
            val dataWhere=Data.CONTACT_ID+"=? AND "+Data.MIMETYPE+" IN ("+inClause+")"
            val dataArgs=(listOf(header.id.toString())+mimes).toTypedArray()
            val writableRows=writableIds(Data.CONTENT_URI,Data._ID,dataWhere+" AND "+Data.IS_READ_ONLY+"=0",dataArgs,512)
            val rows=resolver.query(Data.CONTENT_URI,cols,dataWhere,dataArgs,Data._ID)?.use{c->buildList<ContactRow>{
                while(c.moveToNext()){
                    val kind=ContactFieldKind.entries.firstOrNull{it.mime==c.s(Data.MIMETYPE)}?:continue
                    if(kind==ContactFieldKind.BIRTHDAY && c.s(Data.DATA2)?.toIntOrNull()!=Event.TYPE_BIRTHDAY)continue
                    val rawId=c.l(Data.RAW_CONTACT_ID);require(rawId in rawIds&&size<512)
                    val values=kind.columns.associateWith{c.s(it)}
                    require(values.values.filterNotNull().all{it.length<=64*1024})
                    val rowId=c.l(Data._ID)
                    add(ContactRow(rowId,rawId,c.l(Data.DATA_VERSION),kind,rowId !in writableRows || rawId !in writableRaws,values))
                }
            }}?:return ContactRead.NotAvailable
            ContactRead.Ready(ContactSnapshot(header.id,header.lookup,header.updated,header.display.ifBlank{contact.name},
                header.photo,header.starred,selectedRaw,raws,rows))
        }catch(_:SecurityException){ContactRead.Permission}
        catch(_:Exception){ContactRead.NotAvailable}
    }
    private fun rawSelection(raw:RawIdentity):Pair<String,Array<String>> {
        val columns=mutableListOf(RawContacts._ID+"=?",RawContacts.CONTACT_ID+"=?",RawContacts.VERSION+"=?",
            RawContacts.DELETED+"=0",RawContacts.RAW_CONTACT_IS_READ_ONLY+"=0",RawContacts.RAW_CONTACT_IS_USER_PROFILE+"=0")
        val args=mutableListOf(raw.id.toString(),raw.contactId.toString(),raw.version.toString())
        for((column,value) in listOf(RawContacts.ACCOUNT_NAME to raw.source.name,RawContacts.ACCOUNT_TYPE to raw.source.type,RawContacts.DATA_SET to raw.source.dataSet)){
            if(value==null)columns+=column+" IS NULL" else{columns+=column+"=?";args+=value}
        }
        return columns.joinToString(" AND ") to args.toTypedArray()
    }
    private fun rowSelection(row:ContactRow):Pair<String,Array<String>> =
        (Data._ID+"=? AND "+Data.RAW_CONTACT_ID+"=? AND "+Data.DATA_VERSION+"=? AND "+Data.MIMETYPE+"=? AND "+Data.IS_READ_ONLY+"=0") to
            arrayOf(row.id.toString(),row.rawId.toString(),row.version.toString(),row.kind.mime)
    /** Android type columns are integer-valued, not provider-coerced text. New organization
     * / website rows have explicit documented types; never change a legacy type on update. */
    private fun insertValues(kind:ContactFieldKind,values:Map<String,String?>):Map<String,String?> = when(kind) {
        ContactFieldKind.ORGANIZATION->if(values[Data.DATA2]==null)values+(Data.DATA2 to Organization.TYPE_WORK.toString())else values
        ContactFieldKind.WEBSITE->if(values[Data.DATA2]==null)values+(Data.DATA2 to Website.TYPE_OTHER.toString())else values
        else->values
    }
    private fun ContentProviderOperation.Builder.values(kind:ContactFieldKind,map:Map<String,String?>):ContentProviderOperation.Builder {
        map.forEach{(column,value)->
            if(column==Data.DATA2&&kind in setOf(ContactFieldKind.PHONE,ContactFieldKind.EMAIL,ContactFieldKind.WEBSITE,
                    ContactFieldKind.ORGANIZATION,ContactFieldKind.ADDRESS,ContactFieldKind.BIRTHDAY))
                withValue(column,value?.toInt())
            else withValue(column,value)
        };return this
    }
    private fun addRow(ops:MutableList<ContentProviderOperation>,rawId:Long?,kind:ContactFieldKind,values:Map<String,String?>,jpeg:ByteArray?=null) {
        val op=ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.MIMETYPE,kind.mime).values(kind,insertValues(kind,values))
        if(rawId==null)op.withValueBackReference(Data.RAW_CONTACT_ID,0)else op.withValue(Data.RAW_CONTACT_ID,rawId)
        if(jpeg!=null)op.withValue(Photo.PHOTO,jpeg)
        ops+=op.build()
    }
    private fun patchRow(ops:MutableList<ContentProviderOperation>,patch:ContactPatch,rawId:Long?) {
        when(patch){
            is ContactPatch.Add->addRow(ops,rawId,patch.kind,patch.values)
            is ContactPatch.Remove->{val(s,a)=rowSelection(patch.row);ops+=ContentProviderOperation.newDelete(Data.CONTENT_URI).withSelection(s,a).withExpectedCount(1).build()}
            is ContactPatch.Change->{val(s,a)=rowSelection(patch.row);ops+=ContentProviderOperation.newUpdate(Data.CONTENT_URI).withSelection(s,a).values(patch.row.kind,patch.values).withExpectedCount(1).build()}
        }
    }
    private fun patchPhoto(ops:MutableList<ContentProviderOperation>,baseline:List<ContactRow>,draft:ContactDraft,rawId:Long?) {
        val photo=baseline.singleOrNull{it.kind==ContactFieldKind.PHOTO}
        when(val change=draft.photo){
            ContactPhotoChange.Keep->Unit
            ContactPhotoChange.Remove->if(photo!=null)patchRow(ops,ContactPatch.Remove(photo),rawId)else Unit
            is ContactPhotoChange.Replace->if(photo==null)addRow(ops,rawId,ContactFieldKind.PHOTO,emptyMap(),change.jpeg)
                else {val(s,a)=rowSelection(photo);ops+=ContentProviderOperation.newUpdate(Data.CONTENT_URI).withSelection(s,a)
                    .withValue(Photo.PHOTO,change.jpeg).withExpectedCount(1).build()}
        }
    }
    private fun createBatch(ops:List<ContentProviderOperation>):Array<ContentProviderResult> =
        testCreateBatch?.invoke(ArrayList(ops))?:resolver.applyBatch(ContactsContract.AUTHORITY,ArrayList(ops))
    private data class Readback<T>(val value:T?,val reason:DiagnosticReason?=null)
    private fun createQuery(uri:Uri,projection:Array<String>,selection:String?,args:Array<String>?):Cursor? =
        if(testCreateQuery!=null)testCreateQuery.invoke(uri,projection,selection,args)
        else resolver.query(uri,projection,selection,args,null)
    private fun <T:Any> readProbe(read:()->T?):Readback<T> = try {
        val value=read(); Readback(value,if(value==null)DiagnosticReason.NOT_AVAILABLE else null)
    }catch(_:SecurityException){Readback(null,DiagnosticReason.PERMISSION)}
    catch(_:IllegalArgumentException){Readback(null,DiagnosticReason.INCOMPATIBLE)}
    catch(_:UnsupportedOperationException){Readback(null,DiagnosticReason.INCOMPATIBLE)}
    catch(_:Exception){Readback(null,DiagnosticReason.IO_FAILED)}
    private fun <T:Any> exactFallback(first:()->T?,second:()->T?):Readback<T> {
        val primary=readProbe(first)
        if(primary.value!=null||primary.reason==DiagnosticReason.PERMISSION)return primary
        val alternate=readProbe(second)
        return if(alternate.value!=null||alternate.reason!=DiagnosticReason.NOT_AVAILABLE)alternate else primary
    }
    private fun sourceOf(rawId:Long):Readback<ContactSource> {
        val columns=arrayOf(RawContacts._ID,RawContacts.ACCOUNT_NAME,RawContacts.ACCOUNT_TYPE,
            RawContacts.DATA_SET,RawContacts.DELETED)
        fun read(uri:Uri,selection:String?,args:Array<String>?):ContactSource? =
            createQuery(uri,columns,selection,args)?.use{c->
                if(!c.moveToFirst()||c.b(RawContacts.DELETED))null else {
                    require(c.l(RawContacts._ID)==rawId)
                    val value=ContactSource(c.s(RawContacts.ACCOUNT_NAME),c.s(RawContacts.ACCOUNT_TYPE),c.s(RawContacts.DATA_SET))
                    require(!c.moveToNext())
                    value
                }
            }
        // Some OEM providers reject one URI shape. Both queries verify exactly the raw
        // ID returned by the write; neither searches by name/phone or selects another account.
        return exactFallback(
            {read(ContentUris.withAppendedId(RawContacts.CONTENT_URI,rawId),null,null)},
            {read(RawContacts.CONTENT_URI,RawContacts._ID+"=?",arrayOf(rawId.toString()))})
    }
    private fun <T:Any> verifyBounded(read:()->Readback<T>,matches:(T)->Boolean):Readback<T> {
        val delays=longArrayOf(0,80,160,320,640,800)
        var last=Readback<T>(null,DiagnosticReason.NOT_AVAILABLE)
        for(delay in delays){
            if(delay>0)SystemClock.sleep(delay)
            last=read()
            if(last.value?.let(matches)==true||last.reason==DiagnosticReason.PERMISSION)return last
        }
        return last
    }
    private data class CreatedRow(val kind:ContactFieldKind,val values:Map<String,String?>,val photoPresent:Boolean=false)
    private fun rowsForCreatedRaw(rawId:Long,kinds:Set<ContactFieldKind>):Readback<List<CreatedRow>> {
        val columns=(listOf(Data.RAW_CONTACT_ID,Data.MIMETYPE)+kinds.flatMap{it.columns}+
            if(ContactFieldKind.PHOTO in kinds)listOf(Photo.PHOTO,Photo.PHOTO_FILE_ID)else emptyList()).distinct().toTypedArray()
        val mimes=kinds.map{it.mime}
        val mimeWhere=Data.MIMETYPE+" IN ("+mimes.joinToString(","){"?"}+")"
        fun read(uri:Uri,where:String,args:Array<String>):List<CreatedRow>? =
            createQuery(uri,columns,where,args)?.use{c->buildList{
                while(c.moveToNext()){
                    require(size<128&&c.l(Data.RAW_CONTACT_ID)==rawId)
                    val kind=kinds.singleOrNull{it.mime==c.s(Data.MIMETYPE)}?:throw IllegalArgumentException("Unexpected row kind")
                    val photoPresent=kind==ContactFieldKind.PHOTO&&(
                        !c.isNull(c.getColumnIndexOrThrow(Photo.PHOTO))||
                        c.s(Photo.PHOTO_FILE_ID)?.toLongOrNull()?.let{it>0}==true)
                    add(CreatedRow(kind,kind.columns.associateWith{c.s(it)},photoPresent))
                }
            }.takeIf{it.isNotEmpty()}}
        return exactFallback(
            {read(Data.CONTENT_URI,Data.RAW_CONTACT_ID+"=? AND "+mimeWhere,(listOf(rawId.toString())+mimes).toTypedArray())},
            {read(Uri.withAppendedPath(ContentUris.withAppendedId(RawContacts.CONTENT_URI,rawId),RawContacts.Data.CONTENT_DIRECTORY),
                mimeWhere,mimes.toTypedArray())})
    }
    private fun unconfirmedRows(expected:List<ContactPatch.Add>,actual:List<CreatedRow>):Set<ContactFieldKind> {
        val remaining=actual.toMutableList()
        val missing=mutableSetOf<ContactFieldKind>()
        expected.forEach{patch->
            val values=insertValues(patch.kind,patch.values)
            val index=remaining.indexOfFirst{row->row.kind==patch.kind&&values.all{(column,value)->
                if(patch.kind==ContactFieldKind.PHONE&&column==Data.DATA1)
                    value?.let(::dialString)?.let{it==row.values[column]?.let(::dialString)}==true
                else row.values[column]==value
            }}
            if(index<0)missing+=patch.kind else remaining.removeAt(index)
        }
        return missing
    }
    private fun <T:Any> confirm(read:()->T?):T? {
        // OEM providers can publish their rows slightly after the batch returns. Read only;
        // never resubmit an uncertain insert. Permission failures propagate to the caller.
        repeat(5){attempt->read()?.let{return it};if(attempt<4)SystemClock.sleep(80)}
        return null
    }
    private fun verifyExtra(rawId:Long,uri:Uri?,patch:ContactPatch.Add):Boolean {
        val id=ContentUris.parseId(requireNotNull(uri));require(id>0)
        val expected=insertValues(patch.kind,patch.values)
        val columns=(listOf(Data.RAW_CONTACT_ID,Data.MIMETYPE)+expected.keys).distinct().toTypedArray()
        val verified=confirm{
            resolver.query(ContentUris.withAppendedId(Data.CONTENT_URI,id),columns,null,null,null)?.use{c->
                if(c.moveToFirst()&&c.l(Data.RAW_CONTACT_ID)==rawId&&c.s(Data.MIMETYPE)==patch.kind.mime&&
                    expected.all{(column,value)->c.s(column)==value})true else null
            }
        }
        return verified==true
    }
    private fun createdRawGuard(rawId:Long,source:ContactSource):ContentProviderOperation {
        val s=mutableListOf(RawContacts._ID+"=?",RawContacts.DELETED+"=0")
        val a=mutableListOf(rawId.toString())
        for((column,value) in listOf(RawContacts.ACCOUNT_NAME to source.name,RawContacts.ACCOUNT_TYPE to source.type,RawContacts.DATA_SET to source.dataSet)) {
            if(value==null)s+=column+" IS NULL" else{s+=column+"=?";a+=value}
        }
        return ContentProviderOperation.newAssertQuery(RawContacts.CONTENT_URI)
            .withSelection(s.joinToString(" AND "),a.toTypedArray()).withExpectedCount(1).build()
    }
    private fun appendExtra(rawId:Long,source:ContactSource,kind:ContactFieldKind,fields:List<ContactPatch.Add>):Boolean {
        val op=DiagnosticRuntime.operation(when(kind){
            ContactFieldKind.ORGANIZATION->DiagnosticEvent.CONTACT_ORGANIZATION
            ContactFieldKind.WEBSITE->DiagnosticEvent.CONTACT_WEBSITE
            else->DiagnosticEvent.CONTACT_OPTIONAL_GROUP
        })
        op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.BEGIN)
        return try {
            // Do not write to another account or recreate the base contact, even after an OEM failure.
            val ops=mutableListOf(createdRawGuard(rawId,source))
            fields.forEach{patchRow(ops,it,rawId)}
            val results=createBatch(ops)
            op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.OK)
            val verified=results.size==ops.size&&fields.indices.all{verifyExtra(rawId,results[it+1].uri,fields[it])}
            op.mark(DiagnosticStage.VERIFY,if(verified)DiagnosticOutcome.OK else DiagnosticOutcome.UNKNOWN,
                if(verified)null else DiagnosticReason.INTEGRITY_FAILED)
            verified
        }catch(error:SecurityException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.BLOCKED,DiagnosticReason.PERMISSION,failure=error);false}
        catch(error:OperationApplicationException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.FAILED,DiagnosticReason.WRITE_FAILED,failure=error);false}
        catch(error:IllegalArgumentException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.FAILED,DiagnosticReason.INCOMPATIBLE,failure=error);false}
        catch(error:Exception){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.UNKNOWN,DiagnosticReason.IO_FAILED,failure=error);false}
    }
    private fun appendCreatedPhoto(rawId:Long,source:ContactSource,jpeg:ByteArray):Boolean {
        val op=DiagnosticRuntime.operation(DiagnosticEvent.CONTACT_OPTIONAL_GROUP)
        op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.BEGIN)
        return try{
            val ops=mutableListOf(createdRawGuard(rawId,source))
            addRow(ops,rawId,ContactFieldKind.PHOTO,emptyMap(),jpeg)
            createBatch(ops)
            op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.OK)
            val photo=verifyBounded({rowsForCreatedRaw(rawId,setOf(ContactFieldKind.PHOTO))}){rows->rows.any{it.kind==ContactFieldKind.PHOTO&&it.photoPresent}}
            val stored=photo.value?.any{it.kind==ContactFieldKind.PHOTO&&it.photoPresent}==true
            op.mark(DiagnosticStage.VERIFY,if(stored)DiagnosticOutcome.OK else DiagnosticOutcome.UNKNOWN,
                if(stored)null else photo.reason?:DiagnosticReason.INTEGRITY_FAILED)
            stored
        }catch(error:SecurityException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.BLOCKED,DiagnosticReason.PERMISSION,failure=error);false}
        catch(error:IllegalArgumentException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.FAILED,DiagnosticReason.INCOMPATIBLE,failure=error);false}
        catch(error:Exception){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.UNKNOWN,DiagnosticReason.WRITE_FAILED,failure=error);false}
    }
    fun create(source:ContactSource,draft:ContactDraft):ContactSave {
        val op=DiagnosticRuntime.operation(DiagnosticEvent.CONTACT_SAVE)
        op.mark(DiagnosticStage.REQUEST,DiagnosticOutcome.BEGIN)
        if(!canRead()||!canWrite()){
            op.mark(DiagnosticStage.SAFETY,DiagnosticOutcome.BLOCKED,DiagnosticReason.PERMISSION)
            return ContactSave.Permission
        }
        val allowed=runCatching{source==localSource()||source==selectedGoogleSource(source.name,source.type)}.getOrDefault(false)
        if(!allowed){op.mark(DiagnosticStage.SOURCE,DiagnosticOutcome.BLOCKED,DiagnosticReason.DENIED);return ContactSave.Invalid}
        val plan=runCatching{ContactDraftPolicy.plan(emptyList(),draft)}.onFailure{
            op.mark(DiagnosticStage.CHECK,DiagnosticOutcome.FAILED,DiagnosticReason.INCOMPATIBLE,failure=it)
        }.getOrNull()?:return ContactSave.Invalid
        // Some local OEM stores reject optional MIME kinds. Commit only the atomic
        // name + all telephone rows first; add each optional group to that exact raw.
        // Google-selected sources retain a single atomic full insert. No retry of a write.
        val local=source.type!="com.google"
        val extras=if(local)plan.filterIsInstance<ContactPatch.Add>()
            .filter{it.kind!=ContactFieldKind.NAME&&it.kind!=ContactFieldKind.PHONE}.groupBy{it.kind} else emptyMap()
        val deferred=extras.values.flatten().toSet()
        val rawInsert=ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_NAME,source.name).withValue(RawContacts.ACCOUNT_TYPE,source.type)
        // DATA_SET is optional. Do not send an explicit null to vendor providers that
        // reject the column; the exact readback still requires the requested data set.
        if(source.dataSet!=null)rawInsert.withValue(RawContacts.DATA_SET,source.dataSet)
        val ops=mutableListOf(rawInsert.build())
        plan.filterNot{it in deferred}.forEach{patchRow(ops,it,null)}
        if(!local)patchPhoto(ops,emptyList(),draft,null)
        op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.BEGIN,count=ops.size)
        var committed=false
        return try {
            val results=createBatch(ops)
            committed=true
            op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.OK)
            val id=runCatching{
                val uri=requireNotNull(results.firstOrNull()?.uri)
                require(uri.scheme=="content"&&uri.authority==ContactsContract.AUTHORITY&&
                    uri.pathSegments.size==2&&uri.pathSegments.first()==RawContacts.CONTENT_URI.lastPathSegment)
                ContentUris.parseId(uri).also{require(it>0)}
            }.getOrNull()
            if(id==null){
                op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.UNKNOWN,DiagnosticReason.INTEGRITY_FAILED)
                return ContactSave.CreationUnconfirmed(ContactCreateFailure.INSERT_RESULT)
            }
            op.mark(DiagnosticStage.SOURCE,DiagnosticOutcome.BEGIN)
            val actual=verifyBounded({sourceOf(id)}){it==source}
            if(actual.value!=source){
                op.mark(DiagnosticStage.SOURCE,DiagnosticOutcome.UNKNOWN,actual.reason?:DiagnosticReason.INTEGRITY_FAILED)
                return ContactSave.CreationUnconfirmed(ContactCreateFailure.ACCOUNT_READBACK)
            }
            op.mark(DiagnosticStage.SOURCE,DiagnosticOutcome.OK)
            val wanted=plan.filterIsInstance<ContactPatch.Add>().filter{it.kind==ContactFieldKind.PHONE}
            op.mark(DiagnosticStage.VERIFY,DiagnosticOutcome.BEGIN)
            val phoneRows=verifyBounded({rowsForCreatedRaw(id,setOf(ContactFieldKind.PHONE))}){unconfirmedRows(wanted,it).isEmpty()}
            if(phoneRows.value?.let{unconfirmedRows(wanted,it).isEmpty()}!=true){
                op.mark(DiagnosticStage.VERIFY,DiagnosticOutcome.UNKNOWN,phoneRows.reason?:DiagnosticReason.INTEGRITY_FAILED)
                return ContactSave.CreationUnconfirmed(ContactCreateFailure.PHONE_READBACK)
            }
            op.mark(DiagnosticStage.VERIFY,DiagnosticOutcome.OK)
            val names=plan.filterIsInstance<ContactPatch.Add>().filter{it.kind==ContactFieldKind.NAME}
            if(names.isNotEmpty()){
                val nameRows=verifyBounded({rowsForCreatedRaw(id,setOf(ContactFieldKind.NAME))}){unconfirmedRows(names,it).isEmpty()}
                if(nameRows.value?.let{unconfirmedRows(names,it).isEmpty()}!=true){
                    op.mark(DiagnosticStage.CHECK,DiagnosticOutcome.UNKNOWN,nameRows.reason?:DiagnosticReason.INTEGRITY_FAILED)
                    return ContactSave.CreationUnconfirmed(ContactCreateFailure.NAME_READBACK)
                }
                op.mark(DiagnosticStage.CHECK,DiagnosticOutcome.OK)
            }
            val otherBase=plan.filterIsInstance<ContactPatch.Add>().filter{it !in deferred&&it.kind!=ContactFieldKind.PHONE&&it.kind!=ContactFieldKind.NAME}
            val otherKinds=otherBase.map{it.kind}.toSet()
            val unconfirmed=mutableSetOf<ContactFieldKind>()
            if(otherBase.isNotEmpty()){
                val read=verifyBounded({rowsForCreatedRaw(id,otherKinds)}){unconfirmedRows(otherBase,it).isEmpty()}
                unconfirmed+=read.value?.let{unconfirmedRows(otherBase,it)}?:otherKinds
            }
            if(!local&&draft.photo is ContactPhotoChange.Replace){
                // A provider may downsample a photo. Verify the presence of its exact raw-owned
                // photo row rather than comparing the original JPEG bytes.
                val photo=verifyBounded({rowsForCreatedRaw(id,setOf(ContactFieldKind.PHOTO))}){rows->rows.any{it.kind==ContactFieldKind.PHOTO&&it.photoPresent}}
                if(photo.value?.any{it.kind==ContactFieldKind.PHOTO&&it.photoPresent}!=true)unconfirmed+=ContactFieldKind.PHOTO
            }
            unconfirmed+=extras.filterNot{(kind,fields)->appendExtra(id,source,kind,fields)}.keys
            if(local&&draft.photo is ContactPhotoChange.Replace&&!appendCreatedPhoto(id,source,draft.photo.jpeg))
                unconfirmed+=ContactFieldKind.PHOTO
            if(unconfirmed.isEmpty()){op.mark(DiagnosticStage.COMPLETE,DiagnosticOutcome.OK);ContactSave.Stored(id)}
            else{op.mark(DiagnosticStage.COMPLETE,DiagnosticOutcome.UNKNOWN,DiagnosticReason.WRITE_FAILED);ContactSave.Partial(id,unconfirmed)}
        }catch(error:SecurityException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.BLOCKED,DiagnosticReason.PERMISSION,failure=error);if(committed)ContactSave.CreationUnconfirmed(ContactCreateFailure.INSERT_RESULT) else ContactSave.Permission}
        catch(error:OperationApplicationException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.FAILED,DiagnosticReason.WRITE_FAILED,failure=error);ContactSave.Conflict}
        catch(error:IllegalArgumentException){
            op.mark(if(committed)DiagnosticStage.RESULT else DiagnosticStage.WRITE,DiagnosticOutcome.FAILED,DiagnosticReason.INCOMPATIBLE,failure=error)
            ContactSave.CreationUnconfirmed(if(committed)ContactCreateFailure.INSERT_RESULT else ContactCreateFailure.WRITE_REJECTED)
        }
        catch(error:Exception){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.UNKNOWN,DiagnosticReason.IO_FAILED,failure=error);ContactSave.CreationUnconfirmed(ContactCreateFailure.INSERT_RESULT)}
    }
    fun update(snapshot:ContactSnapshot,raw:RawIdentity,draft:ContactDraft):ContactSave {
        val op=DiagnosticRuntime.operation(DiagnosticEvent.CONTACT_UPDATE)
        op.mark(DiagnosticStage.REQUEST,DiagnosticOutcome.BEGIN)
        if(!canRead()||!canWrite()){
            op.mark(DiagnosticStage.SAFETY,DiagnosticOutcome.BLOCKED,DiagnosticReason.PERMISSION);return ContactSave.Permission
        }
        if(raw.readOnly||raw.contactId!=snapshot.id||snapshot.raws.none{it==raw}){
            op.mark(DiagnosticStage.SOURCE,DiagnosticOutcome.BLOCKED,DiagnosticReason.STALE_TARGET);return ContactSave.Invalid
        }
        val baseline=snapshot.rowsFor(raw)
        val otherPhone=snapshot.rows.any{it.rawId!=raw.id&&it.kind==ContactFieldKind.PHONE&&dialString(it.value())!=null}
        val plan=runCatching{ContactDraftPolicy.plan(baseline,draft,otherPhone)}.onFailure{
            op.mark(DiagnosticStage.CHECK,DiagnosticOutcome.FAILED,DiagnosticReason.INCOMPATIBLE,failure=it)
        }.getOrNull()?:return ContactSave.Invalid
        val(s,a)=rawSelection(raw)
        val ops=mutableListOf(ContentProviderOperation.newAssertQuery(RawContacts.CONTENT_URI).withSelection(s,a).withExpectedCount(1).build())
        plan.forEach{patchRow(ops,it,raw.id)};patchPhoto(ops,baseline,draft,raw.id)
        if(ops.size==1){op.mark(DiagnosticStage.COMPLETE,DiagnosticOutcome.OK);return ContactSave.Unchanged}
        op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.BEGIN,count=ops.size)
        return try{
            resolver.applyBatch(ContactsContract.AUTHORITY,ArrayList(ops))
            op.mark(DiagnosticStage.WRITE,DiagnosticOutcome.OK)
            ContactSave.Stored(raw.id)
        }
        catch(error:SecurityException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.BLOCKED,DiagnosticReason.PERMISSION,failure=error);ContactSave.Permission}
        catch(error:OperationApplicationException){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.FAILED,DiagnosticReason.WRITE_FAILED,failure=error);ContactSave.Conflict}
        catch(error:Exception){op.mark(DiagnosticStage.RESULT,DiagnosticOutcome.UNKNOWN,DiagnosticReason.IO_FAILED,failure=error);ContactSave.Uncertain}
    }
    /** Explicit aggregate favorite, separate from local pins. Android documents STARRED
     * updates all constituent raw favorite flags, so the UI confirms the whole-contact scope. */
    fun updateSystemStar(snapshot:ContactSnapshot,favorite:Boolean):ContactSave {
        if(!canRead()||!canWrite())return ContactSave.Permission
        val s=Contacts._ID+"=? AND "+Contacts.LOOKUP_KEY+"=? AND "+Contacts.CONTACT_LAST_UPDATED_TIMESTAMP+"=?"
        val a=arrayOf(snapshot.id.toString(),snapshot.lookup,snapshot.updated.toString())
        var committed=false
        return try{
            resolver.applyBatch(ContactsContract.AUTHORITY,arrayListOf(
                ContentProviderOperation.newAssertQuery(Contacts.CONTENT_URI).withSelection(s,a).withExpectedCount(1).build(),
                ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Contacts.CONTENT_URI,snapshot.id))
                    .withValue(Contacts.STARRED,if(favorite)1 else 0).withExpectedCount(1).build()))
            committed=true
            val actual=resolver.query(ContentUris.withAppendedId(Contacts.CONTENT_URI,snapshot.id),arrayOf(Contacts.STARRED),null,null,null)?.use{c->
                if(c.moveToFirst())c.b(Contacts.STARRED)else null}
            if(actual==favorite)ContactSave.Stored(snapshot.selectedRawId)else ContactSave.Uncertain
        }catch(_:SecurityException){if(committed)ContactSave.Uncertain else ContactSave.Permission}
        catch(_:OperationApplicationException){ContactSave.Conflict}
        catch(_:Exception){ContactSave.Uncertain}
    }
}
