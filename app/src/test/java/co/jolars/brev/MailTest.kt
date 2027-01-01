package co.jolars.brev

import java.net.URI
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MailTest {
    @Test
    fun specialFoldersRoundTripByRoleAndKeepTheirImapNames() {
        val account = Account(Provider.Outlook, "test@example.org", "test", "example")
        val legacy = account.json().apply { remove("folders") }
        assertTrue(Account.parse(legacy).folders.isEmpty())
        val folders = Folder.special.associateWith { Folder.valueOf("imap:Mail/A &- B/" + it.name) }
        val mapped = account.updated(folders = folders).updated(secret = "rotated")
        assertEquals(
            "Mail/A &- B/Sent",
            mapped.json("token").getJSONObject("folders").getString("Sent"),
        )
        assertEquals(folders, Account.parse(JSONObject(mapped.json().toString())).folders)
        assertTrue(account.folders.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            account.updated(folders = mapOf(Folder.Spam to Folder.valueOf("imap:inbox")))
        }
    }

    @Test
    fun folderChoicesExcludeAssignedNamesAndAllowReturningToAutomatic() {
        val catalog =
            FolderCatalog(
                JSONObject(
                    """{"automatic":{"Archive":"Stored","Sent":"Sent","Spam":null},"available":["Stored","Sent","Work"]}"""
                )
            )
        val work = Folder.valueOf("imap:Work")
        assertEquals(listOf(work), catalog.custom(emptyMap()))
        assertEquals(
            listOf(Folder.valueOf("imap:Stored")),
            catalog.custom(mapOf(Folder.Archive to work)),
        )
        assertTrue(catalog.conflict(mapOf(Folder.Trash to Folder.valueOf("imap:Sent"))))
        assertFalse(catalog.conflict(mapOf(Folder.Archive to work)))
    }

    @Test
    fun mailtoDecodesEachFieldOnceAndPreservesAddressTags() {
        val draft =
            Draft("me@example.org")
                .withMailto(
                    "mailto:ada+tag%40example.org,bo@example.org?TO=cy@example.org&to=BO@example.org" +
                        "&cc=dan@example.org&CC=eli@example.org&subject=H%C3%A9j%20%26%20C++" +
                        "&body=One%0D%0ATwo%3Fa%3Db%26c%23d%2520&bcc=ignored@example.org#fragment"
                )
        assertEquals("ada+tag@example.org, bo@example.org, cy@example.org", draft.to)
        assertEquals("dan@example.org, eli@example.org", draft.cc)
        assertEquals("Héj & C++", draft.subject)
        assertEquals("One\nTwo?a=b&c#d%20", draft.body)
    }

    @Test
    fun mailtoUsesExtrasForMissingFieldsAndRejectsBadHeaders() {
        val base =
            Draft("me@example.org", "ada@example.org", "Meeting", "Text", cc = "bo@example.org")
        assertEquals(base, base.withMailto("mailto:"))
        assertEquals(base.copy(subject = "Notes"), base.withMailto("mailto:?subject=Notes"))
        assertEquals("cy@example.org", base.withMailto("MAILTO:cy@example.org").to)
        for (link in
            listOf(
                "mailto:%xx",
                "mailto:?subject=a%0ABcc:b",
                "mailto:a%0Db",
                "https://example.org",
            )) {
            assertThrows(IllegalArgumentException::class.java) { base.withMailto(link) }
        }
    }

    @Test
    fun recipientSuggestionsMergeAddressBooksAndRecentCorrespondents() {
        val owner = "me@example.org"
        val ada = Recipient("Ada Jones", "ada@example.org")
        val second = Recipient("Ada Jones", "work@example.org")
        val recent =
            listOf(
                Recipient("Ada", "ADA@example.org"),
                Recipient("Me", owner),
                Recipient("Invalid", "bad address@example.org"),
                Recipient("Blank", ""),
            )
        assertEquals(listOf(ada, second), suggestions(" ada ", owner, listOf(ada, second), recent))
        assertEquals(listOf(second), suggestions("WORK@", owner, listOf(ada, second), recent))
        assertEquals(listOf(recent.first()), suggestions("", owner, emptyList(), recent))
        assertTrue(suggestions("ada@example.org", owner, listOf(ada), recent).isEmpty())
    }

    @Test
    fun recipientSuggestionsPreferPrefixesThenRecencyAndLimitResults() {
        val recent = (1..8).map { Recipient("Sam $it", "sam$it@example.org") }
        val other = Recipient("Another Sam", "another@example.org")
        assertEquals(
            recent.take(5),
            suggestions("sam", "me@example.org", emptyList(), listOf(other) + recent),
        )
    }

    @Test
    fun fetchSchedulesGroupAccountsAndRespectExplicitManualOverrides() {
        val keys = listOf("home", "work", "school", "other")
        val off = FetchSettings.parse(JSONObject())
        assertTrue(off.schedules(keys).isEmpty())
        val settings =
            FetchSettings(
                FetchInterval.HalfHour,
                mapOf("work" to FetchInterval.QuarterHour, "school" to FetchInterval.Manual),
            )
        val restored = FetchSettings.parse(JSONObject(settings.json().toString()))
        assertEquals(settings, restored)
        assertEquals(
            mapOf(
                FetchInterval.HalfHour to listOf("home", "other"),
                FetchInterval.QuarterHour to listOf("work"),
            ),
            restored.schedules(keys),
        )
        assertEquals(
            mapOf(FetchInterval.QuarterHour to listOf("work")),
            restored.copy(default = FetchInterval.Manual).schedules(keys),
        )
        assertEquals(
            mapOf(FetchInterval.Hour to listOf("home", "other")),
            restored.copy(default = FetchInterval.Hour).schedules(keys - "work"),
        )
        assertEquals(
            FetchInterval.HalfHour,
            restored.copy(overrides = emptyMap()).interval("school"),
        )
    }

    @Test
    fun retentionDefaultsOverridesAndBoundaries() {
        val now = 20000000L
        assertEquals(Retention.Quarter, FetchSettings.parse(JSONObject()).retention)
        val settings =
            FetchSettings(
                retention = Retention.Month,
                bodyOverrides = mapOf("work" to Retention.All, "home" to Retention.OnDemand),
            )
        val restored = FetchSettings.parse(JSONObject(settings.json().toString()))
        assertEquals(settings, restored)
        assertTrue(restored.bodies("work").includes(0, now))
        assertFalse(restored.bodies("home").includes(now, now))
        assertTrue(restored.bodies("other").includes(now - 30 * 86400, now))
        assertFalse(restored.bodies("other").includes(now - 30 * 86400 - 1, now))
    }

    @Test
    fun downloadsBoundMessageCountAndBytes() {
        val items =
            (1L..20L).map { BodyTarget(it, 1, 1) } +
                listOf(BodyTarget(21, 1, 8388608), BodyTarget(22, 1, 8388609))
        val groups = batches(items)
        assertEquals(listOf(16, 4, 1, 1), groups.map { it.size })
        assertEquals(items, groups.flatten())
    }

    @Test
    fun scheduledRefreshKeepsOlderPagesOnlyWhenTheyOverlap() {
        val older = letter.copy(uid = 1)
        val recent = letter.copy(uid = letter.uid + 1)
        val page = Page(listOf(recent, letter), 40)
        val previous = listOf(letter, older, older.copy(owner = "home"))
        val combined = page.withHistory(previous, 3)
        assertEquals(listOf(recent, letter, older), combined.letters)
        assertEquals(3, combined.before)
        assertSame(page, page.withHistory(listOf(older), 3))
        assertSame(page, page.withHistory(previous.map { it.copy(validity = 9) }, 3))
    }

    @Test
    fun scrollingCannotBecomeASwipe() {
        for (x in listOf(-1f, 1f)) {
            for ((dx, dy) in listOf(4f to 12f, 22f to 15f, 25f to -30f)) {
                val gesture = SwipeGesture(10f)
                assertEquals(0f, gesture.update(dx * x, dy), 0f)
                assertEquals(0f, gesture.update(240f * x, 40f), 0f)
                assertFalse(gesture.commits(240f * x, 400))
            }
        }
    }

    @Test
    fun startedSwipeContinuesWhenTheFingerDriftsAcrossRows() {
        for (direction in listOf(-1f, 1f)) {
            val gesture = SwipeGesture(10f)
            assertEquals(20f * direction, gesture.update(40f * direction, 2f), 0f)
            assertEquals(180f * direction, gesture.update(200f * direction, 250f), 0f)
            assertTrue(gesture.commits(200f * direction, 400))
            assertEquals(0f, gesture.update(-40f * direction, 250f), 0f)
            assertEquals(220f * direction, gesture.update(240f * direction, 250f), 0f)
            assertTrue(gesture.commits(240f * direction, 400))
        }
    }

    @Test
    fun deliberateSwipeRequiresDistanceAndConsistentDirection() {
        for (x in listOf(-1f, 1f)) {
            val gesture = SwipeGesture(10f)
            assertEquals(0f, gesture.update(17f * x, 3f), 0f)
            assertEquals(30f * x, gesture.update(50f * x, 8f), 0f)
            assertFalse(gesture.commits(160f * x, 400))
            assertTrue(gesture.commits(190f * x, 400))
            gesture.update(-200f * x, 2f)
            assertFalse(gesture.commits(-200f * x, 400))
        }
    }

    @Test
    fun swipesRespectDirectionAndFolder() {
        val defaults = SwipeSettings()
        for (folder in Folder.entries) {
            val left = if (folder == Folder.Trash) null else SwipeAction.Delete
            val right =
                if (folder == Folder.Inbox || folder == Folder.Trash) SwipeAction.Archive else null
            assertEquals(left, defaults.action(folder, -1f))
            assertEquals(right, defaults.action(folder, 1f))
            assertNull(defaults.action(folder, 0f))
            val reversed = SwipeSettings(defaults.right, defaults.left)
            assertEquals(right, reversed.action(folder, -1f))
            assertEquals(left, reversed.action(folder, 1f))
        }
        val disabled = SwipeSettings(SwipeAction.None, SwipeAction.None)
        assertNull(disabled.action(Folder.Inbox, -1f))
        assertNull(disabled.action(Folder.Inbox, 1f))
        val archive = SwipeSettings(left = SwipeAction.Archive)
        assertEquals(SwipeAction.Archive, archive.action(Folder.Inbox, -1f))
        assertEquals(SwipeAction.Archive, archive.action(Folder.Inbox, 1f))
    }

    @Test
    fun outlookRedirectHasTheRegisteredSchemeHostAndPath() {
        val uri = URI(OUTLOOK_REDIRECT_URI)
        val suffix = if (BuildConfig.BUILD_TYPE == "debug") ".debug" else ""
        assertEquals("co.jolars.brev$suffix", uri.scheme)
        assertEquals(BuildConfig.APPLICATION_ID, uri.scheme)
        assertEquals("auth", uri.host)
        assertEquals("/oauth2redirect", uri.path)
    }

    private val response =
        JSONObject(
            """{"before":5,"messages":[{"uid":3000000001,"validity":4000000000,
        "subject":"Re: Budget","name":"Ada","reply":"team@example.org","seen":false,"parent":"id@host"}]}"""
        )
    private val letter = Page.parse("work", Folder.Inbox, response).letters.single()

    @Test
    fun mailIdentityIncludesAccountFolderAndValidity() {
        assertNotEquals(letter.copy(owner = "home").key, letter.key)
        assertNotEquals(letter.copy(folder = Folder.Archive).key, letter.key)
        assertNotEquals(letter.copy(validity = 1).key, letter.key)
        val id = letter.request("open").getJSONObject("id")
        assertEquals(3000000001L, id.getLong("uid"))
        assertEquals(4000000000L, id.getLong("validity"))
    }

    @Test
    fun imageTrustIsAccountSpecificAndNeverUsesReplyToOrSentRecipients() {
        val source = letter.copy(address = "News@example.org", reply = "reply@example.org")
        val trust = ImageTrust().change(source.owner, source.address, true)
        val restored = ImageTrust.parse(JSONObject(trust.json().toString()))
        assertTrue(restored.allows(source.copy(address = "news@example.org")))
        assertFalse(restored.allows(source.copy(owner = "other")))
        assertFalse(restored.allows(source.copy(folder = Folder.Sent)))
        assertFalse(restored.allows(source.copy(address = "news+other@example.org")))
        assertFalse(restored.allows(source.copy(address = source.reply)))
        assertNull(source.copy(address = "").imageSender)
        assertFalse(restored.change(source.owner, source.address, false).allows(source))
        assertFalse(restored.without(source.owner).allows(source))
    }

    @Test
    fun replyAllKeepsCopiesAndExcludesOwnAddresses() {
        val headers =
            MessageRecipients(
                listOf("team@example.org"),
                listOf("me@example.org", "Co@example.org"),
                listOf("co@example.org", "other@example.org", "cc@example.org"),
            )
        val source = letter.copy(owner = "me@example.org", recipients = headers)
        val reply = Draft.replyAll(source, listOf("OTHER@example.org"))
        assertEquals("team@example.org, Co@example.org", reply.to)
        assertEquals("cc@example.org", reply.request().getString("cc"))
        assertEquals(source.parent, reply.parent)
        assertEquals(
            "Co@example.org",
            Draft.replyAll(source.copy(folder = Folder.Sent), emptyList()).to,
        )
        assertNull(Draft.replyTo(source).cc)
    }

    @Test
    fun forwardStartsANewThreadWithRemovableFiles() {
        val file = Attachment("2", "report.pdf", "application/pdf", 321, "")
        val image = Attachment("3", "logo.png", "image/png", 42, "logo")
        val forward =
            Draft.forward(letter, MessageBody("Minutes", files = listOf(file, image)), "Monday")
        assertTrue(forward.to.isEmpty())
        assertTrue(forward.parent.isEmpty())
        assertTrue(forward.subject.startsWith("Fwd:"))
        assertTrue(forward.body.endsWith("Minutes"))
        assertEquals(listOf(file), forward.forwarded)
        assertEquals(letter, forward.forwardSource)
    }

    @Test
    fun replyQuoteFollowsTheNewTextAndCanBeRemovedBeforeSending() {
        val attachment = Attachment("2", "report.pdf", "application/pdf", 321, "")
        val message = MessageBody("Minutes\r\n\r\n> Earlier text\r\n", files = listOf(attachment))
        val draft = Draft.replyTo(letter).withReplyQuote(letter, message, "Monday")
        val quote = requireNotNull(draft.quote)
        assertTrue(quote.startsWith("On Monday, "))
        assertTrue(quote.endsWith(" wrote:\n> Minutes\n>\n>> Earlier text"))
        assertTrue(draft.body.isEmpty())
        assertTrue(draft.files.isEmpty() && draft.forwarded.isEmpty())
        val edited = draft.copy(body = "Thanks!")
        assertEquals("Thanks!\n\n$quote", edited.request().getString("body"))
        assertEquals("Thanks!", edited.copy(quote = null).request().getString("body"))
        val sent = draft.withReplyQuote(letter.copy(folder = Folder.Sent), message, "")
        assertTrue(requireNotNull(sent.quote).startsWith("${letter.owner} wrote:"))
    }

    @Test
    fun replyPreservesAccountThreadAndRecipient() {
        val reply = Draft.replyTo(letter)
        assertEquals("team@example.org", reply.to)
        assertEquals("work", reply.from)
        assertEquals("Re: Budget", reply.subject)
        assertEquals("id@host", reply.request().getString("parent"))
        assertTrue(letter.matches("ada"))
    }
}
