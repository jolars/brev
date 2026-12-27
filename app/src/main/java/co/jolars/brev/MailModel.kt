package co.jolars.brev

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import org.json.JSONObject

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

    val fetchSettings
        get() = client.settings

    fun setFetchSettings(value: FetchSettings) = work { client.configure(value) }

    var selected by mutableStateOf<String?>(null)
        private set

    var folder by mutableStateOf(Folder.Inbox)
        private set

    var letters by mutableStateOf(emptyList<Letter>())
        private set

    private var older by mutableStateOf(emptyMap<String, Int>())
    val more
        get() = older.values.any { it > 0 }

    var busy by mutableStateOf(false)
        private set

    var refreshing by mutableStateOf(false)
        private set

    var accountsLoaded by mutableStateOf(false)
        private set

    var notice by mutableStateOf<String?>(null)
    var adding by mutableStateOf(false)
    var opened by mutableStateOf<Letter?>(null)
    var body by mutableStateOf<String?>(null)
    var draft by mutableStateOf<Draft?>(null)
    var query by mutableStateOf("")

    init {
        viewModelScope.launch {
            client.updates.collect { key ->
                launch {
                    snapshotFlow { busy }.first { !it }
                    if (folder == Folder.Inbox && (selected == null || selected == key)) {
                        client.cached(key)?.let { page ->
                            applyPages(
                                mapOf(key to page.withHistory(letters, older[key] ?: page.before))
                            )
                        }
                    }
                }
            }
        }
        loadAccounts()
    }

    private fun scheduleFetches() {
        try {
            client.reconcile()
        } catch (e: MailFailure) {
            notice = e.message
        }
    }

    fun loadAccounts() = work {
        client.load()
        accountsLoaded = true
        scheduleFetches()
        if (accounts.isNotEmpty()) {
            applyPages(
                accounts
                    .mapNotNull { account ->
                        client.cached(account.key)?.let { account.key to it }
                    }
                    .toMap()
            )
            refreshPage(initial = true)
        }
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
                notice = e.message
            } catch (_: Exception) {
                notice = "Could not complete the request. Check your connection and account."
            } finally {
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
            notice = "Microsoft sign-in was not completed."
            return
        }
        work {
            val state = Outlook.exchange(auth, response)
            addAccount(Account(Provider.Outlook, expected.first, expected.first, state))
        }
    }

    fun connect(account: Account) = work { addAccount(account) }

    private suspend fun addAccount(account: Account) {
        val first = client.check(account)
        client.replace(account.key, account)
        scheduleFetches()
        selected = account.key
        folder = Folder.Inbox
        letters = first.letters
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
        letters = emptyList()
        older = emptyMap()
        if (accounts.isNotEmpty()) refreshPage()
    }

    fun refreshCurrentFolder(onLoaded: () -> Unit) =
        work(isRefresh = true) {
            refreshPage()
            onLoaded()
        }

    fun refresh(owner: String? = selected, target: Folder = folder, loadMore: Boolean = false) =
        work {
            if (selected != owner || folder != target) {
                query = ""
                letters = emptyList()
                older = emptyMap()
            }
            selected = owner
            folder = target
            refreshPage(loadMore)
        }

    private suspend fun refreshPage(loadMore: Boolean = false, initial: Boolean = false) =
        coroutineScope {
            val active = accounts.filter {
                (!initial || client.cached(it.key, freshOnly = true) == null) &&
                    (selected == null || it.key == selected) &&
                    (!loadMore || (older[it.key] ?: 0) > 0)
            }
            val results =
                active
                    .map { account ->
                        async {
                            try {
                                account.key to
                                    client.page(
                                        account.key,
                                        folder,
                                        if (loadMore) older.getValue(account.key) else 0,
                                    )
                            } catch (e: MailFailure) {
                                notice = "${account.address} · ${e.message}"
                                null
                            }
                        }
                    }
                    .awaitAll()
                    .filterNotNull()
                    .toMap()
            applyPages(results, loadMore)
        }

    private fun applyPages(results: Map<String, Page>, loadMore: Boolean = false) {
        val previous = if (loadMore) letters else letters.filterNot { it.owner in results }
        letters =
            (previous + results.values.flatMap { it.letters })
                .distinctBy { it.key }
                .sortedByDescending { it.time }
        older = older + results.mapValues { it.value.before }
    }

    fun open(letter: Letter) = work {
        opened = letter
        body = null
        val text = client.call(letter.owner, letter.request("open")).getString("body")
        if (opened?.key != letter.key) return@work
        body = text
        if (!letter.seen) mark(letter, true)
    }

    private suspend fun mark(letter: Letter, seen: Boolean) {
        client.call(letter.owner, letter.request("seen").put("seen", seen))
        letters = letters.map { if (it.key == letter.key) it.copy(seen = seen) else it }
        if (opened?.key == letter.key) opened = letter.copy(seen = seen)
    }

    fun toggle(letter: Letter) = work { mark(letter, !letter.seen) }

    fun move(letter: Letter, action: SwipeAction) = work {
        if (!action.availableIn(letter.folder)) return@work
        client.call(letter.owner, letter.request(action.name.lowercase()))
        letters = letters.filterNot { it.key == letter.key }
        opened = null
        body = null
        notice = if (action == SwipeAction.Archive) "Archived" else "Moved to Trash"
    }

    fun send(message: Draft) = work {
        val result = client.call(message.from, message.request())
        draft = null
        notice = result.optString("warning", "Sent")
    }
}
