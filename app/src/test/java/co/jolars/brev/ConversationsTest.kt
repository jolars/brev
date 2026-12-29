package co.jolars.brev

import androidx.compose.ui.graphics.luminance
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationsTest {
    @Test
    fun readerCardsAreDistinctAndReadableInBothThemes() {
        for (palette in listOf(lightPalette, darkPalette)) {
            val colors = palette.colors
            val card = colors.surfaceContainerLowest
            assertNotEquals(palette.reader, card)
            for (background in listOf(palette.reader, card)) {
                for (foreground in listOf(colors.onSurface, colors.onSurfaceVariant)) {
                    val a = foreground.luminance() + 0.05f
                    val b = background.luminance() + 0.05f
                    assertTrue(maxOf(a, b) / minOf(a, b) >= 4.5f)
                }
            }
        }
    }

    @Test
    fun displayChoicesAreScopedToOneMessageAndReaderSession() {
        val first = letter(1, "original")
        val reply = letter(2, "reply", "original")
        val conversation = Conversation(reply, listOf(first, reply))
        val session = ReaderSession(conversation)
        session.display(first, false).images = true
        assertTrue(session.display(first.copy(seen = false), false).images)
        assertFalse(session.display(reply, false).images)
        assertFalse(ReaderSession(conversation).display(first, false).images)
        assertTrue(session.display(reply, true).images)
        assertFalse(session.display(reply, false).images)
    }

    private fun letter(uid: Long, id: String, vararg refs: String) =
        Letter(
            "me@example.org",
            Folder.Inbox,
            uid,
            1,
            "Ada",
            "ada@example.org",
            "ada@example.org",
            id,
            "Meeting",
            uid * 1000,
            true,
            0,
            references = refs.toList(),
        )

    @Test
    fun folderSharesGroupedRowsAndKeepsAccountCursorsSeparate() {
        val state = FolderState()
        val root = letter(1, "original")
        val reply = letter(2, "reply", "original").copy(seen = false)
        val work = root.copy(owner = "work@example.org")
        assertFalse(state.loaded(null))
        state.put(root.owner, Page(listOf(reply, root), 12))
        state.put(work.owner, Page(listOf(work), 0))
        val unified = state.list(null, true)
        assertEquals(2, unified.size)
        assertSame(unified.first(), state.list(root.owner, true).single())
        assertEquals(listOf(reply, root), state.list(root.owner, false).map { it.anchor })
        assertEquals(listOf(work), state.list(work.owner, true).map { it.anchor })
        assertTrue(state.more(null))
        assertFalse(state.more(work.owner))
        state.put(work.owner, Page(listOf(work.copy()), 0))
        assertSame(unified, state.list(null, true))
        state.update(root.owner) { letters -> letters.map { it.copy(seen = true) } }
        assertFalse(state.list(null, true).first().unread)
        state.update(root.owner) { emptyList() }
        assertTrue(state.loaded(root.owner))
        assertTrue(state.list(root.owner, true).isEmpty())
        assertEquals(work, state.list(null, true).single().anchor)
    }

    @Test
    fun folderKeepsScrolledHistoryOnRefreshAndDropsItOnUidReset() {
        val state = FolderState()
        val latest = letter(3, "new")
        val older = letter(2, "older")
        val key = latest.owner
        state.put(key, Page(listOf(latest), 5))
        state.put(key, Page(listOf(latest, older), 2), append = true)
        state.put(key, Page(listOf(latest), 5), preserveHistory = true)
        assertEquals(listOf(latest, older), state.rows)
        assertEquals(2, state.cursor(key))
        val changed = latest.copy(validity = 9)
        state.put(key, Page(listOf(changed), 5), preserveHistory = true)
        assertEquals(listOf(changed), state.rows)
        assertEquals(5, state.cursor(key))
    }

    @Test
    fun tiedMailKeepsItsPositionAsAccountsRefreshInEitherOrder() {
        val read = letter(9, "same")
        val unread = read.copy(owner = "work@example.org", seen = false)
        val laterUid = letter(10, "another").copy(time = read.time)
        val newer = unread.copy(uid = 1, parent = "new", time = read.time + 1000)
        val expected = listOf(newer, laterUid, read, unread)
        for (incoming in
            listOf(expected, expected.reversed(), listOf(read, unread, newer, laterUid))) {
            assertEquals(expected, incoming.sortedWith(newestFirst))
            assertEquals(expected, conversations(incoming, incoming).map { it.anchor })
            assertEquals(
                expected.map { it.key },
                incoming.map { it.copy(seen = !it.seen) }.sortedWith(newestFirst).map { it.key },
            )
        }
    }

    @Test
    fun tiedRepliesKeepTheSameAnchorPreviewAndReaderOrder() {
        val first = letter(9, "original")
        val reply = letter(10, "answer", "original").copy(time = first.time)
        val thread = listOf(first, reply)
        for (incoming in listOf(thread, thread.reversed())) {
            val conversation = conversations(incoming, incoming).single()
            assertEquals(reply, conversation.anchor)
            assertEquals(reply, conversation.latest)
            assertEquals(thread, conversation.messages)
        }
    }

    @Test
    fun followsMissingAncestorsAndBridgesWithoutMatchingBySubject() {
        val root = letter(1, "root")
        val sibling = letter(2, "sibling", "missing").copy(seen = false)
        val bridge = letter(3, "bridge", "root", "missing").copy(folder = Folder.Sent)
        val latest = letter(4, "latest", "sibling").copy(name = "Bob")
        val other = letter(5, "unrelated")
        val grouped = conversations(listOf(root, latest, other), listOf(bridge, sibling))
        assertEquals(2, grouped.size)
        assertEquals(other, grouped.first().latest)
        val thread = grouped.last()
        assertEquals(listOf(root, sibling, bridge, latest), thread.messages)
        assertEquals(listOf(root, sibling, latest), thread.members)
        assertEquals("Ada, Me, Bob", thread.participants)
        assertEquals(setOf(sibling.key, latest.key), thread.expanded)
        assertTrue(thread.unread)
    }

    @Test
    fun accountsAndMissingIdsStaySeparate() {
        val root = letter(1, "root")
        val other = letter(2, "child", "root").copy(owner = "work@example.org")
        val rows = listOf(root, other, letter(3, ""), letter(4, ""))
        assertEquals(4, conversations(rows, rows).size)
    }

    @Test
    fun searchOperatorsApplyToTheSameMessageAndRespectFields() {
        val mail =
            letter(1, "original")
                .copy(name = "Ada Lovelace", subject = "Team meeting", seen = false)
        val query =
            MailSearch("""from:"ADA LOVELACE" subject:"team meeting" IS:UNREAD""", null, null)
        val read = mail.copy(uid = 2, seen = true)
        val other = mail.copy(uid = 3, name = "Grace")
        assertEquals(listOf(mail), query.matches(listOf(read, other), listOf(mail)))
        assertTrue(searchPredicate("meeting FROM:ada@example.org is:unread")(mail))
        assertFalse(searchPredicate("from:meeting")(mail))
        assertFalse(searchPredicate("subject:ada")(mail))
        assertFalse(searchPredicate("from:me@example.org")(mail))
        assertFalse(searchPredicate("team meet up")(mail))
        assertTrue(searchPredicate("issue:42")(mail.copy(subject = "Issue:42")))
    }

    @Test
    fun fuzzySearchIsOptionalAndAllowsOnlyOneTypoPerTerm() {
        val mail =
            letter(1, "original")
                .copy(name = "Ada Lovelace", subject = "Team meeting today", seen = false)
        val scope = MailSearch("from:lovlace subject:meeitng is:unread", null, null)
        assertTrue(scope.matches(listOf(mail), emptyList()).isEmpty())
        assertEquals(listOf(mail), scope.copy(fuzzy = true).matches(listOf(mail), emptyList()))
        for (term in listOf("meetng", "meeeting", "MEETONG", "meeitng", "team meetng", "meet")) {
            assertTrue(term, searchPredicate(term, fuzzy = true)(mail))
        }
        for (term in listOf("metong", "Ava", "subject:dayy", """subject:"meetng" """, "is:unred")) {
            assertFalse(term, searchPredicate(term, fuzzy = true)(mail))
        }
        assertFalse(searchPredicate("is:unread", fuzzy = true)(mail.copy(seen = true)))
    }

    @Test
    fun searchCombinesInboxAndArchiveWithoutDuplicatingAllMailCopies() {
        val inbox = letter(1, "original")
        val archived = letter(1, "archived").copy(folder = Folder.Archive)
        val duplicate = inbox.copy(folder = Folder.Archive, uid = 2)
        val other = duplicate.copy(owner = "work@example.org")
        val sent = inbox.copy(folder = Folder.Sent)
        val trash = inbox.copy(folder = Folder.Trash)
        val custom = inbox.copy(folder = Folder.valueOf("imap:Trips"))
        val spam = inbox.copy(folder = Folder.Spam)
        val disk = listOf(inbox, archived, duplicate, other, sent, spam, trash, custom)
        val scope = MailSearch("MEET", null, null)
        assertEquals(listOf(Folder.Inbox, Folder.Archive), scope.folders)
        assertEquals(setOf(inbox, archived, other), scope.matches(listOf(inbox), disk).toSet())
        assertEquals(
            setOf(inbox, archived),
            scope.copy(owner = inbox.owner).matches(emptyList(), disk).toSet(),
        )
        for (folder in Folder.entries + custom.folder) {
            assertEquals(
                disk.filter { it.folder == folder }.toSet(),
                scope.copy(filter = folder).matches(emptyList(), disk).toSet(),
            )
        }
        assertTrue(scope.copy(term = "absent").matches(disk, disk).isEmpty())
    }

    @Test
    fun searchKeepsContextButDoesNotReturnUnmatchedThreadsOrDuplicateCopies() {
        val match = letter(1, "original")
        val sent = letter(4, "reply", "original").copy(folder = Folder.Sent)
        val copy = match.copy(folder = Folder.Archive)
        val thread =
            conversations(listOf(match), listOf(copy, sent, match, letter(5, "other"))).single()
        assertEquals(listOf(match, sent), thread.messages)
        assertEquals(listOf(match), thread.members)
        assertEquals(match, thread.anchor)
        assertEquals(sent, thread.latest)
    }

    @Test
    fun repliesKeepOrderedUniqueAncestorsWhileForwardsStartNewThreads() {
        val data =
            JSONObject(
                """{"before":0,"messages":[{"uid":7,"validity":2,"seen":true,
        "parent":"newest","references":["root","middle"],"inReplyTo":["middle","direct"],"to":["me@example.org"],"replyTo":["a@example.org"]}]}"""
            )
        val letter = Page.parse("me@example.org", Folder.Inbox, data).letters.single()
        for (draft in listOf(Draft.replyTo(letter), Draft.replyAll(letter, listOf(letter.owner)))) {
            assertEquals("newest", draft.request().getString("parent"))
            assertEquals(listOf("root", "middle", "direct"), draft.references)
            assertEquals(3, draft.request().getJSONArray("references").length())
        }
        val forward = Draft.forward(letter, MessageBody("body"), "today")
        assertTrue(forward.parent.isEmpty())
        assertTrue(forward.references.isEmpty())
    }

    @Test
    fun selectedThreadsKeepAccountsAndFolderCopiesSeparate() {
        val first = letter(1, "original")
        val sent = letter(3, "sent", "original").copy(folder = Folder.Sent)
        val reply = letter(4, "reply", "sent")
        val other = first.copy(owner = "work@example.org")
        val selected = conversations(listOf(first, reply, other), listOf(sent))
        val group = MoveGroup(selected.flatMap { it.members }, Folder.Trash)
        assertEquals(setOf(first.key, reply.key, other.key), group.keys)
        assertEquals(setOf(first.key, reply.key), group.batches.getValue(first.owner).keys)
        assertEquals(setOf(other.key), group.batches.getValue(other.owner).keys)
        assertEquals(Folder.Trash, group.destination)
    }

    @Test
    fun senderColorsAreStableAndKeepWhiteInitialsLegible() {
        val first = letter(1, "id")
        val other =
            letter(2, "reply")
                .copy(name = "A", address = " ADA@example.org ", folder = Folder.Archive)
        assertEquals(first.senderColor, other.senderColor)
        assertEquals(
            first.copy(address = "").senderColor,
            other.copy(address = "", name = "ada").senderColor,
        )
        val colors =
            (1..100).map { first.copy(address = "sender$it@example.org").senderColor }.toSet()
        assertTrue(colors.size >= 8)
        colors.forEach { assertTrue(1.05f / (it.luminance() + 0.05f) >= 4.5f) }
    }

    @Test
    fun senderInitialSupportsNamesAddressesAndNonBmpCharacters() {
        val message = letter(1, "id")
        assertEquals("A", message.initial)
        assertEquals("B", message.copy(name = "", address = "bob@example.org").initial)
        assertEquals("🌿", message.copy(name = "🌿 Garden").initial)
        assertEquals("U", message.copy(name = "", address = "").initial)
    }

    @Test
    fun batchCannotCrossAccounts() {
        val move = Move("home", Folder.Inbox, 1, 1, Folder.Archive)
        assertThrows(IllegalArgumentException::class.java) {
            MoveBatch(listOf(move, move.copy(owner = "work")))
        }
    }
}
