package co.jolars.brev

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal const val UPLOAD_LIMIT = 20L * 1024 * 1024
internal const val DOWNLOAD_LIMIT = 32L * 1024 * 1024
internal const val INLINE_LIMIT = 8L * 1024 * 1024

internal fun safeName(value: String) =
    value
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
        .trim()
        .trim('.')
        .takeLast(60)
        .ifBlank { "attachment" }

private val mediaType = Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+")

internal fun safeMime(value: String?) =
    value?.takeIf { mediaType.matches(it) }?.lowercase() ?: "application/octet-stream"

data class Attachment(
    val section: String,
    val name: String,
    val mime: String,
    val size: Long,
    val cid: String,
) {
    val embedded
        get() =
            cid.isNotBlank() && mime in setOf("image/png", "image/jpeg", "image/gif", "image/webp")

    fun json() =
        JSONObject()
            .put("section", section)
            .put("name", name)
            .put("mime", mime)
            .put("size", size)
            .put("cid", cid)

    companion object {
        fun parse(json: JSONObject) =
            Attachment(
                json.getString("section"),
                safeName(json.getString("name")),
                safeMime(json.getString("mime")),
                json.getLong("size"),
                json.optString("cid"),
            )
    }
}

data class SelectedFile(val uri: Uri, val name: String, val mime: String, val size: Long?)

internal fun Intent.sharedFiles(): List<Uri> {
    val files =
        when (action) {
            Intent.ACTION_SEND ->
                listOfNotNull(
                    IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
                )
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
                    .orEmpty()
            else -> return emptyList()
        }
    return files
        .ifEmpty {
            clipData
                ?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }
                .orEmpty()
        }
        .distinct()
}

internal fun Context.selectedFile(uri: Uri): SelectedFile {
    if (uri.scheme != "content" || uri.authority == "$packageName.attachments")
        throw MailFailure("Choose a file from a document provider.")
    var name = "attachment"
    var size: Long? = null
    contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        ?.use {
            if (it.moveToFirst()) {
                val title = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val bytes = it.getColumnIndex(OpenableColumns.SIZE)
                if (title >= 0) name = safeName(it.getString(title).orEmpty())
                if (bytes >= 0 && !it.isNull(bytes))
                    size = it.getLong(bytes).takeIf { length -> length >= 0 }
            }
        }
    return SelectedFile(uri, name, safeMime(contentResolver.getType(uri)), size)
}

internal fun copyLimited(input: InputStream, output: OutputStream, remaining: Long): Long {
    val buffer = ByteArray(65536)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return total
        total += n
        if (total > remaining) throw MailFailure("Attachments exceed 20 MiB.")
        output.write(buffer, 0, n)
    }
}

internal suspend fun <T> Context.withUploads(
    files: List<SelectedFile>,
    send: suspend (JSONArray) -> T,
): T {
    if (files.isEmpty()) return send(JSONArray())
    val directory = File(cacheDir, "uploads/${UUID.randomUUID()}")
    try {
        val staged =
            withContext(Dispatchers.IO) {
                check(directory.mkdirs())
                var remaining = UPLOAD_LIMIT
                val result = JSONArray()
                files.forEachIndexed { index, file ->
                    val path = File(directory, index.toString())
                    val input =
                        contentResolver.openInputStream(file.uri)
                            ?: throw MailFailure("Cannot open the selected file.")
                    remaining -= input.use { source ->
                        path.outputStream().use { copyLimited(source, it, remaining) }
                    }
                    result.put(
                        JSONObject()
                            .put("path", path.absolutePath)
                            .put("name", file.name)
                            .put("mime", file.mime)
                    )
                }
                result
            }
        return send(staged)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
    }
}

internal fun Context.exportFile(file: File, attachment: Attachment, share: Boolean) {
    val uri = FileProvider.getUriForFile(this, "$packageName.attachments", file)
    val intent =
        if (share)
            Intent(Intent.ACTION_SEND).setType(attachment.mime).putExtra(Intent.EXTRA_STREAM, uri)
        else Intent(Intent.ACTION_VIEW).setDataAndType(uri, attachment.mime)
    intent.clipData = ClipData.newRawUri(attachment.name, uri)
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
internal fun AttachButton(model: MailModel) {
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files
            ->
            if (files.isNotEmpty()) model.attach(files)
        }
    IconButton(
        onClick = {
            try {
                picker.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                model.showNotice("No file picker is available.")
            }
        },
        enabled = !model.busy,
    ) {
        Icon(painterResource(R.drawable.paperclip), "Attach files")
    }
}

@Composable
internal fun FileDetails(name: String, mime: String, size: Long?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier) {
        Text(name, style = MaterialTheme.typography.titleSmall)
        Text(
            if (size == null) mime else "$mime · ${Formatter.formatShortFileSize(context,size)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun DraftFiles(model: MailModel, draft: Draft) {
    draft.forwarded.forEach { file ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileDetails(file.name, file.mime, file.size, Modifier.weight(1f))
            Tool(Icons.Default.Close, "Remove " + file.name, !model.busy) {
                model.removeAttachment(draft.copy(forwarded = draft.forwarded - file))
            }
        }
    }
    draft.files.forEach { file ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileDetails(file.name, file.mime, file.size, Modifier.weight(1f))
            Tool(Icons.Default.Close, "Remove ${file.name}", !model.busy) {
                model.removeAttachment(draft.copy(files = draft.files - file))
            }
        }
    }
}

@Composable
internal fun MessageFiles(model: MailModel, letter: Letter, message: MessageBody) {
    var saving by rememberSaveable(letter.key) { mutableStateOf<String?>(null) }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            val file = message.files.find { it.section == saving }
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && file != null && uri != null)
                model.download(letter, file, uri)
            saving = null
        }
    if (message.html != null && message.files.any { it.embedded } && message.inline.isEmpty()) {
        OutlinedButton({ model.showEmbedded(letter, message) }, enabled = !model.busy) {
            Text("Show embedded images")
        }
    }
    for (file in message.files) {
        OutlinedCard(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                FileDetails(file.name, file.mime, file.size)
                if (file.size > DOWNLOAD_LIMIT) Text("Exceeds the 32 MiB transfer limit")
                else
                    Row {
                        TextButton({ model.download(letter, file) }, enabled = !model.busy) {
                            Text("Open")
                        }
                        TextButton(
                            {
                                saving = file.section
                                try {
                                    save.launch(
                                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                                            .addCategory(Intent.CATEGORY_OPENABLE)
                                            .setType(file.mime)
                                            .putExtra(Intent.EXTRA_TITLE, file.name)
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    model.showNotice("No file picker is available.")
                                }
                            },
                            enabled = !model.busy,
                        ) {
                            Text("Save")
                        }
                        TextButton(
                            { model.download(letter, file, share = true) },
                            enabled = !model.busy,
                        ) {
                            Text("Share")
                        }
                    }
            }
        }
    }
}
