package co.jolars.brev

import android.annotation.SuppressLint
import android.content.*
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.core.content.edit
import java.security.MessageDigest
import java.util.Base64

internal data class CalendarOption(val id: Long, val label: String, val existing: Long? = null)

private fun Invitation.key(owner: String): String {
    val identity = listOf(owner, organizer.lowercase(), uid).joinToString("\u0000")
    return Base64.getUrlEncoder()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()))
}

internal fun Invitation.checkRevision(saved: Int, removed: Boolean) {
    if (sequence < saved || (sequence == saved && removed))
        throw MailFailure("This invitation is outdated or already cancelled.")
}

// Called only after both calendar permissions are granted. Recheck the stored
// calendar and start time before modifying a row, since sync can replace it.
@SuppressLint("MissingPermission")
internal fun Context.calendarOptions(owner: String, event: Invitation): List<CalendarOption> {
    val prefs = getSharedPreferences("calendar", Context.MODE_PRIVATE)
    val key = event.key(owner)
    event.checkRevision(
        prefs.getInt(key + "revision", -1),
        prefs.getBoolean(key + "removed", false),
    )
    val id = prefs.getLong(key, -1)
    val calendars = mutableListOf<CalendarOption>()
    contentResolver
        .query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME),
            Calendars.CALENDAR_ACCESS_LEVEL + " >= ?",
            arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            null,
        )
        ?.use {
            while (it.moveToNext()) calendars.add(
                CalendarOption(it.getLong(0), it.getString(1) + " · " + it.getString(2))
            )
        }
    if (id >= 0) {
        val calendar = prefs.getLong(key + "calendar", -1)
        val option = calendars.find { it.id == calendar }
        contentResolver
            .query(
                ContentUris.withAppendedId(Events.CONTENT_URI, id),
                arrayOf(Events.CALENDAR_ID, Events.DTSTART, Events.DELETED),
                null,
                null,
                null,
            )
            ?.use {
                if (it.moveToFirst() && it.getInt(2) == 0) {
                    if (
                        option == null ||
                            it.getLong(0) != calendar ||
                            it.getLong(1) != prefs.getLong(key + "start", -1)
                    )
                        throw MailFailure("This event changed. Check your calendar.")
                    return listOf(option.copy(existing = id))
                }
            }
    }
    if (event.cancelled) throw MailFailure("No matching event added by Brev.")
    if (calendars.isEmpty()) throw MailFailure("No writable calendar found.")
    return calendars
}

@SuppressLint("MissingPermission")
internal fun Context.applyEvent(owner: String, event: Invitation, option: CalendarOption) {
    if (option !in calendarOptions(owner, event)) throw MailFailure("Calendar changed. Try again.")
    val key = event.key(owner)
    val prefs = getSharedPreferences("calendar", Context.MODE_PRIVATE)
    val uri = option.existing?.let { ContentUris.withAppendedId(Events.CONTENT_URI, it) }
    if (event.cancelled) {
        check(contentResolver.delete(requireNotNull(uri), null, null) == 1)
        prefs.edit {
            remove(key)
            putInt(key + "revision", event.sequence)
            putBoolean(key + "removed", true)
        }
        return
    }
    val start = requireNotNull(event.start)
    val millis = start.toInstant().toEpochMilli()
    val values =
        ContentValues().apply {
            put(Events.TITLE, event.title)
            put(Events.EVENT_LOCATION, event.location)
            put(
                Events.DESCRIPTION,
                listOfNotNull(event.organizer.takeIf { it.isNotBlank() }, event.link)
                    .joinToString("\n"),
            )
            put(Events.DTSTART, millis)
            put(Events.DTEND, requireNotNull(event.end).toInstant().toEpochMilli())
            put(Events.ALL_DAY, if (event.allDay) 1 else 0)
            put(Events.EVENT_TIMEZONE, if (start.zone.id == "Z") "UTC" else start.zone.id)
        }
    val id =
        if (uri == null) {
            values.put(Events.CALENDAR_ID, option.id)
            ContentUris.parseId(checkNotNull(contentResolver.insert(Events.CONTENT_URI, values)))
        } else {
            check(contentResolver.update(uri, values, null, null) == 1)
            requireNotNull(option.existing)
        }
    prefs.edit {
        putLong(key, id)
        putLong(key + "calendar", option.id)
        putLong(key + "start", millis)
        putInt(key + "revision", event.sequence)
        putBoolean(key + "removed", false)
    }
}
