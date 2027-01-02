// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.ui.prismShell
import com.darkline.phone.ui.ContactNumber
import com.darkline.phone.ui.Glyph
import com.darkline.phone.ui.HistoryEvent
import com.darkline.phone.ui.HistoryGroup
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.ui.PhoneGlyph
import com.darkline.phone.ui.canonicalNumber
import com.darkline.phone.ui.dialString
import com.darkline.phone.ui.eventDate
import com.darkline.phone.ui.timeLabel
import com.darkline.phone.telecom.tr
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only bounded local content URI decoding; no broad media permission or retained URI. */
internal fun decodeContactImage(context:Context, uri:Uri, maxEdge:Int=512):Bitmap?=runCatching {
    require(uri.scheme=="content"&&maxEdge in 64..768)
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)){decoder,info,_->
        val w=info.size.width;val h=info.size.height
        require(w in 1..16384&&h in 1..16384&&w.toLong()*h<=80_000_000)
        val scale=minOf(1.0,maxEdge.toDouble()/maxOf(w,h))
        decoder.setTargetSize((w*scale).toInt().coerceAtLeast(1),(h*scale).toInt().coerceAtLeast(1))
        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
    }
}.getOrNull()
internal fun selectedContactJpeg(context:Context,uri:Uri):ByteArray? {
    val bitmap=decodeContactImage(context,uri,384)?:return null
    try {
        val out=ByteArrayOutputStream()
        if(!bitmap.compress(Bitmap.CompressFormat.JPEG,84,out))return null
        return out.toByteArray().takeIf{it.size in 1..ContactDraftPolicy.MAX_PHOTO_BYTES}
    }finally{bitmap.recycle()}
}

@Composable internal fun rememberContactPhoto(uri:String?,maxEdge:Int=640):Bitmap? {
    val context=LocalContext.current
    val value by key(uri,maxEdge){produceState<Bitmap?>(null){
        value=withContext(Dispatchers.IO){
            uri?.let{runCatching{Uri.parse(it)}.getOrNull()}?.takeIf{it.authority==ContactsContract.AUTHORITY}
                ?.let{decodeContactImage(context,it,maxEdge)}
        }
    }}
    return value
}
internal fun Context.contactSourceLabel(source:ContactSource):String=when(source.type){
    null->tr("On this phone","На устройстве")
    "com.google"->"Google · "+source.name.orEmpty()
    else->tr("System account","Системный аккаунт")+" · "+(source.name?:source.type)
}
internal fun Context.contactSaveText(result:ContactSave):String=when(result){
    ContactSave.Permission->tr("Contacts permission is required.","Нужно разрешение на контакты.")
    ContactSave.Invalid->tr("Check the changed fields and keep a valid phone number.","Проверьте изменённые поля и оставьте корректный номер.")
    ContactSave.Conflict->tr("Contact changed or provider rejected the edit. Reopen it before saving again.","Контакт изменился или система отклонила правку. Откройте заново перед сохранением.")
    is ContactSave.Partial->{
        val groups=result.unconfirmed.map{when(it){
            ContactFieldKind.NAME->tr("name","имя")
            ContactFieldKind.PHONE->tr("phone numbers","номера")
            ContactFieldKind.EMAIL->tr("email","электронная почта")
            ContactFieldKind.WEBSITE->tr("website / social profile","сайт / соцсеть")
            ContactFieldKind.NOTE->tr("note","заметка")
            ContactFieldKind.ORGANIZATION->tr("organization / department","организация / отдел")
            ContactFieldKind.ADDRESS->tr("address","адрес")
            ContactFieldKind.BIRTHDAY->tr("birthday","день рождения")
            ContactFieldKind.PHOTO->tr("photo","фото")
        }}.joinToString(", ")
        tr("The contact was created, but these fields were not confirmed: ","Контакт создан, но не подтверждены поля: ")+groups+tr(". Your draft remains on screen. Do not create a duplicate; reopen the saved contact to check the details.",". Черновик остаётся на экране. Не создавайте дубликат: откройте сохранённый контакт, чтобы проверить поля.")
    }
    is ContactSave.CreationUnconfirmed->when(result.stage){
        ContactCreateFailure.WRITE_REJECTED->tr("Android rejected the contact write as incompatible.","Android отклонил запись контакта как несовместимую.")
        ContactCreateFailure.INSERT_RESULT->tr("Android did not confirm the result of creating the contact.","Android не подтвердил результат создания контакта.")
        ContactCreateFailure.ACCOUNT_READBACK->tr("The storage account could not be confirmed after the write.","После записи не удалось подтвердить аккаунт хранения.")
        ContactCreateFailure.NAME_READBACK->tr("The saved contact name could not be confirmed after the write.","После записи не удалось подтвердить имя контакта.")
        ContactCreateFailure.PHONE_READBACK->tr("Not all saved phone numbers could be confirmed after the write.","После записи не удалось подтвердить все номера.")
    }+tr(" Your draft remains open. Do not create a duplicate; check your contacts first. You can send a technical report without contact data.",
        " Черновик остаётся на экране. Не создавайте дубликат: сначала проверьте список контактов. Можно отправить технический отчёт без данных контакта.")
    ContactSave.Uncertain->tr("Save result is not confirmed. Reopen contacts to check it; don't repeat blindly.","Сохранение не подтверждено. Проверьте контакт заново; не повторяйте вслепую.")
    else->""
}
/** A displayed sRGB channel ≤ .44 provides white contrast > 4.5:1 even if all
 * channels reach that limit. Black composited only beneath identity text. */
internal fun contactIdentityScrim(maxChannel:Int):Float {
    val maximum=maxChannel.coerceIn(0,255)/255f
    return if(maximum<=.44f)0f else (1f-.44f/maximum).coerceIn(0f,.56f)
}
internal fun initials(name:String)=name.trim().split(Regex("\\s+")).filter{it.isNotBlank()}.take(2).mapNotNull{it.firstOrNull()?.uppercase()}.joinToString("")
@Composable
internal fun ContactPortraitImage(name:String,bitmap:Bitmap?,modifier:Modifier=Modifier,round:Boolean=true) {
    val cs=MaterialTheme.colorScheme
    BoxWithConstraints(modifier.then(if(round)Modifier.clip(CircleShape)else Modifier).background(
        Brush.linearGradient(listOf(cs.primaryContainer,cs.surfaceContainerHighest))),contentAlignment=Alignment.Center){
        if(bitmap!=null) Image(bitmap.asImageBitmap(),contentDescription=null,modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Text(initials(name).ifBlank{"?"},style=MaterialTheme.typography.headlineMedium.copy(fontSize=(maxWidth.value/2.3f/LocalDensity.current.fontScale).coerceIn(11f,32f).sp),color=cs.onPrimaryContainer,fontWeight=FontWeight.SemiBold,maxLines=1)
    }
}

@Composable internal fun ContactGlass(title:String,content:@Composable ColumnScope.()->Unit) {
    val cs=MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp),color=cs.surfaceContainerHigh,
        border=BorderStroke(1.dp,cs.outlineVariant.copy(alpha=.74f))){
        Column(Modifier.prismShell().padding(horizontal=12.dp,vertical=9.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            if(title.isNotBlank())Text(title,style=MaterialTheme.typography.labelLarge,color=cs.onSurfaceVariant,fontWeight=FontWeight.SemiBold)
            content()
        }
    }
}
@Composable private fun ContactInfoRow(label:String,value:String,glyph:PhoneGlyph,onClick:(()->Unit)?=null) {
    val cs=MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().then(if(onClick!=null)Modifier.clickable{onClick()}else Modifier).heightIn(min=52.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Glyph(glyph,Modifier.size(22.dp),cs.primary)
        Column(Modifier.weight(1f)){
            Text(label,style=MaterialTheme.typography.labelMedium,color=cs.onSurfaceVariant)
            Text(value,style=MaterialTheme.typography.bodyLarge,fontWeight=FontWeight.Medium)
        }
        if(onClick!=null)Glyph(PhoneGlyph.Chevron,Modifier.size(18.dp),cs.primary)
    }
}
@Composable private fun ContactAction(label:String,glyph:PhoneGlyph,primary:Boolean,enabled:Boolean,onClick:()->Unit,modifier:Modifier=Modifier) {
    val cs=MaterialTheme.colorScheme
    Surface(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=76.dp),
        shape=RoundedCornerShape(22.dp),color=if(primary)cs.primaryContainer else cs.surfaceContainerHighest,
        contentColor=if(primary)cs.onPrimaryContainer else cs.onSurface,border=BorderStroke(1.dp,cs.outlineVariant.copy(alpha=.5f))){
        Column(Modifier.padding(horizontal=4.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.Center){
            if(glyph==PhoneGlyph.Link) {
                val tint=LocalContentColor.current
                Canvas(Modifier.size(24.dp)){
                    val s=size.width/24f
                    drawRoundRect(tint,topLeft=Offset(3*s,3*s),size=Size(18*s,13*s),cornerRadius=CornerRadius(3*s),style=Stroke(1.7f*s))
                    val p=Path().apply{moveTo(8*s,16*s);lineTo(7*s,21*s);lineTo(13*s,16*s)}
                    drawPath(p,tint,style=Stroke(1.7f*s,cap=StrokeCap.Round))
                    drawLine(tint,Offset(7*s,8*s),Offset(17*s,8*s),1.5f*s,StrokeCap.Round)
                    drawLine(tint,Offset(7*s,12*s),Offset(15*s,12*s),1.5f*s,StrokeCap.Round)
                }
            } else Glyph(glyph,Modifier.size(24.dp))
            Spacer(Modifier.height(9.dp));Text(label,style=MaterialTheme.typography.labelLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
    }
}
@Composable internal fun InternalContactDetail(
    activity:MainActivity,contact:ContactNumber,related:List<ContactNumber>,onDial:(String)->Unit,onCopy:(String)->Unit,
    onProvider:(CallProvider,String)->Unit,onSim:((ContactNumber)->Unit)?=null,pinned:List<ContactNumber> = emptyList(),
    onPin:((ContactNumber,String)->Unit)?=null,onEdit:()->Unit,history:List<HistoryEvent> = emptyList(),region:String?=null,
    onHistory:((HistoryGroup)->Unit)?=null,onBack:(()->Unit)?=null,
    onDialContact:((ContactNumber)->Unit)?=null,onEditContact:((ContactNumber)->Unit)?=null,
    lineNames:Map<android.telecom.PhoneAccountHandle,String> = emptyMap(),simRevision:Int=0,
) {
    val c=LocalContext.current;val cs=MaterialTheme.colorScheme
    val repo=remember(activity){ContactRepository(activity.applicationContext)};val scope=rememberCoroutineScope()
    var revision by remember{mutableIntStateOf(0)};var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")};var confirmStar by remember{mutableStateOf<Boolean?>(null)}
    var pendingStar by remember{mutableStateOf<Pair<ContactSnapshot,Boolean>?>(null)}
    val read by key(contact.id,contact.number,activity.contactsRevision,revision){produceState<ContactRead?>(null){
        value=withContext(Dispatchers.IO){repo.load(contact)}
    }}
    fun favorite(snapshot:ContactSnapshot,target:Boolean){
        if(busy)return
        busy=true;scope.launch{
            val result=withContext(Dispatchers.IO){repo.updateSystemStar(snapshot,target)}
            busy=false
            if(result is ContactSave.Stored)revision++ else message=c.contactSaveText(result)
        }
    }
    val grant=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        val request=pendingStar;pendingStar=null
        if(ok&&request!=null)favorite(request.first,request.second)
        else message=c.tr("System favorite was not changed.","Системное избранное не изменено.")
    }
    BackHandler(busy){}
    val result=read
    if(result !is ContactRead.Ready){
        Box(Modifier.fillMaxSize().padding(24.dp),contentAlignment=Alignment.Center){
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(14.dp)){
                if(result==null)CircularProgressIndicator()else{
                    Text(c.tr("Contact unavailable or changed","Контакт недоступен или изменился"))
                    if(result==ContactRead.Permission)Button(activity::requestContacts){Text(c.tr("Allow contacts","Разрешить контакты"))}
                    else OutlinedButton({revision++}){Text(c.tr("Reload","Обновить"))}
                }
                if(onBack!=null)TextButton(onBack){Text(c.tr("Back","Назад"))}
            }
        }
        return
    }
    val snapshot=result.value
    val quickGroups=remember(snapshot.rows){ContactQuickLinkPolicy.groups(snapshot.rows)}
    val bitmap=rememberContactPhoto(snapshot.photo)
    val phones=snapshot.rows.filter{it.kind==ContactFieldKind.PHONE&&it.value().isNotBlank()}
    var selectedId by androidx.compose.runtime.saveable.rememberSaveable(snapshot.id,contact.id){mutableStateOf(contact.id)}
    val primary=phones.firstOrNull{it.id==selectedId} ?: phones.singleOrNull{it.value()==contact.number}
    var numberOptions by remember(snapshot.id){mutableStateOf<Long?>(null)}
    val safe=primary?.value()?.let(::dialString)
    val phoneKeys=remember(phones,region){phones.mapNotNull{canonicalNumber(it.value(),region)}.toSet()}
    val matching by produceState(emptyList<HistoryEvent>(),history,phoneKeys,region){
        value=withContext(Dispatchers.Default){history.filter{e->e.number!=null&&canonicalNumber(e.number,e.regionIso?:region) in phoneKeys}
            .sortedByDescending{it.timestamp}.take(40)}
    }
    fun open(uri:Uri,action:String=Intent.ACTION_VIEW){
        if(!activity.launch(Intent(action,uri)))message=c.tr("No compatible system application.","Нет совместимого системного приложения.")
    }
    fun callNumber(row:ContactRow):ContactNumber=related.firstOrNull{it.id==row.id && it.number==row.value()}?:
        ContactNumber(row.id,snapshot.id,snapshot.lookup,snapshot.name,row.value(),null,snapshot.starred,
            row.value(Data.DATA2).toIntOrNull(),row.value(Data.DATA3).takeIf{it.isNotBlank()},snapshot.photo)
    fun dialRow(row:ContactRow){val d=dialString(row.value())?:return;if(onDialContact!=null)onDialContact(callNumber(row))else onDial(d)}
    fun numberLabel(row:ContactRow):String = row.value(Data.DATA2).toIntOrNull()?.let{Phone.getTypeLabel(c.resources,it,row.value(Data.DATA3)).toString()} ?: c.tr("Phone","Телефон")
    val store=remember(activity){com.darkline.phone.ui.SimPreferenceStore(activity.applicationContext)}
    val routing by key(snapshot.lookup,safe,simRevision,lineNames,region){produceState<com.darkline.phone.ui.SimRouting?>(null){
        if(safe!=null)value=withContext(Dispatchers.IO){store.resolve(snapshot.lookup,safe,region,lineNames.keys.toList())}
    }}
    val routeLabel=when(val r=routing){
        com.darkline.phone.ui.SimRouting.Ask->c.tr("Ask before calling","Спрашивать перед звонком")
        com.darkline.phone.ui.SimRouting.SystemDefault->c.tr("System default","По умолчанию в системе")
        is com.darkline.phone.ui.SimRouting.Specific->lineNames[r.handle]
        null->null
    }
    // The brightest decoded sRGB channel conservatively bounds the luminance
    // of white text's backdrop. Only the text band is shaded; the face is untouched.
    val scrimResult by key(bitmap){produceState((if(bitmap!=null).56f else 0f) to (bitmap==null)){
        val alpha=if(bitmap==null)0f else withContext(Dispatchers.Default){
            runCatching {
                val pixels=IntArray(bitmap.width*bitmap.height)
                bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                val max=pixels.maxOf { pixel->maxOf(android.graphics.Color.red(pixel),android.graphics.Color.green(pixel),android.graphics.Color.blue(pixel)) }
                contactIdentityScrim(max)
            }.getOrDefault(.56f)
        }
        value=alpha to true
    }}
    val scrim=scrimResult.first
    val heroButton=if(bitmap!=null)Color(0xD5222934) else cs.surfaceContainerHighest
    val heroIcon=if(bitmap!=null)Color.White else cs.onSurface
    val heroText=if(bitmap!=null)Color.White else cs.onSurface
    LazyColumn(Modifier.fillMaxSize().testTag("contact_portrait"),contentPadding=PaddingValues(bottom=18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
        item{
            Box(Modifier.fillMaxWidth()){
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(cs.surfaceContainerHigh,cs.surface)))){
                    if(bitmap!=null)Image(bitmap.asImageBitmap(),null,Modifier.fillMaxSize().testTag("portrait_contact_photo"),contentScale=ContentScale.Crop)
                }

                Column(Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth().padding(16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
                    if(onBack!=null)Surface(onClick=onBack,enabled=!busy,shape=CircleShape,color=heroButton,contentColor=heroIcon,
                        modifier=Modifier.size(48.dp).semantics{contentDescription=c.tr("Back","Назад")}){
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Glyph(PhoneGlyph.Back)}
                    }
                    Spacer(Modifier.weight(1f))
                    Surface(onClick={confirmStar=!snapshot.starred},enabled=!busy,shape=CircleShape,color=heroButton,contentColor=if(snapshot.starred && bitmap!=null)Color(0xFFFFD88B)else if(snapshot.starred)cs.primary else heroIcon,
                        modifier=Modifier.size(48.dp).testTag("contact_system_star").semantics{contentDescription=c.tr("Android favorite","Системное избранное")}){
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
                            Text(if(snapshot.starred)"★" else "☆",style=MaterialTheme.typography.headlineSmall)}
                    }
                    if(snapshot.editableRaws().isNotEmpty())Surface(onClick={if(primary!=null && onEditContact!=null)onEditContact(callNumber(primary))else onEdit()},enabled=!busy,shape=CircleShape,color=heroButton,contentColor=heroIcon,
                        modifier=Modifier.size(48.dp).testTag("contact_edit").semantics{contentDescription=c.tr("Edit contact","Изменить контакт")}){
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("✎",style=MaterialTheme.typography.headlineSmall)}
                    }
                }
                if(bitmap==null)Box(Modifier.align(Alignment.CenterHorizontally)){ContactPortraitImage(snapshot.name,null,Modifier.size(72.dp))}
                else Spacer(Modifier.fillMaxWidth().height(108.dp).testTag("portrait_photo_clear_zone"))
                // One continuous local gradient, rather than a short separate
                // fade rectangle meeting a flat scrim. Preserve the old
                // 22dp + 10dp = 32dp distance before white text starts.
                Column(Modifier.fillMaxWidth().testTag(if(scrimResult.second)"portrait_identity_ready" else "portrait_identity_loading")
                    .then(if(bitmap!=null)Modifier.drawWithCache {
                        val end=32.dp.toPx().coerceAtMost(size.height).coerceAtLeast(1f)
                        val stops=(0..12).map{step->
                            val x=step/12f
                            // Smoothstep keeps both endpoints' slopes zero,
                            // avoiding a visible horizontal tone boundary.
                            val eased=x*x*(3f-2f*x)
                            x to Color.Black.copy(alpha=scrim*eased)
                        }.toTypedArray()
                        val brush=Brush.verticalGradient(*stops,startY=0f,endY=end)
                        onDrawBehind{drawRect(brush)}
                    }else Modifier)
                    .padding(start=22.dp,end=22.dp,top=if(bitmap!=null)32.dp else 14.dp,bottom=if(bitmap!=null)10.dp else 14.dp)){
                    Text(snapshot.name,Modifier.testTag("portrait_identity_name"),style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.SemiBold,color=heroText,
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                    val selectedSource=snapshot.raws.firstOrNull{it.id==snapshot.selectedRawId}?.source
                    val storageLabel=when(selectedSource?.type){
                        "com.google"->"Google"
                        null->c.tr("On this phone","На устройстве")
                        else->c.tr("System account","Системный аккаунт")
                    }
                    Text((if(snapshot.starred)c.tr("Android favorite","Системное избранное")+" · " else "")+storageLabel,
                        Modifier.testTag("portrait_identity_status"),style=MaterialTheme.typography.bodyMedium,color=heroText)
                }
                }
            }
        }
        if(safe!=null)item{
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                ContactAction(c.tr("Call","Позвонить"),PhoneGlyph.Call,true,!busy,{primary?.let(::dialRow)},Modifier.weight(1f))
                ContactAction(c.tr("Message","Сообщение"),PhoneGlyph.Link,false,!busy,{open(Uri.fromParts("smsto",safe,null),Intent.ACTION_SENDTO)},Modifier.weight(1f))
                ContactAction(c.tr("Video","Видео"),PhoneGlyph.Video,false,!busy,{onProvider(CallProvider.Meet,safe)},Modifier.weight(1f))
            }
        }
        if(quickGroups.isNotEmpty())item {
            ContactQuickActions(quickGroups,!busy,activity::launch)
        }
        item{
            Box(Modifier.padding(horizontal=16.dp)){ContactGlass(c.tr("PHONE NUMBERS","ТЕЛЕФОНЫ")){
                for((index,row) in phones.withIndex()){
                    val raw=row.value()
                    Surface(onClick={selectedId=row.id;numberOptions=row.id},modifier=Modifier.fillMaxWidth().testTag("portrait_number_"+row.id),
                        color=if(row.id==primary?.id)cs.secondaryContainer else Color.Transparent,
                        contentColor=if(row.id==primary?.id)cs.onSecondaryContainer else cs.onSurface,shape=RoundedCornerShape(15.dp)){
                        Row(Modifier.fillMaxWidth().heightIn(min=56.dp).padding(horizontal=10.dp,vertical=6.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                            Glyph(PhoneGlyph.Call,Modifier.size(20.dp))
                            Column(Modifier.weight(1f)){Text(numberLabel(row),style=MaterialTheme.typography.labelMedium)
                                Text(raw,style=MaterialTheme.typography.titleMedium)}
                            Glyph(PhoneGlyph.Chevron,Modifier.size(18.dp))
                        }
                    }
                    if(index<phones.lastIndex)HorizontalDivider(color=cs.outlineVariant)
                }
                if(onSim!=null && primary!=null && safe!=null)Surface(onClick={onSim(callNumber(primary))},
                    modifier=Modifier.fillMaxWidth().testTag("portrait_selected_sim"),shape=RoundedCornerShape(15.dp),
                    color=cs.primaryContainer,contentColor=cs.onPrimaryContainer){
                    Row(Modifier.heightIn(min=50.dp).padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        Glyph(PhoneGlyph.Tune,Modifier.size(20.dp));Column(Modifier.weight(1f)){
                            Text(c.tr("Preferred SIM","Предпочитаемая SIM")+" · "+numberLabel(primary),style=MaterialTheme.typography.labelMedium)
                            if(routeLabel!=null)Text(routeLabel,style=MaterialTheme.typography.bodyMedium)
                        };Glyph(PhoneGlyph.Chevron,Modifier.size(18.dp))
                    }
                }
                val extras=snapshot.rows.filter{it.kind !in setOf(ContactFieldKind.NAME,ContactFieldKind.PHONE,ContactFieldKind.PHOTO)}
                if(extras.isNotEmpty()){
                HorizontalDivider(color=cs.outlineVariant)
                for(row in extras){
                    val value=when(row.kind){
                        ContactFieldKind.ORGANIZATION->listOf(row.value(),row.value(Data.DATA4),row.value(Data.DATA5)).filter{it.isNotBlank()}.joinToString(" · ")
                        else->row.value()
                    }
                    if(value.isBlank())continue
                    val label=when(row.kind){
                        ContactFieldKind.EMAIL->c.tr("Email","Электронная почта")
                        ContactFieldKind.WEBSITE->row.value(Data.DATA3).ifBlank{c.tr("Website / social profile","Сайт / социальный профиль")}
                        ContactFieldKind.NOTE->c.tr("Note","Заметка")
                        ContactFieldKind.ORGANIZATION->c.tr("Organization","Организация")
                        ContactFieldKind.ADDRESS->c.tr("Address","Адрес")
                        ContactFieldKind.BIRTHDAY->c.tr("Birthday","День рождения")
                        else->c.tr("Details","Данные")
                    }
                    val click:(()->Unit)?=when(row.kind){
                        ContactFieldKind.EMAIL->ContactDraftPolicy.safeEmail(value)?.let{{open(Uri.fromParts("mailto",it,null),Intent.ACTION_SENDTO)}}
                        ContactFieldKind.WEBSITE->ContactDraftPolicy.safeWebLink(value)?.let{{open(Uri.parse(it))}}
                        else->null
                    }
                    ContactInfoRow(label,value,if(row.kind==ContactFieldKind.WEBSITE)PhoneGlyph.Link else PhoneGlyph.Person,click)
                    HorizontalDivider(color=cs.outlineVariant)
                }}
                if(extras.isEmpty()&&phones.isNotEmpty())HorizontalDivider(color=cs.outlineVariant)
                for(raw in snapshot.raws){
                    ContactInfoRow(if(raw.readOnly)c.tr("Read-only source","Только чтение")else c.tr("Contact storage","Хранение контакта"),
                        c.contactSourceLabel(raw.source),PhoneGlyph.Person)
                    if(raw.source.type=="com.google")Text(c.tr("Android controls synchronization; cloud receipt isn't verified here.",
                        "Синхронизацией управляет Android; получение в облаке здесь не подтверждается."),style=MaterialTheme.typography.bodySmall,color=cs.onSurfaceVariant)
                }
            }}
        }
        if(matching.isNotEmpty()&&onHistory!=null){
            item{Text(c.tr("RECENT CALLS","НЕДАВНИЕ ВЫЗОВЫ"),Modifier.padding(horizontal=22.dp),style=MaterialTheme.typography.labelLarge)}
            items(matching,key={it.id}){event->
                TextButton({onHistory(HistoryGroup(canonicalNumber(event.number,event.regionIso?:region)?:event.id.toString(),listOf(event)))},
                    Modifier.fillMaxWidth().padding(horizontal=16.dp)){
                    Text(eventDate(event.timestamp)+" · "+timeLabel(event.timestamp))
                }
            }
        }
    }
    phones.firstOrNull{it.id==numberOptions}?.let { row ->
        val raw=row.value();val dial=dialString(raw);val target=callNumber(row)
        val options=mutableListOf<Pair<String,()->Unit>>()
        if(dial!=null){
            options+=c.tr("Call this number","Позвонить на этот номер") to {dialRow(row)}
            options+=c.tr("Message","Сообщение") to {open(Uri.fromParts("smsto",dial,null),Intent.ACTION_SENDTO)}
            if(onSim!=null)options+=c.tr("Preferred SIM","Предпочитаемая SIM") to {onSim(target)}
        }
        options+=c.tr("Copy number","Копировать номер") to {onCopy(raw)}
        if(onPin!=null){
            val isPinned=pinned.any{it.lookupKey==snapshot.lookup&&it.number==raw}
            options+=(if(isPinned)c.tr("Unpin","Открепить")else c.tr("Pin in DarkLine","Закрепить в DarkLine")) to {onPin(target,if(isPinned)"unpin" else "pin")}
        }
        AlertDialog(onDismissRequest={numberOptions=null},modifier=Modifier.testTag("portrait_number_dialog_"+row.id),
            title={Column{Text(raw,Modifier.testTag("portrait_number_dialog_target"));Text(numberLabel(row),style=MaterialTheme.typography.labelLarge)}},
            text={Column(Modifier.verticalScroll(rememberScrollState())){options.forEach{(label,act)->
                TextButton({numberOptions=null;act()},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text(label,Modifier.fillMaxWidth())}
            }}},confirmButton={TextButton({numberOptions=null},modifier=Modifier.testTag("portrait_number_dialog_done")){Text(c.tr("Done","Готово"))}})
    }
    if(message.isNotBlank())AlertDialog(onDismissRequest={message=""},title={Text(c.tr("Contact","Контакт"))},text={Text(message)},
        confirmButton={TextButton({message=""}){Text(c.tr("OK","ОК"))}})
    confirmStar?.let{target->AlertDialog(onDismissRequest={confirmStar=null},
        title={Text(if(target)c.tr("Set Android favorite?","Добавить в системное избранное?")else c.tr("Remove Android favorite?","Убрать из системного избранного?"))},
        text={Text(c.tr("This changes the whole Android contact, including its linked sources. It is separate from DarkLine pins; Do Not Disturb follows Android settings.",
            "Изменяется системный контакт целиком, включая связанные источники. Это отдельно от закрепления DarkLine; режим «Не беспокоить» зависит от настроек Android."))},
        confirmButton={TextButton({
            confirmStar=null
            if(repo.canWrite())favorite(snapshot,target)else{pendingStar=snapshot to target;grant.launch(Manifest.permission.WRITE_CONTACTS)}
        }){Text(c.tr("Confirm","Подтвердить"))}},
        dismissButton={TextButton({confirmStar=null}){Text(c.tr("Cancel","Отмена"))}})}
}
