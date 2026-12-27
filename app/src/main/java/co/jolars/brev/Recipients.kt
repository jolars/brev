package co.jolars.brev

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal data class Recipient(val name: String, val address: String)

internal fun suggestions(
    query: String,
    owner: String,
    contacts: List<Recipient>,
    recent: List<Recipient>,
): List<Recipient> {
    val term = query.trim()
    return (contacts + recent)
        .asSequence()
        .map { it.copy(address = it.address.trim()) }
        .filter { validRecipientAddress(it.address) }
        .filterNot { it.address.equals(owner, true) || it.address.equals(term, true) }
        .filter { it.name.contains(term, true) || it.address.contains(term, true) }
        .distinctBy { it.address.lowercase() }
        .sortedBy { !it.name.startsWith(term, true) && !it.address.startsWith(term, true) }
        .take(5)
        .toList()
}

internal fun validRecipientAddress(address: String) =
    address.count { it == '@' } == 1 &&
        !address.startsWith('@') &&
        !address.endsWith('@') &&
        address.none { it.isWhitespace() || it.isISOControl() || it in ",;<>" }

private fun Context.canReadContacts() =
    checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

private suspend fun Context.lookup(term: String): List<Recipient> =
    withContext(Dispatchers.IO) {
        val uri =
            Email.CONTENT_FILTER_URI.buildUpon()
                .appendPath(term)
                .appendQueryParameter(
                    ContactsContract.DIRECTORY_PARAM_KEY,
                    ContactsContract.Directory.DEFAULT.toString(),
                )
                .build()
        val result = mutableListOf<Recipient>()
        try {
            contentResolver
                .query(
                    uri,
                    arrayOf(Email.DISPLAY_NAME, Email.ADDRESS),
                    null,
                    null,
                    Email.DISPLAY_NAME,
                )
                ?.use { cursor ->
                    while (result.size < 50 && cursor.moveToNext()) {
                        result.add(
                            Recipient(cursor.getString(0).orEmpty(), cursor.getString(1).orEmpty())
                        )
                    }
                }
        } catch (_: RuntimeException) {
            // The provider may be unavailable or permission may have been revoked.
            return@withContext emptyList()
        }
        result
    }

private suspend fun Context.pickedAddress(uri: Uri): String? =
    withContext(Dispatchers.IO) {
        if (uri.scheme != "content" || uri.authority != ContactsContract.AUTHORITY)
            return@withContext null
        try {
            contentResolver.query(uri, arrayOf(Email.ADDRESS), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.trim()?.takeIf(::validRecipientAddress)
                else null
            }
        } catch (_: RuntimeException) {
            null
        }
    }

@Composable
internal fun RecipientField(
    model: MailModel,
    owner: String,
    inputAddress: String,
    label: String = "To",
    change: (String) -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(context.canReadContacts()) }
    var declined by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            declined = !it
        }
    fun select(address: String) {
        val previous = inputAddress.substringBeforeLast(',', "").trim()
        change(if (previous.isBlank()) address else "$previous, $address")
        focus.clearFocus()
    }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            if (result.resultCode == Activity.RESULT_OK) {
                scope.launch {
                    val address = result.data?.data?.let { context.pickedAddress(it) }
                    if (address != null) select(address)
                    else model.showNotice("Could not read the selected email address.")
                }
            }
        }
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            inputAddress,
            change,
            Modifier.weight(1f)
                .onFocusChanged {
                    focused = it.isFocused
                    if (focused) allowed = context.canReadContacts()
                }
                .padding(vertical = 16.dp),
            maxLines = 4,
            enabled = !model.busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            textStyle =
                MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            decorationBox = { input ->
                Row {
                    Text(
                        label,
                        Modifier.width(64.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Box(Modifier.weight(1f)) { input() }
                }
            },
        )
        IconButton(
            enabled = !model.busy,
            onClick = {
                try {
                    picker.launch(Intent(Intent.ACTION_PICK).setType(Email.CONTENT_TYPE))
                } catch (_: ActivityNotFoundException) {
                    model.showNotice("No contacts app can pick an email address.")
                }
            },
        ) {
            Icon(
                painterResource(R.drawable.contacts),
                if (label == "To") "Choose email address" else "Choose Cc address",
            )
        }
    }
    if (focused && !model.busy) {
        val recent by
            key(owner) {
                produceState<List<Recipient>>(emptyList()) { value = model.recentRecipients(owner) }
            }
        val term = inputAddress.substringAfterLast(',').trim()
        val contacts by
            key(term, allowed) {
                produceState<List<Recipient>>(emptyList()) {
                    if (allowed && term.isNotEmpty()) {
                        delay(180)
                        value = context.lookup(term)
                    }
                }
            }
        if (!allowed && !declined) {
            TextButton({ permission.launch(Manifest.permission.READ_CONTACTS) }) {
                Text("Enable contact suggestions")
            }
        }
        suggestions(term, owner, contacts, recent).forEach { recipient ->
            Column(
                Modifier.fillMaxWidth()
                    .clickable { select(recipient.address) }
                    .padding(start = 12.dp, top = 9.dp, bottom = 9.dp)
            ) {
                if (recipient.name.isNotBlank() && recipient.name != recipient.address)
                    Text(recipient.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    recipient.address,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
