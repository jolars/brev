package co.jolars.epost

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MailTest {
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
