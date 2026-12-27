package co.jolars.brev

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.*

internal fun Invitation.schedule(): String {
    val beginning = start ?: return ""
    val finish = end ?: return ""
    if (allDay) {
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        val last = finish.minusDays(1)
        return beginning.format(date) +
            (if (last > beginning) " – " + last.format(date) else "") +
            " · All day"
    }
    val format =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
    return format.format(beginning) +
        (if (finish != beginning) " – " + format.format(finish) else "")
}

@Composable
internal fun InvitationCard(model: MailModel, letter: Letter, event: Invitation) =
    key(letter.key) {
        val context = LocalContext.current
        val browser = LocalUriHandler.current
        val scope = rememberCoroutineScope()
        var options by remember { mutableStateOf(emptyList<CalendarOption>()) }
        var choice by remember { mutableStateOf<ResponseChoice?>(null) }
        var working by remember { mutableStateOf(false) }
        fun calendar(action: suspend () -> Unit) {
            working = true
            scope.launch {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MailFailure) {
                    model.showNotice(e.message)
                } catch (_: Exception) {
                    model.showNotice("Could not access the calendar.")
                } finally {
                    working = false
                }
            }
        }
        val permission =
            rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { result ->
                if (result.size == 2 && result.values.all { it })
                    calendar {
                        options =
                            withContext(Dispatchers.IO) {
                                context.calendarOptions(letter.owner, event)
                            }
                    }
                else model.showNotice("Calendar access is needed to change events.")
            }
        OutlinedCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    when {
                        event.cancelled -> "Cancelled"
                        event.sequence > 0 -> "Updated invitation"
                        else -> "Calendar invitation"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(event.title, style = MaterialTheme.typography.titleLarge)
                if (event.start != null) Text(event.schedule())
                if (event.location.isNotBlank()) Text(event.location)
                if (event.organizer.isNotBlank()) Text("Organizer: " + event.organizer)
                if (!event.cancelled)
                    event.link?.let { url ->
                        TextButton({
                            try {
                                browser.openUri(url)
                            } catch (_: Exception) {
                                model.showNotice("Cannot open link.")
                            }
                        }) {
                            Text(url, maxLines = 2)
                        }
                    }
                if (event.recurring)
                    Text("Open the calendar attachment to manage this recurring event.")
                else {
                    if (event.canReply(letter.owner) && letter.folder != Folder.Sent) {
                        Row {
                            ResponseChoice.entries.forEach { answer ->
                                TextButton(
                                    { choice = answer },
                                    enabled = !model.busy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(answer.label)
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        {
                            permission.launch(
                                arrayOf(
                                    Manifest.permission.READ_CALENDAR,
                                    Manifest.permission.WRITE_CALENDAR,
                                )
                            )
                        },
                        enabled = !working,
                    ) {
                        Text(if (event.cancelled) "Remove from calendar" else "Save to calendar")
                    }
                }
            }
        }
        choice?.let { answer ->
            AlertDialog(
                onDismissRequest = { choice = null },
                title = { Text(answer.label + " invitation?") },
                text = {
                    Text(
                        "Send a response from " +
                            letter.owner +
                            " to " +
                            event.organizer +
                            "? Your calendar will stay unchanged."
                    )
                },
                confirmButton = {
                    TextButton(
                        {
                            choice = null
                            model.respond(letter, event, answer)
                        },
                        enabled = !model.busy,
                    ) {
                        Text("Send")
                    }
                },
                dismissButton = { TextButton({ choice = null }) { Text("Cancel") } },
            )
        }
        if (options.isNotEmpty()) {
            val verb =
                when {
                    event.cancelled -> "Remove"
                    options.first().existing != null -> "Update"
                    else -> "Add"
                }
            AlertDialog(
                onDismissRequest = { options = emptyList() },
                title = { Text("$verb event") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(event.title)
                        options.forEach { option ->
                            TextButton({
                                options = emptyList()
                                calendar {
                                    withContext(Dispatchers.IO) {
                                        context.applyEvent(letter.owner, event, option)
                                    }
                                    model.showNotice(
                                        if (event.cancelled) "Event removed" else "Event saved"
                                    )
                                }
                            }) {
                                Text("$verb · " + option.label)
                            }
                        }
                    }
                },
                confirmButton = { TextButton({ options = emptyList() }) { Text("Cancel") } },
            )
        }
    }
