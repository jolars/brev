package co.jolars.brev

import kotlinx.coroutines.runBlocking
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class HtmlMailTest {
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
