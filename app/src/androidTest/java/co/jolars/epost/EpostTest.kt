package co.jolars.epost

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class EpostTest {
    @get:Rule val ui = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun pullToRefreshWorksInEmptyAndPopulatedFolders() {
        val store = AccountStore(app, "refresh-test")
        store.save(listOf(Account(Provider.Fastmail, "ada@example.org", "ada@example.org", "fake")))
        val calls = AtomicInteger()
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                check(request.getString("op") == "list")
                check(request.getString("folder") == "Inbox" && request.getInt("before") == 0)
                val count = calls.getAndIncrement()
                val rows =
                    (count downTo 1).joinToString(",") {
                        """{"uid":$it,"validity":2,"subject":"Message $it","date":$it,"seen":false}"""
                    }
                JSONObject("""{"before":0,"messages":[$rows]}""")
            }
        }
        ui.setContent { MaterialTheme { Epost(model) } }
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("No messages to show").fetchSemanticsNodes().isNotEmpty()
        }
        repeat(2) { index ->
            ui.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
            val subject = "Message ${index + 1}"
            ui.waitUntil(5000) { ui.onAllNodesWithText(subject).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(subject).assertIsDisplayed()
            assertEquals(index + 2, calls.get())
        }
        ui.onNodeWithContentDescription("Refresh").assertDoesNotExist()
        store.save(emptyList())
    }

    @Test
    fun nativeRequestCrossesJniWithoutNetwork() {
        val account = Account(Provider.Ku, "test@example.org", "test", "")
        val failure =
            runCatching {
                    MailEngine.execute(
                        account,
                        "",
                        JSONObject().put("op", "list").put("folder", "Inbox"),
                    )
                }
                .exceptionOrNull()
        assertTrue(failure is MailFailure)
        assertEquals("Check your account details.", failure?.message)
    }

    @Test
    fun readReplyAndArchiveWithEncryptedAccount() {
        val store = AccountStore(app, "test-accounts")
        val fake = Account(Provider.Fastmail, "ada@example.org", "ada@example.org", "test-password")
        store.save(listOf(fake))
        val encrypted = File(app.noBackupFilesDir, "test-accounts").readBytes().decodeToString()
        assertFalse(encrypted.contains(fake.secret))
        assertEquals(fake.secret, store.load().single().secret)
        val requests = mutableListOf<JSONObject>()
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                requests.add(request)
                when (request.getString("op")) {
                    "list" ->
                        JSONObject(
                            """{"before":0,"messages":[{"uid":34,"validity":2,"name":"Rita",
                        "address":"rita@example.org","subject":"Conference notes","seen":false,
                        "reply":"team@example.org","parent":"mail-id@example.org"}]}"""
                        )
                    "open" -> JSONObject().put("body", "Here are the minutes.")
                    else -> JSONObject()
                }
            }
        }
        ui.setContent { MaterialTheme { Epost(model) } }
        fun waitFor(label: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        waitFor("Conference notes")
        ui.onNodeWithText("Conference notes").performClick()
        waitFor("Here are the minutes.")
        waitFor("Mark unread")
        ui.onNodeWithText("Reply").performClick()
        ui.onNodeWithText("team@example.org").assertExists()
        ui.onNodeWithText("Write a message").performTextInput("Thanks!")
        ui.onNodeWithText("Send").performClick()
        waitFor("Sent")
        ui.onNodeWithText("Archive").performClick()
        waitFor("Archived")
        ui.onNodeWithText("Conference notes").assertDoesNotExist()
        assertEquals(
            listOf("list", "open", "seen", "send", "archive"),
            requests.map { it.getString("op") },
        )
        assertEquals("Thanks!", requests[3].getString("body"))
        assertEquals("mail-id@example.org", requests[3].getString("parent"))
        store.save(emptyList())
    }
}
