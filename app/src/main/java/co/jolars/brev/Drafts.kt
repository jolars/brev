package co.jolars.brev

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

// IMAP UIDs are scoped to one account, wire mailbox name and UIDVALIDITY.
internal data class RemoteDraft(
    val owner: String,
    val mailbox: String,
    val validity: Long,
    val uid: Long,
) {
    init {
        require(
            owner.isNotBlank() &&
                mailbox.isNotBlank() &&
                validity in 1..4294967295L &&
                uid in 1..4294967295L
        )
    }

    fun request(op: String) =
        JSONObject()
            .put("op", op)
            .put("owner", owner)
            .put("mailbox", mailbox)
            .put("validity", validity)
            .put("uid", uid)

    companion object {
        fun parse(row: JSONObject, owner: String = row.getString("owner")) =
            RemoteDraft(
                owner,
                row.getString("mailbox"),
                row.getLong("validity"),
                row.getLong("uid"),
            )
    }
}

internal fun draftId() = UUID.randomUUID().toString()

internal data class DraftUpload(
    val owner: String,
    val revision: String,
    val digest: String? = null,
) {
    fun json() = JSONObject().put("owner", owner).put("revision", revision).put("digest", digest)

    companion object {
        fun parse(row: JSONObject) =
            DraftUpload(
                row.getString("owner"),
                row.getString("revision"),
                row.optString("digest").ifEmpty { null },
            )
    }
}

internal data class SavedDraft(
    val id: String,
    val message: Draft,
    val edited: Long = System.currentTimeMillis(),
    val remote: RemoteDraft? = null,
    val revision: String = draftId(),
    val dirty: Boolean = true,
    val uploading: DraftUpload? = null,
    val obsolete: List<RemoteDraft> = emptyList(),
    val deleted: Boolean = false,
    val conflict: Boolean = false,
    // Interrupted appends under previous senders must still be reconciled, but
    // an unavailable account cannot hold up an upload under the new sender.
    val unresolved: List<DraftUpload> = emptyList(),
) {
    val pending
        get() = dirty || uploading != null || obsolete.isNotEmpty() || unresolved.isNotEmpty()

    fun forAccounts(owners: Set<String>): SavedDraft? {
        if (message.from !in owners) return null
        return copy(
                message = message.detachSource(),
                remote = remote?.takeIf { it.owner in owners },
                uploading = uploading?.takeIf { it.owner in owners },
                unresolved = unresolved.filter { it.owner in owners },
                obsolete = obsolete.filter { it.owner in owners },
            )
            .takeUnless { it.deleted && !it.pending }
    }

    fun change(value: Draft) =
        copy(
            message = value,
            edited = System.currentTimeMillis(),
            revision = draftId(),
            dirty = true,
        )

    // Preserve a newer local edit (or a deletion) made while the server was responding.
    fun confirmed(attempt: DraftUpload, result: RemoteDraft?): SavedDraft {
        require(attempt == uploading)
        if (result == null) return copy(uploading = null)
        val old = if (deleted) result else remote?.takeUnless { it == result }
        return copy(
            uploading = null,
            dirty = !deleted && revision != attempt.revision,
            remote = if (deleted) null else result,
            obsolete = obsolete + listOfNotNull(old),
        )
    }

    fun defer(attempt: DraftUpload): SavedDraft {
        require(attempt == uploading && (deleted || (dirty && attempt.owner != message.from)))
        return copy(uploading = null, unresolved = unresolved + attempt)
    }

    fun recovered(attempt: DraftUpload, result: RemoteDraft?): SavedDraft {
        if (attempt !in unresolved) return this
        return copy(
            unresolved = unresolved - attempt,
            obsolete = obsolete + listOfNotNull(result?.takeUnless { it == remote }),
        )
    }

    // A replacement may carry our Message-ID. Never put its UID in the
    // deletion queue. Wait for another edit before uploading the same text.
    fun conflicted(attempt: DraftUpload): SavedDraft =
        when (attempt) {
            uploading ->
                copy(
                    uploading = null,
                    conflict = true,
                    dirty = !deleted && revision != attempt.revision,
                )
            in unresolved -> copy(unresolved = unresolved - attempt, conflict = true)
            else -> this
        }

    fun retire() =
        copy(
            message = Draft(message.from),
            deleted = true,
            dirty = false,
            remote = null,
            obsolete = obsolete + listOfNotNull(remote),
        )

    fun json() =
        JSONObject()
            .put("id", id)
            .put("edited", edited)
            .put("message", message.json())
            .put("remote", remote?.request("draft"))
            .put("revision", revision)
            .put("dirty", dirty)
            .put("uploading", uploading?.json())
            .put("obsolete", JSONArray(obsolete.map { it.request("removeDraft") }))
            .put("deleted", deleted)
            .put("conflict", conflict)
            .put("unresolved", JSONArray(unresolved.map { it.json() }))

    companion object {
        fun parse(row: JSONObject) =
            SavedDraft(
                row.getString("id"),
                parseDraft(row.getJSONObject("message")),
                row.getLong("edited"),
                row.optJSONObject("remote")?.let { RemoteDraft.parse(it) },
                row.getString("revision"),
                row.getBoolean("dirty"),
                row.optJSONObject("uploading")?.let {
                    DraftUpload.parse(it)
                },
                row.getJSONArray("obsolete").objects().map { RemoteDraft.parse(it) },
                row.getBoolean("deleted"),
                row.getBoolean("conflict"),
                row.optJSONArray("unresolved")?.objects().orEmpty().map {
                    DraftUpload.parse(it)
                },
            )
    }
}

private fun Draft.json(): JSONObject =
    JSONObject()
        .put("from", from)
        .put("to", to)
        .put("cc", cc)
        .put("body", body)
        .put("subject", subject)
        .put("parent", parent)
        .put("references", JSONArray(references))
        .put("quote", quote)
        .put(
            "source",
            forwardSource?.let { it.request("open").getJSONObject("id").put("owner", it.owner) },
        )
        .put("forwarded", JSONArray(forwarded.map { it.json().put("blob", it.blob) }))
        .put(
            "files",
            JSONArray(
                files.map { file ->
                    JSONObject()
                        .put("blob", requireNotNull(file.blob))
                        .put("name", file.name)
                        .put("mime", file.mime)
                        .put("size", file.size)
                }
            ),
        )

private fun parseDraft(row: JSONObject): Draft {
    val refs = row.getJSONArray("references")
    return Draft(
        from = row.getString("from"),
        to = row.getString("to"),
        cc = if (row.has("cc")) row.getString("cc") else null,
        subject = row.getString("subject"),
        body = row.getString("body"),
        parent = row.getString("parent"),
        quote = if (row.has("quote")) row.getString("quote") else null,
        references = List(refs.length()) { refs.getString(it) },
        forwardSource =
            row.optJSONObject("source")?.let {
                Letter(
                    it.getString("owner"),
                    Folder.valueOf(it.getString("folder")),
                    it.getLong("uid"),
                    it.getLong("validity"),
                    "",
                    "",
                    "",
                    "",
                    "",
                    0,
                    true,
                    0,
                )
            },
        forwarded =
            row.getJSONArray("forwarded").objects().map {
                Attachment.parse(it).copy(blob = if (it.has("blob")) it.getString("blob") else null)
            },
        files =
            row.getJSONArray("files").objects().map {
                SelectedFile(
                    null,
                    it.getString("name"),
                    it.getString("mime"),
                    it.getLong("size"),
                    it.getString("blob"),
                )
            },
    )
}

internal data class DraftHeader(
    val remote: RemoteDraft,
    val to: String,
    val subject: String,
    val time: Long,
)

internal fun Collection<SavedDraft>.pendingMessageIds(owner: String) =
    flatMap { it.unresolved + listOfNotNull(it.uploading) }
        .filter { it.owner == owner }
        .map { it.revision + "@draft.brev" }
        .toSet()

// A single candidate may be our unacknowledged APPEND. When multiple
// messages share its ID, users must be able to inspect each copy.
internal fun List<JSONObject>.visibleDrafts(
    local: Collection<SavedDraft>,
    owner: String,
): List<JSONObject> {
    val attempts = local.pendingMessageIds(owner)
    if (attempts.isEmpty()) return this
    val counts = groupingBy { it.optString("parent") }.eachCount()
    return filterNot {
        val id = it.optString("parent")
        id in attempts && counts[id] == 1
    }
}

internal fun JSONObject.draftAddresses(field: String): String {
    val values = optJSONArray(field) ?: return ""
    return List(values.length()) { values.getString(it) }.joinToString(", ")
}

internal fun Draft.blobs() = files.mapNotNull { it.blob } + forwarded.mapNotNull { it.blob }

// A forwarded part only depends on the source account until its encrypted copy exists.
internal fun Draft.detachSource(): Draft =
    if (forwardSource != null && forwarded.all { it.blob != null }) copy(forwardSource = null)
    else this

internal fun Draft.restoreCopies(cached: Draft?): Draft {
    if (
        cached == null ||
            forwarded.isEmpty() ||
            (cached.forwardSource != null && cached.forwardSource.key != forwardSource?.key)
    )
        return detachSource()
    return copy(
            forwarded =
                forwarded.map { part ->
                    cached.forwarded.find { it.section == part.section && it.blob != null } ?: part
                }
        )
        .detachSource()
}

internal fun Draft.empty() =
    to.isBlank() &&
        cc.isNullOrBlank() &&
        body.isBlank() &&
        subject.isBlank() &&
        files.isEmpty() &&
        forwarded.isEmpty() &&
        quote == null
