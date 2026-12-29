package co.jolars.brev

import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class HtmlMailTest {
    @Test
    fun senderViewportCannotForceWideMailToOpenZoomedIn() {
        val mail =
            MailHtml.prepare(
                """<meta name="viewport" content="width=640, initial-scale=1, user-scalable=no">
            <table width="640"><tr><td>Newsletter</td></tr></table>"""
            )!!
        for (dark in listOf(false, true)) {
            val page = Jsoup.parse(mail.document(images = false, dark = dark))
            assertEquals(
                "width=device-width",
                page.select("meta[name=viewport]").single().attr("content"),
            )
            assertEquals("640", page.select("table").single().attr("width"))
        }
    }

    @Test
    fun readerSelectsTheFinalRepresentationBeforeDisplay() = runBlocking {
        val ready = MessageBody("Fallback", "<p>Formatted</p>").prepareReader()
        assertTrue(ready.display!!.document(false).contains("Formatted"))
        assertEquals("Fallback", ready.message.text)
        assertSame(
            ready.display,
            ready.copy(message = ready.message.copy(text = "Updated")).display,
        )
        assertNull(MessageBody("Plain").prepareReader().display)
        assertNull(MessageBody("Fallback", "<script>blocked()</script>").prepareReader().display)
    }

    @Test
    fun darkReaderKeepsTheOriginalAndImagePolicy() {
        val mail =
            MailHtml.prepare(
                """<body bgcolor="white"><table><tr><td style="color:#111;background:#fff">Note <a href="https://example.org">Open</a></td></tr></table><img src="https://example.org/pixel"></body>"""
            )!!
        val original = Jsoup.parse(mail.document(false))
        val dark = Jsoup.parse(mail.document(false, dark = true))
        assertEquals(original.body().html(), dark.body().html())
        assertEquals("dark", dark.selectFirst("meta[name=color-scheme]")!!.attr("content"))
        assertTrue(dark.select("style").any { it.data().contains("#101115") })
        assertFalse(original.html().contains("#101115"))
        assertEquals(
            original.selectFirst("meta[http-equiv]")!!.attr("content"),
            dark.selectFirst("meta[http-equiv]")!!.attr("content"),
        )
        assertTrue(
            dark.selectFirst("meta[http-equiv]")!!.attr("content").contains("img-src data:;")
        )
        assertTrue(mail.document(true, dark = true).contains("img-src data: https:;"))
    }

    @Test
    fun preservesLayoutsAndAllowsOnlyImagesAfterConsent() {
        val mail =
            MailHtml.prepare(
                """
            <head><style>.banner { color:red }</style></head>
            <body bgcolor="#eee"><table class="banner" style="width: 80%"><tr><td>News</td></tr></table>
            <a href="https://example.org/">Read</a><img src="//example.org/pixel.png"></body>
        """
            )!!
        assertTrue(mail.remoteImages)
        val document = Jsoup.parse(mail.document(false))
        assertEquals("News", document.select("table.banner td").text())
        assertEquals("width: 80%", document.select("table").attr("style"))
        assertTrue(document.select("style").any { it.data().contains(".banner") })
        assertEquals("https://example.org/", document.select("a").attr("href"))
        assertEquals("https://example.org/pixel.png", document.select("img").attr("src"))
        fun policy(allow: Boolean) =
            Jsoup.parse(mail.document(allow)).select("meta[http-equiv]").attr("content")
        assertTrue(policy(false).contains("img-src data:;"))
        assertFalse(policy(false).contains("https:"))
        assertTrue(policy(true).contains("img-src data: https:;"))
        assertTrue(policy(true).contains("default-src 'none'"))
    }

    @Test
    fun removesActiveContentAndNavigation() {
        val mail =
            MailHtml.prepare(
                """
            <meta http-equiv="refresh" content="1;url=https://example.org/">
            <base href="https://example.org/"><link rel="preconnect" href="https://example.org/">
            <form><input><p onclick="go()">Message</p></form><iframe src="https://example.org/"></iframe>
            <script>go()</script><a href="javascript:go()">link</a>
            <img src="file:///example" onerror="go()">
        """
            )!!
        val doc = Jsoup.parse(mail.document(true))
        assertEquals(1, doc.select("meta[http-equiv]").size)
        assertTrue(
            doc.select("form,input,base,link,iframe,script,[onclick],[onerror],a[href],img[src]")
                .isEmpty()
        )
        assertFalse(mail.remoteImages)
        assertNull(MailHtml.prepare("<script>go()</script>"))
    }

    @Test
    fun encryptedCachePayloadKeepsBothAlternativesAndReadsOldPlainText() {
        val body = MessageBody("Möte", "<strong>Möte</strong>")
        assertEquals(body, MessageBody.decode(body.encode()))
        assertEquals(MessageBody("<b>literal</b>"), MessageBody.decode("<b>literal</b>"))
        assertEquals(MessageBody("Plain"), MessageBody.decode(MessageBody("Plain").encode()))
    }
}
