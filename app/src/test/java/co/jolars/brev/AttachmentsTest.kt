package co.jolars.brev

import java.io.ByteArrayOutputStream
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AttachmentsTest {
    @Test
    fun metadataSurvivesOfflineStorageWithoutInlineBytes() {
        val file = Attachment("2.1", "image.png", "image/png", 1024, "logo")
        val message =
            MessageBody(
                "Logo",
                """<img src="cid:logo">""",
                listOf(file),
                mapOf("logo" to "data:image/png;base64,AAAA"),
            )
        val restored = MessageBody.decode(message.encode())
        assertEquals(message.copy(inline = emptyMap()), restored)
        val html = MailHtml.prepare(message.html!!, message.inline)!!
        assertFalse(html.remoteImages)
        assertEquals(
            message.inline["logo"],
            Jsoup.parse(html.document(false)).select("img").attr("src"),
        )
        assertNull(MailHtml.prepare(message.html))
    }

    @Test
    fun metadataIsolatedFromPathsAndHeaderControls() {
        val file =
            Attachment.parse(
                JSONObject()
                    .put("section", "1")
                    .put("name", "../Travel\\ticket\r\n.pdf")
                    .put("mime", "text/plain\r\nBad: header")
                    .put("size", 412)
            )
        assertEquals("ticket.pdf", file.name)
        assertEquals("application/octet-stream", file.mime)
        assertEquals("attachment", safeName(".."))
        assertFalse(file.embedded)
    }

    @Test
    fun uploadLimitUsesActualBytesEvenWithoutProviderSize() {
        val bytes = byteArrayOf(0, 1, -1, 0)
        val result = ByteArrayOutputStream()
        assertEquals(4L, copyLimited(bytes.inputStream(), result, 4))
        assertArrayEquals(bytes, result.toByteArray())
        assertThrows(MailFailure::class.java) { copyLimited(bytes.inputStream(), result, 3) }
        assertEquals(4, result.size())
    }

    @Test
    fun headerCarriesAttachmentDetailsForLargeMail() {
        val data =
            JSONObject(
                """{"before":0,"messages":[{"uid":25,"validity":2,"size":88000000,"seen":true,
            "files":[{"section":"2","name":"report.pdf","mime":"application/pdf","size":87000000}]}]}"""
            )
        val letter = Page.parse("owner", Folder.Sent, data).letters.single()
        assertEquals("report.pdf", letter.files.single().name)
        assertTrue(Draft.replyTo(letter).files.isEmpty())
    }
}
