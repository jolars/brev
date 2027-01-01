package co.jolars.brev

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import org.json.JSONArray
import org.json.JSONObject

internal class MailNotice(val text: String, val undo: (() -> Unit)? = null)

internal class ReaderSession(val conversation: Conversation) {
    var messages by mutableStateOf(conversation.messages)
    val expanded =
        mutableStateMapOf<String, Boolean>().apply {
            conversation.expanded.forEach { put(it, true) }
        }
    val bodies = mutableStateMapOf<String, ReaderBody>()
    val failures = mutableStateMapOf<String, String>()
    val jobs = mutableStateMapOf<String, Job>()
    private val displays = mutableMapOf<String, MessageDisplay>()

    // Lazy rows leave composition when scrolled off screen. Image permission
    // and format choices belong to this message for the life of the reader.
    fun display(letter: Letter, trusted: Boolean): MessageDisplay {
        val previous = displays[letter.key]
        if (previous != null && previous.trusted == trusted) return previous
        return MessageDisplay(trusted).also { displays[letter.key] = it }
    }

    fun contains(letter: Letter) = messages.any { it.key == letter.key }
}

class MailModel
internal constructor(
    application: Application,
    private val client: MailClient,
    private val preferences: SharedPreferences =
        application.getSharedPreferences("swipes", Context.MODE_PRIVATE),
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, MailClient.shared(application))

    internal constructor(
        application: Application,
        store: AccountStore,
        preferences: SharedPreferences =
            application.getSharedPreferences("swipes", Context.MODE_PRIVATE),
        execute: (Account, String, JSONObject) -> JSONObject,
    ) : this(application, MailClient(application, store, execute), preferences)

    private val service = lazy { AuthorizationService(application) }
    private val auth by service
    private var pending: Pair<String, String?>? = null

    private fun savedAction(key: String, fallback: SwipeAction): SwipeAction {
        val name = preferences.getString(key, null)
        return SwipeAction.entries.find { it.name == name } ?: fallback
    }

    var swipes by
        mutableStateOf(
            SwipeSettings().let {
                SwipeSettings(savedAction("left", it.left), savedAction("right", it.right))
            }
        )
        private set

    fun setSwipeSettings(settings: SwipeSettings) {
        preferences.edit {
            putString("left", settings.left.name)
            putString("right", settings.right.name)
        }
        swipes = settings
    }

    val accounts
        get() = client.accounts

    internal val imageTrust
        get() = client.imageTrust

    internal fun trustImages(owner: String, sender: String, allow: Boolean) = work {
        client.trustImages(owner, sender, allow)
    }

    val fetchSettings
        get() = client.settings

    fun setFetchSettings(value: FetchSettings) = work {
        client.configure(value)
        previews.clear()
    }

    internal suspend fun recentRecipients(owner: String) =
        listOf(Folder.Sent, Folder.Inbox, Folder.Archive)
            .flatMap { client.cached(owner, it)?.letters.orEmpty() }
            .sortedByDescending { it.time }
            .map { Recipient(it.name, it.address) }

    var selected by mutableStateOf<String?>(null)
        private set

    var folder by mutableStateOf(Folder.Inbox)
        private set

    private var standard = Folder.entries.associateWith { FolderState() }
    private var current by mutableStateOf(standard.getValue(Folder.Inbox))
    private var preload: Job? = null
    private val refreshingPages = mutableSetOf<Pair<String, Folder>>()
    private val folderStates
        get() = if (folder.custom) standard.values + current else standard.values

    private val previews =
        object : LinkedHashMap<String, String>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) =
                size > 256
        }
    private val rows
        get() =
            current.rows.let { all ->
                selected?.let { owner -> all.filter { it.owner == owner } } ?: all
            }

    val more
        get() = current.more(selected)

    var busy by mutableStateOf(false)
        private set

    internal var folderLoad by mutableStateOf<Job?>(null)
        private set

    internal fun cancelFolderLoad() {
        folderLoad?.cancel()
        folderLoad = null
    }

    var refreshing by mutableStateOf(false)
        private set

    var accountsLoaded by mutableStateOf(false)
        private set

    private val editorFiles = Any()
    private val undoFiles = Any()
    private var currentNotice by mutableStateOf<MailNotice?>(null)
    internal var notice: MailNotice?
        get() = currentNotice
        set(value) {
            currentNotice = value
            drafts.retain(undoFiles, null)
        }

    internal fun showNotice(text: String?, undo: (() -> Unit)? = null) {
        notice = text?.let { MailNotice(it, undo) }
    }

    private fun draftUndo(text: String, previous: Draft, undo: () -> Unit) {
        showNotice(text, undo)
        drafts.retain(undoFiles, previous)
    }

    var adding by mutableStateOf(false)
    internal var reader by mutableStateOf<ReaderSession?>(null)
        private set

    val opened
        get() = reader?.messages?.lastOrNull()

    internal val body
        get() = reader?.let { it.bodies[it.messages.last().key] }

    internal var opening by mutableStateOf(false)
        private set

    internal val drafts
        get() = client.drafts

    internal var draftList by mutableStateOf(false)
    internal var draftOwner by mutableStateOf<String?>(null)
    private var draftKey = draftId()
    private var discarding = false
    private var changed by mutableStateOf(false)
    private var failed by mutableStateOf(false)
    private var localSave: Job? = null
    private var upload: Job? = null
    private var deadline: Job? = null
    private var checkpoint: Job? = null

    private var currentDraft by mutableStateOf<Draft?>(null)
    var draft: Draft?
        get() = currentDraft
        set(value) {
            if (value != null) cancelFolderLoad()
            val old = currentDraft
            drafts.retain(editorFiles, value)
            if (old == null && value != null) notice = null
            currentDraft = value
            if (value == null) {
                cancelSaves()
                draftKey = draftId()
                changed = false
                failed = false
            } else if (old != null && old != value) draftEdited()
        }

    internal val draftStatus: String?
        get() {
            if (failed) return "Could not save on this device"
            val row = drafts.saved[draftKey]
            if (row?.conflict == true) return "Draft changed elsewhere. Check both copies."
            if (row == null && (!changed || draft?.empty() == true)) return null
            if (row == null || row.message != draft?.restoreCopies(row.message)) return "Saving…"
            if (!row.dirty && row.pending) return "Saved to Drafts · Cleanup pending"
            if (drafts.errors.containsKey(draftKey)) return "Saved on this device · Sync failed"
            return if (row.pending) "Saved on this device" else "Saved to Drafts"
        }

    private fun cancelSaves() {
        localSave?.cancel()
        checkpoint?.cancel()
        deadline?.cancel()
        upload?.cancel()
        checkpoint = null
        deadline = null
    }

    internal fun startSharedDraft(message: Draft) {
        draft = message
        if (!message.empty()) draftEdited()
    }

    internal fun draftEdited() {
        changed = true
        localSave?.cancel()
        localSave = viewModelScope.launch {
            delay(1000)
            flushDraft(false)
        }
        if (checkpoint == null)
            checkpoint = viewModelScope.launch {
                delay(5000)
                flushDraft(false)
            }
        upload?.cancel()
        upload = viewModelScope.launch {
            delay(10000)
            flushDraft()
        }
        if (deadline == null)
            deadline = viewModelScope.launch {
                delay(60000)
                flushDraft()
            }
    }

    private suspend fun saveDraft(key: String, message: Draft) {
        try {
            drafts.save(key, message)
            if (key == draftKey) failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (key == draftKey) failed = true
            throw MailFailure(
                "Could not save this draft on the device. Keep the message open and try again."
            )
        }
    }

    internal fun flushDraft(sync: Boolean = true) {
        val message = draft ?: return
        if (!changed || discarding) return
        val key = draftKey
        if (sync) cancelSaves()
        else {
            checkpoint?.cancel()
            checkpoint = null
        }
        drafts.checkpoint(key, message, sync) { success ->
            if (key == draftKey) failed = !success
        }
    }

    internal fun closeDraft() = work {
        val message = draft ?: return@work
        val key = draftKey
        if (changed) {
            saveDraft(key, message)
            drafts.queue(key)
        }
        val saved = drafts.saved[key]
        draft = null
        if (saved != null)
            showNotice(if (saved.dirty) "Draft saved on this device" else "Draft saved")
    }

    internal fun discardDraft() = work {
        val key = draftKey
        val discarded = draft?.restoreCopies(drafts.saved[key]?.message) ?: return@work
        // A lifecycle checkpoint queued behind delete would re-create the row.
        discarding = true
        cancelSaves()
        try {
            drafts.retain(editorFiles, discarded)
            drafts.delete(key)
            draftUndo("Draft discarded", discarded) {
                draft = discarded
                draftEdited()
            }
            draft = null
        } finally {
            discarding = false
            if (draftKey == key && changed) draftEdited()
        }
    }

    internal fun openDraft(local: SavedDraft?, remote: RemoteDraft?) = work {
        val entry = local?.let { drafts.saved[it.id] } ?: drafts.open(requireNotNull(remote))
        if (drafts.saved[entry.id]?.deleted == false) {
            draftKey = entry.id
            draft = entry.message
            if (entry.pending) drafts.queue(entry.id)
        }
    }

    internal fun showDrafts(owner: String?) {
        cancelFolderLoad()
        draftList = true
        draftOwner = owner
    }

    internal fun removeAttachment(updated: Draft) {
        val previous = draft?.restoreCopies(drafts.saved[draftKey]?.message) ?: return
        draftUndo("Attachment removed", previous) {
            draft =
                draft?.copy(
                    files = previous.files,
                    forwarded = previous.forwarded,
                    forwardSource = previous.forwardSource,
                )
        }
        draft = updated
    }

    private var searchText by mutableStateOf("")
    var query: String
        get() = searchText
        set(value) {
            searchText = value
            if (value.isBlank()) searchFilter = null
        }

    internal var searchFilter by mutableStateOf<Folder?>(null)
        private set

    internal val search
        get() = MailSearch(query.trim(), selected, searchFilter, fuzzySearch)

    internal fun filterSearch(target: Folder) {
        searchFilter = target.takeUnless { it == searchFilter }
    }

    private fun searchState(target: Folder) = standard[target] ?: current

    private var hits by mutableStateOf<List<Letter>?>(null)

    var fuzzySearch by mutableStateOf(preferences.getBoolean("fuzzySearch", false))
        private set

    fun chooseFuzzySearch(enabled: Boolean) {
        preferences.edit { putBoolean("fuzzySearch", enabled) }
        fuzzySearch = enabled
    }

    var threaded by mutableStateOf(preferences.getBoolean("conversationView", true))
        private set

    internal var sendDelay by
        mutableStateOf(SendDelay.fromSeconds(preferences.getInt("sendDelay", 10)))
        private set

    internal var sendWindow by mutableStateOf<SendWindow?>(null)
        private set

    internal fun chooseSendDelay(value: SendDelay) {
        preferences.edit { putInt("sendDelay", value.seconds) }
        sendDelay = value
    }

    fun setConversationView(enabled: Boolean) {
        preferences.edit { putBoolean("conversationView", enabled) }
        threaded = enabled
    }

    private var searchRelated by mutableStateOf(emptyList<Letter>())
    private var revision by mutableIntStateOf(0)

    private fun candidates(): List<Letter> {
        if (query.isBlank()) return rows
        val scope = search
        return scope.matches(scope.folders.flatMap { searchState(it).rows }, hits.orEmpty())
    }

    internal fun mailboxRows(exiting: Set<String>): List<Conversation> {
        if (query.isBlank() && client.moving.isEmpty()) return current.list(selected, threaded)
        fun visible(letter: Letter) = letter.key !in client.moving || letter.key in exiting
        val seeds = candidates().filter(::visible)
        if (!threaded) return seeds.map { Conversation(it, listOf(it)) }
        val context =
            if (query.isBlank()) rows + current.related
            else search.folders.flatMap { searchState(it).rows } + searchRelated
        return conversations(seeds, context.filter(::visible))
    }

    internal fun cachedPreview(letter: Letter): String? =
        if (fetchSettings.bodies(letter.owner).includes(letter.time / 1000)) previews[letter.key]
        else null

    private suspend fun preview(letter: Letter): String? {
        if (!fetchSettings.bodies(letter.owner).includes(letter.time / 1000)) return null
        previews[letter.key]?.let {
            return it
        }
        val cache = standard
        val text = client.preview(letter) ?: return null
        if (standard === cache && fetchSettings.bodies(letter.owner).includes(letter.time / 1000))
            previews[letter.key] = text
        return text
    }

    internal fun previews(letter: Letter) =
        client.bodyUpdates
            .onSubscription { emit(setOf(letter.key)) }
            .filter { letter.key in it }
            .map { preview(letter) }

    init {
        viewModelScope.launch {
            snapshotFlow {
                    val scope = search.takeIf { it.term.isNotEmpty() }
                    val seeds =
                        if (!threaded) emptyList()
                        else if (scope != null) candidates() else current.rows
                    Triple(current, revision to scope, seeds)
                }
                .collectLatest { (state, mode, seeds) ->
                    searchRelated = emptyList()
                    val found =
                        try {
                            client.relatedMessages(seeds)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    if (mode.second != null) searchRelated = found else state.related = found
                }
        }
        viewModelScope.launch {
            client.results.collect { (move, error) ->
                if (error != null) showNotice(error)
                else {
                    for (state in folderStates) {
                        state.update(move.owner) { letters ->
                            letters.filterNot { it.key == move.key }
                        }
                    }
                    searchRelated = searchRelated.filterNot { it.key == move.key }
                    previews.remove(move.key)
                    hits = hits?.filterNot { it.key == move.key }
                    if (
                        folder == move.destination && (selected == null || selected == move.owner)
                    ) {
                        launch {
                            try {
                                client.page(move.owner, move.destination, 0, notify = true)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                /* Refresh again on the next sync. */
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            snapshotFlow { search }
                .collectLatest { scope ->
                    hits = null
                    if (scope.term.isNotEmpty()) {
                        delay(200)
                        hits =
                            accounts
                                .filter { scope.owner == null || scope.owner == it.key }
                                .flatMap { account ->
                                    scope.folders.flatMap { target ->
                                        client
                                            .cached(
                                                account.key,
                                                target,
                                                search = scope.term,
                                                fuzzy = scope.fuzzy,
                                            )
                                            ?.letters
                                            .orEmpty()
                                    }
                                }
                    }
                }
        }
        viewModelScope.launch {
            client.updates.collect { (key, target) ->
                if (
                    threaded && (folder == target || target == Folder.Sent || folder == Folder.Sent)
                )
                    revision++
                launch {
                    snapshotFlow { busy }.first { !it }
                    val state =
                        standard[target]
                            ?: current.takeIf { folder == target && selected == key }
                            ?: return@launch
                    if (!state.loaded(key) && target != folder) return@launch
                    // A read change or move can finish while the disk read is suspended.
                    val before = state.page(key)
                    val page = client.cached(key, target) ?: return@launch
                    if (state.page(key) === before) state.put(key, page, preserveHistory = true)
                }
            }
        }
        loadAccounts()
    }

    private fun scheduleFetches() {
        try {
            client.reconcile()
            client.scheduleDownload()
        } catch (e: MailFailure) {
            showNotice(e.message)
        }
    }

    fun loadAccounts() = work {
        client.load()
        accountsLoaded = true
        scheduleFetches()
        if (accounts.isNotEmpty()) {
            showFolder()
            preloadFolders()
        }
    }

    private fun resetFolders() {
        preload?.cancel()
        standard = Folder.entries.associateWith { FolderState() }
        current = standard[folder] ?: FolderState()
        previews.clear()
        hits = null
        searchRelated = emptyList()
    }

    private fun preloadFolders() {
        preload?.cancel()
        preload = viewModelScope.launch {
            for ((target, state) in standard) for (account in accounts) {
                val owner = account.key
                if (state.loaded(owner)) continue
                val page = client.cached(owner, target) ?: continue
                if (!state.loaded(owner)) state.put(owner, page)
            }
            for (state in standard.values) {
                val first = withContext(Dispatchers.Default) { state.list(null, threaded).take(12) }
                for (row in first) preview(row.latest)
            }
        }
    }

    override fun onCleared() {
        drafts.retain(editorFiles, null)
        drafts.retain(undoFiles, null)
        if (service.isInitialized()) auth.dispose()
    }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        cancelFolderLoad()
        busy = true
        notice = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: MailFailure) {
                showNotice(e.message)
            } catch (_: Exception) {
                showNotice("Could not complete the request. Check your connection and account.")
            } finally {
                opening = false
                busy = false
            }
        }
    }

    fun microsoft(address: String, clientId: String): Intent {
        val request = Outlook.request(clientId, address)
        pending = address to request.state
        return auth.getAuthorizationRequestIntent(request)
    }

    fun signedIn(intent: Intent?) {
        val expected = pending
        pending = null
        val response = intent?.let { AuthorizationResponse.fromIntent(it) }
        if (response == null || expected == null || response.state != expected.second) {
            showNotice("Microsoft sign-in was not completed.")
            return
        }
        work {
            val state = Outlook.exchange(auth, response)
            addAccount(Account(Provider.Outlook, expected.first, expected.first, state))
        }
    }

    fun connect(account: Account) = work { addAccount(account) }

    private suspend fun addAccount(account: Account) {
        val first = client.add(account)
        scheduleFetches()
        selected = account.key
        folder = Folder.Inbox
        resetFolders()
        current.put(account.key, first)
        preloadFolders()
        query = ""
        adding = false
    }

    fun remove(account: Account) = work {
        client.replace(account.key, null)
        scheduleFetches()
        selected = null
        folder = Folder.Inbox
        query = ""
        resetFolders()
        if (accounts.isNotEmpty()) {
            showFolder()
            preloadFolders()
        }
    }

    fun refreshCurrentFolder(onLoaded: () -> Unit) {
        if (busy || refreshing) return
        val scope = search
        val originalFolder = folder
        val originalState = current
        val targets =
            (if (scope.term.isEmpty()) listOf(folder) else scope.folders).associateWith(
                ::searchState
            )
        refreshing = true
        viewModelScope.launch {
            try {
                for ((target, state) in targets) {
                    if (searchState(target) !== state) continue
                    refreshPage(owner = scope.owner, target = target) { key, page ->
                        if (searchState(target) === state && accounts.any { it.key == key }) {
                            state.put(key, page, preserveHistory = true)
                        }
                    }
                }
                client.scheduleDownload()
                if (
                    current === originalState &&
                        folder == originalFolder &&
                        search == scope &&
                        reader == null &&
                        draft == null
                )
                    onLoaded()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showNotice("Could not refresh mail. Check your connection and account.")
            } finally {
                refreshing = false
            }
        }
    }

    internal suspend fun folderCatalog(key: String) = client.folderCatalog(key)

    internal fun mapFolders(key: String, catalog: FolderCatalog, overrides: Map<Folder, Folder>) =
        work {
            client.mapFolders(key, catalog, overrides)
            query = ""
            if (selected == key && folder.custom) {
                val assigned = catalog.automatic + overrides
                folder = assigned.entries.firstOrNull { it.value == folder }?.key ?: folder
            }
            resetFolders()
            client.scheduleDownload()
            showNotice("Special folders saved")
            preloadFolders()
            showFolder()
        }

    internal suspend fun cachedFolders(key: String) = client.cachedFolders(key)

    internal suspend fun refreshFolders(key: String) = client.refreshFolders(key)

    fun loadMore() = work { refreshPage(loadMore = true) }

    fun refresh(owner: String? = selected, target: Folder = folder) {
        if (busy) return
        cancelFolderLoad()
        // Keep the displayed mailbox interactive while reading the next one.
        val job =
            viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    showFolder(owner, target)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    showNotice("Could not open ${target.label}.")
                } finally {
                    if (folderLoad === coroutineContext.job) folderLoad = null
                }
            }
        folderLoad = job
        job.start()
    }

    private suspend fun showFolder(owner: String? = selected, target: Folder = folder) {
        val state =
            standard[target]
                ?: if (folder == target && selected == owner) current else FolderState()
        fun display() {
            if (selected != owner || folder != target) {
                query = ""
                hits = null
                searchRelated = emptyList()
                selected = owner
                folder = target
                current = state
            }
        }
        val active = accounts.filter { owner == null || owner == it.key }
        if (!state.loaded(owner)) {
            for (account in active) {
                val page = client.cached(account.key, target) ?: continue
                if (!state.loaded(account.key)) state.put(account.key, page)
            }
        }
        if (!state.loaded(owner))
            refreshPage(owner = owner, target = target) { key, page ->
                state.put(key, page)
                display()
            }
        else {
            display()
            active.forEach { account ->
                val request = account.key to target
                if (!refreshingPages.add(request)) return@forEach
                viewModelScope.launch {
                    try {
                        client.page(account.key, target, 0, notify = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        /* Keep the local copy available offline. */
                    } finally {
                        refreshingPages.remove(request)
                    }
                }
            }
        }
    }

    private suspend fun refreshPage(
        loadMore: Boolean = false,
        owner: String? = selected,
        target: Folder = folder,
        publish: (String, Page) -> Unit = { key, page ->
            current.put(key, page, append = loadMore)
        },
    ) = coroutineScope {
        accounts
            .filter { owner == null || owner == it.key }
            .forEach { account ->
                launch {
                    val key = account.key
                    val cursor = if (loadMore) current.cursor(key) else 0
                    if (loadMore && cursor == 0) return@launch
                    try {
                        val page =
                            if (cursor < 0) client.cached(key, target, -cursor) ?: return@launch
                            else {
                                val fresh = client.page(key, target, cursor)
                                val saved = if (cursor == 0) client.cached(key, target) else null
                                if (
                                    saved != null &&
                                        (saved.before != 0 ||
                                            fresh.before == 0 ||
                                            saved.letters.size > fresh.letters.size)
                                )
                                    saved
                                else fresh
                            }
                        publish(key, page)
                    } catch (e: MailFailure) {
                        showNotice("${account.address} · ${e.message}")
                    }
                }
            }
    }

    internal fun open(conversation: Conversation) = work {
        opening = true
        val session = ReaderSession(conversation)
        reader = session
        readMessage(session, conversation.latest)
    }

    internal fun closeReader() {
        reader?.jobs?.values?.toList()?.forEach { it.cancel() }
        reader = null
        notice = null
    }

    internal fun loadExpanded(session: ReaderSession, letter: Letter) {
        val key = letter.key
        if (
            reader !== session ||
                key in session.bodies ||
                key in session.jobs ||
                (opening && key == opened?.key)
        )
            return
        val job =
            viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    readMessage(session, letter)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.failures[key] = (e as? MailFailure)?.message ?: "Message unavailable"
                } finally {
                    session.jobs.remove(key)
                }
            }
        session.jobs[key] = job
        job.start()
    }

    private suspend fun readMessage(session: ReaderSession, letter: Letter) {
        val prepared = client.read(letter).prepareReader()
        val text = prepared.message
        if (reader !== session) return
        session.bodies[letter.key] = prepared
        // A body saved before calendar support can still be displayed immediately.
        val calendar = if (!text.calendarChecked) text.files.calendarPart() else null
        if (calendar != null) {
            val updated =
                try {
                    val file = client.retrieve(letter, calendar)
                    try {
                        withContext(Dispatchers.IO) { text.withCalendar(file.readText()) }
                    } finally {
                        file.parentFile?.deleteRecursively()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (reader !== session) return
            session.bodies[letter.key] =
                prepared.copy(message = updated ?: text.copy(calendarChecked = true))
            if (updated != null) client.cacheBody(letter, updated)
        }
        if (!letter.seen) mark(listOf(letter), true)
    }

    fun respond(letter: Letter, event: Invitation, choice: ResponseChoice) = work {
        val from = accounts.first { it.key == letter.owner }.address
        val label = choice.label
        val title = event.title
        val request =
            Draft(
                    from,
                    event.organizer,
                    "$label: $title",
                    "$from responded to $title: $label.",
                    letter.parent,
                    references = letter.references,
                )
                .request()
        val result = client.call(letter.owner, request.put("calendar", event.reply(from, choice)))
        showNotice(result.optString("warning", "Response sent"))
    }

    private suspend fun mark(batch: List<Letter>, seen: Boolean) {
        val first = batch.first()
        val request = first.request("seen").put("seen", seen)
        if (batch.size > 1) request.put("additional", JSONArray(batch.drop(1).map { it.uid }))
        client.call(first.owner, request)
        val keys = batch.mapTo(hashSetOf()) { it.key }
        fun List<Letter>.updated() = map { if (it.key in keys) it.copy(seen = seen) else it }
        for (state in folderStates) state.update(first.owner) { it.updated() }
        hits = hits?.updated()
        searchRelated = searchRelated.updated()
        reader?.let { it.messages = it.messages.updated() }
    }

    fun toggle(letter: Letter) = markSelected(listOf(letter), !letter.seen)

    fun markSelected(letters: List<Letter>, seen: Boolean) = work {
        val batches =
            letters
                .filter { it.seen != seen }
                .groupBy { Triple(it.owner, it.folder, it.validity) }
                .values
                .flatMap { it.chunked(256) }
        markBatches(batches, seen, allowUndo = true)
    }

    private suspend fun markBatches(
        batches: List<List<Letter>>,
        seen: Boolean,
        allowUndo: Boolean,
    ) {
        val changed = mutableListOf<List<Letter>>()
        var failure: Exception? = null
        for (batch in batches) {
            try {
                mark(batch, seen)
                changed.add(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
        }
        if (changed.isEmpty()) {
            failure?.let { throw it }
            return
        }
        if (!allowUndo) {
            if (failure != null) showNotice("Some read statuses could not be restored")
            return
        }
        val label =
            if (failure != null) "Some messages could not be updated"
            else if (seen) "Marked read" else "Marked unread"
        showNotice(label) {
            work { markBatches(changed, !seen, allowUndo = false) }
        }
    }

    internal val undoable
        get() = client.undoable

    internal fun undo(move: MoveGroup) = client.undo(move)

    internal fun move(letters: List<Letter>, action: SwipeAction) {
        if (letters.any { !action.availableIn(it.folder) }) return
        move(letters, if (action == SwipeAction.Delete) Folder.Trash else Folder.Archive)
    }

    internal fun move(letters: List<Letter>, destination: Folder) {
        if (
            letters.isEmpty() || letters.any { it.folder == destination || it.key in client.moving }
        )
            return
        cancelFolderLoad()
        client.move(letters, destination)
        if (reader != null) closeReader()
        notice = null
    }

    private val app
        get() = getApplication<Application>()

    fun attach(uris: List<Uri>) = work {
        val current = draft ?: return@work
        drafts.attach(current.files, uris) { files ->
            draft = draft?.copy(files = files)
            flushDraft(false)
        }
    }

    fun download(
        letter: Letter,
        attachment: Attachment,
        save: Uri? = null,
        share: Boolean = false,
    ) = work {
        val file = client.retrieve(letter, attachment)
        if (save == null) {
            if (reader?.contains(letter) == true) app.exportFile(file, attachment, share)
            else file.parentFile?.deleteRecursively()
        } else {
            try {
                withContext(Dispatchers.IO) {
                    val stream =
                        app.contentResolver.openOutputStream(save)
                            ?: throw MailFailure("Cannot save attachment.")
                    stream.use { out -> file.inputStream().use { it.copyTo(out) } }
                }
                showNotice("Attachment saved")
            } finally {
                file.parentFile?.deleteRecursively()
            }
        }
    }

    fun showEmbedded(letter: Letter, message: MessageBody) = work {
        val images = message.files.filter { it.embedded }
        if (images.sumOf { it.size } > INLINE_LIMIT)
            throw MailFailure("Embedded images exceed 8 MiB. Open them individually.")
        val inline = mutableMapOf<String, String>()
        for (image in images) {
            if (reader?.contains(letter) != true) return@work
            val file = client.retrieve(letter, image)
            try {
                inline[image.cid] =
                    withContext(Dispatchers.IO) {
                        "data:${image.mime};base64," +
                            Base64.getEncoder().encodeToString(file.readBytes())
                    }
            } finally {
                file.parentFile?.deleteRecursively()
            }
        }
        val prepared = message.copy(inline = inline).prepareReader()
        reader?.bodies?.set(letter.key, prepared)
    }

    fun reply(letter: Letter, all: Boolean = false) = work {
        val session = reader?.takeIf { it.contains(letter) } ?: return@work
        val fresh = if (all) client.withRecipients(letter) else letter
        if (reader !== session) return@work
        val reply =
            if (all) Draft.replyAll(fresh, accounts.map { it.key }) else Draft.replyTo(fresh)
        if (reply.to.isBlank()) throw MailFailure("No other recipients to reply to.")
        if (all) session.messages = session.messages.map { if (it.key == fresh.key) fresh else it }
        val message =
            try {
                session.bodies[letter.key]?.message ?: client.read(letter)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        if (reader !== session) return@work
        draft = message?.let { reply.withReplyQuote(fresh, it, date(fresh.time, true)) } ?: reply
        if (message == null) showNotice("Could not load the original message to quote.")
    }

    fun send(message: Draft) = work {
        if (message.files.size + message.forwarded.size > 32)
            throw MailFailure("Choose at most 32 files.")
        if (sendDelay != SendDelay.Off) {
            val window = SendWindow(sendDelay.seconds)
            sendWindow = window
            try {
                if (!window.awaitSend()) return@work
            } finally {
                sendWindow = null
            }
        }
        val key = draftKey
        if (changed) saveDraft(key, message)
        val result =
            drafts.withPrepared(message.restoreCopies(drafts.saved[key]?.message)) { ready ->
                // Once the server can accept the message, clearing the editor must
                // not cancel the successful response on its way back from IO.
                withContext(NonCancellable) {
                    val sent = client.submit(ready)
                    draft = null
                    try {
                        drafts.delete(key)
                        showNotice(sent.optString("warning", "Sent"))
                    } catch (_: Exception) {
                        showNotice("Sent, but the draft could not be removed.")
                    }
                    sent
                }
            }
        val id = result.optString("messageId")
        if (threaded && id.isNotBlank()) refreshSent(message, id)
    }

    private fun refreshSent(draft: Draft, id: String) {
        val session = reader
        viewModelScope.launch {
            try {
                val sent = client.page(draft.from, Folder.Sent, 0, notify = true)
                if (
                    session == null ||
                        reader !== session ||
                        draft.parent.isBlank() ||
                        session.conversation.anchor.owner != draft.from
                )
                    return@launch
                val copy = sent.letters.firstOrNull { it.parent == id } ?: return@launch
                if (session.contains(copy)) return@launch
                session.messages = (session.messages + copy).sortedWith(newestFirst.reversed())
                session.expanded[copy.key] = true
                loadExpanded(session, copy)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Sending succeeded. The normal header sync will pick up the copy later.
            }
        }
    }
}
