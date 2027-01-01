package co.jolars.brev

import android.app.Application
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationService
import org.json.JSONArray
import org.json.JSONObject

// The job service and the UI share account updates, including rotated Outlook tokens.
internal class MailClient(
    internal val app: Application,
    internal val store: AccountStore,
    private val execute: (Account, String, JSONObject) -> JSONObject,
    private val background: Boolean = false,
    private val schedule: (Set<FetchInterval>) -> Unit = {},
) {
    companion object {
        private var instance: MailClient? = null

        fun shared(app: Application) =
            instance
                ?: MailClient(app, AccountStore(app), MailEngine::execute, true) {
                        scheduleFetch(app, it)
                    }
                    .also { instance = it }
    }

    internal val drafts = DraftSync(this, store) { if (background) scheduleSync(app, DRAFTS) }

    private val storage = Mutex()
    private val requests = mutableMapOf<String, Mutex>()
    private var loaded = false
    private val cache = store.cache
    private val disk = Mutex()
    private val syncing = Mutex()
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val moveScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val writing = Mutex()
    private val drains = mutableMapOf<String, Mutex>()
    private val queue = mutableListOf<Move>()
    val moving = mutableStateMapOf<String, Move>()
    var undoable by mutableStateOf<MoveGroup?>(null, referentialEqualityPolicy())
        private set

    private var timeout: Job? = null
    private val cancelling = mutableSetOf<String>()
    val results = MutableSharedFlow<MoveResult>()
    val updates = MutableSharedFlow<Pair<String, Folder>>()
    val bodyUpdates = MutableSharedFlow<Set<String>>()

    private suspend fun <T> onDisk(action: MailCache.() -> T) = disk.withLock {
        withContext(Dispatchers.IO) { cache.action() }
    }

    fun scheduleDownload() {
        if (background && accounts.isNotEmpty()) scheduleSync(app)
    }

    var accounts by mutableStateOf(emptyList<Account>())
        private set

    var settings by mutableStateOf(FetchSettings())
        private set

    var imageTrust by mutableStateOf(ImageTrust())
        private set

    private suspend fun saveImageTrust(value: ImageTrust) {
        withContext(Dispatchers.IO) { store.saveImageTrust(value) }
        imageTrust = value
    }

    suspend fun trustImages(owner: String, sender: String, allow: Boolean) = storage.withLock {
        if (accounts.none { it.key == owner }) throw MailFailure("Account changed.")
        try {
            saveImageTrust(imageTrust.change(owner, sender, allow))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw MailFailure("Could not save the image preference.")
        }
    }

    suspend fun load() = storage.withLock {
        if (loaded) return@withLock
        val saved = withContext(Dispatchers.IO) { store.load() to store.loadFetch() }
        accounts = saved.first
        settings = saved.second
        imageTrust =
            withContext(Dispatchers.IO) {
                runCatching { store.loadImageTrust() }.getOrDefault(ImageTrust())
            }
        onDisk {
            val legacy = runCatching { store.loadInbox() }.getOrNull()
            for (account in accounts) {
                legacy?.optJSONObject(account.key)?.optJSONObject("page")?.let {
                    put(account.key, Folder.Inbox, it)
                }
            }
            if (legacy != null && legacy.length() > 0) store.saveInbox(JSONObject())
        }
        val savedMoves = onDisk { accounts.flatMap { moves(it.key) } }
        queue.addAll(savedMoves)
        savedMoves.forEach { moving[it.key] = it }
        drafts.load()
        loaded = true
        if (background && savedMoves.isNotEmpty()) runCatching { scheduleSync(app, MOVES) }
    }

    fun reconcile() = schedule(settings.schedules(accounts.map { it.key }).keys)

    suspend fun configure(value: FetchSettings) = storage.withLock {
        withContext(Dispatchers.IO) { store.saveFetch(value) }
        settings = value
        onDisk { accounts.forEach { prune(it.key, value.bodies(it.key)) } }
        reconcile()
        scheduleDownload()
    }

    private suspend fun persist(value: List<Account>) {
        withContext(Dispatchers.IO) { store.save(value) }
        accounts = value
    }

    suspend fun replace(key: String, account: Account?) =
        lock(key).withLock {
            storage.withLock {
                val remaining = accounts.filterNot { it.key == key }
                if (
                    account == null || accounts.find { it.key == key }?.provider != account.provider
                ) {
                    drafts.forget(key)
                    if (imageTrust.senders(key).isNotEmpty())
                        saveImageTrust(imageTrust.without(key))
                }
                writing.withLock {
                    onDisk { remove(key) }
                    queue.removeAll { it.owner == key }
                    if (undoable?.batches?.keys?.singleOrNull() == key) clearUndo()
                    moving.values.filter { it.owner == key }.forEach { moving.remove(it.key) }
                }
                if (account == null) {
                    val updated =
                        settings.copy(
                            overrides = settings.overrides - key,
                            bodyOverrides = settings.bodyOverrides - key,
                        )
                    withContext(Dispatchers.IO) { store.saveFetch(updated) }
                    settings = updated
                }
                persist(if (account == null) remaining else remaining + account)
            }
        }

    private suspend fun token(account: Account, saved: Boolean): String {
        if (account.provider != Provider.Outlook) return account.secret
        val state = AuthState.jsonDeserialize(account.secret)
        val auth = AuthorizationService(app)
        val access =
            try {
                Outlook.access(auth, state)
            } finally {
                auth.dispose()
            }
        val secret = state.jsonSerializeString()
        if (saved && secret != account.secret)
            storage.withLock {
                if (account !in accounts) throw MailFailure("Account changed.")
                val updated = account.updated(secret = secret)
                persist(accounts.map { if (it === account) updated else it })
            }
        return access
    }

    private suspend fun request(
        account: Account,
        request: JSONObject,
        saved: Boolean = true,
    ): JSONObject {
        val credential = token(account, saved)
        return withContext(Dispatchers.IO) { execute(account, credential, request) }
    }

    suspend fun add(account: Account): Page {
        val data = request(account, listRequest(Folder.Inbox, 0), false)
        val page = Page.parse(account.key, Folder.Inbox, data)
        val previous = accounts.find { it.key == account.key && it.provider == account.provider }
        val saved = previous?.let { account.updated(folders = it.folders) } ?: account
        replace(account.key, saved)
        onDisk { runCatching { put(account.key, Folder.Inbox, data) } }
        queuePrefetch(account.key, Folder.Inbox, page, saved.folders[Folder.Inbox])
        return page
    }

    private fun listRequest(folder: Folder, before: Int) =
        JSONObject().put("op", "list").put("folder", folder.name).put("before", before)

    private fun lock(key: String) = requests.getOrPut(key) { Mutex() }

    private fun clearUndo() {
        timeout?.cancel()
        timeout = null
        undoable = null
    }

    private fun commit(group: MoveGroup) {
        if (undoable !== group) return
        clearUndo()
        group.batches.keys.forEach { owner -> moveScope.launch { drain(owner) } }
    }

    fun undo(group: MoveGroup) {
        if (undoable !== group) return
        cancelling.addAll(group.keys)
        clearUndo()
        group.batches.values.forEach(::cancelBatch)
    }

    private fun cancelBatch(batch: MoveBatch) {
        moveScope.launch {
            try {
                writing.withLock {
                    if (!batch.moves.all { moving[it.key] === it }) return@launch
                    onDisk {
                        saveMoves(
                            batch.owner,
                            queue.filter { it.owner == batch.owner && it.key !in batch.keys },
                        )
                    }
                    queue.removeAll { it.key in batch.keys }
                    batch.keys.forEach(moving::remove)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                results.emit(MoveResult(batch.moves.first(), "Could not undo this move."))
            } finally {
                cancelling.removeAll(batch.keys)
            }
            drain(batch.owner)
        }
    }

    // The UI hides the row synchronously. Persist before starting IMAP, independently
    // of the account request lock so rapid swipes survive slow connections.
    fun move(letters: List<Letter>, destination: Folder) {
        val group = MoveGroup(letters, destination)
        if (group.keys.any { it in moving }) return
        undoable?.let(::commit)
        group.batches.values.forEach { batch -> batch.moves.forEach { moving[it.key] = it } }
        undoable = group
        timeout = moveScope.launch {
            delay(5000)
            commit(group)
        }
        group.batches.values.forEach { enqueue(group, it) }
    }

    private fun enqueue(group: MoveGroup, batch: MoveBatch) {
        moveScope.launch {
            try {
                writing.withLock {
                    if (!batch.moves.all { moving[it.key] === it }) return@launch
                    onDisk {
                        saveMoves(
                            batch.owner,
                            queue.filter { it.owner == batch.owner } + batch.moves,
                        )
                    }
                    queue.addAll(batch.moves)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                batch.keys.forEach(moving::remove)
                if (undoable === group && group.keys.none { it in moving }) clearUndo()
                results.emit(MoveResult(batch.moves.first(), "Could not save this move."))
                return@launch
            }
            if (background) runCatching { scheduleSync(app, MOVES) }
            if (drains[batch.owner]?.isLocked != true) drain(batch.owner)
        }
    }

    suspend fun retryMoves(): Boolean = supervisorScope {
        load()
        queue.map { it.owner }.distinct().map { async { drain(it) } }.awaitAll()
        queue.isNotEmpty()
    }

    private suspend fun drain(key: String) {
        val drain = drains.getOrPut(key) { Mutex() }
        drain.withLock {
            while (true) {
                val move = queue.firstOrNull { it.owner == key } ?: return
                // Both the Android retry job and foreground sync use this gate.
                if (undoable?.keys?.contains(move.key) == true || move.key in cancelling) return
                lock(key).withLock {
                    if (moving[move.key] !== move) return
                    val account = accounts.first { it.key == key }
                    val error =
                        try {
                            request(account, move.request())
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: MailFailure) {
                            if (e.retryable) return
                            e.message ?: "Move failed."
                        } catch (_: Exception) {
                            return
                        }
                    // Keep the original cache row until confirmation so a rejection
                    // restores the message even after navigating away or restarting.
                    withContext(NonCancellable) {
                        try {
                            writing.withLock {
                                onDisk {
                                    if (error == null) change(key, move.request())
                                    saveMoves(key, queue.filter { it.owner == key && it != move })
                                }
                                queue.remove(move)
                            }
                        } catch (_: Exception) {
                            return@withContext
                        }
                        results.emit(MoveResult(move, error))
                        moving.remove(move.key)
                    }
                    if (move in queue) return
                }
            }
        }
    }

    suspend fun call(key: String, payload: JSONObject) =
        lock(key).withLock {
            val result = request(accounts.first { it.key == key }, payload)
            if (payload.getString("op") == "seen")
                onDisk {
                    try {
                        change(key, payload)
                    } catch (_: Exception) {
                        // Reconcile the stale block on the next sync.
                    }
                }
            result
        }

    suspend fun folderCatalog(key: String) =
        FolderCatalog(call(key, JSONObject().put("op", "folders")))

    suspend fun mapFolders(key: String, catalog: FolderCatalog, overrides: Map<Folder, Folder>) =
        lock(key).withLock {
            storage.withLock {
                val account = accounts.first { it.key == key }
                val updated = account.updated(folders = overrides)
                require(!catalog.conflict(overrides))
                val affected = mutableSetOf<Folder>()
                for (role in Folder.special) {
                    if (account.folders[role] == overrides[role]) continue
                    val target = overrides[role]
                    require(target == null || target in catalog.available)
                    affected.add(role)
                    (account.folders[role] ?: catalog.automatic[role])?.let(affected::add)
                    (target ?: catalog.automatic[role])?.let(affected::add)
                }
                if (
                    moving.values.any {
                        it.owner == key && (it.folder in affected || it.destination in affected)
                    }
                )
                    throw MailFailure("Finish pending moves in these folders before changing them.")
                onDisk {
                    invalidate(key, affected)
                    saveFolders(
                        key,
                        JSONArray(catalog.custom(overrides).map { it.name.removePrefix("imap:") }),
                    )
                }
                persist(accounts.map { if (it.key == key) updated else it })
            }
        }

    suspend fun cachedFolders(key: String) = onDisk { folders(key) }

    suspend fun refreshFolders(key: String) =
        lock(key).withLock {
            val data = request(accounts.first { it.key == key }, JSONObject().put("op", "folders"))
            onDisk {
                saveFolders(key, data.getJSONArray("folders"))
                folders(key)
            }
        }

    suspend fun cached(
        key: String,
        folder: Folder,
        offset: Int = 0,
        search: String = "",
        fuzzy: Boolean = false,
    ) = onDisk {
        try {
            local(key, folder, offset, search, fuzzy)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun preview(letter: Letter): String? = onDisk {
        runCatching {
                body(letter, settings.bodies(letter.owner))
                    ?.text
                    ?.take(240)
                    ?.trim()
                    ?.replace(Regex("\\s+"), " ")
            }
            .getOrNull()
    }

    suspend fun relatedMessages(seeds: List<Letter>): List<Letter> =
        withContext(Dispatchers.Default) {
            val result = mutableListOf<Letter>()
            for ((key, letters) in seeds.groupBy { it.owner }) {
                val loaded =
                    letters
                        .groupBy { it.folder }
                        .mapValues { (_, rows) -> rows.mapTo(hashSetOf()) { it.uid } }
                val folders =
                    if (Folder.Sent in loaded) listOf(Folder.Sent, Folder.Inbox, Folder.Archive)
                    else loaded.keys + Folder.Sent
                val index = ThreadIndex()
                letters.forEach { index.link(it.threadIds()) }
                val blocks = folders.flatMap { folder ->
                    onDisk { threadBlocks(key, folder) }
                        .map { file ->
                            Triple(folder, file, onDisk { threadLinks(file) })
                        }
                }
                blocks.forEach { (_, _, links) -> links.values.forEach(index::link) }
                val roots = letters.flatMap { it.threadIds() }.mapTo(hashSetOf(), index::root)
                for ((folder, file, links) in blocks) {
                    val matching =
                        links
                            .filter { (uid, ids) ->
                                loaded[folder]?.contains(uid) != true &&
                                    ids.isNotEmpty() &&
                                    index.root(ids.first()) in roots
                            }
                            .keys
                    if (matching.isNotEmpty())
                        result += onDisk { related(key, folder, file, matching) }
                }
            }
            result
        }

    // Older cached headers predate To and Cc. Upgrade just this message on demand.
    suspend fun withRecipients(letter: Letter): Letter {
        if (letter.recipients != null) return letter
        return lock(letter.owner).withLock {
            val payload =
                JSONObject()
                    .put("op", "headers")
                    .put("folder", letter.folder.name)
                    .put("validity", letter.validity)
                    .put("uids", JSONArray(listOf(letter.uid)))
            val data = request(accounts.first { it.key == letter.owner }, payload)
            val fresh =
                Page.parse(letter.owner, letter.folder, data).letters.singleOrNull {
                    it.key == letter.key && it.recipients != null
                } ?: throw MailFailure("Could not load the original recipients.")
            onDisk { runCatching { put(letter.owner, letter.folder, data) } }
            fresh
        }
    }

    suspend fun read(letter: Letter): MessageBody {
        suspend fun cached() = onDisk {
            runCatching { body(letter, settings.bodies(letter.owner)) }.getOrNull()
        }
        fun withFiles(body: MessageBody) =
            if (body.files.isEmpty()) body.copy(files = letter.files) else body
        val cached = cached()
        if (cached != null) return withFiles(cached)
        val text =
            lock(letter.owner).withLock {
                // A body prefetch may have finished while the reader waited for this account.
                cached()?.let {
                    return withFiles(it)
                }
                val data =
                    request(accounts.first { it.key == letter.owner }, letter.request("open"))
                withContext(Dispatchers.Default) { MessageBody.parse(data) }
                    .also {
                        cacheBody(letter, it)
                    }
            }
        // A failed calendar fetch can retry on a later open, never twice on this one.
        return if (!text.calendarChecked && text.files.calendarPart() != null)
            text.copy(calendarChecked = true)
        else text
    }

    suspend fun cacheBody(letter: Letter, text: MessageBody) {
        onDisk { runCatching { body(letter, settings.bodies(letter.owner), text) } }
    }

    suspend fun page(
        key: String,
        folder: Folder,
        before: Int,
        scheduled: FetchInterval? = null,
        notify: Boolean = false,
    ): Page {
        val (page, mapping) =
            lock(key).withLock {
                val account = accounts.first { it.key == key }
                if (scheduled != null && settings.interval(key) != scheduled)
                    throw MailFailure("Schedule changed.")
                val response = request(account, listRequest(folder, before))
                val page = Page.parse(key, folder, response)
                onDisk { runCatching { put(key, folder, response, newest = before == 0) } }
                if (scheduled != null || notify) updates.emit(key to folder)
                page to account.folders[folder]
            }
        if (
            before == 0 && page.letters.isNotEmpty() && settings.bodies(key) != Retention.OnDemand
        ) {
            if (scheduled != null) prefetchBodies(key, folder, page, mapping)
            else queuePrefetch(key, folder, page, mapping)
        }
        return page
    }

    private fun queuePrefetch(key: String, folder: Folder, page: Page, mapping: Folder?) {
        if (!background || page.letters.isEmpty() || settings.bodies(key) == Retention.OnDemand)
            return
        prefetchScope.launch { prefetchBodies(key, folder, page, mapping) }
    }

    private suspend fun prefetchBodies(key: String, folder: Folder, page: Page, mapping: Folder?) {
        val validity = page.letters.first().validity
        val uids = page.letters.mapTo(hashSetOf()) { it.uid }
        try {
            syncBodies(key, folder, mapping, uids, validity)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The headers are available even if these bodies need a later retry.
        }
    }

    private suspend fun syncHeaders(key: String, folder: Folder) {
        fun payload(op: String) = JSONObject().put("op", op).put("folder", folder.name)
        val mapping = accounts.first { it.key == key }.folders[folder]
        val (validity, missing) =
            lock(key).withLock {
                val index = request(accounts.first { it.key == key }, payload("inventory"))
                val validity = index.getLong("validity")
                val ids = index.getJSONArray("ids")
                validity to
                    onDisk {
                        reconcile(key, folder, validity, List(ids.length()) { ids.getLong(it) })
                    }
            }
        if (missing.isEmpty()) updates.emit(key to folder)
        for ((i, batch) in missing.chunked(256).withIndex()) {
            lock(key).withLock {
                val account = accounts.first { it.key == key }
                if (account.folders[folder] != mapping) return
                val data =
                    request(
                        account,
                        payload("headers").put("validity", validity).put("uids", JSONArray(batch)),
                    )
                onDisk { put(key, folder, data) }
            }
            if (i % 20 == 0) updates.emit(key to folder)
        }
        if (missing.size > 256) updates.emit(key to folder)
    }

    private suspend fun syncBodies(
        key: String,
        folder: Folder,
        mapping: Folder? = accounts.first { it.key == key }.folders[folder],
        uids: Set<Long>? = null,
        expectedValidity: Long? = null,
    ) {
        val (validity, targets) =
            onDisk { pending(key, folder, settings.bodies(key), uids) } ?: return
        if (expectedValidity != null && validity != expectedValidity) return
        for (batch in batches(targets)) {
            lock(key).withLock {
                val account = accounts.firstOrNull { it.key == key } ?: return
                if (account.folders[folder] != mapping) return
                val batchUids = batch.mapTo(hashSetOf()) { it.uid }
                val (currentValidity, keep) =
                    onDisk { pending(key, folder, settings.bodies(key), batchUids) } ?: return
                if (currentValidity != validity) return
                if (keep.isEmpty()) return@withLock
                val payload =
                    JSONObject()
                        .put("op", "bodies")
                        .put("folder", folder.name)
                        .put("validity", validity)
                        .put("uids", JSONArray(keep.map { it.uid }))
                val texts = request(account, payload)
                onDisk { saveBodies(key, folder, validity, keep, texts, settings.bodies(key)) }
                bodyUpdates.emit(keep.mapTo(hashSetOf()) { "$key/$folder/$validity/${it.uid}" })
            }
        }
    }

    suspend fun sync(interval: FetchInterval?) = syncing.withLock {
        load()
        val keys =
            accounts.map { it.key }.filter { interval == null || settings.interval(it) == interval }
        onDisk { keys.forEach { prune(it, settings.bodies(it)) } }
        for (headers in listOf(true, false)) for (folder in Folder.entries) for (key in keys) {
            if (interval != null && settings.interval(key) != interval) continue
            try {
                if (headers) syncHeaders(key, folder) else syncBodies(key, folder)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A missing folder or unavailable account must not block other mailboxes.
            }
        }
    }

    suspend fun fetch(interval: FetchInterval) = supervisorScope {
        load()
        val keys = settings.schedules(accounts.map { it.key })[interval].orEmpty()
        keys.forEach { key ->
            launch {
                try {
                    page(key, Folder.Inbox, 0, interval)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A failed account must not prevent fetching the other inboxes.
                }
            }
        }
    }
}
