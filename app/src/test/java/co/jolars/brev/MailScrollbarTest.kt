package co.jolars.brev

import org.junit.Assert.*
import org.junit.Test

class MailScrollbarTest {
    @Test
    fun shortContentAndTinyViewportsHaveNoThumb() {
        assertNull(scrollThumb(800f, 0f, 0f, 48f))
        assertNull(scrollThumb(32f, 10f, 100f, 48f))
    }

    @Test
    fun thumbTracksProportionalPositionInALongMessage() {
        val thumb = requireNotNull(scrollThumb(600f, 300f, 900f, 48f))
        assertEquals(200f, thumb.height, 0.01f)
        assertEquals(100f, thumb.top, 0.01f)
        assertEquals(300f, thumb.scale * 100f, 0.01f)
    }

    @Test
    fun minimumThumbCanStillReachBothEndsOfALargeMailbox() {
        val first = requireNotNull(scrollThumb(600f, 0f, 100000f, 48f))
        val last = requireNotNull(scrollThumb(600f, 100000f, 0f, 48f))
        assertEquals(0f, first.top, 0.01f)
        assertEquals(48f, first.height, 0.01f)
        assertEquals(600f, last.top + last.height, 0.01f)
        assertEquals(100000f, last.top * first.scale, 0.01f)
    }
}
