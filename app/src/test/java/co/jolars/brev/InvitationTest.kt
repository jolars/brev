package co.jolars.brev

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InvitationTest {
    private val source =
        """BEGIN:VCALENDAR
METHOD:REQUEST
BEGIN:VEVENT
UID:meeting@example.org
SEQUENCE:2
SUMMARY:Lunch\, followed by
  coffee
DTSTART;TZID=Europe/Stockholm:20260503T123000
DURATION:PT1H
ORGANIZER;CN="Host: Office":mailto:host@example.org
ATTENDEE;RSVP=TRUE:mailto:Me@example.org
ATTENDEE:mailto:other@example.org
DESCRIPTION:Join https://example.org/call
BEGIN:VALARM
SUMMARY:Alarm
END:VALARM
END:VEVENT
END:VCALENDAR"""

    @Test
    fun invitation() {
        val event = parseInvitation(source)
        assertEquals("Lunch, followed by coffee", event.title)
        assertEquals("host@example.org", event.organizer)
        assertEquals("https://example.org/call", event.link)
        assertEquals(Instant.parse("2026-05-03T10:30:00Z"), event.start!!.toInstant())
        assertEquals(event.start.plusHours(1), event.end)
        assertFalse(event.canReply("stranger@example.org"))
        val body = MessageBody.parse(JSONObject().put("body", "mail").put("calendar", source))
        assertEquals(event, MessageBody.decode(body.encode()).invitation)
    }

    @Test
    fun unsupportedCalendarIsNotRetriedOrAllowedToHideMail() {
        val body = MessageBody("mail").withCalendar("broken")
        val saved = MessageBody.decode(body.encode())
        assertTrue(saved.calendarChecked)
        assertNull(saved.invitation)
        assertEquals("mail", saved.text)
    }

    @Test
    fun responses() {
        val uid = "ä".repeat(75)
        val event = parseInvitation(source.replace("meeting@example.org", uid))
        for (choice in ResponseChoice.entries) {
            val reply = event.reply("me@example.org", choice, Instant.EPOCH)
            assertTrue(reply.lines().all { it.toByteArray().size <= 75 })
            assertTrue(reply.replace("\r\n ", "").contains("UID:$uid\r\n"))
            assertTrue(reply.contains("METHOD:REPLY\r\n"))
            assertTrue(reply.contains("DTSTAMP:19700101T000000Z\r\nSEQUENCE:2"))
            assertTrue(
                reply.contains("ATTENDEE;PARTSTAT=" + choice.status + ":mailto:me@example.org")
            )
            assertFalse(reply.contains("other@example.org"))
        }
    }

    @Test
    fun cancellation() {
        val event =
            parseInvitation(
                source
                    .replace("REQUEST", "CANCEL")
                    .lines()
                    .filterNot { it.startsWith("DTSTART") }
                    .joinToString("\n")
            )
        assertTrue(event.cancelled)
        assertFalse(event.canReply("me@example.org"))
        assertThrows(MailFailure::class.java) { event.checkRevision(3, false) }
        assertThrows(MailFailure::class.java) { event.checkRevision(2, true) }
    }

    @Test
    fun datesAndRecurrence() {
        val event =
            parseInvitation(
                source
                    .replace(
                        "DTSTART;TZID=Europe/Stockholm:20260503T123000",
                        "DTSTART;VALUE=DATE:20260503",
                    )
                    .replace("DURATION:PT1H", "RRULE:FREQ=DAILY")
            )
        assertTrue(event.allDay)
        assertEquals(event.start!!.plusDays(1), event.end)
        assertFalse(event.canReply("me@example.org"))
    }
}
