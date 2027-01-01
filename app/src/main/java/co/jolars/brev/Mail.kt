package co.jolars.brev

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

enum class Provider(val label: String, val hint: String, val initials: String) {
    Ku("University of Copenhagen", "KU username and password", "KU"),
    Fastmail("Fastmail", "Mail app password", "F"),
    Posteo("Posteo", "Mailbox password", "P"),
    Gmail("Gmail", "Google app password", "G"),
    Outlook("Outlook.com", "Sign in with Microsoft", "O"),
}

@ConsistentCopyVisibility
data class Folder private constructor(val name: String) {
    override fun toString() = name

    val custom
        get() = name.startsWith("imap:")

    val label by lazy {
        if (!custom) name
        else
            Regex("&([A-Za-z0-9+,]*)-").replace(name.removePrefix("imap:")) { match ->
                val encoded = match.groupValues[1]
                if (encoded.isEmpty()) "&"
                else
                    runCatching {
                            val bytes = Base64.getDecoder().decode(encoded.replace(',', '/'))
                            require(bytes.size % 2 == 0)
                            String(bytes, Charsets.UTF_16BE)
                        }
                        .getOrDefault(match.value)
            }
    }

    companion object {
        val Inbox = Folder("Inbox")
        val Archive = Folder("Archive")
        val Sent = Folder("Sent")
        val Spam = Folder("Spam")
        val Trash = Folder("Trash")
        val Drafts = Folder("Drafts")
        val special = listOf(Archive, Sent, Drafts, Spam, Trash)
        // Drafts have their own sync journal and editor, outside mail retention.
        val entries = listOf(Inbox) + special - Drafts

        fun valueOf(name: String): Folder =
            (entries + Drafts).firstOrNull { it.name == name }
                ?: Folder(name).also {
                    require(it.custom && name.length > 5 && name.none(Char::isISOControl))
                }
    }
}

enum class SwipeAction {
    Archive,
    Delete,
    None;

    fun availableIn(folder: Folder) =
        when (this) {
            Archive -> folder == Folder.Inbox || folder == Folder.Trash
            Delete -> folder != Folder.Trash
            None -> false
        }
}

data class SwipeSettings(
    val left: SwipeAction = SwipeAction.Delete,
    val right: SwipeAction = SwipeAction.Archive,
) {
    fun action(folder: Folder, offset: Float): SwipeAction? =
        when {
            offset < 0 -> left
            offset > 0 -> right
            else -> null
        }?.takeIf { it.availableIn(folder) }
}

internal fun folderMappings(json: JSONObject?): Map<Folder, Folder> =
    Folder.special
        .mapNotNull { role ->
            if (json == null || json.isNull(role.name)) return@mapNotNull null
            val name = json.getString(role.name)
            require(!name.equals("INBOX", ignoreCase = true))
            role to Folder.valueOf("imap:$name")
        }
        .toMap()

internal class FolderCatalog(data: JSONObject) {
    val automatic = folderMappings(data.getJSONObject("automatic"))
    val available =
        data.getJSONArray("available").let { names ->
            List(names.length()) { Folder.valueOf("imap:" + names.getString(it)) }
                .distinct()
                .sortedBy { it.label.lowercase() }
        }

    fun conflict(overrides: Map<Folder, Folder>): Boolean {
        val assigned = (automatic + overrides).values
        return assigned.distinct().size != assigned.size
    }

    fun custom(overrides: Map<Folder, Folder>) = available - (automatic + overrides).values.toSet()
}

class Account(
    val provider: Provider,
    val address: String,
    val login: String,
    val secret: String,
    val folders: Map<Folder, Folder> = emptyMap(),
) {
    init {
        require(
            folders.all { (role, folder) ->
                role in Folder.special && folder.custom && !folder.name.equals("imap:INBOX", true)
            }
        )
    }

    fun updated(secret: String = this.secret, folders: Map<Folder, Folder> = this.folders) =
        Account(provider, address, login, secret, folders)

    val key = address.lowercase()

    fun json(credential: String = secret): JSONObject =
        JSONObject()
            .put("provider", provider.name.lowercase())
            .put("address", address)
            .put("login", login)
            .put("secret", credential)
            .put(
                "folders",
                JSONObject().apply {
                    folders.forEach { (role, folder) ->
                        put(role.name, folder.name.removePrefix("imap:"))
                    }
                },
            )

    companion object {
        fun parse(json: JSONObject) =
            Account(
                Provider.entries.first {
                    it.name.equals(json.getString("provider"), ignoreCase = true)
                },
                json.getString("address"),
                json.getString("login"),
                json.getString("secret"),
                folderMappings(json.optJSONObject("folders")),
            )
    }
}

data class MessageRecipients(
    val replyTo: List<String>,
    val to: List<String>,
    val cc: List<String>,
) {
    companion object {
        fun parse(row: JSONObject): MessageRecipients? {
            if (!row.has("to")) return null
            fun addresses(key: String): List<String> {
                val values = row.optJSONArray(key) ?: return emptyList()
                return List(values.length()) { values.getString(it) }
            }
            return MessageRecipients(addresses("replyTo"), addresses("to"), addresses("cc"))
        }
    }
}

data class Letter(
    val owner: String,
    val folder: Folder,
    val uid: Long,
    val validity: Long,
    val name: String,
    val address: String,
    val reply: String,
    val parent: String,
    val subject: String,
    val time: Long,
    val seen: Boolean,
    val size: Long,
    val files: List<Attachment> = emptyList(),
    val recipients: MessageRecipients? = null,
    val references: List<String> = emptyList(),
) {
    val key
        get() = "$owner/$folder/$validity/$uid"

    val sender
        get() = name.ifBlank { address.ifBlank { "Unknown sender" } }

    val initial: String
        get() {
            val label = sender.trim()
            return String(Character.toChars(Character.toUpperCase(label.codePointAt(0))))
        }

    val title
        get() = subject.ifBlank { "(No subject)" }

    fun request(operation: String) =
        JSONObject()
            .put("op", operation)
            .put(
                "id",
                JSONObject().put("folder", folder.name).put("uid", uid).put("validity", validity),
            )

    fun matches(query: String, fuzzy: Boolean = false) =
        name.matchesText(query, fuzzy) ||
            address.matchesText(query, fuzzy) ||
            subject.matchesText(query, fuzzy) ||
            owner.matchesText(query, fuzzy)
}

// Keep substring matches, but only allow a typo at word boundaries.
private fun String.matchesText(query: String, fuzzy: Boolean): Boolean {
    if (contains(query, ignoreCase = true)) return true
    if (!fuzzy || query.length < 4 || query.length > length + 1) return false
    for (start in 0..length - query.length + 1) {
        if (start > 0 && this[start - 1].isLetterOrDigit()) continue
        var i = 0
        while (i < query.length && start + i < length && this[start + i].equals(query[i], true)) i++
        fun remainder(skipText: Int, skipQuery: Int): Boolean {
            val end = start + query.length + skipText - skipQuery
            if (end > length || (end < length && this[end].isLetterOrDigit())) return false
            return regionMatches(
                start + i + skipText,
                query,
                i + skipQuery,
                query.length - i - skipQuery,
                true,
            )
        }
        // One missing, extra, substituted, or transposed character.
        if (remainder(0, 1) || remainder(1, 0) || remainder(1, 1)) return true
        if (
            i + 1 < query.length &&
                start + i + 1 < length &&
                this[start + i].equals(query[i + 1], true) &&
                this[start + i + 1].equals(query[i], true) &&
                remainder(2, 2)
        )
            return true
    }
    return false
}

private val searchOperator =
    Regex(
        """(?<!\S)(?:(from|subject):("[^"]+"|[^\s"]+)|is:unread)(?=\s|$)""",
        RegexOption.IGNORE_CASE,
    )

internal fun searchPredicate(query: String, fuzzy: Boolean = false): (Letter) -> Boolean {
    val conditions = mutableListOf<(Letter) -> Boolean>()
    fun literal(text: String) {
        val phrase = text.trim()
        if (phrase.isNotEmpty()) conditions.add { it.matches(phrase, fuzzy) }
    }
    var start = 0
    for (match in searchOperator.findAll(query)) {
        literal(query.substring(start, match.range.first))
        val value = match.groupValues[2].removeSurrounding("\"")
        val allowTypo = fuzzy && !match.groupValues[2].startsWith('"')
        when (match.groupValues[1].lowercase()) {
            "from" ->
                conditions.add {
                    it.name.matchesText(value, allowTypo) ||
                        it.address.matchesText(value, allowTypo)
                }
            "subject" -> conditions.add { it.subject.matchesText(value, allowTypo) }
            else -> conditions.add { !it.seen }
        }
        start = match.range.last + 1
    }
    literal(query.substring(start))
    return { letter -> conditions.all { it(letter) } }
}

internal data class MailSearch(
    val term: String,
    val owner: String?,
    val filter: Folder?,
    val fuzzy: Boolean = false,
) {
    val folders = filter?.let { listOf(it) } ?: listOf(Folder.Inbox, Folder.Archive)

    fun matches(memory: List<Letter>, disk: List<Letter>): List<Letter> {
        val accepts = searchPredicate(term, fuzzy)
        val matches =
            (memory + disk)
                .distinctBy { it.key }
                .filter {
                    it.folder in folders && (owner == null || it.owner == owner) && accepts(it)
                }
        // All Mail can include a second copy of the same inbox message.
        val inboxIds =
            matches
                .filter { it.folder == Folder.Inbox && it.parent.isNotBlank() }
                .mapTo(hashSetOf()) { it.owner to it.parent }
        return matches
            .filterNot { it.folder == Folder.Archive && (it.owner to it.parent) in inboxIds }
            .sortedWith(newestFirst)
    }
}

data class Draft(
    val from: String,
    val to: String = "",
    val subject: String = "",
    val body: String = "",
    val parent: String = "",
    val files: List<SelectedFile> = emptyList(),
    val cc: String? = null,
    val forwardSource: Letter? = null,
    val forwarded: List<Attachment> = emptyList(),
    val references: List<String> = emptyList(),
    val quote: String? = null,
) {
    fun request(uploads: JSONArray = JSONArray()) =
        JSONObject()
            .put("op", "send")
            .put("files", uploads)
            .put("to", to.trim())
            .put("cc", cc?.trim().orEmpty())
            .put("subject", subject)
            .put("body", quote?.let { body.trimEnd() + "\n\n" + it } ?: body)
            .put("parent", parent)
            .put("references", JSONArray(references))

    internal fun withReplyQuote(letter: Letter, message: MessageBody, date: String): Draft {
        if (message.text.isBlank()) return this
        val sender =
            when {
                letter.folder == Folder.Sent -> letter.owner
                letter.name.isBlank() -> letter.address.ifBlank { letter.sender }
                letter.address.isBlank() -> letter.name
                else -> "${letter.name} <${letter.address}>"
            }
        val attribution = if (date.isBlank()) "$sender wrote:" else "On $date, $sender wrote:"
        val quoted =
            message.text.trimEnd().lineSequence().joinToString("\n") { line ->
                when {
                    line.isBlank() -> ">"
                    line.startsWith(">") -> ">$line"
                    else -> "> $line"
                }
            }
        return copy(quote = "$attribution\n$quoted")
    }

    companion object {
        fun replyTo(letter: Letter): Draft {
            val subject =
                if (letter.subject.startsWith("Re:", true)) letter.subject
                else "Re: ${letter.subject}"
            val target =
                if (letter.folder == Folder.Sent) letter.address
                else
                    letter.recipients?.replyTo?.joinToString(", ").orEmpty().ifBlank {
                        letter.reply
                    }
            return Draft(
                letter.owner,
                target,
                subject,
                parent = letter.parent,
                references = letter.references,
            )
        }

        fun replyAll(letter: Letter, accounts: List<String>): Draft {
            val headers = requireNotNull(letter.recipients)
            val used = (accounts + letter.owner).map { it.lowercase() }.toMutableSet()
            fun unique(address: String) = address.isNotBlank() && used.add(address.lowercase())
            val reply =
                if (letter.folder == Folder.Sent) emptyList()
                else headers.replyTo.ifEmpty { listOf(letter.reply) }
            val to = (reply + headers.to).filter(::unique).toMutableList()
            val cc = headers.cc.filter(::unique).toMutableList()
            if (to.isEmpty() && cc.isNotEmpty()) to.add(cc.removeAt(0))
            return replyTo(letter).copy(to = to.joinToString(", "), cc = cc.joinToString(", "))
        }

        fun forward(letter: Letter, message: MessageBody, date: String): Draft {
            val subject =
                if (letter.subject.startsWith("Fwd:", true)) letter.subject
                else "Fwd: " + letter.subject
            val body = buildString {
                appendLine()
                appendLine()
                appendLine("---------- Forwarded message ----------")
                appendLine(
                    "From: " +
                        when {
                            letter.folder == Folder.Sent -> letter.owner
                            letter.name.isBlank() -> letter.address
                            else -> letter.name + " <" + letter.address + ">"
                        }
                )
                if (date.isNotBlank()) appendLine("Date: " + date)
                appendLine("Subject: " + letter.subject)
                letter.recipients?.let {
                    if (it.to.isNotEmpty()) appendLine("To: " + it.to.joinToString(", "))
                    if (it.cc.isNotEmpty()) appendLine("Cc: " + it.cc.joinToString(", "))
                }
                appendLine()
                append(message.text)
            }
            return Draft(
                letter.owner,
                subject = subject,
                body = body,
                forwardSource = letter,
                forwarded = message.files.filterNot { it.embedded },
            )
        }
    }
}

class Page(val letters: List<Letter>, val before: Int) {
    // Keep already loaded history only when the new page overlaps the same UID sequence.
    fun withHistory(previous: List<Letter>, cursor: Int): Page {
        if (before == 0 || letters.isEmpty()) return this
        val oldest = letters.minBy { it.uid }
        if (previous.none { it.key == oldest.key }) return this
        val history = previous.filter {
            it.owner == oldest.owner &&
                it.folder == oldest.folder &&
                it.validity == oldest.validity &&
                it.uid < oldest.uid
        }
        return if (history.isEmpty()) this else Page(letters + history, cursor)
    }

    companion object {
        fun parse(owner: String, folder: Folder, data: JSONObject): Page {
            val rows = data.getJSONArray("messages")
            return Page(
                List(rows.length()) { i ->
                    val row = rows.getJSONObject(i)
                    Letter(
                        owner,
                        folder,
                        row.getLong("uid"),
                        row.getLong("validity"),
                        row.optString("name"),
                        row.optString("address"),
                        row.optString("reply"),
                        row.optString("parent"),
                        row.optString("subject"),
                        row.optLong("date") * 1000,
                        row.getBoolean("seen"),
                        row.optLong("size"),
                        row.optJSONArray("files")
                            ?.objects()
                            ?.map { Attachment.parse(it) }
                            .orEmpty(),
                        MessageRecipients.parse(row),
                        row.threadReferences(),
                    )
                },
                data.getInt("before"),
            )
        }
    }
}

fun JSONArray.objects() = List(length()) { getJSONObject(it) }

class MailFailure(message: String, val retryable: Boolean = false) : Exception(message)

object MailEngine {
    init {
        System.loadLibrary("epost")
    }

    private external fun call(input: String): String

    fun execute(account: Account, credential: String, request: JSONObject): JSONObject {
        val payload = request.put("account", account.json(credential))
        val response = JSONObject(call(payload.toString()))
        if (response.has("error"))
            throw MailFailure(response.getString("error"), response.optBoolean("retryable"))
        return response
    }
}
