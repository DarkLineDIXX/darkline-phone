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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.darkline.phone.screening.CallerLabels
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The headline and number belong to the shared renderer. Only one *additional*,
 * sourced detail may appear here. Do not infer a contact's identity from a label.
 */
@Composable internal fun CallerCard(number:String?, telecomName:String?, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    val c=LocalContext.current
    if(number.isNullOrBlank()) return
    val detail by key(number,telecomName) { produceState<String?>(null,number,telecomName) {
        value=withContext(Dispatchers.IO) {
            val note=runCatching { CallerText.clean(CallerLabels.lookup(c,number),80) }.getOrNull()
            if (!note.isNullOrBlank()) return@withContext c.tr("My label: ","Моя метка: ")+note
            if (!telecomName.isNullOrBlank()) return@withContext null
            val saved=runCatching { CallerLabels.lookupProvider(c,number) }.getOrNull() ?: return@withContext null
            val name=CallerText.clean(saved.name,80) ?: return@withContext null
            val source=CallerText.clean(saved.source,50)
            listOfNotNull(name,source,c.tr("Unverified","Не подтверждено")).joinToString(" · ")
        }
    } }
    detail?.let { Text(it,Modifier.testTag("prism_caller_detail"),style=MaterialTheme.typography.labelMedium.copy(fontSize=14.sp),color=color,
        maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
}

/** Contact-provider-only photo, bounded decoding; it never paints above the console. */
@Composable internal fun CallPortrait(number:String?, modifier: Modifier = Modifier.size(76.dp).clip(CircleShape),
    onReady: (Boolean) -> Unit = {}) {
    val c=LocalContext.current
    val report by rememberUpdatedState(onReady)
    if(number.isNullOrBlank() || c.checkSelfPermission(Manifest.permission.READ_CONTACTS)!=PackageManager.PERMISSION_GRANTED) {
        LaunchedEffect(number) { report(false) }
        return
    }
    val photo by key(number) { produceState<ImageBitmap?>(null, number) {
        value=withContext(Dispatchers.IO) { runCatching {
            val lookup=Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI,Uri.encode(number))
            val uris=c.contentResolver.query(lookup,arrayOf(PhoneLookup.PHOTO_URI, PhoneLookup.PHOTO_THUMBNAIL_URI),null,null,null)?.use { cursor ->
                if(cursor.moveToFirst()) listOfNotNull(cursor.getString(0), cursor.getString(1)).distinct().map(Uri::parse) else emptyList()
            }.orEmpty().filter { it.scheme=="content" && it.authority=="com.android.contacts" }
            uris.firstNotNullOfOrNull { uri -> runCatching { c.contentResolver.loadThumbnail(uri,Size(720,900),null).asImageBitmap() }.getOrNull() }
        }.getOrNull() }
    } }
    LaunchedEffect(number, photo) { report(photo != null) }
    photo?.let { Image(it,null,modifier,contentScale=ContentScale.Crop) }
}
