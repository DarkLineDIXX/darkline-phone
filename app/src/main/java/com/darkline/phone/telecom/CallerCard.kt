package com.darkline.phone.telecom

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.darkline.phone.screening.CallerLabels
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class Party(val name:String?,val photo:ImageBitmap?,val label:String?, val provider:String?, val source:String?)
@Composable internal fun CallerCard(number:String?, telecomName:String?) {
    val c=LocalContext.current
    if(number.isNullOrBlank()) return
    val party by key(number) { produceState<Party?>(null,number) {
        value=withContext(Dispatchers.IO) {
            val label=runCatching { CallerText.clean(CallerLabels.lookup(c,number),80) }.getOrNull()
            val provider=if(label==null && telecomName==null) runCatching { CallerLabels.lookupProvider(c,number) }.getOrNull() else null
            val providerName=CallerText.clean(provider?.name,80)
            val source=provider?.let { CallerText.clean(it.source,50).orEmpty()+" · "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date.from(it.lookedUpAt)) }
            if(c.checkSelfPermission(Manifest.permission.READ_CONTACTS)!=PackageManager.PERMISSION_GRANTED)
                return@withContext Party(null,null,label,providerName,source)
            val lookup=Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI,Uri.encode(number))
            runCatching { c.contentResolver.query(lookup,arrayOf(PhoneLookup.DISPLAY_NAME,PhoneLookup.PHOTO_THUMBNAIL_URI),null,null,null)?.use { cursor ->
                if(!cursor.moveToFirst()) return@use null
                val name=CallerText.clean(cursor.getString(0),120)
                val uri=cursor.getString(1)?.let(Uri::parse)?.takeIf { it.scheme=="content" && it.authority=="com.android.contacts" }
                val photo=uri?.let { runCatching { c.contentResolver.loadThumbnail(it,Size(180,180),null).asImageBitmap() }.getOrNull() }
                Party(name,photo,label,providerName,source)
            } }.getOrNull() ?: Party(null,null,label,providerName,source)
        }
    } }
    party?.photo?.let { Image(it,null,Modifier.size(66.dp).clip(CircleShape),contentScale=ContentScale.Crop) }
    if(telecomName!=null) Text(number) else party?.name?.let { Text(it,style=MaterialTheme.typography.titleLarge) }
    if(telecomName==null && party?.name==null && party?.label==null && !party?.provider.isNullOrBlank()) {
        Text(party?.provider.orEmpty(),style=MaterialTheme.typography.titleLarge)
        Text(party?.source.orEmpty()+" · "+c.tr("Unverified","Не подтверждено"),style=MaterialTheme.typography.labelMedium)
    }
    party?.label?.let { Text(c.tr("My label: ","Моя метка: ")+it,style=MaterialTheme.typography.labelLarge) }
}
