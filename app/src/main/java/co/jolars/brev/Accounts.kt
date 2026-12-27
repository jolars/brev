package co.jolars.brev

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.net.toUri
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import net.openid.appauth.*
import org.json.JSONArray
import org.json.JSONObject

class AccountStore(context: Context, name: String = "accounts") {
    private val file = AtomicFile(File(context.noBackupFilesDir, name))
    private val settings = AtomicFile(File(context.noBackupFilesDir, "$name.fetch"))
    private val trusted = AtomicFile(File(context.noBackupFilesDir, "$name.images"))
    private val inbox = AtomicFile(File(context.noBackupFilesDir, "$name.inbox"))
    internal val cache =
        MailCache(
            File(context.noBackupFilesDir, "$name.mail"),
            { read(AtomicFile(it)) },
            { target, value -> write(AtomicFile(target), value) },
        )
    private val alias = "brev.$name"
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                generateKey()
            }
    }

    fun load(): List<Account> = JSONArray(read(file) ?: "[]").objects().map { Account.parse(it) }

    fun save(accounts: List<Account>) =
        write(file, JSONArray(accounts.map { it.json() }).toString())

    internal fun loadImageTrust() = ImageTrust.parse(JSONObject(read(trusted) ?: "{}"))

    internal fun saveImageTrust(value: ImageTrust) = write(trusted, value.json().toString())

    internal fun loadFetch() = FetchSettings.parse(JSONObject(read(settings) ?: "{}"))

    internal fun saveFetch(value: FetchSettings) = write(settings, value.json().toString())

    internal fun loadInbox() = JSONObject(read(inbox) ?: "{}")

    internal fun saveInbox(data: JSONObject) {
        try {
            if (data.length() == 0) inbox.delete() else write(inbox, data.toString())
        } catch (_: Exception) {
            // A cache write failure must not turn a successful server move into a failed move.
            inbox.delete()
        }
    }

    private fun read(file: AtomicFile): String? {
        if (!file.baseFile.exists()) return null
        val data = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        val bytes = cipher.doFinal(data, 12, data.size - 12)
        return bytes.decodeToString()
    }

    private fun write(file: AtomicFile, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val data = value.encodeToByteArray()
        val encrypted = cipher.iv + cipher.doFinal(data)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}

internal const val OUTLOOK_REDIRECT_URI = "${BuildConfig.APPLICATION_ID}://auth/oauth2redirect"

object Outlook {
    private const val base = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    private val config =
        AuthorizationServiceConfiguration("$base/authorize".toUri(), "$base/token".toUri())
    val redirect = OUTLOOK_REDIRECT_URI.toUri()

    fun request(clientId: String, address: String): AuthorizationRequest =
        AuthorizationRequest.Builder(config, clientId, ResponseTypeValues.CODE, redirect)
            .setLoginHint(address)
            .setScopes(
                "offline_access",
                "https://outlook.office.com/IMAP.AccessAsUser.All",
                "https://outlook.office.com/SMTP.Send",
            )
            .build()

    suspend fun exchange(service: AuthorizationService, response: AuthorizationResponse): String =
        suspendCoroutine { continuation ->
            service.performTokenRequest(response.createTokenExchangeRequest()) { token, error ->
                if (token?.accessToken == null || error != null) {
                    continuation.resumeWithException(
                        MailFailure("Microsoft sign-in failed. Check your client ID.")
                    )
                } else {
                    val state = AuthState(response, token, null)
                    continuation.resume(state.jsonSerializeString())
                }
            }
        }

    suspend fun access(service: AuthorizationService, state: AuthState): String =
        suspendCoroutine { continuation ->
            state.performActionWithFreshTokens(service) { accessToken, _, error ->
                if (accessToken == null || error != null) {
                    continuation.resumeWithException(
                        MailFailure(
                            "Please add your Outlook account again to sign in.",
                            retryable = error?.cause is java.io.IOException,
                        )
                    )
                } else continuation.resume(accessToken)
            }
        }
}
