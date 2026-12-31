// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.graphics.BitmapFactory
import android.provider.ContactsContract.CommonDataKinds.*
import android.provider.ContactsContract.Data
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.darkline.phone.businesscard.SocialLinkCatalog
import com.darkline.phone.businesscard.SocialService
import com.darkline.phone.ui.prismShell
import com.darkline.phone.ui.ContactNumber
import com.darkline.phone.ui.Glyph
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.ui.PhoneGlyph
import com.darkline.phone.ui.dialString
import com.darkline.phone.telecom.tr
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class EditorSimChoice(val mode:com.darkline.phone.ui.SimPreferenceMode?,val handle:android.telecom.PhoneAccountHandle?=null)

/** Resolve the aggregate lookup only after provider commit, scoped to the exact saved raw + phone. */
private fun savedLookup(context:android.content.Context,rawId:Long,number:String):String?=
    context.contentResolver.query(Phone.CONTENT_URI,arrayOf(Phone.LOOKUP_KEY),
        Phone.RAW_CONTACT_ID+"=? AND "+Phone.NUMBER+"=?",arrayOf(rawId.toString(),number),null)?.use{cur->
        val keys=mutableSetOf<String>();while(cur.moveToNext()){cur.getString(0)?.let(keys::add)};keys.singleOrNull()
    }

private fun freshName()=ContactDraftField.fresh(ContactFieldKind.NAME)
private fun freshPhone(number:String?=null)=ContactDraftField.fresh(ContactFieldKind.PHONE,
    mapOf(Data.DATA1 to number?.takeIf{dialString(it)!=null},Data.DATA2 to Phone.TYPE_MOBILE.toString()))
private fun draftFor(snapshot:ContactSnapshot,raw:RawIdentity):ContactDraft {
    val rows=snapshot.rowsFor(raw).filter{it.kind!=ContactFieldKind.PHOTO}
    val fields=rows.map{ContactDraftField.from(it)}.toMutableList()
    if(fields.none{it.kind==ContactFieldKind.NAME})fields.add(0,freshName())
    return ContactDraft(fields)
}
private fun serviceLabel(s:SocialService)=when(s.name){
    "TELEGRAM"->"Telegram";"WHATSAPP"->"WhatsApp";"INSTAGRAM"->"Instagram";"FACEBOOK"->"Facebook"
    "LINKEDIN"->"LinkedIn";"TIKTOK"->"TikTok";"YOUTUBE"->"YouTube";"GITHUB"->"GitHub";"X"->"X"
    else->""
}
private fun serviceFor(label:String)=SocialService.entries.firstOrNull{serviceLabel(it).isNotBlank() && serviceLabel(it).equals(label,true)}
private fun normalizeSocialDraft(draft:ContactDraft):ContactDraft?=runCatching{
    draft.copy(fields=draft.fields.map{f->
        if(f.kind!=ContactFieldKind.WEBSITE||f.value().isBlank()||
            (f.row!=null&&f.row.values==f.values))f
        else serviceFor(f.value(Data.DATA3))?.let{service->
            f.with(Data.DATA1,requireNotNull(SocialLinkCatalog.normalize(service,f.value())))
        }?:f
    })
}.getOrNull()

@Composable private fun ContactEditInput(label:String,value:String,enabled:Boolean,onChange:(String)->Unit,
    modifier:Modifier=Modifier,keyboard:KeyboardType=KeyboardType.Text,multiline:Boolean=false,tag:String?=null){
    val cs=MaterialTheme.colorScheme
    OutlinedTextField(value=value,onValueChange={if(it.length<=4096)onChange(it)},label={Text(label)},enabled=enabled,
        colors=OutlinedTextFieldDefaults.colors(focusedTextColor=cs.onSurface,unfocusedTextColor=cs.onSurface,disabledTextColor=cs.onSurfaceVariant,
            focusedLabelColor=cs.primary,unfocusedLabelColor=cs.onSurfaceVariant,disabledLabelColor=cs.onSurfaceVariant),
        singleLine=!multiline,minLines=if(multiline)2 else 1,maxLines=if(multiline)5 else 1,
        keyboardOptions=KeyboardOptions(keyboardType=keyboard),shape=RoundedCornerShape(19.dp),
        modifier=modifier.then(if(tag!=null)Modifier.testTag(tag)else Modifier))
}
private fun android.content.Context.fieldLabel(kind:ContactFieldKind)=when(kind){
    ContactFieldKind.PHONE->tr("Phone","Телефон")
    ContactFieldKind.EMAIL->tr("Email","Почта")
    ContactFieldKind.WEBSITE->tr("Website / social profile","Сайт / соцсеть")
    ContactFieldKind.NOTE->tr("Note","Заметка")
    ContactFieldKind.ORGANIZATION->tr("Organization","Организация")
    ContactFieldKind.ADDRESS->tr("Address","Адрес")
    ContactFieldKind.BIRTHDAY->tr("Birthday","День рождения")
    ContactFieldKind.NAME->tr("Name","Имя")
    else->tr("Photo","Фото")
}
private fun fieldTypeOptions(c:android.content.Context,field:ContactDraftField)=when(field.kind){
        ContactFieldKind.PHONE->listOf(Phone.TYPE_MOBILE to c.tr("Mobile","Мобильный"),Phone.TYPE_HOME to c.tr("Home","Домашний"),
            Phone.TYPE_WORK to c.tr("Work","Рабочий"),Phone.TYPE_OTHER to c.tr("Other","Другой"),Phone.TYPE_CUSTOM to c.tr("Custom","Свой тип"))
        ContactFieldKind.EMAIL->listOf(Email.TYPE_HOME to c.tr("Home","Личный"),Email.TYPE_WORK to c.tr("Work","Рабочий"),
            Email.TYPE_OTHER to c.tr("Other","Другой"),Email.TYPE_CUSTOM to c.tr("Custom","Свой тип"))
        ContactFieldKind.ADDRESS->listOf(StructuredPostal.TYPE_HOME to c.tr("Home","Домашний"),StructuredPostal.TYPE_WORK to c.tr("Work","Рабочий"),
            StructuredPostal.TYPE_OTHER to c.tr("Other","Другой"),StructuredPostal.TYPE_CUSTOM to c.tr("Custom","Свой тип"))
        else->emptyList()
    }
private fun fieldTypeLabel(c:android.content.Context,field:ContactDraftField):String {
    val type=field.value(Data.DATA2).toIntOrNull()
    if(type==0&&field.value(Data.DATA3).isNotBlank())return field.value(Data.DATA3)
    return fieldTypeOptions(c,field).firstOrNull{it.first==type}?.second ?: when(field.kind){
        ContactFieldKind.PHONE->type?.let{Phone.getTypeLabel(c.resources,it,field.value(Data.DATA3)).toString()}
        ContactFieldKind.EMAIL->type?.let{Email.getTypeLabel(c.resources,it,field.value(Data.DATA3)).toString()}
        ContactFieldKind.ADDRESS->type?.let{StructuredPostal.getTypeLabel(c.resources,it,field.value(Data.DATA3)).toString()}
        else->null
    }?:c.tr("Type","Тип")
}
@Composable private fun TypeField(field:ContactDraftField,enabled:Boolean,onChange:(ContactDraftField)->Unit, modifier:Modifier=Modifier,
    compact:Boolean=false,iconOnly:Boolean=false){
    val c=LocalContext.current
    val options=fieldTypeOptions(c,field)
    if(options.isEmpty())return
    val type=field.value(Data.DATA2).toIntOrNull()
    val label=fieldTypeLabel(c,field)
    var expanded by remember{mutableStateOf(false)}
    Box(modifier){
        if(iconOnly)IconButton({expanded=true},enabled=enabled,
            modifier=Modifier.size(48.dp).testTag("contact_editor_type_picker").semantics{contentDescription=c.tr("Change type","Изменить тип")+", "+label}){
            Glyph(PhoneGlyph.Chevron,Modifier.size(18.dp),tint=MaterialTheme.colorScheme.primary)
        }else if(compact)TextButton(onClick={expanded=true},enabled=enabled,modifier=Modifier.heightIn(min=48.dp).testTag("contact_editor_type_picker"),contentPadding=PaddingValues(horizontal=4.dp)){
            Text(label,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium);Spacer(Modifier.width(4.dp));Glyph(PhoneGlyph.Chevron,Modifier.size(15.dp))
        }else OutlinedButton(onClick={expanded=true},enabled=enabled){Text(label,maxLines=1,overflow=TextOverflow.Ellipsis);Spacer(Modifier.width(6.dp));Glyph(PhoneGlyph.Chevron,Modifier.size(15.dp))}
        DropdownMenu(expanded,{expanded=false}){options.forEach{(value,text)->
            DropdownMenuItem(text={Text(text)},onClick={
                expanded=false;onChange(field.with(Data.DATA2,value.toString()).with(Data.DATA3,if(value==0)field.value(Data.DATA3)else null))
            })
        }}
    }
    if(type==0 && !compact)ContactEditInput(c.tr("Custom label","Свой тип"),field.value(Data.DATA3),enabled,
        {onChange(field.with(Data.DATA3,it))},Modifier.fillMaxWidth())
}

@Composable private fun EditorField(field:ContactDraftField,enabled:Boolean,onChange:(ContactDraftField)->Unit,onRemove:()->Unit){
    val c=LocalContext.current
    val writable=enabled&&field.row?.readOnly!=true
    var identityDetails by remember(field.key){mutableStateOf(field.value(Data.DATA5).isNotBlank())}
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(3.dp)) {
        if(field.kind !in setOf(ContactFieldKind.PHONE,ContactFieldKind.EMAIL,ContactFieldKind.ADDRESS) && (field.kind!=ContactFieldKind.NAME || identityDetails))Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(c.fieldLabel(field.kind),style=MaterialTheme.typography.labelLarge,modifier=Modifier.weight(1f))
            if(field.row?.readOnly==true)Text(c.tr("Read-only","Только чтение"),style=MaterialTheme.typography.labelSmall)
            else IconButton(onClick=onRemove,enabled=writable,modifier=Modifier.semantics{contentDescription=c.tr("Remove field","Удалить поле")}){Glyph(PhoneGlyph.Delete,Modifier.size(22.dp))}
        }
        fun edit(column:String,value:String){onChange(field.with(column,value))}
        when(field.kind){
            ContactFieldKind.NAME->{
                // A display-only preexisting name remains visible/editable instead of being
                // guessed/split and thereby overwriting a system's structured name.
                if(field.row!=null && field.value(Data.DATA2).isBlank() && field.value(Data.DATA3).isBlank() && field.value().isNotBlank())
                    ContactEditInput(c.tr("Display name","Имя для отображения"),field.value(),writable,{edit(Data.DATA1,it)},Modifier.fillMaxWidth())
                else {
                    ContactEditInput(c.tr("First name","Имя"),field.value(Data.DATA2),writable,{edit(Data.DATA2,it)},Modifier.fillMaxWidth(),tag="contact_first_name")
                    ContactEditInput(c.tr("Last name","Фамилия"),field.value(Data.DATA3),writable,{edit(Data.DATA3,it)},Modifier.fillMaxWidth(),tag="contact_last_name")
                    if(identityDetails)ContactEditInput(c.tr("Middle name","Отчество / второе имя"),field.value(Data.DATA5),writable,{edit(Data.DATA5,it)},Modifier.fillMaxWidth())
                }
            }
            ContactFieldKind.PHONE,ContactFieldKind.EMAIL,ContactFieldKind.ADDRESS->{
                val cs=MaterialTheme.colorScheme
                Surface(shape=RoundedCornerShape(17.dp),color=cs.surfaceContainerLow,contentColor=cs.onSurface,
                    border=BorderStroke(1.dp,cs.outlineVariant),modifier=Modifier.fillMaxWidth()){
                    BoxWithConstraints(Modifier.fillMaxWidth().prismShell().padding(horizontal=3.dp,vertical=1.dp)){
                        val stack=maxWidth.value/androidx.compose.ui.platform.LocalDensity.current.fontScale<270f
                        val remove:@Composable ()->Unit={
                            if(field.row?.readOnly==true)Text(c.tr("Read-only","Только чтение"),style=MaterialTheme.typography.labelSmall,color=cs.onSurfaceVariant)
                            else IconButton(onClick=onRemove,enabled=writable,modifier=Modifier.size(48.dp).semantics{contentDescription=c.tr("Remove field","Удалить поле")}){
                                Glyph(PhoneGlyph.Delete,Modifier.size(20.dp))
                            }
                        }
                        Column {
                            if(stack)Row(verticalAlignment=Alignment.CenterVertically){
                                TypeField(field,writable,onChange,Modifier.weight(1f),compact=true);remove()
                            }
                            val caption=c.fieldLabel(field.kind)
                            val trailing: (@Composable ()->Unit)?=if(stack||field.row?.readOnly==true)null else ({
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    TypeField(field,writable,onChange,compact=true,iconOnly=true);remove()
                                }
                            })
                            TextField(value=field.value(),onValueChange={if(it.length<=4096)edit(Data.DATA1,it)},enabled=writable,
                                singleLine=field.kind!=ContactFieldKind.ADDRESS,keyboardOptions=KeyboardOptions(keyboardType=when(field.kind){
                                    ContactFieldKind.PHONE->KeyboardType.Phone;ContactFieldKind.EMAIL->KeyboardType.Email;else->KeyboardType.Text}),
                                label={Text(if(stack)caption else fieldTypeLabel(c,field))},
                                placeholder={Text(caption)},
                                trailingIcon=trailing,
                                modifier=Modifier.fillMaxWidth().semantics{contentDescription=caption}
                                    .then(if(field.kind==ContactFieldKind.PHONE)Modifier.testTag("contact_phone_field")else Modifier),
                                colors=TextFieldDefaults.colors(focusedTextColor=cs.onSurface,unfocusedTextColor=cs.onSurface,disabledTextColor=cs.onSurfaceVariant,
                                    focusedLabelColor=cs.primary,unfocusedLabelColor=cs.onSurfaceVariant,disabledLabelColor=cs.onSurfaceVariant,
                                    focusedPlaceholderColor=cs.onSurfaceVariant,unfocusedPlaceholderColor=cs.onSurfaceVariant,disabledPlaceholderColor=cs.onSurfaceVariant,
                                    focusedContainerColor=androidx.compose.ui.graphics.Color.Transparent,
                                    unfocusedContainerColor=androidx.compose.ui.graphics.Color.Transparent,disabledContainerColor=androidx.compose.ui.graphics.Color.Transparent,
                                    focusedIndicatorColor=cs.primary,unfocusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,
                                    disabledIndicatorColor=androidx.compose.ui.graphics.Color.Transparent))
                            if(!stack&&field.row?.readOnly==true)Text(c.tr("Read-only","Только чтение"),
                                Modifier.padding(horizontal=12.dp,vertical=4.dp),style=MaterialTheme.typography.labelSmall,color=cs.onSurfaceVariant)
                            if(field.value(Data.DATA2).toIntOrNull()==0)ContactEditInput(c.tr("Custom label","Свой тип"),field.value(Data.DATA3),writable,
                                {edit(Data.DATA3,it)},Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp))
                        }
                    }
                }
            }
            ContactFieldKind.WEBSITE->{
                val focus=LocalFocusManager.current;val keyboard=LocalSoftwareKeyboardController.current
                var expanded by remember{mutableStateOf(false)}
                Box{
                    OutlinedButton({focus.clearFocus();keyboard?.hide();expanded=true},enabled=writable,modifier=Modifier.testTag("contact_website_service_picker")){Text(field.value(Data.DATA3).ifBlank{c.tr("Website","Сайт")})}
                    DropdownMenu(expanded,{expanded=false}){
                        DropdownMenuItem(text={Text(c.tr("Website / custom link","Сайт / другая ссылка"))},onClick={
                            expanded=false;onChange(field.with(Data.DATA2,Website.TYPE_OTHER.toString()).with(Data.DATA3,null))
                        })
                        SocialService.entries.filter{serviceLabel(it).isNotBlank()}.forEach{service->
                            DropdownMenuItem(text={Text(serviceLabel(service))},modifier=Modifier.testTag("contact_website_service_${service.name}"),onClick={
                                expanded=false;onChange(field.with(Data.DATA2,Website.TYPE_CUSTOM.toString()).with(Data.DATA3,serviceLabel(service)))
                            })
                        }
                    }
                }
                ContactEditInput(c.tr("Link or username","Ссылка или имя пользователя"),field.value(),writable,{edit(Data.DATA1,it)},
                    Modifier.fillMaxWidth(),keyboard=KeyboardType.Uri,tag="contact_website_field")
                serviceFor(field.value(Data.DATA3))?.let{service->
                    if(field.value().isNotBlank())Text(SocialLinkCatalog.normalize(service,field.value())?:c.tr("Check the link","Проверьте ссылку"),
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(field.value(Data.DATA2).toIntOrNull()==Website.TYPE_CUSTOM && serviceFor(field.value(Data.DATA3))==null)
                    ContactEditInput(c.tr("Custom label","Название"),field.value(Data.DATA3),writable,{edit(Data.DATA3,it)},Modifier.fillMaxWidth())
            }
            ContactFieldKind.ORGANIZATION->{
                ContactEditInput(c.tr("Company","Компания"),field.value(),writable,{edit(Data.DATA1,it)},Modifier.fillMaxWidth())
                ContactEditInput(c.tr("Job title","Должность"),field.value(Data.DATA4),writable,{edit(Data.DATA4,it)},Modifier.fillMaxWidth())
                ContactEditInput(c.tr("Department","Отдел"),field.value(Data.DATA5),writable,{edit(Data.DATA5,it)},Modifier.fillMaxWidth(),tag="contact_department_field")
            }
            ContactFieldKind.NOTE->ContactEditInput(c.tr("Note","Заметка"),field.value(),writable,{edit(Data.DATA1,it)},Modifier.fillMaxWidth(),multiline=true)
            ContactFieldKind.BIRTHDAY->ContactEditInput(c.tr("YYYY-MM-DD or --MM-DD","ГГГГ-ММ-ДД или --ММ-ДД"),
                field.value(),writable,{edit(Data.DATA1,it)},Modifier.fillMaxWidth())
            else->Unit
        }
        if(field.kind==ContactFieldKind.NAME)TextButton({identityDetails=!identityDetails}){
            Text(if(identityDetails)c.tr("Less","Свернуть")else c.tr("More name fields","Ещё поля имени"))
        }
    }
}

@Composable internal fun InternalContactEditor(activity:MainActivity,contact:ContactNumber?,initialNumber:String?,
    onClose:()->Unit,onSaved:()->Unit,lineNames:Map<android.telecom.PhoneAccountHandle,String> = emptyMap(),region:String?=null,
    onCheckContacts:()->Unit=onClose,testRepository:ContactRepository?=null) {
    val c=LocalContext.current;val cs=MaterialTheme.colorScheme
    val focus=LocalFocusManager.current;val keyboard=LocalSoftwareKeyboardController.current
    val repo=remember(activity,testRepository){testRepository?:ContactRepository(activity.applicationContext)}
    val scope=rememberCoroutineScope()
    val creating=contact==null
    val existing by produceState<ContactRead?>(null,contact?.id,contact?.number){
        if(contact!=null)value=withContext(Dispatchers.IO){repo.load(contact)}
    }
    val snapshot=(existing as? ContactRead.Ready)?.value
    var raw by remember{mutableStateOf<RawIdentity?>(null)}
    val simStore=remember(activity){com.darkline.phone.ui.SimPreferenceStore(activity.applicationContext)}
    val simEdits=remember{mutableStateMapOf<String,EditorSimChoice>()}
    var source by remember{mutableStateOf<ContactSource?>(null)}
    var draft by remember{mutableStateOf(if(creating)ContactDraft(listOf(freshName(),freshPhone(initialNumber)))else ContactDraft(emptyList()))}
    var dirty by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var blocked by remember{mutableStateOf(false)};var message by remember{mutableStateOf("")}
    var closeConfirm by remember{mutableStateOf(false)};var switchConfirm by remember{mutableStateOf<RawIdentity?>(null)}
    var pendingSave by remember{mutableStateOf<ContactDraft?>(null)}
    var fieldMenu by remember{mutableStateOf(false)};var accountMenu by remember{mutableStateOf(false)}
    var savedWithWarning by remember{mutableStateOf(false)}
    var partialSaved by remember{mutableStateOf(false)}
    var checkAfterClose by remember{mutableStateOf(false)}
    var reportableFailure by remember{mutableStateOf(false)}
    var googleChoosing by remember{mutableStateOf(false)}
    LaunchedEffect(creating){if(creating)source=withContext(Dispatchers.IO){runCatching{repo.localSource()}.getOrNull()}}
    LaunchedEffect(snapshot){
        if(snapshot!=null&&raw==null&&!dirty){
            // Never pick another raw source just because the selected phone source is read-only.
            val selected=snapshot.editableRaws().firstOrNull{it.id==snapshot.selectedRawId}
            if(selected!=null){raw=selected;source=selected.source;draft=draftFor(snapshot,selected)}
        }
    }
    fun chooseRaw(target:RawIdentity){
        if(snapshot!=null&&!target.readOnly&&target in snapshot.raws){
            raw=target;source=target.source;draft=draftFor(snapshot,target);dirty=false;simEdits.clear()
        }
    }
    fun submit(value:ContactDraft){
        if(busy||blocked)return
        val chosenSource=source?:return
        val selectedRaw=raw
        val staged=value.fields.filter{it.kind==ContactFieldKind.PHONE}.mapNotNull{field->simEdits[field.key]?.let{field.value() to it}}
        if(!creating&&(selectedRaw==null||snapshot==null))return
        reportableFailure=false
        busy=true;scope.launch{
            val result=withContext(Dispatchers.IO){if(creating)repo.create(chosenSource,value)else repo.update(requireNotNull(snapshot),requireNotNull(selectedRaw),value)}
            val persisted=result is ContactSave.Stored || result is ContactSave.Partial || result==ContactSave.Unchanged
            val committedRaw=when(result){is ContactSave.Stored->result.rawId;is ContactSave.Partial->result.rawId;else->selectedRaw?.id}
            val routeOk=if(!persisted || staged.isEmpty())true else withContext(Dispatchers.IO) {
                committedRaw!=null && staged.all{(number, choice)->
                    // Match the saved raw and phone, not merely the display name.
                    val lookup=runCatching{savedLookup(activity,committedRaw,number)}.getOrNull()
                    lookup!=null && when(choice.mode){
                        null -> simStore.clearContact(lookup,number,region)
                        else -> simStore.setContact(lookup,number,region,choice.mode,choice.handle)
                    }
                }
            }
            busy=false
            when(result){
                is ContactSave.Stored,ContactSave.Unchanged->if(routeOk)onSaved()else {
                    savedWithWarning=true;blocked=true;message=c.tr("Contact saved. A line preference could not be applied. Check it from the contact card.",
                        "Контакт сохранён. Настройку SIM не удалось применить полностью. Проверьте её в карточке.")
                }
                is ContactSave.Partial->{
                    partialSaved=true;blocked=true;reportableFailure=true;message=c.contactSaveText(result)+if(routeOk)"" else "\n"+c.tr("Check the SIM preference too.","Проверьте также настройку SIM.")
                }
                is ContactSave.CreationUnconfirmed->{
                    blocked=true;checkAfterClose=true;reportableFailure=true;message=c.contactSaveText(result)
                }
                else->{
                    message=c.contactSaveText(result)
                    if(result==ContactSave.Conflict||result==ContactSave.Uncertain){
                        blocked=true;reportableFailure=true
                        if(creating)checkAfterClose=true
                    }
                }
            }
        }
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        val request=pendingSave;pendingSave=null
        if(request!=null&&repo.canRead()&&repo.canWrite())submit(request)
        else message=c.tr("Not saved. Android did not grant contacts access.","Не сохранено. Android не предоставил доступ к контактам.")
    }
    val chooseGoogle=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        googleChoosing=false
        if(result.resultCode==Activity.RESULT_OK){
            val name=result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val type=result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
            scope.launch{
                val chosen=withContext(Dispatchers.IO){repo.selectedGoogleSource(name,type)}
                if(chosen!=null){source=chosen;dirty=true}
                else message=c.tr("No selected visible Google account. Choose again or use local storage.",
                    "Выбранный аккаунт Google недоступен. Выберите заново или сохраните локально.")
            }
        }
    }
    val choosePhoto=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!busy&&!blocked){
            busy=true;scope.launch{
                val jpeg=withContext(Dispatchers.IO){selectedContactJpeg(activity,uri)}
                busy=false
                if(jpeg!=null){draft=draft.copy(photo=ContactPhotoChange.Replace(jpeg));dirty=true}
                else message=c.tr("Image could not be read or is unsupported.","Не удалось прочитать изображение или формат не поддерживается.")
            }
        }
    }
    fun close(){
        if(busy)return
        if(partialSaved||blocked)closeConfirm=true else if(dirty)closeConfirm=true else onClose()
    }
    BackHandler{close()}
    val ready=if(creating)source!=null else raw!=null&&snapshot!=null
    fun save(){
        if(!ready||busy||blocked)return
        val final=normalizeSocialDraft(draft)
        val baseline=raw?.let{snapshot?.rowsFor(it)}?:emptyList()
        val other=snapshot?.rows?.any{it.rawId!=raw?.id&&it.kind==ContactFieldKind.PHONE&&dialString(it.value())!=null}==true
        if(final==null||runCatching{ContactDraftPolicy.plan(baseline,final,other)}.isFailure){
            message=c.tr("Check values and links, and leave at least one valid phone. Use Remove to clear an existing field.",
                "Проверьте значения и ссылки; оставьте хотя бы один корректный номер. Для очистки существующего поля нажмите «Удалить».")
            return
        }
        // Write permission is requested ONLY after the explicit Save action, never at startup.
        val missing=listOfNotNull(Manifest.permission.READ_CONTACTS.takeUnless{repo.canRead()},Manifest.permission.WRITE_CONTACTS.takeUnless{repo.canWrite()})
        if(missing.isEmpty())submit(final)else{pendingSave=final;permissions.launch(missing.toTypedArray())}
    }
    val enabled=ready&&!busy&&!blocked
    // This screen is returned before PhoneHome's Scaffold. Own both the actual
    // background and LocalContentColor, rather than inheriting default black text.
    Surface(modifier=Modifier.fillMaxSize(),color=cs.surface,contentColor=cs.onSurface){
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding().testTag("internal_contact_editor")){
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
            TextButton(::close,enabled=!busy){Text(if(blocked)c.tr("Close","Закрыть")else c.tr("Cancel","Отмена"),Modifier.testTag("contact_editor_cancel"))}
            Text(if(creating)c.tr("New contact","Новый контакт")else c.tr("Edit","Редактирование"),
                Modifier.weight(1f).testTag("contact_editor_title"),color=cs.onSurface,textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontWeight=FontWeight.SemiBold,style=MaterialTheme.typography.titleMedium,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            Button(::save,enabled=enabled,modifier=Modifier.testTag("contact_save")){Text(c.tr("Save","Сохранить"),Modifier.testTag("contact_editor_save_label"))}
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=8.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            var storageDetails by remember {mutableStateOf(false)}
            ContactGlass("") {
                Box(Modifier.fillMaxWidth()){
                    Surface(onClick={if(creating)accountMenu=true else storageDetails=!storageDetails},modifier=Modifier.fillMaxWidth().heightIn(min=56.dp),
                        enabled=!busy&&!blocked&&!googleChoosing,shape=RoundedCornerShape(15.dp),color=androidx.compose.ui.graphics.Color.Transparent,contentColor=cs.onSurface){
                        Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            Glyph(PhoneGlyph.Person,Modifier.size(20.dp),cs.primary)
                            Column(Modifier.weight(1f)){
                                Text(c.tr("Storage account","Аккаунт хранения"),Modifier.testTag("contact_editor_storage_label"),style=MaterialTheme.typography.labelSmall,color=cs.onSurfaceVariant)
                                Text(source?.let{c.contactSourceLabel(it)}?:if(creating)c.tr("Loading…","Загрузка…")else c.tr("Choose source","Выберите источник"),Modifier.testTag("contact_editor_storage_value"),color=cs.onSurface,style=MaterialTheme.typography.titleSmall)
                                if(source?.type=="com.google")Text(c.tr("Android manages sync","Синхронизацией управляет Android"),style=MaterialTheme.typography.labelSmall,color=cs.onSurfaceVariant)
                            };Glyph(PhoneGlyph.Chevron,Modifier.size(18.dp))
                        }
                    }
                    if(creating)DropdownMenu(accountMenu,{accountMenu=false}){
                        DropdownMenuItem(text={Text(c.tr("On this phone","На устройстве"))},onClick={
                            accountMenu=false;scope.launch{source=withContext(Dispatchers.IO){runCatching{repo.localSource()}.getOrNull()};dirty=true}
                        })
                        DropdownMenuItem(text={Text(c.tr("Choose Google account in Android","Выбрать Google-аккаунт в Android"))},onClick={
                            accountMenu=false;googleChoosing=true
                            runCatching{chooseGoogle.launch(AccountManager.newChooseAccountIntent(null,null,arrayOf("com.google"),null,null,null,null))}
                                .onFailure{googleChoosing=false;message=c.tr("Account chooser unavailable.","Выбор аккаунта недоступен.")}
                        })
                    }
                }
                if(!creating && snapshot!=null && (storageDetails || raw==null)){
                    Text(c.tr("Edits apply to the chosen source only. Other accounts are unchanged.","Меняется только выбранная запись. Остальные аккаунты не затрагиваются."),
                        style=MaterialTheme.typography.bodySmall,color=cs.onSurfaceVariant)
                    snapshot.raws.forEach { candidate ->
                        TextButton(onClick={if(candidate!=raw){if(dirty)switchConfirm=candidate else chooseRaw(candidate)}},
                            enabled=!candidate.readOnly&&!busy&&!blocked&&candidate!=raw){
                            Text(c.contactSourceLabel(candidate.source)+if(candidate.readOnly)c.tr(" · Read-only"," · Только чтение")else "")
                        }
                    }
                }else if(!creating && snapshot==null){
                    if(existing==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                    else Text(c.tr("Contact cannot be edited. Reopen it from the contact list.","Контакт нельзя редактировать. Откройте его заново из списка."))
                }
            }
            if(ready){
                val avatarName=draft.fields.firstOrNull{it.kind==ContactFieldKind.NAME}?.let{f->listOf(f.value(Data.DATA2),f.value(Data.DATA3)).joinToString(" ").trim().ifBlank{f.value()}}
                    ?:contact?.name.orEmpty()
                val actualPhoto=rememberContactPhoto(snapshot?.photo)
                val preview=remember(draft.photo){(draft.photo as? ContactPhotoChange.Replace)?.let{BitmapFactory.decodeByteArray(it.jpeg,0,it.jpeg.size)}}
                val photoChangeable=raw?.let{snapshot?.rowsFor(it)}?.filter{it.kind==ContactFieldKind.PHOTO}?.let{it.size<=1&&it.none(ContactRow::readOnly)}?:true
                val firstName = draft.fields.firstOrNull{it.kind==ContactFieldKind.NAME}
                var photoMenu by remember{mutableStateOf(false)}
                val photo:@Composable ()->Unit = {
                    Box{
                        Surface(onClick={photoMenu=true},enabled=enabled&&photoChangeable,shape=androidx.compose.foundation.shape.CircleShape,
                            modifier=Modifier.size(68.dp).semantics{contentDescription=c.tr("Contact photo","Фото контакта")}){
                            ContactPortraitImage(avatarName,when(draft.photo){ContactPhotoChange.Remove->null;is ContactPhotoChange.Replace->preview;else->actualPhoto},Modifier.fillMaxSize())
                        }
                        Box(Modifier.align(Alignment.BottomEnd).size(23.dp).clearAndSetSemantics{}.background(cs.primary,androidx.compose.foundation.shape.CircleShape),
                            contentAlignment=Alignment.Center){
                            Text("✎",color=cs.onPrimary,style=MaterialTheme.typography.labelMedium)
                        }
                        DropdownMenu(photoMenu,{photoMenu=false}){
                            DropdownMenuItem(text={Text(c.tr("Choose photo","Изменить фото"))},onClick={photoMenu=false;choosePhoto.launch(arrayOf("image/*"))})
                            if(draft.photo is ContactPhotoChange.Replace || raw?.let{r->snapshot?.rowsFor(r)?.any{it.kind==ContactFieldKind.PHOTO}}==true)
                                DropdownMenuItem(text={Text(c.tr("Remove photo","Удалить фото"))},onClick={photoMenu=false;draft=draft.copy(photo=ContactPhotoChange.Remove);dirty=true})
                        }
                    }
                }
                val fieldView:@Composable (ContactDraftField)->Unit = {f->
                    key(f.key){EditorField(f,enabled,{draft=draft.replace(it);dirty=true},{draft=draft.remove(f);dirty=true})}
                }
                ContactGlass(""){BoxWithConstraints{
                    if(maxWidth.value/androidx.compose.ui.platform.LocalDensity.current.fontScale<245f){
                        Column(verticalArrangement=Arrangement.spacedBy(6.dp)){photo();if(firstName!=null)fieldView(firstName)}
                    }else Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        photo();Column(Modifier.weight(1f)){if(firstName!=null)fieldView(firstName)}
                    }
                }}
                draft.fields.filter{it.kind==ContactFieldKind.NAME && it.key!=firstName?.key}.forEach{field->ContactGlass(""){fieldView(field)}}
                val phones=draft.fields.filter{it.kind==ContactFieldKind.PHONE}
                Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(7.dp)){
                    Text(c.tr("PHONES","ТЕЛЕФОНЫ"),Modifier.testTag("contact_editor_phones_title"),style=MaterialTheme.typography.labelLarge,color=cs.onSurfaceVariant)
                    phones.forEach{field->fieldView(field)}
                    if(draft.fields.size<ContactDraftPolicy.MAX_FIELDS)TextButton({draft=draft.copy(fields=draft.fields+freshPhone());dirty=true},enabled=enabled){
                        Glyph(PhoneGlyph.Add,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text(c.tr("Add number","Добавить номер"))
                    }
                }
                val extras=draft.fields.filter{it.kind!=ContactFieldKind.NAME && it.kind!=ContactFieldKind.PHONE}
                if(extras.isNotEmpty())ContactGlass(c.tr("CONTACT DETAILS","СВЯЗЬ")){
                    extras.forEachIndexed{index,f->if(index>0)HorizontalDivider(color=cs.outlineVariant);fieldView(f)}
                }
                if(extras.isEmpty()&&phones.any{it.value().isNotBlank()})
                    Text(c.tr("COMMUNICATION","СВЯЗЬ"),style=MaterialTheme.typography.labelLarge,color=cs.onSurfaceVariant)
                phones.filter{it.value().isNotBlank()}.forEach { f -> key(f.key){
                    var simMenu by remember{mutableStateOf(false)}
                    val number=f.value()
                    val old by key(snapshot?.lookup,number,region,lineNames){
                        produceState<com.darkline.phone.ui.SimPreference?>(null){value=withContext(Dispatchers.IO){simStore.contact(snapshot?.lookup,number,region)}}
                    }
                    val modes=listOf(EditorSimChoice(null),EditorSimChoice(com.darkline.phone.ui.SimPreferenceMode.ASK),
                        EditorSimChoice(com.darkline.phone.ui.SimPreferenceMode.SYSTEM))+lineNames.keys.map{EditorSimChoice(com.darkline.phone.ui.SimPreferenceMode.SPECIFIC,it)}
                    val oldLabel=when(old?.mode){
                        null->c.tr("Use general setting","Общая настройка")
                        com.darkline.phone.ui.SimPreferenceMode.ASK->c.tr("Ask before calling","Спрашивать перед звонком")
                        com.darkline.phone.ui.SimPreferenceMode.SYSTEM->c.tr("System default","Выбор системы")
                        com.darkline.phone.ui.SimPreferenceMode.SPECIFIC->lineNames.entries.firstOrNull{com.darkline.phone.ui.simAccountFingerprint(it.key)==old?.fingerprint}?.value?:c.tr("Saved SIM unavailable","Сохранённая SIM недоступна")
                    }
                    fun choiceLabel(ch:EditorSimChoice)=when(ch.mode){
                        null->c.tr("Use general setting","Общая настройка")
                        com.darkline.phone.ui.SimPreferenceMode.ASK->c.tr("Ask before calling","Спрашивать перед звонком")
                        com.darkline.phone.ui.SimPreferenceMode.SYSTEM->c.tr("System default","Выбор системы")
                        com.darkline.phone.ui.SimPreferenceMode.SPECIFIC->lineNames[ch.handle]?:c.tr("Unavailable","Недоступно")
                    }
                    Box(Modifier.fillMaxWidth()){
                        OutlinedButton({simMenu=true},enabled=enabled&&com.darkline.phone.ui.strictCanonicalNumber(number,region)!=null,
                            modifier=Modifier.fillMaxWidth().heightIn(min=56.dp),shape=RoundedCornerShape(17.dp)){
                            Column(Modifier.weight(1f)){Text(c.tr("Preferred SIM","Предпочитаемая SIM")+(if(phones.size>1)" · "+number else ""),style=MaterialTheme.typography.labelSmall)
                                Text(simEdits[f.key]?.let(::choiceLabel)?:oldLabel,style=MaterialTheme.typography.bodyMedium)}
                            Glyph(PhoneGlyph.Chevron,Modifier.size(16.dp))
                        }
                        DropdownMenu(simMenu,{simMenu=false}){modes.forEach{choice->DropdownMenuItem(text={Text(choiceLabel(choice))},onClick={
                            simEdits[f.key]=choice;dirty=true;simMenu=false
                        })}}
                    }
                } }
                Box(Modifier.fillMaxWidth()){
                    OutlinedButton({focus.clearFocus();keyboard?.hide();fieldMenu=true},enabled=enabled&&draft.fields.size<ContactDraftPolicy.MAX_FIELDS,
                        modifier=Modifier.fillMaxWidth().heightIn(min=56.dp).testTag("contact_add_field"),shape=RoundedCornerShape(19.dp)){
                        Glyph(PhoneGlyph.Add,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text(c.tr("Add field","Добавить поле"))
                    }
                    DropdownMenu(fieldMenu,{fieldMenu=false}){
                        val kinds=listOf(ContactFieldKind.NAME,ContactFieldKind.EMAIL,ContactFieldKind.WEBSITE,ContactFieldKind.NOTE,
                            ContactFieldKind.ORGANIZATION,ContactFieldKind.ADDRESS,ContactFieldKind.BIRTHDAY)
                        kinds.forEach{kind->DropdownMenuItem(text={Text(c.fieldLabel(kind))},onClick={
                            fieldMenu=false
                            val defaults=when(kind){
                                ContactFieldKind.EMAIL->mapOf(Data.DATA2 to Email.TYPE_HOME.toString())
                                ContactFieldKind.WEBSITE->mapOf(Data.DATA2 to Website.TYPE_OTHER.toString())
                                ContactFieldKind.ORGANIZATION->mapOf(Data.DATA2 to Organization.TYPE_WORK.toString())
                                ContactFieldKind.ADDRESS->mapOf(Data.DATA2 to StructuredPostal.TYPE_HOME.toString())
                                ContactFieldKind.BIRTHDAY->mapOf(Data.DATA2 to Event.TYPE_BIRTHDAY.toString())
                                else->emptyMap()
                            }
                            draft=draft.copy(fields=draft.fields+ContactDraftField.fresh(kind,defaults));dirty=true
                        })}
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }}
    if(closeConfirm)AlertDialog(onDismissRequest={closeConfirm=false},
        title={Text(if(blocked)c.tr("Close editor?","Закрыть редактор?")else c.tr("Discard changes?","Отменить изменения?"))},text={Text(c.tr("Unconfirmed or unsaved fields may be lost from this draft. Existing saved contact data will not be deleted.","Неподтверждённые или несохранённые поля могут быть потеряны из черновика. Сохранённые данные контакта не удаляются."))},
        confirmButton={TextButton({closeConfirm=false;if(partialSaved)onSaved()else if(checkAfterClose)onCheckContacts()else onClose()}){Text(if(blocked)c.tr("Close","Закрыть")else c.tr("Discard","Отменить"))}},
        dismissButton={TextButton({closeConfirm=false}){Text(c.tr("Keep editing","Продолжить"))}})
    switchConfirm?.let{target->AlertDialog(onDismissRequest={switchConfirm=null},title={Text(c.tr("Change source?","Сменить источник?"))},
        text={Text(c.tr("Discard unsaved edits to this source before editing another.","Отменить несохранённые изменения текущего источника перед выбором другого."))},
        confirmButton={TextButton({switchConfirm=null;chooseRaw(target)}){Text(c.tr("Switch","Сменить"))}},
        dismissButton={TextButton({switchConfirm=null}){Text(c.tr("Cancel","Отмена"))}})}
    if(message.isNotBlank())AlertDialog(onDismissRequest={message="";reportableFailure=false},title={Text(c.tr("Contact","Контакт"))},text={Text(message)},
        dismissButton=if(reportableFailure) ({
            TextButton(onClick={com.darkline.phone.diagnostics.DiagnosticsActivity.openContactSaveError(activity)},
                modifier=Modifier.testTag("contact_send_report")){Text(c.tr("Send report","Отправить отчёт"))}
        }) else null,
        confirmButton={TextButton({message="";reportableFailure=false;if(savedWithWarning)onSaved()}){Text(c.tr("OK","ОК"))}})
}
