package co.jolars.brev

import org.json.JSONObject

internal fun JSONObject.threadReferences(): List<String> =
    buildSet {
            for (field in listOf("references", "inReplyTo")) {
                val ids = optJSONArray(field) ?: continue
                for (i in 0 until ids.length()) ids.optString(i)
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let(::add)
            }
        }
        .toList()

// A missing ancestor can still connect siblings. Never infer identity from a subject.
internal class ThreadIndex {
    private val roots = mutableMapOf<String, String>()

    fun root(id: String): String {
        var current = id
        while (true) {
            val parent = roots[current] ?: break
            roots[parent]?.let { roots[current] = it }
            current = parent
        }
        if (current != id) roots[id] = current
        return current
    }

    fun link(ids: List<String>) {
        val first = ids.firstOrNull() ?: return
        val root = root(first)
        for (id in ids) {
            val other = root(id)
            if (other != root) roots[other] = root
        }
    }
}

internal fun Letter.threadIds() = references + listOfNotNull(parent.takeIf { it.isNotBlank() })

// Account refreshes finish independently. Break timestamp ties with the full
// IMAP identity so response order and read flags cannot move a row.
internal val newestFirst =
    compareByDescending<Letter> { it.time }
        .thenBy { it.owner }
        .thenBy { it.folder.name }
        .thenByDescending { it.validity }
        .thenByDescending { it.uid }

internal class Conversation(val anchor: Letter, val messages: List<Letter>) {
    val latest = messages.last()
    val unread = messages.any { !it.seen }
    val participants =
        if (messages.size == 1) anchor.sender
        else
            messages
                .map { if (it.folder == Folder.Sent) "Me" else it.sender }
                .distinct()
                .joinToString(", ")
    val members = messages.filter { it.folder == anchor.folder }
    val expanded = messages.filter { !it.seen || it == latest }.mapTo(mutableSetOf()) { it.key }
}

internal fun conversations(visible: List<Letter>, context: List<Letter>): List<Conversation> {
    val byOwner = context.groupBy { it.owner }
    return visible
        .groupBy { it.owner }
        .flatMap { (owner, seeds) ->
            val index = ThreadIndex()
            val all = (seeds + byOwner[owner].orEmpty()).distinctBy { it.key }
            all.forEach { index.link(it.threadIds()) }
            fun group(letter: Letter) = letter.threadIds().firstOrNull()?.let { index.root(it) }
            val groups = all.groupBy(::group)
            val used = mutableSetOf<String>()
            seeds.sortedWith(newestFirst).mapNotNull { anchor ->
                val id = group(anchor) ?: return@mapNotNull Conversation(anchor, listOf(anchor))
                if (!used.add(id)) return@mapNotNull null
                val members = groups.getValue(id)
                // Providers can expose the same mail in Sent and All Mail.
                val localIds =
                    members.filter { it.folder == anchor.folder }.mapTo(hashSetOf()) { it.parent }
                Conversation(
                    anchor,
                    members
                        .filter {
                            it.folder == anchor.folder ||
                                it.parent.isBlank() ||
                                localIds.add(it.parent)
                        }
                        .sortedWith(newestFirst.reversed()),
                )
            }
        }
        .sortedWith(compareBy(newestFirst) { it.latest })
}
