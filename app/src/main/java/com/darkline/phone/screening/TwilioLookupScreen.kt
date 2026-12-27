package com.darkline.phone.screening

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TwilioLookupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Not Saveable: no Bundles, persistence, backup, logs or automatic requests for credentials.
    var sid by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    var confirmNumber by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<TwilioLookup.Result?>(null) }
    var resultSource by remember { mutableStateOf<Pair<String, Instant>?>(null) }
    var cacheMessage by remember { mutableStateOf<Int?>(null) }
    var cacheBusy by remember { mutableStateOf(false) }
    var clearCache by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var documentationError by remember { mutableStateOf(false) }
    val validNumber = remember(number) { TwilioLookup.canonicalUsNumber(number) }
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.screening_twilio_title)) },
            navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.screening_back)) } }) },
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.screening_twilio_coverage), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.screening_twilio_privacy))
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://www.twilio.com/docs/lookup/v2-api/caller-name")))
                        }.onFailure { documentationError = true }
                    }) { Text(stringResource(R.string.screening_twilio_docs)) }
                    if (documentationError) Text(stringResource(R.string.screening_twilio_docs_error), style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !cacheBusy, onClick = { clearCache = true }) {
                        Text(stringResource(R.string.screening_twilio_cache_clear))
                    }
                    cacheMessage?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                }
            }
            OutlinedTextField(sid, { sid = it.trim().take(34) }, enabled = !running,
                label = { Text(stringResource(R.string.screening_twilio_key)) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(secret, { secret = it.take(128) }, enabled = !running,
                label = { Text(stringResource(R.string.screening_twilio_secret)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
                supportingText = { Text(stringResource(R.string.screening_twilio_key_hint)) })
            OutlinedTextField(number, { number = it.take(64); result = null; resultSource = null; cacheMessage = null }, enabled = !running && !cacheBusy,
                label = { Text(stringResource(R.string.screening_twilio_number)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                isError = number.isNotEmpty() && validNumber == null)
            Button(
                enabled = !running && !cacheBusy && validNumber != null && TwilioLookup.credentialsValid(sid, secret),
                onClick = { confirmNumber = validNumber },
            ) { Text(stringResource(if (running) R.string.screening_twilio_pending else R.string.screening_twilio_lookup)) }
            when (val value = result) {
                is TwilioLookup.Result.Found -> {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(value.name, style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(when (value.kind) {
                                TwilioLookup.Kind.BUSINESS -> R.string.screening_twilio_business
                                TwilioLookup.Kind.CONSUMER -> R.string.screening_twilio_consumer
                                TwilioLookup.Kind.UNKNOWN -> R.string.screening_twilio_no_kind
                            }), style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.screening_twilio_unverified), style = MaterialTheme.typography.bodySmall)
                            val cached = resultSource
                            if (cached != null) TextButton(
                                enabled = !cacheBusy && cacheMessage != R.string.screening_twilio_saved,
                                onClick = {
                                    if (cacheBusy) return@TextButton
                                    cacheBusy = true
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) { runCatching {
                                            ScreeningStore.saveProviderLabel(context.applicationContext, cached.first, value.name, cached.second)
                                        }.getOrDefault(false) }
                                        cacheMessage = if (ok) R.string.screening_twilio_saved else R.string.screening_twilio_cache_error
                                        cacheBusy = false
                                    }
                                },
                            ) { Text(stringResource(R.string.screening_twilio_save)) }
                        }
                    }
                }
                TwilioLookup.Result.NoResult -> Text(stringResource(R.string.screening_twilio_empty))
                TwilioLookup.Result.UnsupportedNumber -> Text(stringResource(R.string.screening_twilio_coverage))
                TwilioLookup.Result.CredentialsRejected -> Text(stringResource(R.string.screening_twilio_bad_key))
                TwilioLookup.Result.Throttled -> Text(stringResource(R.string.screening_twilio_throttled))
                TwilioLookup.Result.Unavailable -> Text(stringResource(R.string.screening_twilio_unavailable))
                null -> Unit
            }
        }
    }
    if (clearCache) AlertDialog(
        onDismissRequest = { clearCache = false },
        title = { Text(stringResource(R.string.screening_twilio_cache_clear)) },
        text = { Text(stringResource(R.string.screening_twilio_cache_clear_note)) },
        confirmButton = { TextButton(enabled = !cacheBusy, onClick = {
            if (cacheBusy) return@TextButton
            clearCache = false
            cacheBusy = true
            scope.launch {
                val ok = withContext(Dispatchers.IO) { runCatching {
                    ScreeningStore.clearProviderLabels(context.applicationContext)
                }.getOrDefault(false) }
                cacheMessage = if (ok) R.string.screening_twilio_cache_cleared else R.string.screening_twilio_cache_error
                cacheBusy = false
            }
        }) { Text(stringResource(R.string.screening_clear)) } },
        dismissButton = { TextButton(onClick = { clearCache = false }) { Text(stringResource(R.string.screening_cancel)) } },
    )
    confirmNumber?.let { authorizedNumber ->
        AlertDialog(
            onDismissRequest = { confirmNumber = null },
            title = { Text(stringResource(R.string.screening_twilio_confirm_title)) },
            text = { Text(stringResource(R.string.screening_twilio_confirm, authorizedNumber)) },
            confirmButton = { TextButton(enabled = !running, onClick = {
                if (running || confirmNumber != authorizedNumber) return@TextButton
                val key = sid
                val password = secret
                confirmNumber = null
                running = true
                result = null
                resultSource = null
                cacheMessage = null
                scope.launch {
                    try {
                        val response = withContext(Dispatchers.IO) { TwilioLookup.query(authorizedNumber, key, password) }
                        resultSource = if (response is TwilioLookup.Result.Found) authorizedNumber to Instant.now() else null
                        result = response
                    } finally { running = false }
                }
            }) { Text(stringResource(R.string.screening_twilio_send)) } },
            dismissButton = { TextButton(onClick = { confirmNumber = null }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
}
