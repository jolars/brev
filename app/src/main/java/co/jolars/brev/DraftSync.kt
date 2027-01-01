package co.jolars.brev

import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

// All mutations start on Main. Network work may take seconds, so it never holds
// the local writer lock. Only a confirmed upload can retire an older UID.
internal class DraftSync(
    private val client: MailClient,
    private val store: AccountStore,
    private val schedule: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val writer = Mutex()
    private val network = Mutex()
    val errors = mutableStateMapOf<String, String>()
    var saved by mutableStateOf(emptyMap<String, SavedDraft>())
        private set

    var headers by mutableStateOf(emptyList<DraftHeader>())
        private set

    // The composer, its undo action and an in-flight upload can all
    // outlive the journal entry that originally referenced a file.
    private val leases = mutableMapOf<Any, Set<String>>()

    fun retain(holder: Any, message: Draft?) {
        val blobs = message?.blobs().orEmpty().toSet()
        val previous = if (blobs.isEmpty()) leases.remove(holder) else leases.put(holder, blobs)
        reclaim(previous.orEmpty() - blobs)
    }

    private fun reclaim(candidates: Collection<String>) {
        if (candidates.isEmpty()) return
        scope.launch {
            val unused = writer.withLock {
                candidates.toSet() -
                    leases.values.flatten().toSet() -
                    saved.values.flatMap { it.message.blobs() }.toSet()
            }
            withContext(Dispatchers.IO) {
                for (id in unused) {
                    val name =
                        runCatching { java.util.UUID.fromString(id).toString() }.getOrNull()
                            ?: continue
                    java.io.File(store.draftFiles, name).deleteRecursively()
                }
            }
        }
    }

    // Record a new encrypted copy on the IO dispatcher before a cancellation
    // can interrupt the return to Main. On failure reclaim the entire batch.
    private class Import {
        val created = mutableListOf<String>()

        fun remember(file: SelectedFile): SelectedFile {
            created.add(requireNotNull(file.blob))
            return file
        }
    }

    private suspend fun <T> importing(block: suspend Import.() -> T): T {
        val batch = Import()
        try {
            return batch.block()
        } finally {
            reclaim(batch.created)
        }
    }

    private suspend fun commit(transform: (Map<String, SavedDraft>) -> Map<String, SavedDraft>) =
        writer.withLock {
            val next = transform(saved)
            if (next == saved) return@withLock
            if (!available)
                throw MailFailure("Could not read the saved drafts. Restart Brev to try again.")
            val scheduleRetry = next.values.any { it.pending } && saved.values.none { it.pending }
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { store.saveDrafts(next.values) }
                val retired =
                    saved.values.flatMap { it.message.blobs() } -
                        next.values.flatMap { it.message.blobs() }.toSet()
                saved = next
                reclaim(retired)
                errors.keys.removeAll { next[it]?.pending != true }
                // A network-constrained job survives process death, even if Android
                // kills us before the editor's debounce timer or onStop fires.
                if (scheduleRetry) runCatching { schedule() }
            }
        }

    private suspend fun update(id: String, transform: (SavedDraft) -> SavedDraft) = commit { rows ->
        val old = rows[id] ?: return@commit rows
        val row = transform(old)
        if (row.deleted && !row.pending) rows - id else rows + (id to row)
    }

    private var available = false

    suspend fun load() {
        try {
            readIndex()
            available = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A damaged index must neither lock the user out of mail nor be
            // overwritten by the first empty autosave after startup.
            available = false
        }
    }

    private suspend fun readIndex() {
        val owners = client.accounts.map { it.key }.toSet()
        val entries =
            withContext(Dispatchers.IO) {
                val all = store.loadDrafts()
                val active = all.mapNotNull { it.forAccounts(owners) }
                if (active != all) store.saveDrafts(active)
                val files = active.flatMap { it.message.blobs() }.toSet()
                store.draftFiles
                    .listFiles()
                    ?.filter { it.name !in files }
                    ?.forEach { it.deleteRecursively() }
                active.associateBy { it.id }
            }
        saved = entries
        if (entries.values.any { it.pending }) runCatching { schedule() }
    }

    suspend fun forget(owner: String) {
        val owners = client.accounts.map { it.key }.toSet() - owner
        commit { rows ->
            rows.values.mapNotNull { it.forAccounts(owners) }.associateBy { it.id }
        }
        headers = headers.filterNot { it.remote.owner == owner }
    }

    // One writer orders a final checkpoint behind earlier autosaves and ahead of
    // a subsequent discard. The client outlives the composing Activity.
    fun checkpoint(id: String, draft: Draft, upload: Boolean, done: (Boolean) -> Unit) {
        scope.launch {
            try {
                save(id, draft)
                if (upload) queue(id)
                done(true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                done(false)
            }
        }
    }

    suspend fun attach(
        files: List<SelectedFile>,
        uris: List<Uri>,
        accept: (List<SelectedFile>) -> Unit,
    ) = importing {
        val selected =
            withContext(Dispatchers.IO) {
                val added = uris.distinct().filterNot { uri -> files.any { it.uri == uri } }
                if (added.size + files.size > 32) throw MailFailure("Choose at most 32 files.")
                var remaining = UPLOAD_LIMIT - files.sumOf { it.size ?: 0 }
                files +
                    added.map { uri ->
                        val file = client.app.selectedFile(uri)
                        val input =
                            client.app.contentResolver.openInputStream(uri)
                                ?: throw MailFailure("Cannot open the selected file.")
                        val stored = input.use { remember(store.keepFile(file, it, remaining)) }
                        remaining -= requireNotNull(stored.size)
                        stored
                    }
            }

        accept(selected)
    }

    private suspend fun Import.copyPart(
        source: Letter,
        part: Attachment,
        remaining: Long,
    ): SelectedFile {
        if (part.size > DOWNLOAD_LIMIT) throw MailFailure("Draft attachment is too large.")
        if (client.accounts.none { it.key == source.owner })
            throw MailFailure("Reconnect the original account or remove the missing attachment.")
        val file = client.retrieve(source, part)
        try {
            return withContext(Dispatchers.IO) {
                val selected = SelectedFile(null, part.name, part.mime, file.length())
                file.inputStream().use { remember(store.keepFile(selected, it, remaining)) }
            }
        } finally {
            withContext(Dispatchers.IO + NonCancellable) { file.parentFile?.deleteRecursively() }
        }
    }

    suspend fun <T> withPrepared(message: Draft, use: suspend (Draft) -> T): T {
        val lease = Any()
        retain(lease, message)
        try {
            return importing {
                val ready = prepare(message)
                retain(lease, ready)
                use(ready)
            }
        } finally {
            retain(lease, null)
        }
    }

    private suspend fun Import.prepare(message: Draft): Draft {
        if (message.files.size + message.forwarded.size > 32)
            throw MailFailure("Choose at most 32 files.")
        if (message.forwarded.isEmpty()) return message
        var remaining = UPLOAD_LIMIT - message.files.sumOf { it.size ?: 0 }
        val files =
            message.forwarded.map { part ->
                val stored =
                    if (part.blob != null) part
                    else {
                        val copy = copyPart(requireNotNull(message.forwardSource), part, remaining)
                        part.copy(size = requireNotNull(copy.size), blob = copy.blob)
                    }
                remaining -= stored.size
                if (remaining < 0) throw MailFailure("Attachments exceed 20 MiB.")
                stored
            }
        return message.copy(forwarded = files).detachSource()
    }

    suspend fun save(id: String, draft: Draft) {
        commit { rows ->
            require(client.accounts.any { it.key == draft.from })
            val old = rows[id]
            if (old?.deleted == true) return@commit rows
            val local = draft.restoreCopies(old?.message)
            if (old?.message == local || (old == null && local.empty())) rows
            else rows + (id to (old?.change(local) ?: SavedDraft(id, local)))
        }
    }

    suspend fun delete(id: String) {
        update(id) { it.retire() }
        queue(id)
    }

    fun queue(id: String) {
        if (saved[id]?.pending != true) return
        scope.launch {
            if (!attemptSync(id)) runCatching { schedule() }
        }
    }

    private suspend fun attemptSync(id: String): Boolean {
        try {
            sync(id)
            errors.remove(id)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (saved[id]?.pending == true)
                errors[id] = (e as? MailFailure)?.message ?: "Could not sync Drafts."
            return false
        }
    }

    suspend fun retry(): Boolean {
        if (!available) return true
        for (id in saved.keys) {
            if (saved[id]?.pending == true) attemptSync(id)
        }
        // The editor can save a new revision or a new ID during any request.
        return saved.values.any { it.pending }
    }

    private suspend fun resolve(id: String, attempt: DraftUpload) {
        val result = client.call(attempt.owner, attempt.json().put("op", "findDraft"))
        val remote = if (result.isNull("uid")) null else RemoteDraft.parse(result, attempt.owner)
        val conflict = result.optBoolean("conflict")
        update(id) { row ->
            when {
                conflict -> row.conflicted(attempt)
                row.uploading == attempt -> row.confirmed(attempt, remote)
                else -> row.recovered(attempt, remote)
            }
        }
    }

    private suspend fun sync(id: String) = network.withLock {
        val initial = saved[id] ?: return@withLock
        val attempt = initial.uploading
        if (attempt != null) {
            if (initial.deleted || (initial.dirty && attempt.owner != initial.message.from)) {
                update(id) { it.defer(attempt) }
            } else {
                resolve(id, attempt)
            }
        }
        val row = saved[id] ?: return@withLock
        if (row.dirty) {
            withPrepared(row.message) { ready ->
                client.withDraftMime(ready, row.revision) { upload, request ->
                    // Stage the exact MIME digest durably before APPEND can reach IMAP.
                    update(id) { latest ->
                        if (latest.deleted) latest
                        else
                            latest.copy(
                                message = latest.message.restoreCopies(ready),
                                uploading = upload.takeIf { latest.revision == row.revision },
                            )
                    }
                    if (saved[id]?.uploading != upload) return@withDraftMime
                    val result = client.call(upload.owner, request)
                    if (result.optBoolean("conflict")) update(id) { it.conflicted(upload) }
                    else {
                        val remote = RemoteDraft.parse(result, upload.owner)
                        update(id) { it.confirmed(upload, remote) }
                    }
                }
            }
        }
        for (old in saved[id]?.obsolete.orEmpty().sortedBy { it.owner != row.message.from }) {
            remove(id, old)
        }
        for (previous in saved[id]?.unresolved.orEmpty()) {
            resolve(id, previous)
        }
        for (old in saved[id]?.obsolete.orEmpty()) remove(id, old)
    }

    private suspend fun remove(id: String, old: RemoteDraft) {
        val result = client.call(old.owner, old.request("removeDraft"))
        headers = headers.filterNot { it.remote == old }
        update(id) {
            it.copy(
                obsolete = it.obsolete - old,
                conflict = it.conflict || result.optBoolean("missing"),
            )
        }
    }

    suspend fun refresh(owner: String) = network.withLock {
        if (!available) throw MailFailure("Could not open the saved drafts.")
        val snapshot = saved
        val result = client.call(owner, JSONObject().put("op", "drafts"))
        val inventory = result.getJSONArray("messages").objects()
        val visible = inventory.visibleDrafts(snapshot.values, owner)
        val found = visible.map {
            DraftHeader(
                RemoteDraft(
                    owner,
                    result.getString("mailbox"),
                    result.getLong("validity"),
                    it.getLong("uid"),
                ),
                it.draftAddresses("to"),
                it.optString("subject"),
                it.optLong("date") * 1000,
            )
        }
        val present = found.map { it.remote }.toSet()
        commit { rows ->
            rows.filterValues { row ->
                row.pending ||
                    row.conflict ||
                    row.remote?.owner != owner ||
                    row.remote in present ||
                    snapshot[row.id] !== row
            }
        }
        headers = headers.filterNot { it.remote.owner == owner } + found
    }

    suspend fun open(ref: RemoteDraft): SavedDraft = network.withLock {
        saved.values
            .firstOrNull { it.remote == ref }
            ?.let {
                return@withLock it
            }
        importing { importDraft(ref) }
    }

    private suspend fun Import.importDraft(ref: RemoteDraft): SavedDraft {
        val data = client.call(ref.owner, ref.request("editDraft"))
        val source =
            Letter(
                ref.owner,
                Folder.valueOf("imap:" + ref.mailbox),
                ref.uid,
                ref.validity,
                "",
                "",
                "",
                "",
                "",
                0,
                true,
                0,
            )
        val attachments = data.getJSONArray("files").objects().map { Attachment.parse(it) }
        if (attachments.size > 32) throw MailFailure("Draft contains more than 32 files.")
        var remaining = UPLOAD_LIMIT
        val files = attachments.map { attachment ->
            val selected = copyPart(source, attachment, remaining)
            remaining -= requireNotNull(selected.size)
            selected
        }
        val refs = data.getJSONArray("references")
        val draft =
            Draft(
                ref.owner,
                data.draftAddresses("to"),
                data.optString("subject"),
                data.getString("body"),
                parent = data.draftAddresses("inReplyTo").substringAfterLast(", "),
                files = files,
                cc = data.draftAddresses("cc").ifBlank { null },
                references = List(refs.length()) { refs.getString(it) },
            )
        val entry =
            SavedDraft(draftId(), draft, data.optLong("date") * 1000, remote = ref, dirty = false)
        commit {
            if (client.accounts.none { it.key == ref.owner }) throw MailFailure("Account changed.")
            it + (entry.id to entry)
        }
        return entry
    }
}
