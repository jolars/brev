package co.jolars.brev

import android.app.Application
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationService
import org.json.JSONObject

// The job service and the UI share account updates, including rotated Outlook tokens.
internal class MailClient(
    private val app: Application,
    private val store: AccountStore,
    private val execute: (Account, String, JSONObject) -> JSONObject,
    private val schedule: (Set<FetchInterval>) -> Unit = {},
) {
    companion object {
        private var instance: MailClient? = null

        fun shared(app: Application) =
            instance
                ?: MailClient(app, AccountStore(app), MailEngine::execute) {
                        scheduleFetch(app, it)
                    }
                    .also { instance = it }
    }

    private val storage = Mutex()
    private val requests = mutableMapOf<String, Mutex>()
    private var loaded = false
    private var inbox = JSONObject()
    val updates = MutableSharedFlow<String>()
    var accounts by mutableStateOf(emptyList<Account>())
        private set

    var settings by mutableStateOf(FetchSettings())
        private set

    suspend fun load() = storage.withLock {
        if (loaded) return@withLock
        val saved = withContext(Dispatchers.IO) { store.load() to store.loadFetch() }
        accounts = saved.first
        settings = saved.second
        inbox =
            withContext(Dispatchers.IO) {
                runCatching { store.loadInbox() }.getOrDefault(JSONObject())
            }
        loaded = true
    }

    fun reconcile() = schedule(settings.schedules(accounts.map { it.key }).keys)

    suspend fun configure(value: FetchSettings) = storage.withLock {
        withContext(Dispatchers.IO) { store.saveFetch(value) }
        settings = value
        val disabled = accounts.filter { settings.interval(it.key) == FetchInterval.Manual }
        if (disabled.any { inbox.has(it.key) }) {
            disabled.forEach { inbox.remove(it.key) }
            saveInbox()
        }
        reconcile()
    }

    private suspend fun persist(value: List<Account>) {
        withContext(Dispatchers.IO) { store.save(value) }
        accounts = value
    }

    suspend fun replace(key: String, account: Account?) =
        lock(key).withLock {
            storage.withLock {
                val remaining = accounts.filterNot { it.key == key }
                if (inbox.remove(key) != null) saveInbox()
                if (account == null && key in settings.overrides) {
                    val updated = settings.copy(overrides = settings.overrides - key)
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
                val updated = Account(account.provider, account.address, account.login, secret)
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

    suspend fun check(account: Account) =
        Page.parse(account.key, Folder.Inbox, request(account, listRequest(Folder.Inbox, 0), false))

    private fun listRequest(folder: Folder, before: Int) =
        JSONObject().put("op", "list").put("folder", folder.name).put("before", before)

    private fun lock(key: String) = requests.getOrPut(key) { Mutex() }

    suspend fun call(key: String, payload: JSONObject) =
        lock(key).withLock {
            val result = request(accounts.first { it.key == key }, payload)
            storage.withLock {
                if (inbox.optJSONObject(key)?.getJSONObject("page")?.applyChange(payload) == true)
                    saveInbox()
            }
            result
        }

    private suspend fun saveInbox() =
        withContext(Dispatchers.IO) {
            store.saveInbox(inbox)
        }

    fun cached(key: String, freshOnly: Boolean = false): Page? {
        val interval = settings.interval(key)
        if (interval == FetchInterval.Manual) return null
        val entry = inbox.optJSONObject(key) ?: return null
        val age = System.currentTimeMillis() - entry.optLong("time")
        if (freshOnly && age !in 0 until interval.millis) return null
        return Page.parse(key, Folder.Inbox, entry.getJSONObject("page"))
    }

    suspend fun page(
        key: String,
        folder: Folder,
        before: Int,
        scheduled: FetchInterval? = null,
    ): Page =
        lock(key).withLock {
            val account = accounts.first { it.key == key }
            if (scheduled != null && settings.interval(key) != scheduled)
                throw MailFailure("Schedule changed.")
            val response = request(account, listRequest(folder, before))
            val page = Page.parse(key, folder, response)
            if (folder == Folder.Inbox && before == 0)
                storage.withLock {
                    if (
                        settings.interval(key) != FetchInterval.Manual &&
                            accounts.any { it.key == key }
                    ) {
                        inbox.put(
                            key,
                            JSONObject()
                                .put("time", System.currentTimeMillis())
                                .put("page", response),
                        )
                        saveInbox()
                        if (scheduled != null) updates.emit(key)
                    }
                }
            page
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
