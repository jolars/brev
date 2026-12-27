package co.jolars.brev

import java.net.URI
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MailTest {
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
