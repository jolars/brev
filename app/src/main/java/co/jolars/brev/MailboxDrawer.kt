package co.jolars.brev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun MailboxDrawer(
    model: MailModel,
    enabled: Boolean,
    content: @Composable (() -> Unit) -> Unit,
) {
    if (!enabled) {
        content({})
        return
    }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    fun close() {
        scope.launch { drawer.close() }
    }
    // Opening by gesture would compete with horizontal message swipes.
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        scrimColor = Color.Black.copy(alpha = 0.42f),
        drawerContent = {
            Surface(
                Modifier.fillMaxHeight().fillMaxWidth(.8f).semantics { paneTitle = "Mailboxes" },
                shape =
                    MaterialTheme.shapes.extraLarge.copy(
                        topStart = CornerSize(0.dp),
                        bottomStart = CornerSize(0.dp),
                    ),
            ) {
                if (drawer.isOpen || drawer.targetValue == DrawerValue.Open) {
                    MailboxList(model) { owner, folder ->
                        close()
                        if (folder == Folder.Drafts) model.showDrafts(owner)
                        else if (model.selected != owner || model.folder != folder)
                            model.refresh(owner, folder)
                    }
                }
            }
        },
    ) {
        content { scope.launch { drawer.open() } }
    }
    BackHandler(drawer.isOpen) { close() }
}

@Composable
private fun MailboxList(model: MailModel, select: (String?, Folder) -> Unit) {
    var expanded by rememberSaveable {
        mutableStateOf(model.selected ?: model.accounts.singleOrNull()?.key)
    }
    Column(
        Modifier.safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 16.dp)
    ) {
        Text("Mailboxes", Modifier.padding(12.dp), style = MaterialTheme.typography.headlineSmall)
        NavigationDrawerItem(
            label = { Text("All accounts") },
            selected = model.selected == null,
            onClick = { select(null, if (model.folder.custom) Folder.Inbox else model.folder) },
            icon = { Icon(Icons.Default.Email, null) },
        )
        NavigationDrawerItem(
            label = { Text("Drafts") },
            selected = false,
            onClick = { select(null, Folder.Drafts) },
            icon = { Icon(Icons.Default.Edit, null) },
        )
        model.accounts.forEach { account ->
            key(account.key) {
                val open = expanded == account.key
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { expanded = if (open) null else account.key }
                        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Badge(account.provider)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(account.provider.label, style = MaterialTheme.typography.labelLarge)
                        Text(
                            account.address,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        if (open) Icons.Default.KeyboardArrowUp
                        else Icons.Default.KeyboardArrowDown,
                        null,
                    )
                }
                if (open) AccountFolders(model, account.key) { select(account.key, it) }
            }
        }
    }
}

@Composable
private fun AccountFolders(model: MailModel, owner: String, select: (Folder) -> Unit) {
    NavigationDrawerItem(
        modifier = Modifier.padding(start = 12.dp),
        label = { Text("Drafts") },
        selected = false,
        onClick = { select(Folder.Drafts) },
    )
    FolderChoices(model, setOf(owner)) { folder ->
        NavigationDrawerItem(
            modifier = Modifier.padding(start = 12.dp).heightIn(min = 48.dp),
            label = { Text(folder.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            selected = model.selected == owner && model.folder == folder,
            onClick = { select(folder) },
        )
    }
}

@Composable
internal fun FolderChoices(
    model: MailModel,
    owners: Set<String>,
    item: @Composable (Folder) -> Unit,
) {
    var extra by remember(owners) { mutableStateOf(emptyList<Folder>()) }
    var failed by remember(owners) { mutableStateOf(false) }
    var loading by remember(owners) { mutableStateOf(true) }
    var attempt by remember(owners) { mutableIntStateOf(0) }
    LaunchedEffect(owners, attempt) {
        loading = true
        failed = false
        try {
            val folders =
                owners
                    .associateWith {
                        try {
                            model.cachedFolders(it)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    .toMutableMap()
            extra = sharedFolders(folders.values)
            for (owner in owners) {
                try {
                    folders[owner] = model.refreshFolders(owner)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                }
            }
            extra = sharedFolders(folders.values)
        } finally {
            loading = false
        }
    }
    (Folder.entries + extra).forEach { item(it) }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
    if (failed) TextButton({ attempt++ }) { Text("Retry loading folders") }
}
