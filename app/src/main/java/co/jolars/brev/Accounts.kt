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
    private val draftIndex = AtomicFile(File(context.noBackupFilesDir, "$name.drafts"))
    internal val draftFiles = File(context.noBackupFilesDir, "$name.attachments")

    internal fun loadDrafts() =
        JSONArray(read(draftIndex) ?: "[]").objects().map { SavedDraft.parse(it) }

    internal fun saveDrafts(rows: Collection<SavedDraft>) =
        write(draftIndex, JSONArray(rows.map { it.json() }).toString())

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

    private fun read(file: AtomicFile) = decrypt(file)?.decodeToString()

    private fun decrypt(file: AtomicFile): ByteArray? {
        if (!file.baseFile.exists()) return null
        val data = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        val bytes = cipher.doFinal(data, 12, data.size - 12)
        return bytes
    }

    private fun write(file: AtomicFile, value: String) = encrypt(file, value.encodeToByteArray())

    private fun encrypt(file: AtomicFile, data: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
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

    // Authenticate each chunk independently to bound the Keystore's memory use.
    internal fun keepFile(
        file: SelectedFile,
        input: java.io.InputStream,
        limit: Long,
    ): SelectedFile {
        val id = java.util.UUID.randomUUID().toString()
        val directory = File(draftFiles, id)
        check(directory.mkdirs())
        try {
            var total = 0L
            var index = 0
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                val chunk = if (count == buffer.size) buffer else buffer.copyOf(count)
                total += count
                if (total > limit) throw MailFailure("Attachments exceed 20 MiB.")
                encrypt(AtomicFile(File(directory, index++.toString())), chunk)
            }
            return file.copy(blob = id, size = total)
        } catch (e: Exception) {
            directory.deleteRecursively()
            throw e
        }
    }

    internal fun restoreFile(file: SelectedFile, output: java.io.OutputStream, limit: Long): Long {
        val directory = File(draftFiles, java.util.UUID.fromString(file.blob).toString())
        val size = requireNotNull(file.size)
        if (!directory.exists() || size > limit) throw MailFailure("Cannot restore the attachment.")
        var total = 0L
        var index = 0
        while (total < size) {
            val chunk = requireNotNull(decrypt(AtomicFile(File(directory, index++.toString()))))
            check(chunk.isNotEmpty() && total + chunk.size <= size)
            output.write(chunk)
            total += chunk.size
        }
        return total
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
