package co.jolars.brev

import androidx.compose.runtime.*

// Share each account's page between the unified list and the account drawer.
internal class FolderState {
    private var pages by mutableStateOf(emptyMap<String, Page>())
    var related by mutableStateOf(emptyList<Letter>())
    val rows by derivedStateOf { pages.values.flatMap { it.letters }.sortedWith(newestFirst) }
    private val threads by derivedStateOf { conversations(rows, rows + related) }
    private val individual by derivedStateOf { rows.map { Conversation(it, listOf(it)) } }

    fun loaded(owner: String?) = if (owner == null) pages.isNotEmpty() else owner in pages

    fun page(owner: String) = pages[owner]

    fun cursor(owner: String) = pages[owner]?.before ?: 0

    fun more(owner: String?) = pages.any { (key, page) ->
        (owner == null || key == owner) && page.before > 0
    }

    fun list(owner: String?, threaded: Boolean): List<Conversation> {
        val all = if (threaded) threads else individual
        return if (owner == null) all else all.filter { it.anchor.owner == owner }
    }

    fun put(owner: String, page: Page, append: Boolean = false, preserveHistory: Boolean = false) {
        val old = pages[owner]
        val next =
            when {
                old == null -> page
                append -> Page((old.letters + page.letters).distinctBy { it.key }, page.before)
                preserveHistory -> page.withHistory(old.letters, old.before)
                else -> page
            }
        if (old?.before == next.before && old.letters == next.letters) return
        pages = pages + (owner to next)
    }

    fun update(owner: String, edit: (List<Letter>) -> List<Letter>) {
        pages[owner]?.let { put(owner, Page(edit(it.letters), it.before)) }
        related = edit(related)
    }
}
