package co.jolars.brev

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MailCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private fun cache() =
        MailCache(
            temp.root,
            { if (it.exists()) it.readText() else null },
            { file, value ->
                file.parentFile!!.mkdirs()
                file.writeText(value)
            },
        )

    private fun page(ids: IntRange, validity: Long = 2L) =
        JSONObject()
            .put("before", 0)
            .put(
                "messages",
                JSONArray(
                    ids.map { uid ->
                        JSONObject()
                            .put("uid", uid)
                            .put("validity", validity)
                            .put("subject", "Letter $uid")
                            .put("seen", false)
                            .put("date", 100)
                            .put("size", 500)
                            .put("files", JSONArray())
                            .put("references", JSONArray())
                    }
                ),
            )

    @Test
    fun remappingClearsOnlyAffectedFoldersForOneAccount() {
        val store = cache()
        val target = Folder.valueOf("imap:Work")
        for (key in listOf("a", "b")) for (folder in listOf(Folder.Inbox, Folder.Archive, target)) {
            store.put(key, folder, page(1..2))
        }
        store.invalidate("a", setOf(Folder.Archive, target))
        assertNull(store.local("a", Folder.Archive))
        assertNull(store.local("a", target))
        assertNotNull(store.local("a", Folder.Inbox))
        assertNotNull(store.local("b", Folder.Archive))
        assertNotNull(store.local("b", target))
    }

    @Test
    fun customMovesSurviveRestartAndOnlyRemoveConfirmedMail() {
        val store = cache()
        val destination = Folder.valueOf("imap:Projects/A &- B")
        val move = Move("a", Folder.Inbox, 2, 1, destination)
        store.put("a", Folder.Inbox, page(1..2))
        store.saveMoves("a", listOf(move))
        val queued = cache().moves("a").single()
        assertEquals(move, queued)
        assertEquals("move", queued.request().getString("op"))
        assertEquals(destination.name, queued.request().getString("destination"))
        store.change("a", queued.request())
        assertEquals(listOf(2L), store.local("a", Folder.Inbox)!!.letters.map { it.uid })
        assertThrows(IllegalArgumentException::class.java) { move.copy(destination = Folder.Inbox) }
        assertEquals(
            listOf(destination),
            sharedFolders(
                listOf(listOf(destination, Folder.valueOf("imap:Private")), listOf(destination))
            ),
        )
    }

    @Test
    fun batchReadChangesOnlySelectedUidsAcrossCacheBlocks() {
        val store = cache()
        store.put("a", Folder.Inbox, page(1..601))
        val first =
            store.local("a", Folder.Inbox, search = "Letter")!!.letters.first { it.uid == 1L }
        val update =
            first.request("seen").put("seen", true).put("additional", JSONArray(listOf(601, 3)))
        store.change("a", update)
        assertEquals(
            setOf(1L, 3L, 601L),
            cache()
                .local("a", Folder.Inbox, search = "Letter")!!
                .letters
                .filter { it.seen }
                .map { it.uid }
                .toSet(),
        )
        fun unread() =
            cache()
                .local("a", Folder.Inbox, search = """subject:"Letter 601" is:unread""")!!
                .letters
        assertTrue(unread().isEmpty())
        store.change("a", update.put("seen", false))
        assertEquals(601L, unread().single().uid)
        val fuzzy = cache().local("a", Folder.Inbox, search = "subject:Letetr", fuzzy = true)!!
        assertEquals(601, fuzzy.letters.size)
        assertTrue(cache().local("a", Folder.Inbox, search = "Letter")!!.letters.none { it.seen })
    }

    @Test
    fun customFoldersKeepServerNamesAndSeparateLocalPages() {
        val store = cache()
        val path = "Projects/Trips &- &AMU-land"
        store.saveFolders("a", JSONArray(listOf(path, path)))
        val folder = cache().folders("a").single()
        assertEquals("Projects/Trips & Åland", folder.label)
        assertTrue(cache().folders("b").isEmpty())
        store.put("a", folder, page(1..1).put("before", 51))
        val saved = cache().local("a", folder)!!
        assertEquals(51, saved.before)
        assertEquals(
            "imap:$path",
            saved.letters.single().request("open").getJSONObject("id").getString("folder"),
        )
        assertNull(cache().local("b", folder))
        assertNull(cache().local("a", Folder.Inbox))
        assertFalse(temp.root.walk().any { it.name.contains("Projects") })
        assertThrows(IllegalArgumentException::class.java) { Folder.valueOf("../Inbox") }
    }

    @Test
    fun queuedMovesSurviveRestartAndKeepOriginalUntilConfirmed() {
        val cache = cache()
        cache.put("a", Folder.Inbox, page(1..2))
        val first = Move("a", Folder.Inbox, 2, 1, Folder.Trash)
        val second = Move("a", Folder.Inbox, 2, 2, Folder.Archive)
        cache.saveMoves("a", listOf(first, second))
        val reopened = cache()
        assertEquals(listOf(first, second), reopened.moves("a"))
        assertTrue(reopened.moves("b").isEmpty())
        assertEquals(2, reopened.local("a", Folder.Inbox)!!.letters.size)
        reopened.change("a", first.request())
        reopened.saveMoves("a", emptyList())
        assertEquals(listOf(2L), cache.local("a", Folder.Inbox)!!.letters.map { it.uid })
        assertTrue(cache.moves("a").isEmpty())
        cache.saveMoves("a", listOf(second))
        cache.remove("a")
        assertTrue(cache.moves("a").isEmpty())
    }

    @Test
    fun conversationUpgradeKeepsOldMailAndInvalidatesCachedLinks() {
        val cache = cache()
        val old = page(1..1)
        val row = old.getJSONArray("messages").getJSONObject(0)
        row.put("parent", "reply").remove("references")
        cache.put("a", Folder.Inbox, old)
        val block = cache.threadBlocks("a", Folder.Inbox).single()
        assertEquals(listOf("reply"), cache.threadLinks(block)[1L])
        assertEquals(listOf(1L), cache.reconcile("a", Folder.Inbox, 2, listOf(1L)))
        assertEquals("Letter 1", cache.local("a", Folder.Inbox)!!.letters.single().subject)
        row.put("references", JSONArray().put("root"))
        cache.put("a", Folder.Inbox, old)
        assertEquals(listOf("root", "reply"), cache.threadLinks(block)[1L])
        assertTrue(cache.reconcile("a", Folder.Inbox, 2, listOf(1L)).isEmpty())
        assertEquals(
            listOf("root"),
            cache.related("a", Folder.Inbox, block, setOf(1L)).single().references,
        )
    }

    @Test
    fun upgradeRefreshesMissingAttachmentMetadataWithoutDiscardingOfflineMail() {
        val old = page(1..2)
        old.getJSONArray("messages").getJSONObject(0).remove("files")
        val cache = cache()
        cache.put("a", Folder.Inbox, old)
        assertEquals(listOf(1L), cache.reconcile("a", Folder.Inbox, 2, listOf(1L, 2L)))
        assertEquals(2, cache.local("a", Folder.Inbox)!!.letters.size)
        cache.put("a", Folder.Inbox, page(1..1))
        assertTrue(cache.reconcile("a", Folder.Inbox, 2, listOf(1L, 2L)).isEmpty())
    }

    @Test
    fun localPagesSurviveRestartAndSearchAcrossBlocks() {
        val cache = cache()
        cache.put("a", Folder.Inbox, page(1..600))
        cache.put("a", Folder.Inbox, page(590..601))
        val reopened = cache()
        val first = reopened.local("a", Folder.Inbox)!!
        assertTrue(first.before < 0)
        assertEquals(601L, first.letters.first().uid)
        assertEquals(511L, reopened.local("a", Folder.Inbox, -first.before)!!.letters.first().uid)
        assertEquals(
            42L,
            reopened.local("a", Folder.Inbox, search = "Letter 42")!!.letters.last().uid,
        )
        assertNull(reopened.local("a", Folder.Sent))
        assertNull(reopened.local("b", Folder.Inbox))
        assertEquals(listOf(602L), reopened.reconcile("a", Folder.Inbox, 2, (1L..602L).toList()))
    }

    @Test
    fun movesFlagsAndUidValidityInvalidateOnlyMatchingMail() {
        val cache = cache()
        cache.put("a", Folder.Trash, page(1..3))
        val letter = cache.local("a", Folder.Trash)!!.letters.first()
        cache.body(letter, Retention.All, MessageBody("text"))
        cache.change("a", letter.copy(validity = 8).request("archive"))
        assertEquals(MessageBody("text"), cache.body(letter, Retention.All))
        cache.change("a", letter.request("archive"))
        assertNull(cache.body(letter, Retention.All))
        cache.reconcile("a", Folder.Trash, 2, listOf(-2L))
        assertTrue(cache.local("a", Folder.Trash)!!.letters.single().seen)
        assertEquals(listOf(2L), cache.reconcile("a", Folder.Trash, 3, listOf(2L)))
        assertTrue(cache.local("a", Folder.Trash)!!.letters.isEmpty())
    }

    @Test
    fun prefetchSelectsOnlyUncachedBodiesFromTheRequestedHeaders() {
        val store = cache()
        store.put("a", Folder.Inbox, page(1..3))
        val cached = store.local("a", Folder.Inbox)!!.letters.first { it.uid == 2L }
        store.body(cached, Retention.All, MessageBody("Saved"))

        val recent = setOf(2L, 3L, 999L)
        val pending = store.pending("a", Folder.Inbox, Retention.All, recent)!!.second
        assertEquals(listOf(3L), pending.map { it.uid })
        assertNull(store.pending("a", Folder.Inbox, Retention.OnDemand, recent))
    }

    @Test
    fun upgradesOnlyInvitesAndPrunesDetailsWithTheBody() {
        val store = cache()
        val data = page(1..2)
        val invite = Attachment("2", "meeting.ICS", "application/octet-stream", 300, "")
        data.getJSONArray("messages").getJSONObject(0).put("files", JSONArray().put(invite.json()))
        store.put("a", Folder.Inbox, data)
        val letters = store.local("a", Folder.Inbox)!!.letters
        letters.forEach { store.body(it, Retention.All, MessageBody("cached")) }
        val first = letters.single { it.uid == 1L }
        val (validity, pending) = store.pending("a", Folder.Inbox, Retention.All)!!
        assertEquals(listOf(1L), pending.map { it.uid })
        assertEquals("cached", store.body(first, Retention.All)?.text)
        val calendar =
            "BEGIN:VCALENDAR\nMETHOD:CANCEL\nBEGIN:VEVENT\nUID:cancel\nEND:VEVENT\nEND:VCALENDAR"
        val update = JSONObject().put("body", "cached").put("calendar", calendar)
        store.saveBodies(
            "a",
            Folder.Inbox,
            validity,
            pending,
            JSONObject().put("1", update),
            Retention.All,
        )
        assertTrue(cache().body(first, Retention.All)!!.invitation!!.cancelled)
        assertTrue(store.pending("a", Folder.Inbox, Retention.All)!!.second.isEmpty())
        store.prune("a", Retention.OnDemand)
        assertNull(store.body(first, Retention.All))
    }

    @Test
    fun textRetentionAndRemovalLeaveHeadersUntilAccountRemoval() {
        val cache = cache()
        cache.put("a", Folder.Archive, page(1..2))
        val letter = cache.local("a", Folder.Archive)!!.letters.first()
        val (validity, pending) = cache.pending("a", Folder.Archive, Retention.All)!!
        cache.saveBodies(
            "a",
            Folder.Archive,
            validity,
            pending,
            JSONObject().put("2", JSONObject().put("body", "text")),
            Retention.All,
        )
        assertEquals(MessageBody("text"), cache().body(letter, Retention.All))
        assertEquals(1, cache.pending("a", Folder.Archive, Retention.All)!!.second.size)
        cache.prune("a", Retention.Month)
        assertNull(cache.body(letter, Retention.All))
        assertEquals(2, cache.local("a", Folder.Archive)!!.letters.size)
        cache.remove("a")
        assertNull(cache.local("a", Folder.Archive))
    }
}
