package co.jolars.brev

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BrevTest {
    @get:Rule val ui = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun mailboxScrollbarAppearsDragsAndFades() {
        val state = LazyListState()
        ui.setContent {
            BrevTheme {
                MailColumn(
                    Modifier.fillMaxWidth().height(300.dp),
                    state,
                    contentPadding = PaddingValues(0.dp),
                ) {
                    items(1000) { Text("Row $it", Modifier.height(60.dp)) }
                }
            }
        }
        val bar = ui.onNodeWithTag("mail-scrollbar")
        bar.assertDoesNotExist()
        ui.mainClock.autoAdvance = false
        try {
            ui.onNode(hasScrollToIndexAction()).performTouchInput {
                down(center)
                moveBy(Offset(0f, -height * 0.25f), 150)
            }
            ui.mainClock.advanceTimeBy(100)
            ui.onNode(hasScrollToIndexAction()).performTouchInput {
                advanceEventTime(250)
                up()
            }
            ui.mainClock.advanceTimeBy(100)
            bar.assertIsDisplayed().performTouchInput {
                swipe(center, center + Offset(0f, height * 2f), 250)
            }
            ui.mainClock.advanceTimeBy(100)
            assertTrue(state.firstVisibleItemIndex > 100)
            ui.mainClock.advanceTimeBy(1500)
            bar.assertDoesNotExist()
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test
    fun queuedMovesCannotBeRedirectedByRemapping() {
        val store = AccountStore(app, "pending-folder-test")
        val account = Account(Provider.Fastmail, "pending@example.org", "test", "fake")
        val move = Move(account.key, Folder.Inbox, 1, 1, Folder.Archive)
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.cache.saveMoves(account.key, listOf(move))
        val catalog =
            FolderCatalog(
                JSONObject(
                    """{"automatic":{"Archive":"Stored"},"available":["Stored","Projects"]}"""
                )
            )
        val projects = Folder.valueOf("imap:Projects")
        val client = MailClient(app, store, { _, _, _ -> error("Unexpected network request") })
        runBlocking(Dispatchers.Main) {
            client.load()
            val failure =
                runCatching {
                        client.mapFolders(account.key, catalog, mapOf(Folder.Archive to projects))
                    }
                    .exceptionOrNull()
            assertTrue(failure is MailFailure)
            client.mapFolders(account.key, catalog, mapOf(Folder.Sent to projects))
        }
        assertEquals(mapOf(Folder.Sent to projects), store.load().single().folders)
        assertEquals(listOf(move), store.cache.moves(account.key))
        store.cache.remove(account.key)
        store.save(emptyList())
    }

    @Test
    fun accountFolderPickerSavesAndRestoresAutomaticArchive() {
        val store = AccountStore(app, "special-folder-test")
        val account = Account(Provider.Fastmail, "folders@example.org", "test", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        val model = ui.runOnUiThread {
            MailModel(app, store) { current, _, request ->
                if (request.getString("op") == "folders") {
                    JSONObject(
                        """{"automatic":{"Archive":"Stored"},"available":["Stored","Projects"],"folders":["Projects"]}"""
                    )
                } else {
                    val folder = Folder.valueOf(request.getString("folder"))
                    val label = current.folders[folder]?.label ?: folder.label
                    JSONObject(
                        """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"Mail in $label","seen":true}]}"""
                    )
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        fun waitFor(label: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        fun mapArchive(current: String, next: String) {
            ui.onNodeWithContentDescription("Settings").performClick()
            ui.onNodeWithText("Accounts").performClick()
            ui.onNodeWithText("Special folders").performScrollTo().performClick()
            waitFor(current)
            ui.onNodeWithText(current).performClick()
            ui.onNodeWithText(next).performScrollTo().performClick()
            ui.onNodeWithText("Save").performClick()
            ui.waitUntil(5000) { !model.busy }
            ui.onNodeWithContentDescription("Back").performClick()
        }
        waitFor("Mail in Inbox")
        mapArchive("Automatic (Stored)", "Projects")
        assertEquals(Folder.valueOf("imap:Projects"), store.load().single().folders[Folder.Archive])
        ui.onNodeWithText("Archive").performClick()
        waitFor("Mail in Projects")
        mapArchive("Projects", "Automatic (Stored)")
        assertTrue(store.load().single().folders.isEmpty())
        waitFor("Mail in Archive")
        ui.onNodeWithText("Mail in Projects").assertDoesNotExist()
        store.save(emptyList())
    }

    @Test
    fun drawerOpensTheCustomFolderInTheChosenAccount() {
        val store = AccountStore(app, "drawer-test")
        val accounts =
            listOf("one@example.org", "two@example.org").map {
                Account(Provider.Fastmail, it, it, "fake")
            }
        accounts.forEach { store.cache.remove(it.key) }
        store.save(accounts)
        val model = ui.runOnUiThread {
            MailModel(app, store) { account, _, request ->
                if (request.getString("op") == "folders")
                    JSONObject("""{"folders":["Projects/Brev"]}""")
                else {
                    val label = account.key + " " + request.getString("folder")
                    JSONObject(
                        """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"$label","seen":true}]}"""
                    )
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        fun waitFor(label: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        waitFor("two@example.org Inbox")
        val row = ui.onNodeWithText("two@example.org Inbox").fetchSemanticsNode().boundsInRoot
        val divider =
            ui.onAllNodesWithTag("message-divider").onFirst().fetchSemanticsNode().boundsInRoot
        assertEquals(row.left, divider.left, 0f)
        assertEquals(row.right, divider.right, 0f)
        val buttons = Folder.entries.map { ui.onNodeWithText(it.label).getUnclippedBoundsInRoot() }
        fun iconEdge(label: String, left: Boolean): Float {
            val icon = ui.onNodeWithContentDescription(label)
            val bounds = icon.getUnclippedBoundsInRoot()
            val pixels = icon.captureToImage().toPixelMap()
            val background = pixels[0, 0].luminance()
            val columns =
                (0 until pixels.width).filter { x ->
                    (0 until pixels.height).any { y ->
                        kotlin.math.abs(pixels[x, y].luminance() - background) > 0.1f
                    }
                }
            val edge = if (left) columns.first() else columns.last() + 1
            return bounds.left.value + (bounds.right - bounds.left).value * edge / pixels.width
        }
        val left = iconEdge("Mailboxes", true)
        val right = iconEdge("Settings", false)
        assertEquals(left, buttons.first().left.value, 1f)
        val required =
            buttons.sumOf { (it.right - it.left).value.toDouble() } + 4 * (buttons.size - 1)
        if (required <= right - left) {
            assertEquals(right, buttons.last().right.value, 1f)
            val gaps = buttons.zipWithNext { left, right -> (right.left - left.right).value }
            assertTrue(gaps.max() - gaps.min() <= 1f)
        }
        ui.onNodeWithText("two@example.org").assertDoesNotExist()
        ui.onNodeWithContentDescription("Mailboxes").performClick()
        ui.onNodeWithText("two@example.org").performClick()
        waitFor("Projects/Brev")
        ui.onNodeWithText("Projects/Brev").performScrollTo().performClick()
        waitFor("two@example.org imap:Projects/Brev")
        ui.onNodeWithText("one@example.org imap:Projects/Brev").assertDoesNotExist()
        ui.onNodeWithContentDescription("Mailboxes").performClick()
        ui.onNodeWithText("All accounts").performClick()
        waitFor("one@example.org Inbox")
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Accounts").performClick()
        ui.onNodeWithText("Add account").assertExists()
        store.save(emptyList())
    }

    @Test
    fun emailIntentsResolveToBrevAndOpenEditableFieldsWithoutFiles() {
        for (action in listOf(Intent.ACTION_SENDTO, Intent.ACTION_VIEW)) {
            val request =
                Intent(action, Uri.parse("mailto:ada+news@example.org?subject=Hello"))
                    .setPackage(app.packageName)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .putExtra(Intent.EXTRA_EMAIL, arrayOf("fallback@example.org"))
                    .putExtra(Intent.EXTRA_CC, arrayOf("bo@example.org", "cy@example.org"))
                    .putExtra(Intent.EXTRA_TEXT, "Message")
                    .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://example.org/file"))
            assertNotNull(request.resolveActivity(app.packageManager))
            assertTrue(request.isMailRequest)
            assertTrue(request.sharedFiles().isEmpty())
            assertEquals(
                Draft(
                    "me@example.org",
                    "ada+news@example.org",
                    "Hello",
                    "Message",
                    cc = "bo@example.org, cy@example.org",
                ),
                request.mailDraft("me@example.org"),
            )
            request.data = Uri.parse("mailto:")
            assertEquals("fallback@example.org", request.mailDraft("me@example.org").to)
            request.data = Uri.parse("https://example.org/")
            assertFalse(request.isMailRequest)
            assertNull(request.resolveActivity(app.packageManager))
        }
    }

    @Test
    fun incomingSharesAcceptSingleOrMultipleFiles() {
        val first = Uri.parse("content://example.org/a")
        val second = Uri.parse("content://example.org/b")
        val single = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, first)
        val multiple =
            Intent(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(first, second, first))
        assertEquals(listOf(first), single.sharedFiles())
        assertEquals(listOf(first, second), multiple.sharedFiles())
        assertTrue(
            Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_STREAM, first).sharedFiles().isEmpty()
        )
    }

    @Test
    fun senderImagePermissionCanBeGrantedAndRevoked() {
        val message = runBlocking {
            MessageBody("Fallback", """<img src="https://example.org/pixel">""").prepareReader()
        }
        val sender = "news@example.org"
        val trusted = mutableStateOf(false)
        ui.setContent {
            Column {
                val state =
                    androidx.compose.runtime.remember(trusted.value) {
                        MessageDisplay(trusted.value)
                    }
                MessageFormatMenu(message, state, sender, true) { _, allow ->
                    trusted.value = allow
                }
                MessageImageBanner(message, state)
                MessageContent(message, state) { _, allow, _ ->
                    Text(if (allow) "Allowed" else "Blocked")
                }
            }
        }
        ui.onNodeWithContentDescription("Message options").performClick()
        ui.onNodeWithText("Always show images from this sender").performClick()
        ui.onNodeWithText("Allowed").assertIsDisplayed()
        ui.onNodeWithText("Show images").assertDoesNotExist()
        ui.onNodeWithContentDescription("Message options").performClick()
        ui.onNodeWithText("Block images from this sender").performClick()
        ui.onNodeWithText("Blocked").assertIsDisplayed()
        ui.onNodeWithText("Show images").assertIsDisplayed()
    }

    @Test
    fun fixedWidthEmailFitsBothEdgesOfTheReader() {
        val message = runBlocking {
            MessageBody(
                    "Fallback",
                    """
                <table width="640" cellspacing="0" cellpadding="0" style="table-layout:fixed;height:180px">
                <tr><td style="background:#00ff00">Left</td><td style="background:#0000ff">Right</td></tr>
                </table>
            """,
                )
                .prepareReader()
        }
        val state = MessageDisplay().apply { originalColors = true }
        ui.setContent {
            Box(Modifier.width(280.dp).height(160.dp).testTag("html-card")) {
                MessageContent(message, state)
            }
        }
        ui.waitUntil(5000) {
            val pixels = ui.onNodeWithTag("html-card").captureToImage().toPixelMap()
            val left = pixels[pixels.width / 4, pixels.height / 8]
            val right = pixels[pixels.width * 3 / 4, pixels.height / 8]
            left.green > 0.9f && left.blue < 0.1f && right.blue > 0.9f && right.green < 0.1f
        }
    }

    @Test
    fun htmlAppearsBelowTheHeaderWithoutCoveringIt() {
        val message = runBlocking {
            MessageBody("Fallback", """<div style="background:#00ff00;height:1200px">Body</div>""")
                .prepareReader()
        }
        val show = mutableStateOf(false)
        val state = MessageDisplay().apply { originalColors = true }
        val readerScroll = LazyListState()
        lateinit var root: View
        ui.setContent {
            root = LocalView.current.rootView
            ZoomableReaderPage(state) {
                LazyColumn(state = readerScroll) {
                    item {
                        Box(
                            Modifier.fillMaxWidth()
                                .height(64.dp)
                                .background(Color.Red)
                                .testTag("reader-header")
                        )
                    }
                    item { if (show.value) MessageContent(message, state) }
                }
            }
        }
        ui.runOnIdle { show.value = true }
        ui.waitUntil(5000) {
            val pixels = ui.onRoot().captureToImage().toPixelMap()
            val x = pixels.width / 2
            val header = pixels[x, 10]
            assertTrue("HTML covered the header", header.red > 0.9f && header.green < 0.1f)
            val body = pixels[x, pixels.height / 2]
            body.green > 0.9f && body.red < 0.1f
        }
        val header = ui.onNodeWithTag("reader-header")
        val originalHeight = header.fetchSemanticsNode().boundsInRoot.height
        fun htmlView(view: View): WebView? {
            if (view is WebView) return view
            if (view !is ViewGroup) return null
            return (0 until view.childCount).firstNotNullOfOrNull { htmlView(view.getChildAt(it)) }
        }
        ui.runOnIdle {
            val web = requireNotNull(htmlView(root))
            web.scrollTo(25, 50)
            assertEquals(0, web.scrollX)
            assertEquals(0, web.scrollY)
        }
        ui.onRoot().performTouchInput {
            val y = height * 0.45f
            down(0, Offset(width * 0.4f, y))
            down(1, Offset(width * 0.6f, y))
            for (step in 1..5) {
                val distance = width * (0.1f + step * 0.025f)
                moveTo(0, Offset(center.x - distance, y))
                moveTo(1, Offset(center.x + distance, y))
            }
            up(1)
            up(0)
        }
        assertTrue(header.fetchSemanticsNode().boundsInRoot.height > originalHeight * 1.4f)
        ui.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(Offset(width / 2f, height * 0.7f), Offset(width / 2f, height * 0.3f))
        }
        ui.waitUntil(5000) { readerScroll.firstVisibleItemIndex > 0 }
    }

    @Test
    fun imageConsentIsLimitedToOneOpenMessage() {
        val key = mutableStateOf("first")
        val message = runBlocking {
            MessageBody("Fallback", """<p>Text</p><img src="https://example.org/pixel">""")
                .prepareReader()
        }
        ui.setContent {
            Column {
                val state = androidx.compose.runtime.remember(key.value) { MessageDisplay() }
                MessageFormatMenu(message, state, null, true) { _, _ -> }
                MessageImageBanner(message, state)
                MessageContent(message, state) { _, allow, _ ->
                    Text(if (allow) "Allowed" else "Blocked")
                }
            }
        }
        fun waitBlocked() {
            ui.waitUntil(5000) {
                ui.onAllNodesWithText("Blocked").fetchSemanticsNodes().isNotEmpty()
            }
        }
        waitBlocked()
        ui.onNodeWithText("Remote images blocked").assertIsDisplayed()
        ui.onNodeWithText("Show images").performClick()
        ui.onNodeWithText("Remote images blocked").assertDoesNotExist()
        ui.onNodeWithText("Show images").assertDoesNotExist()
        ui.onNodeWithText("Allowed").assertIsDisplayed()
        ui.onNodeWithText("Plain text").assertDoesNotExist()
        ui.onNodeWithContentDescription("Message options").performClick()
        ui.onNodeWithText("Plain text").performClick()
        ui.onNodeWithText("Fallback").assertIsDisplayed()
        ui.onNodeWithContentDescription("Message options").performClick()
        ui.onNodeWithText("Show HTML").performClick()
        ui.onNodeWithText("Allowed").assertIsDisplayed()
        ui.runOnIdle { key.value = "second" }
        waitBlocked()
        ui.onNodeWithText("Show images").assertIsDisplayed()
        ui.runOnIdle { key.value = "first" }
        waitBlocked()
    }

    @Test
    fun unreadMessageUsesThreeLinesWithRegularPreview() {
        val store = AccountStore(app, "row-preview-test")
        val account = Account(Provider.Fastmail, "preview@example.org", "preview", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.saveFetch(FetchSettings(retention = Retention.All))
        val subject = "Quarterly review ".repeat(12).trim()
        val now = java.time.ZonedDateTime.now()
        val date = now.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        val page =
            JSONObject(
                """{"before":0,"messages":[{"uid":1,"validity":2,"date":${now.toEpochSecond()},"name":"Ada","subject":"$subject","seen":false}]}"""
            )
        store.cache.put(account.key, Folder.Inbox, page)
        val letter = Page.parse(account.key, Folder.Inbox, page).letters.single()
        store.cache.body(letter, Retention.All, MessageBody("First line\n   second line"))
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                check(request.getString("op") == "list")
                page
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        val preview = "First line second line"
        ui.waitUntil(5000) { ui.onAllNodesWithText(preview).fetchSemanticsNodes().isNotEmpty() }
        fun checkLine(text: String, weight: FontWeight): Float {
            val node = ui.onNodeWithText(text, useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(1, layout.lineCount)
            assertEquals(weight, layout.layoutInput.style.fontWeight)
            if (text == subject || text == preview)
                assertEquals(14.sp, layout.layoutInput.style.fontSize)
            return node.fetchSemanticsNode().boundsInRoot.top
        }
        val titleTop = checkLine(subject, FontWeight.Bold)
        assertTrue(checkLine("Ada", FontWeight.Bold) < titleTop)
        assertTrue(checkLine(date, FontWeight.Bold) < titleTop)
        val dot =
            ui.onNodeWithTag("unread-dot", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val stamp =
            ui.onNodeWithText(date, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(dot.right < stamp.left)
        assertEquals(stamp.center.y, dot.center.y, 1f)
        assertTrue(checkLine(preview, FontWeight.Normal) > titleTop)
        store.save(emptyList())
    }

    @Test
    fun fullDownloadRestoresTextOfflineAndRespectsChanges() {
        val store = AccountStore(app, "download-test")
        val account = Account(Provider.Fastmail, "local@example.org", "local", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.saveFetch(FetchSettings(retention = Retention.All))
        val invite = Attachment("2", "meeting.ics", "text/calendar", 120, "")
        val calendar =
            "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:meeting\nSUMMARY:Lunch\nDTSTART:20270101T120000Z\nEND:VEVENT\nEND:VCALENDAR"
        val calls = CopyOnWriteArrayList<String>()
        val client =
            MailClient(
                app,
                store,
                { _, _, request ->
                    val op = request.getString("op")
                    calls.add(op)
                    when (op) {
                        "inventory" -> JSONObject("""{"validity":5,"ids":[-12]}""")
                        "headers" ->
                            JSONObject(
                                """{"messages":[{"uid":12,"validity":5,"date":100,"seen":true,"size":150,"subject":"Test","references":[],"files":[${invite.json()}]}],"before":0}"""
                            )
                        "bodies" ->
                            JSONObject()
                                .put(
                                    "12",
                                    JSONObject()
                                        .put("body", "Saved text")
                                        .put("calendar", calendar)
                                        .put("html", "<b>Saved text</b>"),
                                )
                        else -> error("Unexpected request")
                    }
                },
            )
        runBlocking(Dispatchers.Main) {
            client.sync(null)
            assertEquals(Folder.entries.size, calls.count { it == "headers" })
            assertEquals(Folder.entries.size, calls.count { it == "bodies" })
            calls.clear()
            client.sync(null)
            assertEquals(List(Folder.entries.size) { "inventory" }, calls.toList())
            val offline = MailClient(app, store, { _, _, _ -> throw MailFailure("Offline") })
            offline.load()
            for (folder in Folder.entries) {
                val letter = offline.cached(account.key, folder)!!.letters.single()
                assertEquals(
                    MessageBody(
                        "Saved text",
                        "<b>Saved text</b>",
                        files = listOf(invite),
                        invitation = parseInvitation(calendar),
                    ),
                    offline.read(letter),
                )
            }
            offline.configure(
                FetchSettings(
                    retention = Retention.All,
                    bodyOverrides = mapOf(account.key to Retention.OnDemand),
                )
            )
            val letter = offline.cached(account.key, Folder.Inbox)!!.letters.single()
            assertTrue(runCatching { offline.read(letter) }.exceptionOrNull() is MailFailure)
            offline.replace(account.key, null)
        }
    }

    @Test
    fun fetchingNewHeadersCachesEligibleBodiesBeforeFirstOpen() {
        val store = AccountStore(app, "prefetch-test")
        val account = Account(Provider.Fastmail, "prefetch@example.org", "prefetch", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.saveFetch(FetchSettings(FetchInterval.Hour, retention = Retention.Month))
        val today = System.currentTimeMillis() / 1000
        val requests = CopyOnWriteArrayList<String>()
        val client =
            MailClient(
                app,
                store,
                { _, _, request ->
                    val op = request.getString("op")
                    requests.add(op)
                    when (op) {
                        "list" ->
                            JSONObject(
                                """{"before":0,"messages":[
                    {"uid":8,"validity":2,"date":$today,"subject":"New mail"},
                    {"uid":7,"validity":2,"date":1,"subject":"Older mail"}
                    ]}"""
                            )
                        "bodies" -> {
                            assertEquals("[8]", request.getJSONArray("uids").toString())
                            JSONObject(
                                """{"8":{"body":"Available offline","html":"<p>Available offline</p>"}}"""
                            )
                        }
                        else -> error("Unexpected request")
                    }
                },
            )
        try {
            runBlocking(Dispatchers.Main) {
                client.fetch(FetchInterval.Hour)
                client.fetch(FetchInterval.Hour)
                val newest = client.cached(account.key, Folder.Inbox)!!.letters.first()
                assertEquals("Available offline", client.read(newest).text)
                assertEquals(listOf("list", "bodies", "list"), requests.toList())

                client.configure(
                    FetchSettings(
                        FetchInterval.Hour,
                        bodyOverrides = mapOf(account.key to Retention.OnDemand),
                    )
                )
                client.fetch(FetchInterval.Hour)
                assertEquals(listOf("list", "bodies", "list", "list"), requests.toList())
            }
        } finally {
            store.cache.remove(account.key)
            store.save(emptyList())
        }
    }

    @Test
    fun scheduledChecksUseOverridesAndRestoreEncryptedInboxHeaders() {
        val store = AccountStore(app, "fetch-test")
        val accounts =
            listOf("one", "two", "three").map {
                Account(Provider.Fastmail, "$it@example.org", it, "fake")
            }
        store.save(accounts)
        store.saveFetch(FetchSettings())
        store.saveInbox(JSONObject())
        val requests = CopyOnWriteArrayList<String>()
        var scheduled = emptySet<FetchInterval>()
        fun newClient() =
            MailClient(
                app,
                store,
                { account, _, request ->
                    check(
                        request.getString("op") == "list" && request.getString("folder") == "Inbox"
                    )
                    requests.add(account.login)
                    if (account.login == "two") throw MailFailure("Offline")
                    JSONObject(
                        """{"before":0,"messages":[{"uid":8,"validity":2,"subject":"Private header","seen":false}]}"""
                    )
                },
            ) {
                scheduled = it
            }
        runBlocking(Dispatchers.Main) {
            val client = newClient()
            client.load()
            client.configure(
                FetchSettings(FetchInterval.Hour, mapOf(accounts[2].key to FetchInterval.Manual))
            )
            assertEquals(setOf(FetchInterval.Hour), scheduled)
            client.fetch(FetchInterval.QuarterHour)
            assertTrue(requests.isEmpty())
            client.fetch(FetchInterval.Hour)
            assertEquals(listOf("one", "two"), requests.sorted())
            val restored = newClient()
            restored.load()
            val key = accounts.first().key
            assertEquals(
                "Private header",
                restored.cached(key, Folder.Inbox)?.letters?.single()?.subject,
            )
            assertNull(restored.cached(accounts[1].key, Folder.Inbox))
            val bytes =
                File(app.noBackupFilesDir, "fetch-test.mail")
                    .walk()
                    .first { it.name.endsWith(".headers") }
                    .readBytes()
            assertFalse(bytes.decodeToString().contains("Private header"))
            restored.configure(FetchSettings())
            assertTrue(scheduled.isEmpty())
            assertNotNull(restored.cached(key, Folder.Inbox))
            restored.replace(key, null)
            assertNull(restored.cached(key, Folder.Inbox))
        }
        store.save(emptyList())
    }

    @Test
    fun offlineMovesRetryInOrderAfterRestart() {
        val store = AccountStore(app, "move-retry-test")
        val owner = "offline@example.org"
        store.cache.remove(owner)
        store.save(listOf(Account(Provider.Fastmail, owner, owner, "fake")))
        val moves =
            listOf(
                Move(owner, Folder.Inbox, 2, 7, Folder.Archive),
                Move(owner, Folder.Inbox, 2, 8, Folder.Trash),
            )
        store.cache.saveMoves(owner, moves)
        val attempts = CopyOnWriteArrayList<Move>()
        fun client() =
            MailClient(
                app,
                store,
                { _, _, request ->
                    attempts.add(Move.parse(owner, request))
                    if (attempts.size == 1) throw MailFailure("Offline", retryable = true)
                    JSONObject()
                },
            )
        runBlocking(Dispatchers.Main) {
            val offline = client()
            assertTrue(offline.retryMoves())
            assertEquals(moves.map { it.key }.toSet(), offline.moving.keys.toSet())
            val online = client()
            assertFalse(online.retryMoves())
            assertTrue(online.moving.isEmpty())
        }
        assertEquals(listOf(moves.first()) + moves, attempts)
        assertTrue(store.cache.moves(owner).isEmpty())
        store.save(emptyList())
    }

    @Test
    fun selectionMenuRestoresMixedReadFlagsAndMovesToCustomFolder() {
        val store = AccountStore(app, "selection-menu-test")
        val account = Account(Provider.Fastmail, "ada@example.org", "Ada", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        val flags = CopyOnWriteArrayList<Pair<Long, Boolean>>()
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                when (request.getString("op")) {
                    "list" ->
                        JSONObject(
                            """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"First","seen":true},{"uid":2,"validity":2,"subject":"Second","seen":false}]}"""
                        )
                    "folders" -> JSONObject("""{"folders":["Projects/Brev"]}""")
                    "seen" -> {
                        flags.add(
                            request.getJSONObject("id").getLong("uid") to request.getBoolean("seen")
                        )
                        JSONObject()
                    }
                    else -> error("Unexpected request")
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        fun openMenu() {
            ui.onNodeWithContentDescription("Select First").performClick()
            ui.onNodeWithText("Second").performClick()
            ui.onNodeWithText("Mark read").assertDoesNotExist()
            val toolbar =
                listOf(
                        ui.onNodeWithContentDescription("Clear selection"),
                        ui.onNodeWithText("2 selected"),
                        ui.onNodeWithContentDescription("Archive selected"),
                        ui.onNodeWithContentDescription("Delete selected"),
                        ui.onNodeWithContentDescription("More selection actions"),
                    )
                    .map { it.fetchSemanticsNode().boundsInRoot }
            assertTrue(toolbar.zipWithNext().all { (left, right) -> left.right <= right.left })
            ui.onNodeWithContentDescription("More selection actions").performClick()
        }
        for ((uid, seen) in listOf(2L to true, 1L to false)) {
            openMenu()
            ui.onNodeWithText(if (seen) "Mark read" else "Mark unread").performClick()
            ui.waitUntil(5000) { !model.busy && model.notice != null }
            ui.onNodeWithText("Undo").performClick()
            ui.waitUntil(5000) { !model.busy }
            assertEquals(listOf(uid to seen, uid to !seen), flags.toList())
            flags.clear()
        }
        openMenu()
        ui.onNodeWithText("Move to folder").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Projects/Brev").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Projects/Brev").performScrollTo().performClick()
        ui.onNodeWithText("Moved to Projects/Brev").assertIsDisplayed()
        ui.waitUntil(3000) { store.cache.moves(account.key).size == 2 }
        assertTrue(
            store.cache.moves(account.key).all { it.destination.name == "imap:Projects/Brev" }
        )
        ui.onNodeWithText("Undo").performClick()
        ui.waitUntil(3000) { store.cache.moves(account.key).isEmpty() }
        ui.onNodeWithText("First").assertIsDisplayed()
        ui.onNodeWithText("Second").assertIsDisplayed()
        store.save(emptyList())
    }

    @Test
    fun senderSelectionMovesAcrossAccountsWithOneUndo() {
        val store = AccountStore(app, "selection-test")
        val accounts =
            listOf("Ada", "Bo").map { Account(Provider.Fastmail, "$it@example.org", it, "fake") }
        accounts.forEach { store.cache.remove(it.key) }
        store.save(accounts)
        val calls = CopyOnWriteArrayList<String>()
        val model = ui.runOnUiThread {
            MailModel(app, store) { account, _, request ->
                calls.add(request.getString("op"))
                JSONObject(
                    """{"before":0,"messages":[{"uid":1,"validity":2,"name":"${account.login}","subject":"From ${account.login}","seen":false}]}"""
                )
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        val ada = ui.onNodeWithContentDescription("Select From Ada")
        val bo = ui.onNodeWithText("From Bo")
        bo.performTouchInput { longClick() }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Deselect From Bo").assertIsDisplayed()
        bo.performClick()
        ui.onNodeWithContentDescription("Search mail").assertIsDisplayed()
        ada.performClick()
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Compose").assertDoesNotExist()
        ui.onNodeWithContentDescription("Deselect From Ada").performClick()
        ui.onNodeWithContentDescription("Search mail").assertIsDisplayed()
        for (action in listOf("Archive", "Delete")) {
            ada.performClick()
            bo.performClick()
            ui.onNodeWithText("2 selected").assertIsDisplayed()
            bo.performTouchInput { swipeLeft() }
            ui.onNodeWithText("2 selected").assertIsDisplayed()
            ui.onNodeWithContentDescription("$action selected").performClick()
            bo.assertDoesNotExist()
            ada.assertDoesNotExist()
            ui.waitUntil(3000) { accounts.all { store.cache.moves(it.key).size == 1 } }
            ui.onNodeWithText("Undo").performClick()
            ui.waitUntil(3000) {
                ui.onAllNodesWithContentDescription("Select From Bo")
                    .fetchSemanticsNodes()
                    .isNotEmpty() &&
                    ui.onAllNodesWithContentDescription("Select From Ada")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
            }
            assertTrue(accounts.all { store.cache.moves(it.key).isEmpty() })
        }
        assertTrue(calls.all { it == "list" })
        store.save(emptyList())
    }

    @Test
    fun conversationIncludesSentAndUndoesOnlyMovesFromTheCurrentFolder() {
        val store = AccountStore(app, "conversation-test")
        val account = Account(Provider.Fastmail, "me@example.org", "me", "fake")
        val prefs = app.getSharedPreferences("conversation-test", 0)
        prefs.edit().clear().apply()
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.cache.put(
            account.key,
            Folder.Sent,
            JSONObject(
                """{"before":0,"messages":[{"uid":3,"validity":2,"date":2,"name":"Ada","address":"ada@example.org","parent":"sent@example.org",
                "references":["root@example.org"],"subject":"Re: Plan","seen":true}]}"""
            ),
        )
        val calls = CopyOnWriteArrayList<String>()
        val model = ui.runOnUiThread {
            MailModel(app, store, prefs) { _, _, request ->
                val op = request.getString("op")
                calls.add(op)
                when (op) {
                    "list" ->
                        JSONObject(
                            """{"before":0,"messages":[
                        {"uid":1,"validity":2,"date":1,"name":"Ada","subject":"Plan","parent":"root@example.org","seen":true},
                        {"uid":2,"validity":2,"date":3,"name":"Bob","subject":"Re: Plan","parent":"tail@example.org",
                         "inReplyTo":["sent@example.org"],"seen":false}]}"""
                        )
                    "open" ->
                        JSONObject()
                            .put("body", "Body " + request.getJSONObject("id").getLong("uid"))
                    else -> JSONObject()
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        fun waitFor(label: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        waitFor("Ada, Me, Bob")
        ui.onNodeWithText("3").assertIsDisplayed()
        ui.onNodeWithText("Re: Plan").performTouchInput { swipeRight() }
        waitFor("Archived")
        ui.waitUntil(3000) { store.cache.moves(account.key).size == 2 }
        assertEquals(setOf(1L, 2L), store.cache.moves(account.key).map { it.uid }.toSet())
        ui.onNodeWithText("Undo").performClick()
        waitFor("Ada, Me, Bob")
        assertTrue(store.cache.moves(account.key).isEmpty())
        assertFalse("archive" in calls)
        ui.onNodeWithText("Re: Plan").performClick()
        waitFor("Body 2")
        ui.onNodeWithText("Body 1").assertDoesNotExist()
        val header = ui.onNodeWithText("To Ada")
        val collapsedState =
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                "Collapsed",
            )
        val expandedState =
            SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                "Expanded",
            )
        header.assert(collapsedState)
        ui.onNodeWithText("B", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("ada@example.org").assertIsDisplayed()
        val collapsed = header.fetchSemanticsNode().boundsInRoot
        assertTrue(ui.onNodeWithText("Bob").fetchSemanticsNode().boundsInRoot.top < collapsed.top)
        assertTrue(collapsed.top < ui.onNodeWithText("Ada").fetchSemanticsNode().boundsInRoot.top)
        header.performClick()
        waitFor("Body 3")
        header.assert(expandedState)
        ui.onNodeWithText("ada@example.org").assertIsDisplayed()
        assertEquals(collapsed, header.fetchSemanticsNode().boundsInRoot)
        header.performClick()
        header.assert(collapsedState)
        ui.onNodeWithText("ada@example.org").assertIsDisplayed()
        ui.onNodeWithText("Body 3").assertIsDisplayed()
        assertEquals(collapsed, header.fetchSemanticsNode().boundsInRoot)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Conversation view").performScrollTo().performClick()
        ui.onNodeWithText("Conversation view").assertIsOff()
        ui.onNodeWithText("Fuzzy search").performScrollTo().assertIsOff().performClick()
        ui.runOnIdle { assertTrue(prefs.getBoolean("fuzzySearch", false)) }
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Plan").assertExists()
        ui.onNodeWithText("Re: Plan").assertExists()
        assertFalse(prefs.getBoolean("conversationView", true))
        store.save(emptyList())
    }

    @Test
    fun swipesHideImmediatelyAndRestoreRejectedMoves() {
        val store = AccountStore(app, "swipe-test")
        store.cache.remove("ada@example.org")
        store.save(listOf(Account(Provider.Fastmail, "ada@example.org", "ada@example.org", "fake")))
        val settings = app.getSharedPreferences("swipe-test", 0)
        settings.edit().clear().apply()
        val moves = CopyOnWriteArrayList<String>()
        val release = java.util.concurrent.CountDownLatch(1)
        val model = ui.runOnUiThread {
            MailModel(app, store, settings) { _, _, request ->
                val op = request.getString("op")
                if (op == "list") {
                    val folder = request.getString("folder")
                    JSONObject(
                        """{"before":0,"messages":[{"uid":7,"validity":2,"subject":"$folder message","seen":false}]}"""
                    )
                } else {
                    val id = request.getJSONObject("id")
                    moves.add("$op ${id.getString("folder")} ${id.getLong("uid")}")
                    if (moves.size == 1) {
                        release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        throw MailFailure("Move failed")
                    }
                    JSONObject()
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        fun waitFor(label: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        waitFor("Inbox message")
        val inbox = ui.onNodeWithText("Inbox message")
        inbox.performTouchInput { swipe(center, center + Offset(width * 0.15f, 0f)) }
        inbox.performTouchInput {
            down(centerLeft)
            moveTo(centerRight)
            cancel()
        }
        ui.runOnIdle { assertTrue(moves.isEmpty()) }
        for (delete in listOf(true, false)) {
            inbox.performTouchInput {
                val start = if (delete) centerRight else centerLeft
                val direction = if (delete) -1 else 1
                down(start)
                moveTo(start + Offset(width * 0.55f * direction, 0f))
                moveTo(start + Offset(width * 0.6f * direction, height * 2f))
                up()
            }
            waitFor(if (delete) "Moved to Trash" else "Archived")
            inbox.assertDoesNotExist()
            ui.onNodeWithText("Undo").assertIsDisplayed().performClick()
            waitFor("Inbox message")
            ui.onNodeWithText("Undo").assertDoesNotExist()
            assertTrue(moves.isEmpty())
            assertTrue(store.cache.moves("ada@example.org").isEmpty())
        }
        inbox.performTouchInput { swipeLeft() }
        try {
            ui.waitUntil(9000) { moves.isNotEmpty() }
            inbox.assertDoesNotExist()
            ui.onNodeWithText("Undo").assertDoesNotExist()
            ui.runOnIdle { assertFalse(model.busy) }
        } finally {
            release.countDown()
        }
        waitFor("Move failed")
        inbox.assertIsDisplayed().performTouchInput { swipeLeft() }
        waitFor("Moved to Trash")
        inbox.assertDoesNotExist()
        ui.onNodeWithText("Trash").performScrollTo().performClick()
        waitFor("Trash message")
        val trash = ui.onNodeWithText("Trash message")
        trash.performTouchInput { swipeLeft() }
        ui.waitUntil(9000) { moves.size == 2 }
        ui.runOnIdle { assertEquals(2, moves.size) }
        trash.performTouchInput { swipeRight() }
        waitFor("Archived")
        trash.assertDoesNotExist()
        ui.waitUntil(9000) { moves.size == 3 }
        assertEquals(listOf("delete Inbox 7", "delete Inbox 7", "archive Trash 7"), moves)
        store.save(emptyList())
    }

    @Test
    fun changedSwipeSettingsPersistAndControlBothDirections() {
        val store = AccountStore(app, "settings-test")
        store.cache.remove("ada@example.org")
        store.save(listOf(Account(Provider.Fastmail, "ada@example.org", "ada@example.org", "fake")))
        val settings = app.getSharedPreferences("settings-test", 0)
        settings.edit().clear().apply()
        val moves = CopyOnWriteArrayList<String>()
        fun createModel() = ui.runOnUiThread {
            MailModel(app, store, settings) { _, _, request ->
                val op = request.getString("op")
                if (op == "list") {
                    JSONObject(
                        """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"One","seen":true},{"uid":2,"validity":2,"subject":"Two","seen":true}]}"""
                    )
                } else {
                    moves.add(op)
                    JSONObject()
                }
            }
        }
        val model = createModel()
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { ui.onAllNodesWithText("One").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Inbox").assertIsSelected()
        ui.onNodeWithContentDescription("Search mail").performTextInput("One")
        ui.onNodeWithText("Two").assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Settings").assertIsDisplayed()
        ui.onNodeWithContentDescription("Search mail").assertDoesNotExist()
        ui.onNodeWithContentDescription("Compose").assertDoesNotExist()
        ui.onNodeWithText("Send delay").performScrollTo().performClick()
        ui.onNodeWithText("20 seconds").performScrollTo().performClick()
        ui.onNodeWithText("20 seconds").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("One").assertIsDisplayed()
        ui.onNodeWithText("Two").assertDoesNotExist()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Two").assertIsDisplayed()
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Swipe gestures").performScrollTo().performClick()
        val option = isSelectable() and hasAnyAncestor(isDialog())
        ui.onAllNodes(hasText("Archive") and option)[0].performScrollTo().performClick()
        ui.onAllNodes(hasText("Delete") and option)[1].performScrollTo().performClick()
        ui.onNodeWithText("Done").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.runOnIdle {
            assertEquals(SwipeSettings(SwipeAction.Archive, SwipeAction.Delete), model.swipes)
        }
        val restored = createModel()
        ui.runOnIdle {
            assertEquals(model.swipes, restored.swipes)
            assertEquals(SendDelay.Twenty, restored.sendDelay)
        }
        ui.onNodeWithText("One").performTouchInput { swipeLeft() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("One").fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle { model.setSwipeSettings(model.swipes.copy(right = SwipeAction.None)) }
        ui.onNodeWithText("Two").performTouchInput { swipeRight() }
        ui.waitUntil(9000) { moves.isNotEmpty() }
        ui.runOnIdle {
            assertEquals(listOf("archive"), moves)
            model.setSwipeSettings(restored.swipes)
        }
        ui.onNodeWithText("Two").performTouchInput { swipeRight() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Two").fetchSemanticsNodes().isEmpty() }
        ui.waitUntil(9000) { moves.size == 2 }
        assertEquals(listOf("archive", "delete"), moves)
        store.save(emptyList())
    }

    @Test
    fun searchFolderButtonsNarrowResultsWithoutLeavingTheOriginalMailbox() {
        val store = AccountStore(app, "search-scope-test")
        val account = Account(Provider.Fastmail, "search@example.org", "search", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        fun page(folder: String) =
            JSONObject(
                """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"Notes in $folder","seen":true}]}"""
            )
        Folder.entries.forEach { store.cache.put(account.key, it, page(it.name)) }
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request -> page(request.getString("folder")) }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        ui.onNodeWithText("Sent").performClick()
        ui.waitUntil(5000) { model.folder == Folder.Sent }
        ui.onNodeWithContentDescription("Search mail").performTextInput("Notes")
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("Notes in Archive").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Notes in Inbox").assertIsDisplayed()
        ui.onNodeWithText("Notes in Sent").assertDoesNotExist()
        ui.onNodeWithText("Notes in Trash").assertDoesNotExist()
        ui.onNodeWithText("Notes in Spam").assertDoesNotExist()
        ui.onNodeWithText("Inbox").assertIsSelected()
        ui.onNodeWithText("Archive").assertIsSelected().performClick()
        ui.onNodeWithText("Notes in Inbox").assertDoesNotExist()
        ui.onNodeWithText("Notes in Archive").assertIsDisplayed()
        ui.onNodeWithText("Archive").performClick()
        ui.onNodeWithText("Notes in Inbox").assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Sent").assertIsSelected()
        ui.onNodeWithText("Notes in Sent").assertIsDisplayed()
        ui.onNodeWithText("Spam").performScrollTo().performClick()
        ui.waitUntil(5000) { model.folder == Folder.Spam }
        ui.onNodeWithText("Notes in Spam").assertIsDisplayed()
        store.save(emptyList())
    }

    @Test
    fun preloadedFoldersRestoreScrollAndPreviewsWithoutWaitingForTheServer() {
        val store = AccountStore(app, "preload-test")
        val account = Account(Provider.Fastmail, "preload@example.org", "preload", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.saveFetch(FetchSettings(retention = Retention.All))
        val headers =
            (1..35).joinToString(",") { uid ->
                """{"uid":$uid,"validity":2,"date":$uid,"subject":"Row $uid","seen":true}"""
            }
        store.cache.put(
            account.key,
            Folder.Inbox,
            JSONObject("""{"before":0,"messages":[$headers]}"""),
        )
        val archive =
            JSONObject(
                """{"before":0,"messages":[{"uid":1,"validity":3,"date":1,"subject":"Archived mail","seen":true}]}"""
            )
        store.cache.put(account.key, Folder.Archive, archive)
        val saved = Page.parse(account.key, Folder.Archive, archive).letters.single()
        store.cache.body(saved, Retention.All, MessageBody("Saved preview"))
        val release = java.util.concurrent.CountDownLatch(1)
        val requests = CopyOnWriteArrayList<String>()
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                requests.add(request.getString("folder"))
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                throw MailFailure("Offline")
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        try {
            ui.waitUntil(5000) {
                ui.runOnUiThread { !model.busy && model.cachedPreview(saved) == "Saved preview" }
            }
            assertFalse("Archive" in requests)
            ui.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
            val top = ui.onNodeWithText("Row 20").fetchSemanticsNode().boundsInRoot.top
            ui.runOnIdle {
                model.refresh(target = Folder.Archive)
                assertEquals(saved, model.mailboxRows(emptySet()).single().anchor)
                assertNull(model.folderLoad)
            }
            ui.onNodeWithText("Saved preview").assertIsDisplayed()
            ui.onNodeWithText("Inbox").performClick()
            assertEquals(top, ui.onNodeWithText("Row 20").fetchSemanticsNode().boundsInRoot.top, 1f)
        } finally {
            release.countDown()
            store.save(emptyList())
        }
    }

    @Test
    fun folderSwitchKeepsRowsUntilReadyAndLatestTapWins() {
        val store = AccountStore(app, "switch-test")
        val account = Account(Provider.Fastmail, "switch@example.org", "switch", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        fun page(folder: String) =
            JSONObject(
                """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"From $folder","seen":true}]}"""
            )
        store.cache.put(account.key, Folder.Archive, page("Archive"))
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                val folder = request.getString("folder")
                if (folder == "Sent") {
                    started.countDown()
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                }
                page(folder)
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        try {
            ui.onNodeWithText("Sent").performClick()
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            ui.onNodeWithText("From Inbox").assertIsDisplayed()
            ui.onNodeWithText("Archive").assertIsEnabled().performClick()
            ui.waitUntil(5000) { model.folder == Folder.Archive }
            ui.onNodeWithText("From Archive").assertIsDisplayed()
            ui.onNodeWithText("From Inbox").assertDoesNotExist()
            ui.onNodeWithText("Inbox").assertIsEnabled()
        } finally {
            release.countDown()
        }
        ui.runOnIdle {
            model.refresh(target = Folder.Inbox)
            assertFalse(model.busy)
            assertEquals(Folder.Inbox, model.folder)
            assertEquals("From Inbox", model.mailboxRows(emptySet()).single().anchor.subject)
        }
        ui.waitUntil(5000) { model.folder == Folder.Inbox }
        ui.onNodeWithText("From Inbox").assertIsDisplayed()
        store.save(emptyList())
    }

    @Test
    fun manualRefreshKeepsCachedMailUsableAndDoesNotInterruptNavigation() {
        val store = AccountStore(app, "interactive-refresh-test")
        val account = Account(Provider.Fastmail, "refresh@example.org", "refresh", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        store.saveFetch(FetchSettings(retention = Retention.All))
        fun page(subject: String) =
            JSONObject(
                """{"before":0,"messages":[{"uid":1,"validity":2,"subject":"$subject","seen":true}]}"""
            )
        val inbox = page("Cached inbox")
        store.cache.put(account.key, Folder.Inbox, inbox)
        store.cache.put(account.key, Folder.Archive, page("Cached archive"))
        val letter = Page.parse(account.key, Folder.Inbox, inbox).letters.single()
        store.cache.body(letter, Retention.All, MessageBody("Saved body"))
        val calls = AtomicInteger()
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                if (request.getString("folder") == "Inbox") {
                    if (calls.incrementAndGet() > 1) {
                        started.countDown()
                        release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    inbox
                } else page("Cached archive")
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        try {
            ui.waitUntil(5000) { model.accountsLoaded && !model.busy && calls.get() == 1 }
            val completion = AtomicInteger()
            ui.runOnIdle {
                model.refreshCurrentFolder { completion.incrementAndGet() }
                model.refreshCurrentFolder { completion.incrementAndGet() }
            }
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            ui.onNodeWithText("Cached inbox").assertIsEnabled().performClick()
            ui.waitUntil(5000) {
                ui.onAllNodesWithText("Saved body").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithText("Archive").assertIsEnabled().performClick()
            ui.waitUntil(5000) { model.folder == Folder.Archive }
            ui.onNodeWithText("Cached archive").assertIsDisplayed()
            release.countDown()
            ui.waitUntil(5000) { !model.refreshing }
            ui.onNodeWithText("Cached archive").assertIsDisplayed()
            assertEquals(2, calls.get())
            assertEquals(0, completion.get())
        } finally {
            release.countDown()
            store.save(emptyList())
        }
    }

    @Test
    fun pullToRefreshWorksInEmptyAndPopulatedFolders() {
        val store = AccountStore(app, "refresh-test")
        store.cache.remove("ada@example.org")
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
        ui.setContent { BrevTheme { Brev(model) } }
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
    fun recentRecipientCanBeSelectedWithoutOpeningContacts() {
        val store = AccountStore(app, "recipient-test")
        val account = Account(Provider.Fastmail, "me@example.org", "me", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                check(request.getString("op") == "list")
                JSONObject(
                    """{"before":0,"messages":[{"uid":1,"validity":2,"name":"Ada","address":"ada@example.org","seen":true}]}"""
                )
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Ada").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Compose").assertDoesNotExist()
        ui.onNodeWithContentDescription("Compose").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Choose email address").assertIsDisplayed()
        ui.onNodeWithText("To").performClick()
        ui.waitUntil(5000) {
            ui.onAllNodesWithText("ada@example.org").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("ada@example.org").performClick()
        ui.runOnIdle { assertEquals("ada@example.org", model.draft?.to) }
        store.cache.remove(account.key)
        store.save(emptyList())
    }

    @Test
    fun lostAppendIsHiddenAndUnavailableOldSenderDoesNotBlockReplacement() {
        val store = AccountStore(app, "interrupted-append")
        val first = Account(Provider.Fastmail, "first@example.org", "first", "fake")
        val second = Account(Provider.Fastmail, "second@example.org", "second", "fake")
        store.save(listOf(first, second))
        store.saveDrafts(emptyList())
        val uploaded = CopyOnWriteArrayList<String>()
        val removed = CopyOnWriteArrayList<Long>()
        var offline = true
        val remote = JSONObject().put("mailbox", "Drafts").put("validity", 77)
        fun client() =
            MailClient(
                app,
                store,
                { account, _, request ->
                    when (request.getString("op")) {
                        "saveDraft" -> {
                            uploaded.add(account.key)
                            if (account.key == first.key) throw MailFailure("Lost response", true)
                            JSONObject(remote.toString()).put("uid", 9)
                        }
                        "drafts" -> {
                            val id = store.loadDrafts().single().uploading!!.revision
                            val rows =
                                org.json
                                    .JSONArray()
                                    .put(
                                        JSONObject().put("uid", 7).put("parent", id + "@draft.brev")
                                    )
                                    .put(
                                        JSONObject()
                                            .put("uid", 8)
                                            .put("parent", "other@example.org")
                                    )
                            JSONObject(remote.toString()).put("messages", rows)
                        }
                        "findDraft" -> {
                            assertEquals(first.key, account.key)
                            if (offline) throw MailFailure("Expired credentials")
                            JSONObject(remote.toString()).put("uid", 7)
                        }
                        "removeDraft" -> {
                            assertEquals(first.key, account.key)
                            removed.add(request.getLong("uid"))
                            JSONObject()
                        }
                        else -> error("Unexpected draft request")
                    }
                },
            )
        runBlocking(Dispatchers.Main) {
            val editor = client()
            editor.load()
            editor.drafts.save("one", Draft(first.key, body = "old"))
            assertTrue(editor.drafts.retry())
            val resumed = client()
            resumed.load()
            val sync = resumed.drafts
            sync.refresh(first.key)
            assertEquals(listOf(8L), sync.headers.map { it.remote.uid })
            sync.save("one", Draft(second.key, body = "new"))
            assertTrue(sync.retry())
            val current = sync.saved.getValue("one")
            assertEquals(second.key, current.remote?.owner)
            assertFalse(current.dirty)
            assertTrue(removed.isEmpty())
            offline = false
            assertFalse(sync.retry())
            assertEquals(listOf(7L), removed.toList())
            assertEquals(listOf(first.key, second.key), uploaded.toList())
            assertEquals("new", sync.saved.getValue("one").message.body)
        }
    }

    @Test
    fun retryChecksTheJournalAfterConcurrentEdits() {
        val store = AccountStore(app, "concurrent-drafts")
        val key = "editor@example.org"
        store.save(listOf(Account(Provider.Fastmail, key, key, "fake")))
        store.saveDrafts(emptyList())
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val reply = kotlinx.coroutines.CompletableDeferred<Unit>()
        val client =
            MailClient(
                app,
                store,
                { _, _, request ->
                    assertEquals("saveDraft", request.getString("op"))
                    started.complete(Unit)
                    runBlocking { kotlinx.coroutines.withTimeout(5000) { reply.await() } }
                    JSONObject().put("mailbox", "Drafts").put("validity", 7).put("uid", 1)
                },
            )
        runBlocking(Dispatchers.Main) {
            client.load()
            val sync = client.drafts
            sync.save("one", Draft(key, body = "old"))
            val job = async { sync.retry() }
            kotlinx.coroutines.withTimeout(5000) { started.await() }
            sync.save("one", Draft(key, body = "new"))
            reply.complete(Unit)
            assertTrue(job.await())
            assertTrue(sync.saved.getValue("one").dirty)
            assertEquals("new", store.loadDrafts().single().message.body)
        }
    }

    @Test
    fun discardWorksWithAnUnreadableDraftIndex() {
        val name = "damaged-drafts"
        val store = AccountStore(app, name)
        val account = Account(Provider.Fastmail, "writer@example.org", "writer", "fake")
        store.save(listOf(account))
        val index = File(app.noBackupFilesDir, "$name.drafts")
        val broken = byteArrayOf(1, 2, 3)
        index.writeBytes(broken)
        try {
            val model = ui.runOnUiThread {
                MailModel(app, store) { _, _, request ->
                    check(request.getString("op") == "list")
                    JSONObject("""{"before":0,"messages":[]}""")
                }
            }
            ui.setContent { BrevTheme { Brev(model) } }
            ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
            ui.runOnIdle {
                model.draft = Draft(account.key)
                model.draft = model.draft!!.copy(body = "unsaved")
                model.discardDraft()
            }
            ui.waitUntil(5000) { !model.busy }
            ui.runOnIdle { assertNull(model.draft) }
            assertArrayEquals(broken, index.readBytes())
        } finally {
            index.delete()
        }
    }

    @Test
    fun failedRemoteImportReleasesCompletedPartsInTheSameSession() {
        val store = AccountStore(app, "draft-import-failure")
        val key = "editor@example.org"
        store.save(listOf(Account(Provider.Fastmail, key, key, "fake")))
        store.saveDrafts(emptyList())
        val client =
            MailClient(
                app,
                store,
                { _, _, request ->
                    when (request.getString("op")) {
                        "editDraft" ->
                            JSONObject()
                                .put(
                                    "files",
                                    org.json.JSONArray(
                                        listOf(
                                            Attachment("1", "first.txt", "text/plain", 10, "")
                                                .json(),
                                            Attachment("2", "second.txt", "text/plain", 8, "")
                                                .json(),
                                        )
                                    ),
                                )
                        "attachment" -> {
                            if (request.getString("section") == "2") {
                                assertTrue(!store.draftFiles.listFiles().isNullOrEmpty())
                                throw MailFailure("Offline", true)
                            }
                            File(request.getString("destination")).writeText("first")
                            JSONObject()
                        }
                        else -> error("Unexpected request")
                    }
                },
            )
        runBlocking(Dispatchers.Main) {
            client.load()
            val failure =
                runCatching { client.drafts.open(RemoteDraft(key, "Drafts", 10, 8)) }
                    .exceptionOrNull()
            assertTrue(failure is MailFailure)
            assertTrue(client.drafts.saved.isEmpty())
            kotlinx.coroutines.withTimeout(5000) {
                while (!store.draftFiles.listFiles().isNullOrEmpty()) kotlinx.coroutines.delay(10)
            }
        }
    }

    @Test
    fun successfulDeliveryRetiresTheDraftEvenWhenTheViewModelIsCleared() {
        val store = AccountStore(app, "draft-sent-cancellation")
        val account = Account(Provider.Fastmail, "send@example.org", "sender", "fake")
        store.save(listOf(account))
        store.saveDrafts(emptyList())
        val began = java.util.concurrent.CountDownLatch(1)
        val accepted = java.util.concurrent.CountDownLatch(1)
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                when (request.getString("op")) {
                    "list" -> JSONObject("""{"before":0,"messages":[]}""")
                    "send" -> {
                        began.countDown()
                        check(accepted.await(5, java.util.concurrent.TimeUnit.SECONDS))
                        JSONObject()
                    }
                    else -> error("Unexpected request")
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        ui.runOnIdle {
            model.chooseSendDelay(SendDelay.Off)
            model.draft = Draft(account.key)
            model.draft = model.draft!!.copy(to = "reader@example.org", body = "Unsent")
            model.send(requireNotNull(model.draft))
        }
        try {
            assertTrue(began.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1, store.loadDrafts().size)
            ui.runOnUiThread { model.viewModelScope.cancel() }
        } finally {
            accepted.countDown()
        }
        ui.waitUntil(5000) { model.drafts.saved.isEmpty() }
        assertTrue(store.loadDrafts().isEmpty())
    }

    @Test
    fun failedSharedAttachmentPreservesTheIncomingText() {
        val store = AccountStore(app, "draft-shared-text")
        val account = Account(Provider.Fastmail, "share@example.org", "sender", "fake")
        store.save(listOf(account))
        store.saveDrafts(emptyList())
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                when (request.getString("op")) {
                    "list" -> JSONObject("""{"before":0,"messages":[]}""")
                    "saveDraft" -> throw MailFailure("Offline", true)
                    else -> error("Unexpected request")
                }
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        ui.runOnIdle {
            val shared =
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "shared text")
            model.startSharedDraft(shared.mailDraft(account.key))
            model.attach(listOf(Uri.parse("content://invalid.example.org/part")))
        }
        ui.waitUntil(5000) { !model.busy }
        ui.runOnIdle { model.closeDraft() }
        ui.waitUntil(5000) { model.draft == null }
        assertEquals("shared text", store.loadDrafts().single().message.body)
    }

    @Test
    fun stoppingWhileDiscardWritesTheIndexDoesNotRecreateTheMessage() {
        val store = AccountStore(app, "discard-checkpoint")
        val key = "cancel@example.org"
        val account = Account(Provider.Fastmail, key, key, "fake")
        store.save(listOf(account))
        val row = SavedDraft("local", Draft(key, body = "old text"), dirty = false)
        store.saveDrafts(listOf(row))
        val requests = CopyOnWriteArrayList<String>()
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                val op = request.getString("op")
                requests.add(op)
                check(op == "list")
                JSONObject("""{"before":0,"messages":[]}""")
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        ui.runOnIdle { model.openDraft(row, null) }
        ui.waitUntil(5000) { model.draft != null && !model.busy }
        ui.runOnIdle {
            model.draft = model.draft!!.copy(body = "new edit")
            model.discardDraft()
            // onStop can run while the non-cancellable disk write is suspended.
            model.flushDraft()
        }
        ui.waitUntil(5000) { !model.busy }
        ui.runOnIdle { assertNull(model.draft) }
        // The same writer serializes this new save after any final checkpoint.
        runBlocking(Dispatchers.Main) {
            model.drafts.save("barrier", Draft(key, body = "barrier"))
        }
        assertEquals(listOf("barrier"), store.loadDrafts().map { it.id })
        assertFalse("saveDraft" in requests)
        store.saveDrafts(emptyList())
    }

    @Test
    fun discardCleansUpReachableSenderBeforeUnavailableRecovery() {
        val store = AccountStore(app, "discard-reconcile")
        val first = Account(Provider.Fastmail, "old@example.org", "old", "fake")
        val second = Account(Provider.Fastmail, "new@example.org", "new", "fake")
        store.save(listOf(first, second))
        val attempt = DraftUpload(first.key, draftId(), "digest")
        val known = RemoteDraft(second.key, "Drafts", 1, 7)
        val row =
            SavedDraft("one", Draft(second.key, body = "note"), remote = known, uploading = attempt)
        store.saveDrafts(listOf(row))
        val commands = CopyOnWriteArrayList<String>()
        val client =
            MailClient(
                app,
                store,
                { account, _, request ->
                    val op = request.getString("op")
                    commands.add(op)
                    when (op) {
                        "removeDraft" -> {
                            assertEquals(second.key, account.key)
                            assertEquals(7, request.getInt("uid"))
                            JSONObject()
                        }
                        "findDraft" -> {
                            assertEquals(first.key, account.key)
                            throw MailFailure("Offline", true)
                        }
                        else -> error(op)
                    }
                },
            )
        runBlocking(Dispatchers.Main) {
            client.load()
            client.drafts.delete("one")
            assertTrue(client.drafts.retry())
            assertEquals("removeDraft", commands.first())
            assertEquals(1, commands.count { it == "removeDraft" })
            assertEquals(listOf(attempt), store.loadDrafts().single().unresolved)
        }
    }

    @Test
    fun offlineDraftSurvivesRestartAndRetriesWithoutSending() {
        val store = AccountStore(app, "draft-recovery")
        val key = "draft@example.org"
        val account = Account(Provider.Fastmail, key, key, "fake")
        store.save(listOf(account))
        store.saveDrafts(emptyList())
        val ops = CopyOnWriteArrayList<String>()
        val remote = JSONObject().put("mailbox", "Kladder").put("validity", 19).put("uid", 7)
        fun client(offline: Boolean) =
            MailClient(
                app,
                store,
                { _, _, request ->
                    val op = request.getString("op")
                    ops.add(op)
                    if (offline) throw MailFailure("Offline", true)
                    when (op) {
                        "findDraft" -> JSONObject().put("uid", JSONObject.NULL)
                        "saveDraft" -> {
                            val mime = File(request.getString("path")).readText()
                            assertTrue(mime.contains("notes.txt"))
                            assertTrue(mime.contains("ZmlsZSBjb250ZW50cw=="))
                            assertTrue(request.getString("digest").isNotBlank())
                            remote
                        }
                        "removeDraft" -> {
                            assertEquals(7, request.getInt("uid"))
                            assertEquals(19, request.getInt("validity"))
                            assertEquals("Kladder", request.getString("mailbox"))
                            JSONObject()
                        }
                        else -> error(op)
                    }
                },
            )
        runBlocking(Dispatchers.Main) {
            val offline = client(true)
            offline.load()
            val file =
                store.keepFile(
                    SelectedFile(null, "notes.txt", "text/plain", null),
                    "file contents".byteInputStream(),
                    UPLOAD_LIMIT,
                )
            val draft =
                Draft(key, subject = "Private subject", body = "Unsent", files = listOf(file))
            offline.drafts.save("local", draft)
            assertTrue(offline.drafts.retry())
            val restarted = client(false)
            restarted.load()
            assertEquals(draft, restarted.drafts.saved.getValue("local").message)
            assertFalse(restarted.drafts.retry())
            assertFalse(restarted.drafts.saved.getValue("local").pending)
            val undo = Any()
            val active = Any()
            val directory = File(store.draftFiles, requireNotNull(file.blob))
            restarted.drafts.retain(undo, draft)
            restarted.drafts.retain(active, draft)
            restarted.drafts.delete("local")
            restarted.drafts.retry()
            assertTrue(restarted.drafts.saved.isEmpty())
            assertEquals(listOf("saveDraft", "findDraft", "saveDraft", "removeDraft"), ops.toList())
            restarted.drafts.retain(undo, null)
            assertTrue(directory.exists())
            restarted.drafts.retain(active, null)
            kotlinx.coroutines.withTimeout(5000) {
                while (directory.exists()) kotlinx.coroutines.delay(10)
            }
            restarted.replace(key, null)
        }
    }

    @Test
    fun draftUndoPreservesEditsAndPopupsSitBelowActions() {
        val store = AccountStore(app, "draft-undo")
        val account = Account(Provider.Fastmail, "writer@example.org", "writer", "fake")
        store.cache.remove(account.key)
        store.save(listOf(account))
        val model = ui.runOnUiThread {
            MailModel(app, store) { _, _, request ->
                check(request.getString("op") == "list")
                JSONObject("""{"before":0,"messages":[]}""")
            }
        }
        ui.setContent { BrevTheme { Brev(model) } }
        ui.waitUntil(5000) { model.accountsLoaded && !model.busy }
        val compose = ui.onNodeWithContentDescription("Compose")
        val edge = compose.fetchSemanticsNode().boundsInRoot.right
        fun buttonBottom() = compose.fetchSemanticsNode().boundsInRoot.bottom
        val resting = buttonBottom()
        ui.mainClock.autoAdvance = false
        try {
            ui.runOnIdle { model.showNotice("First notice") }
            ui.mainClock.advanceTimeBy(120)
            val rising = buttonBottom()
            ui.mainClock.advanceTimeBy(300)
            val raised = buttonBottom()
            assertTrue(raised < rising && rising < resting)
            ui.runOnIdle { model.showNotice("Next notice") }
            ui.mainClock.advanceTimeBy(64)
            assertEquals(raised, buttonBottom(), 1f)
            ui.onNodeWithContentDescription("Dismiss").performClick()
            ui.mainClock.advanceTimeBy(112)
            val falling = buttonBottom()
            assertTrue(raised < falling && falling < resting)
            ui.mainClock.advanceTimeBy(300)
            assertEquals(resting, buttonBottom(), 1f)
            ui.onNodeWithText("Next notice").assertDoesNotExist()
        } finally {
            ui.mainClock.autoAdvance = true
        }
        compose.performClick()
        val send = ui.onNodeWithText("Send")
        assertEquals(edge, send.fetchSemanticsNode().boundsInRoot.right, 1f)
        val file =
            store.keepFile(
                SelectedFile(Uri.parse("content://example.org/doc"), "notes.txt", "text/plain", 5L),
                "notes".byteInputStream(),
                UPLOAD_LIMIT,
            )
        ui.runOnIdle { model.draft = model.draft!!.copy(files = listOf(file)) }
        ui.onNodeWithContentDescription("Remove notes.txt").performScrollTo().performClick()
        ui.onNodeWithText("Write a message").performTextInput("Keep this edit")
        val undo = ui.onNodeWithText("Undo")
        assertTrue(
            send.fetchSemanticsNode().boundsInRoot.bottom <=
                undo.fetchSemanticsNode().boundsInRoot.top
        )
        undo.performClick()
        val edited = Draft(account.key, body = "Keep this edit", files = listOf(file))
        ui.runOnIdle { assertEquals(edited, model.draft) }
        ui.onNodeWithText("Discard").performClick()
        ui.onNodeWithText("Discard").performClick()
        ui.onNodeWithText("Draft discarded").assertIsDisplayed()
        undo.performClick()
        ui.runOnIdle { assertEquals(edited, model.draft) }
        ui.runOnIdle { model.showNotice("Test notice") }
        ui.onNodeWithText("Test notice").assertIsDisplayed()
        undo.assertDoesNotExist()
        ui.mainClock.advanceTimeBy(5100)
        ui.onNodeWithText("Test notice").assertDoesNotExist()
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
        store.cache.remove(fake.key)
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
                        "reply":"team@example.org","replyTo":["team@example.org"],
                        "to":["ada@example.org","other@example.org"],"cc":[],
                        "parent":"mail-id@example.org"}]}"""
                        )
                    "open" -> JSONObject().put("body", "Here are the minutes.")
                    else -> JSONObject()
                }
            }
        }
        val dark = mutableStateOf(true)
        ui.setContent { BrevTheme(dark.value) { Brev(model) } }
        fun waitFor(label: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        }
        waitFor("Conference notes")
        val composeRight =
            ui.onNodeWithContentDescription("Compose").fetchSemanticsNode().boundsInRoot.right
        ui.onNodeWithText("Conference notes").performClick()
        waitFor("Here are the minutes.")
        ui.waitUntil(5000) { !model.busy && model.opened?.seen == true }
        fun assertLightForeground(node: SemanticsNodeInteraction) {
            val pixels = node.captureToImage().toPixelMap()
            assertTrue(
                (0 until pixels.height).any { y ->
                    (0 until pixels.width).any { x -> pixels[x, y].luminance() > 0.45f }
                }
            )
        }
        assertLightForeground(ui.onNodeWithText("Conference notes"))
        assertLightForeground(ui.onNodeWithText("Rita"))
        assertLightForeground(ui.onNodeWithContentDescription("Archive"))
        val replyAll = ui.onNodeWithText("Reply all").assertIsDisplayed()
        assertLightForeground(replyAll)
        val button = replyAll.captureToImage().toPixelMap()
        // Sample the padding above the label, inside the floating bar.
        assertTrue(button[button.width / 2, button.height / 8].luminance() < 0.15f)
        fun readerBounds() =
            listOf("Conference notes", "R", "Rita", "Here are the minutes.").map {
                ui.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            }
        val darkBounds = readerBounds()
        ui.runOnIdle { dark.value = false }
        assertEquals(darkBounds, readerBounds())
        ui.runOnIdle { dark.value = true }
        val forward = ui.onNodeWithContentDescription("Forward").assertIsDisplayed()
        assertEquals(composeRight, forward.fetchSemanticsNode().boundsInRoot.right, 1f)
        ui.onNodeWithText("Mark unread").assertDoesNotExist()
        ui.onNodeWithContentDescription("Message options").performClick()
        ui.onNodeWithText("Mark unread").performClick()
        waitFor("Marked unread")
        ui.onNodeWithText("Undo").performClick()
        ui.waitUntil(5000) { !model.busy && model.opened?.seen == true }
        replyAll.performClick()
        val editor = ui.onNodeWithContentDescription("Message body")
        editor.assertIsFocused().performTextInput("Keep my reply")
        ui.onNodeWithText("Remove quote").performScrollTo().performClick()
        ui.runOnIdle {
            assertNull(model.draft?.quote)
            assertEquals("Keep my reply", model.draft?.body)
        }
        ui.onNodeWithText("Discard").performClick()
        ui.onNodeWithText("Discard").performClick()
        ui.onNodeWithContentDescription("Reply").performClick()
        ui.onNodeWithText("team@example.org").assertExists()
        editor.assertIsFocused().performTextInput("Thanks!")
        ui.onNodeWithText("Send").performClick()
        ui.onNodeWithText("Send now").assertIsDisplayed()
        ui.onNodeWithText("Undo").performClick()
        ui.onNodeWithText("Thanks!").assertExists()
        ui.onNodeWithText("team@example.org").assertExists()
        assertFalse(requests.any { it.getString("op") == "send" })
        ui.onNodeWithText("Send").performClick()
        ui.onNodeWithText("Send now").performClick()
        waitFor("Sent")
        ui.onNodeWithContentDescription("Archive").performClick()
        waitFor("Archived")
        ui.onNodeWithText("Conference notes").assertDoesNotExist()
        ui.waitUntil(9000) { requests.size >= 7 }
        assertEquals(
            listOf("list", "open", "seen", "seen", "seen", "send", "archive"),
            requests.map { it.getString("op") },
        )
        assertFalse(requests[3].getBoolean("seen"))
        assertTrue(requests[4].getBoolean("seen"))
        assertEquals(
            "Thanks!\n\nRita <rita@example.org> wrote:\n> Here are the minutes.",
            requests[5].getString("body"),
        )
        assertEquals("mail-id@example.org", requests[5].getString("parent"))
        store.save(emptyList())
    }
}
