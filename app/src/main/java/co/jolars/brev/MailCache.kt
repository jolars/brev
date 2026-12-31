package co.jolars.brev

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

internal fun List<Attachment>.calendarPart() =
    firstOrNull { it.mime == "text/calendar" || it.name.endsWith(".ics", true) }
        ?.takeIf { it.size <= 512 * 1024 }

data class MessageBody(
    val text: String,
    val html: String? = null,
    val files: List<Attachment> = emptyList(),
    val inline: Map<String, String> = emptyMap(),
    val invitation: Invitation? = null,
    val calendarChecked: Boolean = invitation != null,
) {
    internal fun withCalendar(raw: String) =
        copy(
            invitation = runCatching { parseInvitation(raw) }.getOrNull(),
            calendarChecked = true,
        )

    fun encode(): String {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).bufferedWriter().use {
            it.write(
                JSONObject()
                    .put("body", text)
                    .put("html", html)
                    .put("files", JSONArray(files.map { file -> file.json() }))
                    .put("invitation", invitation?.json())
                    .put("calendarChecked", calendarChecked)
                    .toString()
            )
        }
        return PREFIX + Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    companion object {
        private const val PREFIX = "\u0000brev-body-1:"

        fun parse(json: JSONObject): MessageBody {
            val body =
                MessageBody(
                    json.getString("body"),
                    json.optString("html").takeIf { it.isNotBlank() },
                    json.optJSONArray("files")?.objects()?.map { Attachment.parse(it) }.orEmpty(),
                    invitation = json.optJSONObject("invitation")?.let(Invitation::fromJson),
                    calendarChecked = json.optBoolean("calendarChecked"),
                )
            return if (json.has("calendar")) body.withCalendar(json.getString("calendar")) else body
        }

        fun decode(value: String): MessageBody {
            if (!value.startsWith(PREFIX)) return MessageBody(value)
            val bytes = Base64.getDecoder().decode(value.removePrefix(PREFIX))
            val json = GZIPInputStream(bytes.inputStream()).bufferedReader().use { it.readText() }
            return parse(JSONObject(json))
        }
    }
}

enum class Retention(val days: Int, val label: String) {
    OnDemand(0, "On demand"),
    Month(30, "30 days"),
    Quarter(90, "90 days"),
    Year(365, "One year"),
    All(-1, "All mail");

    fun includes(seconds: Long, now: Long = System.currentTimeMillis() / 1000) =
        this == All || (days > 0 && seconds > 0 && seconds >= now - days * 86400L)
}

internal data class BodyTarget(val uid: Long, val date: Long, val size: Long)

internal fun batches(targets: List<BodyTarget>): List<List<BodyTarget>> {
    val result = mutableListOf<List<BodyTarget>>()
    var batch = mutableListOf<BodyTarget>()
    var bytes = 0L
    for (item in targets) {
        if (batch.isNotEmpty() && (batch.size == 16 || bytes + item.size > 8388608L)) {
            result.add(batch)
            batch = mutableListOf()
            bytes = 0
        }
        batch.add(item)
        bytes += item.size
    }
    if (batch.isNotEmpty()) result.add(batch)
    return result
}

// Each encrypted block covers a stable range of 256 UIDs. New arrivals don't shift older pages.
internal class MailCache(
    private val root: File,
    private val read: (File) -> String?,
    private val save: (File, String) -> Unit,
) {
    private fun hash(key: String) =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") {
            "%02x".format(it)
        }

    private fun account(key: String) = File(root, hash(key))

    private fun folder(key: String, folder: Folder) =
        File(account(key), if (folder.custom) hash(folder.name) else folder.name)

    fun folders(key: String): List<Folder> {
        val names = JSONArray(read(File(account(key), "folders")) ?: "[]")
        return List(names.length()) { Folder.valueOf("imap:" + names.getString(it)) }
            .distinct()
            .sortedBy { it.label.lowercase() }
    }

    fun saveFolders(key: String, names: JSONArray) =
        save(File(account(key), "folders"), names.toString())

    private fun current(key: String, folder: Folder) =
        folder(key, folder).listFiles()?.singleOrNull { it.isDirectory }

    private fun directory(key: String, folder: Folder, validity: Long): File {
        val parent = folder(key, folder)
        val dir = File(parent, validity.toString())
        if (!dir.exists()) {
            links.clear()
            check(parent.deleteRecursively() || !parent.exists())
            check(dir.mkdirs())
        }
        return dir
    }

    fun moves(key: String): List<Move> =
        JSONArray(read(File(account(key), "moves")) ?: "[]").objects().map { Move.parse(key, it) }

    fun saveMoves(key: String, queue: List<Move>) {
        val file = File(account(key), "moves")
        if (queue.isEmpty()) check(!file.exists() || file.delete())
        else save(file, JSONArray(queue.map { it.request() }).toString())
    }

    fun invalidate(key: String, folders: Set<Folder>) {
        links.clear()
        for (target in folders) {
            val dir = folder(key, target)
            check(!dir.exists() || dir.deleteRecursively())
        }
    }

    fun remove(key: String) {
        links.clear()
        account(key).deleteRecursively()
    }

    private fun blocks(dir: File) =
        dir.listFiles()
            .orEmpty()
            .filter { it.name.endsWith(".headers") }
            .sortedByDescending { it.nameWithoutExtension.toLong() }

    private fun block(dir: File, uid: Long) = File(dir, "${uid / 256}.headers")

    private fun rows(file: File): List<JSONObject> =
        try {
            JSONArray(read(file) ?: "[]").objects()
        } catch (_: Exception) {
            // Leave unreadable blocks eligible for download on the next inventory.
            emptyList()
        }

    // Keep only identifiers in memory for older blocks. Fetch full rows only for
    // conversations represented in the current page or search results.
    private val links = mutableMapOf<File, Map<Long, List<String>>>()

    fun threadBlocks(key: String, folder: Folder) = current(key, folder)?.let(::blocks).orEmpty()

    fun threadLinks(file: File) =
        links.getOrPut(file) {
            rows(file).associate { row ->
                val ids =
                    row.threadReferences() +
                        listOfNotNull(row.optString("parent").takeIf { it.isNotBlank() })
                row.getLong("uid") to ids
            }
        }

    fun related(key: String, folder: Folder, file: File, ids: Set<Long>): List<Letter> {
        if (current(key, folder) != file.parentFile) return emptyList()
        val matches = rows(file).filter { it.getLong("uid") in ids }
        return Page.parse(
                key,
                folder,
                JSONObject().put("messages", JSONArray(matches)).put("before", 0),
            )
            .letters
    }

    private fun write(file: File, rows: List<JSONObject>) {
        links.remove(file)
        if (rows.isEmpty()) file.delete()
        else
            save(
                file,
                JSONArray(rows.sortedByDescending { it.getLong("uid") }).toString(),
            )
    }

    fun put(key: String, folder: Folder, data: JSONObject, newest: Boolean = false) {
        val items = data.getJSONArray("messages").objects()
        if (newest && data.getInt("before") == 0) {
            val validity =
                items.firstOrNull()?.getLong("validity") ?: current(key, folder)?.name?.toLong()
            if (validity != null) reconcile(key, folder, validity, items.map { it.getLong("uid") })
        }
        if (items.isEmpty()) {
            if (folder.custom && newest) current(key, folder)?.let { File(it, "before").delete() }
            return
        }
        val dir = directory(key, folder, items.first().getLong("validity"))
        items
            .groupBy { block(dir, it.getLong("uid")) }
            .forEach { (file, added) ->
                write(file, (added + rows(file)).distinctBy { it.getLong("uid") })
            }
        // Custom folders page on demand and have no background inventory.
        if (folder.custom) save(File(dir, "before"), data.getInt("before").toString())
    }

    fun local(
        key: String,
        folder: Folder,
        offset: Int = 0,
        search: String = "",
        fuzzy: Boolean = false,
    ): Page? {
        val dir = current(key, folder) ?: return null
        val files = blocks(dir)
        val letters = mutableListOf<Letter>()
        val accepts = searchPredicate(search, fuzzy)
        for (index in offset until files.size) {
            val data = JSONObject().put("messages", JSONArray(rows(files[index]))).put("before", 0)
            letters += Page.parse(key, folder, data).letters.filter(accepts)
            // Negative cursors refer to local blocks, positive ones to IMAP sequence numbers.
            if (search.isBlank() && letters.size >= 40 && index + 1 < files.size)
                return Page(letters, -(index + 1))
        }
        val before = if (folder.custom) read(File(dir, "before"))?.toIntOrNull() else null
        return Page(letters, before ?: 0)
    }

    fun reconcile(key: String, folder: Folder, validity: Long, ids: List<Long>): List<Long> {
        val dir = directory(key, folder, validity)
        val missing = ids.associateByTo(HashMap()) { abs(it) }
        for (file in blocks(dir)) {
            var changed = false
            val kept =
                rows(file).filter { row ->
                    val uid = row.getLong("uid")
                    val signed =
                        if (row.has("files") && row.has("references")) missing.remove(uid)
                        else missing[uid]
                    if (signed == null) {
                        bodyFile(dir, uid, row.optLong("date")).delete()
                        changed = true
                    } else if (row.getBoolean("seen") != (signed < 0)) {
                        row.put("seen", signed < 0)
                        changed = true
                    }
                    signed != null
                }
            if (changed) write(file, kept)
        }
        return missing.keys.sortedDescending()
    }

    private fun bodyFile(dir: File, uid: Long, date: Long) =
        File(dir, "text/${uid / 256}/$uid.$date")

    fun body(letter: Letter, retention: Retention, value: MessageBody? = null): MessageBody? {
        val dir = current(letter.owner, letter.folder) ?: return null
        if (dir.name != letter.validity.toString() || !retention.includes(letter.time / 1000))
            return null
        val file = bodyFile(dir, letter.uid, letter.time / 1000)
        if (value != null) {
            save(file, value.encode())
            return value
        }
        return read(file)?.let(MessageBody::decode)
    }

    fun change(key: String, request: JSONObject) {
        val id = request.optJSONObject("id") ?: return
        val folder = Folder.valueOf(id.getString("folder"))
        val dir = current(key, folder) ?: return
        if (dir.name != id.getLong("validity").toString()) return
        val uid = id.getLong("uid")
        when (request.getString("op")) {
            "seen" -> {
                val uids = mutableSetOf(uid)
                request.optJSONArray("additional")?.let { others ->
                    for (i in 0 until others.length()) uids.add(others.getLong(i))
                }
                for (file in uids.map { block(dir, it) }.distinct()) {
                    val rows = rows(file)
                    val matches = rows.filter { it.getLong("uid") in uids }
                    if (matches.isEmpty()) continue
                    matches.forEach { it.put("seen", request.getBoolean("seen")) }
                    write(file, rows)
                }
            }
            "archive",
            "delete",
            "move" -> {
                val file = block(dir, uid)
                val rows = rows(file).toMutableList()
                val row = rows.find { it.getLong("uid") == uid } ?: return
                rows.remove(row)
                bodyFile(dir, uid, row.optLong("date")).delete()
                write(file, rows)
            }
        }
    }

    fun prune(key: String, retention: Retention) {
        if (retention == Retention.All) return
        for (folder in account(key).listFiles().orEmpty().filter { it.isDirectory }) {
            val dir = folder.listFiles()?.singleOrNull { it.isDirectory } ?: continue
            File(dir, "text")
                .walk()
                .filter { it.isFile }
                .forEach { file ->
                    if (!retention.includes(file.extension.toLongOrNull() ?: 0L)) file.delete()
                }
        }
    }

    fun pending(
        key: String,
        folder: Folder,
        retention: Retention,
        uids: Set<Long>? = null,
    ): Pair<Long, List<BodyTarget>>? {
        val dir = current(key, folder) ?: return null
        if (retention == Retention.OnDemand) return null
        val files = uids?.map { block(dir, it) }?.distinct() ?: blocks(dir)
        val targets = files.flatMap { file ->
            rows(file).mapNotNull { row ->
                val date = row.optLong("date")
                val uid = row.getLong("uid")
                if (uids != null && uid !in uids) return@mapNotNull null
                if (!retention.includes(date)) return@mapNotNull null
                val file = bodyFile(dir, uid, date)
                if (file.exists()) {
                    // Older bodies lack event details. Only revisit mail with an invitation.
                    val files = row.optJSONArray("files")?.objects().orEmpty()
                    if (
                        files.isEmpty() ||
                            files.map(Attachment::parse).calendarPart() == null ||
                            runCatching {
                                    read(file)?.let(MessageBody::decode)?.calendarChecked
                                }
                                .getOrNull() == true
                    )
                        return@mapNotNull null
                }
                BodyTarget(uid, date, row.optLong("size"))
            }
        }
        return dir.name.toLong() to targets
    }

    fun saveBodies(
        key: String,
        folder: Folder,
        validity: Long,
        targets: List<BodyTarget>,
        texts: JSONObject,
        retention: Retention,
    ) {
        val dir = current(key, folder) ?: return
        if (dir.name != validity.toString()) return
        val rowsForBatch =
            targets
                .map { it.uid / 256 }
                .distinct()
                .associateWith { index ->
                    rows(block(dir, index * 256)).map { it.getLong("uid") }.toSet()
                }
        targets.forEach { item ->
            val uid = item.uid.toString()
            if (
                texts.has(uid) &&
                    retention.includes(item.date) &&
                    rowsForBatch.getValue(item.uid / 256).contains(item.uid)
            )
                save(
                    bodyFile(dir, item.uid, item.date),
                    MessageBody.parse(texts.getJSONObject(uid)).encode(),
                )
        }
    }
}
