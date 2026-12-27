package co.jolars.brev

import java.net.URI
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MailTest {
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
    fun inboxCacheTracksReadStateAndMovesOnlyForMatchingMessageIds() {
        assertFalse(response.applyChange(letter.copy(folder = Folder.Sent).request("delete")))
        assertFalse(response.applyChange(letter.copy(validity = 9).request("archive")))
        assertFalse(response.applyChange(letter.copy(uid = 4).request("delete")))
        assertFalse(response.applyChange(letter.request("open")))
        assertTrue(response.applyChange(letter.request("seen").put("seen", false)))
        assertFalse(Page.parse("work", Folder.Inbox, response).letters.single().seen)
        assertTrue(response.applyChange(letter.request("delete")))
        assertTrue(Page.parse("work", Folder.Inbox, response).letters.isEmpty())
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
    fun replyPreservesAccountThreadAndRecipient() {
        val reply = Draft.replyTo(letter)
        assertEquals("team@example.org", reply.to)
        assertEquals("work", reply.from)
        assertEquals("Re: Budget", reply.subject)
        assertEquals("id@host", reply.request().getString("parent"))
        assertTrue(letter.matches("ada"))
    }
}
