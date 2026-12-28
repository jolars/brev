package co.jolars.brev

import android.content.Intent
import java.net.URLDecoder

internal val Intent.isMailRequest: Boolean
    get() =
        when (action) {
            Intent.ACTION_SEND,
            Intent.ACTION_SEND_MULTIPLE -> true
            Intent.ACTION_VIEW,
            Intent.ACTION_SENDTO -> data?.scheme.equals("mailto", ignoreCase = true)
            else -> false
        }

internal fun Intent.mailDraft(from: String): Draft {
    require(isMailRequest)
    fun addresses(key: String) =
        getStringArrayExtra(key)?.joinToString(", ") ?: getStringExtra(key).orEmpty()
    val draft =
        Draft(
            from,
            to = addresses(Intent.EXTRA_EMAIL),
            cc = addresses(Intent.EXTRA_CC).ifBlank { null },
            subject = getStringExtra(Intent.EXTRA_SUBJECT).orEmpty(),
            body = getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty(),
        )
    return if (action == Intent.ACTION_VIEW || action == Intent.ACTION_SENDTO)
        draft.withMailto(requireNotNull(dataString))
    else draft
}

// Split the opaque URI before decoding. A literal plus is part of an address,
// not a form-encoded space. Only fields visible in the composer are accepted.
internal fun Draft.withMailto(link: String): Draft {
    require(link.startsWith("mailto:", ignoreCase = true))
    fun decode(value: String) = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    val uri = link.substringAfter(':').substringBefore('#')
    val fields =
        uri.substringAfter('?', "")
            .splitToSequence('&')
            .filter { '=' in it }
            .groupBy(
                { decode(it.substringBefore('=')).lowercase() },
                { decode(it.substringAfter('=')) },
            )
    fun recipients(values: List<String>) =
        values
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .joinToString(", ")
    val targets = listOf(decode(uri.substringBefore('?'))) + fields["to"].orEmpty()
    val draft =
        copy(
            to = recipients(targets).ifBlank { to },
            cc = recipients(fields["cc"].orEmpty()).ifBlank { cc },
            subject = fields["subject"]?.firstOrNull() ?: subject,
            body =
                (fields["body"]?.firstOrNull() ?: body).replace("\r\n", "\n").replace('\r', '\n'),
        )
    require(listOfNotNull(draft.to, draft.cc, draft.subject).none { it.any(Char::isISOControl) })
    return draft
}
