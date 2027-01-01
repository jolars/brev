package co.jolars.brev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun DraftList(model: MailModel, inset: Dp) {
    val sync = model.drafts
    val owner = model.draftOwner
    val accounts = model.accounts.filter { owner == null || it.key == owner }
    var refreshing by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var failures by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(owner, attempt) {
        refreshing = true
        failures = emptyList()
        try {
            for (account in accounts) {
                try {
                    sync.refresh(account.key)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failures += account.address
                }
            }
        } finally {
            refreshing = false
        }
    }
    fun close() {
        if (!model.busy) model.draftList = false
    }
    BackHandler { close() }
    val local = sync.saved.values
    val hidden = local.flatMap { it.obsolete + listOfNotNull(it.remote) }.toSet()
    val rows =
        local
            .filter { !it.deleted && (owner == null || owner == it.message.from) }
            .map {
                val status =
                    when {
                        it.conflict -> "Changed elsewhere · check both copies"
                        !it.dirty && it.pending -> "Saved to Drafts · Cleanup pending"
                        sync.errors.containsKey(it.id) ->
                            "Saved on this device · " + sync.errors[it.id]
                        it.dirty -> "Saved on this device"
                        else -> null
                    }
                DraftRow(
                    it,
                    it.remote,
                    it.message.from,
                    it.message.to,
                    it.message.subject,
                    it.edited,
                    status,
                )
            } +
            sync.headers
                .filter { it.remote !in hidden && (owner == null || owner == it.remote.owner) }
                .map {
                    DraftRow(null, it.remote, it.remote.owner, it.to, it.subject, it.time, null)
                }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Back(::close)
            Column(Modifier.weight(1f)) {
                Text("Drafts", style = MaterialTheme.typography.titleLarge)
                owner?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Tool(Icons.Default.Refresh, "Refresh drafts", !refreshing && !model.busy) {
                local
                    .filter { it.pending && (owner == null || it.message.from == owner) }
                    .forEach { sync.queue(it.id) }
                attempt++
            }
        }
        if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (local.any { it.deleted && it.pending && (owner == null || owner == it.message.from) }) {
            Text("Waiting to remove a draft from the server.", Modifier.padding(16.dp))
        }
        if (failures.isNotEmpty())
            Text(
                "Could not refresh Drafts for " +
                    failures.joinToString() +
                    ". Showing saved copies.",
                Modifier.padding(16.dp),
            )
        if (!refreshing && rows.isEmpty() && failures.isEmpty())
            Text("No drafts", Modifier.padding(20.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = inset)) {
            items(rows.sortedByDescending { it.time }) { row ->
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(!model.busy) { model.openDraft(row.local, row.remote) }
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Text(
                        row.to.ifBlank { "No recipients" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        row.subject.ifBlank { "(No subject)" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(row.owner, row.status).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}

private data class DraftRow(
    val local: SavedDraft?,
    val remote: RemoteDraft?,
    val owner: String,
    val to: String,
    val subject: String,
    val time: Long,
    val status: String?,
)
