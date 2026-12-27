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
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import org.json.JSONObject

internal class MailNotice(val text: String, val undo: (() -> Unit)? = null)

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

    fun setFetchSettings(value: FetchSettings) = work { client.configure(value) }

    internal suspend fun recentRecipients(owner: String) =
        listOf(Folder.Sent, Folder.Inbox, Folder.Archive)
            .flatMap { client.cached(owner, it)?.letters.orEmpty() }
            .sortedByDescending { it.time }
            .map { Recipient(it.name, it.address) }

    var selected by mutableStateOf<String?>(null)
        private set

    var folder by mutableStateOf(Folder.Inbox)
        private set

    private var rows by mutableStateOf(emptyList<Letter>())

    private var older by mutableStateOf(emptyMap<String, Int>())
    val more
        get() = older.values.any { it > 0 }

    var busy by mutableStateOf(false)
        private set

    var refreshing by mutableStateOf(false)
        private set

    var accountsLoaded by mutableStateOf(false)
        private set

    internal var notice by mutableStateOf<MailNotice?>(null)

    internal fun showNotice(text: String?, undo: (() -> Unit)? = null) {
        notice = text?.let { MailNotice(it, undo) }
    }

    var adding by mutableStateOf(false)
    var opened by mutableStateOf<Letter?>(null)
    internal var body by mutableStateOf<ReaderBody?>(null)
    internal var opening by mutableStateOf(false)
        private set

    private var currentDraft by mutableStateOf<Draft?>(null)
    var draft: Draft?
        get() = currentDraft
        set(value) {
            if ((currentDraft == null) != (value == null)) notice = null
            currentDraft = value
        }

    internal fun discardDraft() {
        val discarded = draft ?: return
        draft = null
        showNotice("Draft discarded") { draft = discarded }
    }

    internal fun removeAttachment(updated: Draft) {
        val previous = draft ?: return
        draft = updated
        showNotice("Attachment removed") {
            draft = draft?.copy(files = previous.files, forwarded = previous.forwarded)
        }
    }

    var query by mutableStateOf("")

    private var hits by mutableStateOf<List<Letter>?>(null)

    internal fun mailboxRows(exiting: Set<String>): List<Letter> {
        val term = query.trim()
        val candidates =
            if (term.isEmpty()) rows
            else (rows.filter { it.matches(term) } + hits.orEmpty()).distinctBy { it.key }
        return candidates.filterNot { it.key in client.moving && it.key !in exiting }
    }

    init {
        viewModelScope.launch {
            client.results.collect { (move, error) ->
                if (error != null) showNotice(error)
                else {
                    rows = rows.filterNot { it.key == move.key }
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
            snapshotFlow { Triple(query.trim(), folder, selected) }
                .collectLatest { (term, target, owner) ->
                    hits = null
                    if (term.isNotEmpty()) {
                        delay(200)
                        hits =
                            accounts
                                .filter { owner == null || owner == it.key }
                                .flatMap {
                                    client.cached(it.key, target, search = term)?.letters.orEmpty()
                                }
                                .sortedByDescending { it.time }
                    }
                }
        }
        viewModelScope.launch {
            client.updates.collect { (key, target) ->
                launch {
                    snapshotFlow { busy }.first { !it }
                    if (target != folder || (selected != null && selected != key)) return@launch
                    val page = client.cached(key, target) ?: return@launch
                    if (!busy && folder == target && (selected == null || selected == key)) {
                        applyPages(mapOf(key to page.withHistory(rows, older[key] ?: page.before)))
                    }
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
        if (accounts.isNotEmpty()) showFolder()
    }

    override fun onCleared() {
        if (service.isInitialized()) auth.dispose()
    }

    private fun work(isRefresh: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        refreshing = isRefresh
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
                refreshing = false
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
        rows = first.letters
        older = mapOf(account.key to first.before)
        query = ""
        adding = false
    }

    fun remove(account: Account) = work {
        client.replace(account.key, null)
        scheduleFetches()
        selected = null
        folder = Folder.Inbox
        query = ""
        rows = emptyList()
        older = emptyMap()
        if (accounts.isNotEmpty()) showFolder()
    }

    fun refreshCurrentFolder(onLoaded: () -> Unit) =
        work(isRefresh = true) {
            refreshPage()
            client.scheduleDownload()
            onLoaded()
        }

    internal suspend fun cachedFolders(key: String) = client.cachedFolders(key)

    internal suspend fun refreshFolders(key: String) = client.refreshFolders(key)

    fun refresh(owner: String? = selected, target: Folder = folder, loadMore: Boolean = false) =
        work {
            if (selected != owner || folder != target) {
                query = ""
                rows = emptyList()
                older = emptyMap()
            }
            selected = owner
            folder = target
            if (loadMore) refreshPage(true) else showFolder()
        }

    private suspend fun showFolder() {
        val active = accounts.filter { selected == null || selected == it.key }
        val cached =
            active
                .mapNotNull { account ->
                    client.cached(account.key, folder)?.let { account.key to it }
                }
                .toMap()
        applyPages(cached)
        if (cached.isEmpty()) refreshPage()
        else {
            val target = folder
            active.forEach { account ->
                viewModelScope.launch {
                    try {
                        client.page(account.key, target, 0, notify = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        /* Keep the local copy available offline. */
                    }
                }
            }
        }
    }

    private suspend fun refreshPage(loadMore: Boolean = false) = coroutineScope {
        accounts
            .filter { selected == null || selected == it.key }
            .forEach { account ->
                launch {
                    val key = account.key
                    val cursor = if (loadMore) older[key] ?: 0 else 0
                    if (loadMore && cursor == 0) return@launch
                    try {
                        val page =
                            if (cursor < 0) client.cached(key, folder, -cursor) ?: return@launch
                            else {
                                val fresh = client.page(key, folder, cursor)
                                val saved = if (cursor == 0) client.cached(key, folder) else null
                                if (
                                    saved != null &&
                                        (saved.before != 0 ||
                                            fresh.before == 0 ||
                                            saved.letters.size > fresh.letters.size)
                                )
                                    saved
                                else fresh
                            }
                        applyPages(mapOf(key to page), loadMore)
                    } catch (e: MailFailure) {
                        showNotice("${account.address} · ${e.message}")
                    }
                }
            }
    }

    private fun applyPages(results: Map<String, Page>, loadMore: Boolean = false) {
        val previous = if (loadMore) rows else rows.filterNot { it.owner in results }
        rows =
            (previous + results.values.flatMap { it.letters })
                .distinctBy { it.key }
                .sortedByDescending { it.time }
        older = older + results.mapValues { it.value.before }
    }

    fun open(letter: Letter) = work {
        opening = true
        opened = letter
        body = null
        val prepared = client.read(letter).prepareReader()
        val text = prepared.message
        if (opened?.key != letter.key) return@work
        body = prepared
        if (!letter.seen) mark(letter, true)
        val calendar =
            text.files.firstOrNull { it.mime == "text/calendar" || it.name.endsWith(".ics", true) }
        if (calendar != null && calendar.size <= 512 * 1024 && opened?.key == letter.key) {
            val file = retrieve(letter, calendar)
            try {
                val invitation =
                    withContext(Dispatchers.IO) {
                        runCatching { parseInvitation(file.readText()) }.getOrNull()
                    }
                if (opened?.key == letter.key)
                    body = prepared.copy(message = text.copy(invitation = invitation))
            } finally {
                file.parentFile?.deleteRecursively()
            }
        }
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
                )
                .request()
        val result = client.call(letter.owner, request.put("calendar", event.reply(from, choice)))
        showNotice(result.optString("warning", "Response sent"))
    }

    private suspend fun mark(letter: Letter, seen: Boolean) {
        client.call(letter.owner, letter.request("seen").put("seen", seen))
        rows = rows.map { if (it.key == letter.key) it.copy(seen = seen) else it }
        hits = hits?.map { if (it.key == letter.key) it.copy(seen = seen) else it }
        if (opened?.key == letter.key) opened = letter.copy(seen = seen)
    }

    fun toggle(letter: Letter) = work {
        mark(letter, !letter.seen)
        showNotice(if (letter.seen) "Marked unread" else "Marked read") {
            work { mark(letter, letter.seen) }
        }
    }

    internal val undoable
        get() = client.undoable

    internal fun undo(move: Move) = client.undo(move)

    fun move(letter: Letter, action: SwipeAction) {
        if (!action.availableIn(letter.folder) || letter.key in client.moving) return
        client.move(letter, action)
        if (opened?.key == letter.key) {
            opened = null
            body = null
        }
        notice = null
    }

    private val app
        get() = getApplication<Application>()

    fun attach(uris: List<Uri>) = work {
        val current = draft ?: return@work
        val files =
            withContext(Dispatchers.IO) {
                val added = uris.distinct().filterNot { uri -> current.files.any { it.uri == uri } }
                if (added.size + current.files.size > 32)
                    throw MailFailure("Choose at most 32 files.")
                val all = current.files + added.map { app.selectedFile(it) }
                if (all.sumOf { (it.size ?: 0L).coerceAtMost(UPLOAD_LIMIT + 1) } > UPLOAD_LIMIT)
                    throw MailFailure("Attachments exceed 20 MiB.")
                all
            }
        draft = current.copy(files = files)
    }

    private suspend fun retrieve(letter: Letter, attachment: Attachment): File {
        val folder = File(app.cacheDir, "exports/${UUID.randomUUID()}")
        val file = File(folder, safeName(attachment.name))
        try {
            withContext(Dispatchers.IO) { check(folder.mkdirs()) }
            client.call(
                letter.owner,
                letter
                    .request("attachment")
                    .put("section", attachment.section)
                    .put("destination", file.absolutePath),
            )
            return file
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
    }

    fun download(
        letter: Letter,
        attachment: Attachment,
        save: Uri? = null,
        share: Boolean = false,
    ) = work {
        val file = retrieve(letter, attachment)
        if (save == null) {
            if (opened?.key == letter.key) app.exportFile(file, attachment, share)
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
            if (opened?.key != letter.key) return@work
            val file = retrieve(letter, image)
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
        if (opened?.key == letter.key) body = prepared
    }

    fun replyAll(letter: Letter) = work {
        val fresh = client.withRecipients(letter)
        if (opened?.key != letter.key) return@work
        val reply = Draft.replyAll(fresh, accounts.map { it.key })
        if (reply.to.isBlank()) throw MailFailure("No other recipients to reply to.")
        opened = fresh
        draft = reply
    }

    fun send(message: Draft) = work {
        if (message.files.size + message.forwarded.size > 32)
            throw MailFailure("Choose at most 32 files.")
        val result =
            app.withUploads(message.files) { files ->
                val temporary = mutableListOf<File>()
                try {
                    var remaining = UPLOAD_LIMIT
                    for (attachment in message.forwarded) {
                        if (attachment.size > DOWNLOAD_LIMIT)
                            throw MailFailure("Remove oversized attachments before forwarding.")
                        val file = retrieve(requireNotNull(message.forwardSource), attachment)
                        temporary.add(file)
                        remaining -= file.length()
                        if (remaining < 0) throw MailFailure("Attachments exceed 20 MiB.")
                        files.put(
                            JSONObject()
                                .put("path", file.absolutePath)
                                .put("name", attachment.name)
                                .put("mime", attachment.mime)
                        )
                    }
                    client.call(message.from, message.request(files))
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        temporary.forEach { it.parentFile?.deleteRecursively() }
                    }
                }
            }
        draft = null
        showNotice(result.optString("warning", "Sent"))
    }
}
