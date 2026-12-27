package co.jolars.brev

import org.json.JSONArray
import org.json.JSONObject

enum class Provider(val label: String, val hint: String, val initials: String) {
    Ku("University of Copenhagen", "KU username and password", "KU"),
    Fastmail("Fastmail", "Mail app password", "F"),
    Posteo("Posteo", "Mailbox password", "P"),
    Gmail("Gmail", "Google app password", "G"),
    Outlook("Outlook.com", "Sign in with Microsoft", "O"),
}

enum class Folder {
    Inbox,
    Archive,
    Sent,
    Trash,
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

class Account(val provider: Provider, val address: String, val login: String, val secret: String) {
    val key = address.lowercase()

    fun json(credential: String = secret): JSONObject =
        JSONObject()
            .put("provider", provider.name.lowercase())
            .put("address", address)
            .put("login", login)
            .put("secret", credential)

    companion object {
        fun parse(json: JSONObject) =
            Account(
                Provider.entries.first {
                    it.name.equals(json.getString("provider"), ignoreCase = true)
                },
                json.getString("address"),
                json.getString("login"),
                json.getString("secret"),
            )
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
) {
    val key
        get() = "$owner/$folder/$validity/$uid"

    val sender
        get() = name.ifBlank { address.ifBlank { "Unknown sender" } }

    val title
        get() = subject.ifBlank { "(No subject)" }

    fun request(operation: String) =
        JSONObject()
            .put("op", operation)
            .put(
                "id",
                JSONObject().put("folder", folder.name).put("uid", uid).put("validity", validity),
            )

    fun matches(query: String) =
        listOf(name, address, subject, owner).any { it.contains(query, true) }
}

data class Draft(
    val from: String,
    val to: String = "",
    val subject: String = "",
    val body: String = "",
    val parent: String = "",
    val files: List<SelectedFile> = emptyList(),
) {
    fun request(uploads: JSONArray = JSONArray()) =
        JSONObject()
            .put("op", "send")
            .put("files", uploads)
            .put("to", to.trim())
            .put("subject", subject)
            .put("body", body)
            .put("parent", parent)

    companion object {
        fun replyTo(letter: Letter): Draft {
            val subject =
                if (letter.subject.startsWith("Re:", true)) letter.subject
                else "Re: ${letter.subject}"
            return Draft(letter.owner, letter.reply, subject, parent = letter.parent)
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
