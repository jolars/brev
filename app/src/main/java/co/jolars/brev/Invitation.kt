package co.jolars.brev

import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

enum class ResponseChoice(val label: String, val status: String) {
    Accept("Accept", "ACCEPTED"),
    Maybe("Maybe", "TENTATIVE"),
    Decline("Decline", "DECLINED"),
}

data class Invitation(
    val uid: String,
    val sequence: Int,
    val method: String,
    val organizer: String,
    val attendees: List<String>,
    val title: String,
    val location: String,
    val link: String?,
    val start: ZonedDateTime?,
    val end: ZonedDateTime?,
    val allDay: Boolean,
    val recurring: Boolean,
) {
    val cancelled
        get() = method == "CANCEL"

    internal fun json() =
        JSONObject()
            .put("uid", uid)
            .put("sequence", sequence)
            .put("method", method)
            .put("organizer", organizer)
            .put("attendees", JSONArray(attendees))
            .put("title", title)
            .put("location", location)
            .put("link", link)
            .put("start", start?.toString())
            .put("end", end?.toString())
            .put("allDay", allDay)
            .put("recurring", recurring)

    companion object {
        internal fun fromJson(data: JSONObject): Invitation =
            with(data) {
                val attendees = getJSONArray("attendees")
                Invitation(
                    getString("uid"),
                    getInt("sequence"),
                    getString("method"),
                    getString("organizer"),
                    List(attendees.length()) { attendees.getString(it) },
                    getString("title"),
                    getString("location"),
                    optString("link").ifEmpty { null },
                    optString("start").takeIf { it.isNotEmpty() }?.let(ZonedDateTime::parse),
                    optString("end").takeIf { it.isNotEmpty() }?.let(ZonedDateTime::parse),
                    getBoolean("allDay"),
                    getBoolean("recurring"),
                )
            }
    }

    fun canReply(address: String) =
        method == "REQUEST" &&
            !recurring &&
            organizer.isNotBlank() &&
            attendees.any { it.equals(address, true) } &&
            validAddress(address)

    fun reply(address: String, choice: ResponseChoice, now: Instant = Instant.now()): String {
        require(canReply(address))
        val stamp = utc.format(now)
        val status = choice.status
        return listOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//Brev//Android//EN",
                "METHOD:REPLY",
                "BEGIN:VEVENT",
                "UID:$uid",
                "DTSTAMP:$stamp",
                "SEQUENCE:$sequence",
                "ORGANIZER:mailto:$organizer",
                "ATTENDEE;PARTSTAT=$status:mailto:$address",
                "END:VEVENT",
                "END:VCALENDAR",
            )
            .joinToString("", transform = ::foldLine)
    }
}

private val utc =
    DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

private fun validAddress(value: String) =
    Regex("""[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+""").matches(value)

private fun foldLine(line: String) = buildString {
    var n = 0
    var i = 0
    while (i < line.length) {
        val point = line.codePointAt(i)
        val size =
            when {
                point < 128 -> 1
                point < 2048 -> 2
                point < 65536 -> 3
                else -> 4
            }
        if (n + size > 75) {
            append("\r\n ")
            n = 1
        }
        appendCodePoint(point)
        n += size
        i += Character.charCount(point)
    }
    append("\r\n")
}

private data class Property(val header: String, val value: String) {
    val key
        get() = header.substringBefore(';').uppercase()

    fun address() = value.takeIf { it.startsWith("mailto:", true) }?.drop(7)?.takeIf(::validAddress)

    fun text() =
        Regex("""\\(.)""").replace(value) {
            if (it.groupValues[1].equals("n", true)) " " else it.groupValues[1]
        }

    fun date(): ZonedDateTime {
        if (value.length == 8)
            return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE)
                .atStartOfDay(ZoneOffset.UTC)
        val tz = Regex("""(?i);TZID=("[^"]+"|[^;]+)""").find(header)?.groupValues?.get(1)?.trim('"')
        val zone =
            when {
                value.endsWith("Z") -> ZoneOffset.UTC
                tz == null -> ZoneId.systemDefault()
                tz == "W. Europe Standard Time" -> ZoneId.of("Europe/Berlin")
                tz == "Romance Standard Time" -> ZoneId.of("Europe/Paris")
                else -> ZoneId.of(tz)
            }
        return LocalDateTime.parse(
                value.removeSuffix("Z"),
                DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss", Locale.ROOT)
                    .withResolverStyle(ResolverStyle.STRICT),
            )
            .atZone(zone)
    }
}

internal fun parseInvitation(raw: String): Invitation {
    require(raw.length <= 512 * 1024)
    val stack = mutableListOf<String>()
    val fields = mutableListOf<Property>()
    var method = "PUBLISH"
    var events = 0
    for (line in raw.replace(Regex("\\r?\\n[ \\t]"), "").lineSequence()) {
        if (line.isBlank()) continue
        var quoted = false
        val split = line.indexOfFirst {
            if (it == '"') quoted = !quoted
            it == ':' && !quoted
        }
        require(split > 0)
        val prop = Property(line.take(split), line.drop(split + 1))
        when (prop.key) {
            "BEGIN" -> {
                stack.add(prop.value.uppercase())
                if (stack.size == 2 && stack.last() == "VEVENT") events++
            }
            "END" -> require(stack.removeAt(stack.lastIndex) == prop.value.uppercase())
            else ->
                if (stack.firstOrNull() == "VCALENDAR") {
                    if (stack.size == 1 && prop.key == "METHOD") method = prop.value.uppercase()
                    if (stack.size == 2 && stack.last() == "VEVENT") fields.add(prop)
                }
        }
    }
    require(events == 1 && stack.isEmpty() && method in setOf("REQUEST", "CANCEL", "PUBLISH"))
    fun field(key: String) = fields.firstOrNull { it.key == key }
    val uid = requireNotNull(field("UID")).value
    require(uid.isNotBlank() && uid.none(Char::isISOControl))
    if (field("STATUS")?.value.equals("CANCELLED", true)) method = "CANCEL"
    val start = field("DTSTART")?.date()
    require(start != null || method == "CANCEL")
    val day = field("DTSTART")?.value?.length == 8
    val end =
        field("DTEND")?.date()
            ?: start?.let {
                val duration = field("DURATION")?.value
                when {
                    duration != null -> it.plus(Duration.parse(duration))
                    day -> it.plusDays(1)
                    else -> it
                }
            }
    if (start != null && end != null) require(!end.isBefore(start))
    val location = field("LOCATION")?.text().orEmpty()
    val link =
        listOf(
                "CONFERENCE",
                "X-GOOGLE-CONFERENCE",
                "X-MICROSOFT-SKYPETEAMSMEETINGURL",
                "URL",
                "LOCATION",
                "DESCRIPTION",
            )
            .firstNotNullOfOrNull { key ->
                field(key)?.text()?.let {
                    Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
                        .find(it)
                        ?.value
                        ?.trimEnd('.', ',', ')')
                }
            }
    return Invitation(
        uid,
        (field("SEQUENCE")?.value?.toInt() ?: 0).also { require(it >= 0) },
        method,
        field("ORGANIZER")?.address().orEmpty(),
        fields.filter { it.key == "ATTENDEE" }.mapNotNull { it.address() },
        field("SUMMARY")?.text()?.ifBlank { null } ?: "Calendar event",
        location,
        link,
        start,
        end,
        day,
        fields.any { it.key in setOf("RRULE", "RDATE", "RECURRENCE-ID", "EXDATE") },
    )
}
