package co.jolars.brev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

internal fun date(time: Long, full: Boolean = false): String {
    if (time == 0L) return ""
    val stamp = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val pattern =
        when {
            full -> "d MMM yyyy · HH:mm"
            stamp.toLocalDate() == today -> "HH:mm"
            stamp.year == today.year -> "d MMM"
            else -> "d MMM yy"
        }
    return stamp.format(DateTimeFormatter.ofPattern(pattern))
}

private val senderColors =
    listOf(
        Color(0xff7954b2),
        Color(0xff38794c),
        Color(0xff876453),
        Color(0xff517284),
        Color(0xffb45b09),
        Color(0xff007975),
        Color(0xffba4277),
        Color(0xff946e00),
        Color(0xff346bb3),
        Color(0xff985092),
        Color(0xffb54542),
        Color(0xff545fb0),
    )

internal val Letter.senderColor: Color
    get() {
        val identity = address.ifBlank { sender }.trim().lowercase()
        return senderColors[identity.hashCode().mod(senderColors.size)]
    }

@Composable
private fun SenderIcon(
    conversation: Conversation,
    selected: Boolean,
    enabled: Boolean,
    toggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sender = conversation.anchor
    val label = (if (selected) "Deselect " else "Select ") + conversation.latest.title
    IconToggleButton(
        checked = selected,
        onCheckedChange = { toggle() },
        enabled = enabled,
        modifier = Modifier.padding(horizontal = 10.dp).semantics { contentDescription = label },
    ) {
        Box(
            Modifier.size(40.dp)
                .background(
                    if (selected) colors.primary else sender.senderColor,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Default.Check, null, tint = colors.onPrimary)
            else Text(sender.initial, color = Color.White, fontSize = 18.sp, maxLines = 1)
        }
    }
}

@Composable
private fun SelectionToolbar(model: MailModel, selected: List<Conversation>, clear: () -> Unit) {
    val letters = selected.flatMap { it.members }
    var menuOpen by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    fun mark(seen: Boolean) {
        model.markSelected(letters, seen)
        clear()
    }
    fun move(action: SwipeAction) {
        model.move(letters.filter { action.availableIn(it.folder) }, action)
        clear()
    }
    if (moving) {
        val owners = letters.mapTo(mutableSetOf()) { it.owner }
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text("Move to folder") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (owners.size > 1)
                        Text("Only folders shared by all selected accounts are shown.")
                    FolderChoices(model, owners) { folder ->
                        if (letters.any { it.folder != folder })
                            Text(
                                folder.label,
                                Modifier.fillMaxWidth()
                                    .clickable(enabled = !model.busy) {
                                        model.move(letters.filter { it.folder != folder }, folder)
                                        clear()
                                    }
                                    .padding(vertical = 14.dp),
                            )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ moving = false }) { Text("Cancel") } },
        )
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tool(Icons.Default.Close, "Clear selection", action = clear)
        Text(
            "${selected.size} selected",
            Modifier.weight(1f).padding(start = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (letters.any { SwipeAction.Archive.availableIn(it.folder) }) {
            IconButton({ move(SwipeAction.Archive) }, enabled = !model.busy) {
                Icon(painterResource(R.drawable.archive), "Archive selected")
            }
        }
        if (letters.any { SwipeAction.Delete.availableIn(it.folder) }) {
            Tool(Icons.Default.Delete, "Delete selected", !model.busy) { move(SwipeAction.Delete) }
        }
        Box {
            Tool(Icons.Default.MoreVert, "More selection actions", !model.busy) { menuOpen = true }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                if (letters.any { !it.seen })
                    DropdownMenuItem(text = { Text("Mark read") }, onClick = { mark(true) })
                if (letters.any { it.seen })
                    DropdownMenuItem(text = { Text("Mark unread") }, onClick = { mark(false) })
                DropdownMenuItem(
                    text = { Text("Move to folder") },
                    onClick = {
                        menuOpen = false
                        moving = true
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Inbox(
    model: MailModel,
    listState: LazyListState,
    openDrawer: () -> Unit,
    inset: Dp,
    selection: Set<String>,
    select: (Set<String>) -> Unit,
    openSettings: () -> Unit,
) {
    val search = model.query.isNotBlank()
    val focus = LocalFocusManager.current
    fun clearSearch() {
        model.cancelFolderLoad()
        model.query = ""
        focus.clearFocus()
    }
    val exits = remember(listState) { mutableStateMapOf<String, SwipeExit>() }
    val scope = rememberCoroutineScope()
    val rows by remember(model, listState) { derivedStateOf { model.mailboxRows(exits.keys) } }
    val selected =
        if (selection.isEmpty()) emptyList() else rows.filter { it.anchor.key in selection }
    val selecting = selected.isNotEmpty()
    if (selected.size != selection.size) {
        LaunchedEffect(selection, selected) {
            select(selected.mapTo(mutableSetOf()) { it.anchor.key })
        }
    }
    fun clearSelection() = select(emptySet())
    val enabled = !model.busy
    fun refresh() = model.refreshCurrentFolder { listState.requestScrollToItem(0) }
    BackHandler(model.query.isNotEmpty() || selecting) {
        if (selecting) clearSelection() else clearSearch()
    }
    Box(Modifier.fillMaxSize()) {
        Column {
            if (selecting) SelectionToolbar(model, selected, ::clearSelection)
            else
                Row(
                    Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Tool(Icons.Default.Menu, "Mailboxes", enabled) {
                        focus.clearFocus()
                        model.cancelFolderLoad()
                        openDrawer()
                    }
                    val colors = MaterialTheme.colorScheme
                    BasicTextField(
                        value = model.query,
                        onValueChange = {
                            model.cancelFolderLoad()
                            model.query = it
                        },
                        modifier =
                            Modifier.weight(1f)
                                .padding(vertical = 6.dp)
                                .background(colors.surfaceContainerHigh, CircleShape)
                                .heightIn(min = 48.dp)
                                .semantics { contentDescription = "Search mail" },
                        textStyle =
                            MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        singleLine = true,
                        decorationBox = { field ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.weight(1f).padding(horizontal = 18.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (model.query.isEmpty())
                                        Text(
                                            "Search mail",
                                            Modifier.align(Alignment.Center),
                                            color = colors.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    field()
                                }
                                if (model.query.isNotEmpty())
                                    Tool(Icons.Default.Close, "Clear search") { clearSearch() }
                            }
                        },
                    )
                    Tool(Icons.Default.Settings, "Settings", enabled) {
                        focus.clearFocus()
                        model.cancelFolderLoad()
                        openSettings()
                    }
                }
            Row(
                Modifier.fillMaxWidth()
                    // The visible icons start 23 dp in (8 dp inset + 24 dp to center
                    // minus 9 dp of artwork). Each folder button adds 2 dp of spacing.
                    .padding(start = 21.dp, end = 21.dp, bottom = 4.dp)
                    .horizontalScroll(key(model.folder.custom) { rememberScrollState() }),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val shortcuts =
                    if (model.folder.custom) listOf(model.folder) + Folder.entries
                    else Folder.entries
                shortcuts.forEach { folder ->
                    FolderButton(
                        folder,
                        selected =
                            if (search) folder in model.search.folders else model.folder == folder,
                        enabled = enabled && !selecting,
                    ) {
                        focus.clearFocus()
                        if (search) model.filterSearch(folder) else model.refresh(target = folder)
                    }
                }
            }
            PullToRefreshBox(
                isRefreshing = model.refreshing,
                onRefresh = ::refresh,
                modifier = Modifier.background(MaterialTheme.colorScheme.surface),
            ) {
                MailColumn(
                    modifier =
                        Modifier.fillMaxSize().semantics {
                            if (enabled)
                                customActions =
                                    listOf(
                                        CustomAccessibilityAction("Refresh") {
                                            refresh()
                                            true
                                        }
                                    )
                        },
                    state = listState,
                    contentPadding = PaddingValues(bottom = inset + 16.dp),
                ) {
                    if (rows.isEmpty() && enabled)
                        item {
                            Text(
                                if (search) "No matching messages" else "No messages to show",
                                Modifier.padding(24.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    items(rows, key = { it.anchor.key }) { conversation ->
                        val letter = conversation.anchor
                        val latest = conversation.latest
                        val exit = exits[letter.key]
                        val checked = letter.key in selection
                        fun toggle() {
                            model.cancelFolderLoad()
                            focus.clearFocus()
                            select(if (checked) selection - letter.key else selection + letter.key)
                        }
                        SwipeRow(
                            model,
                            letter,
                            exit,
                            selecting,
                            onCommit = { animation ->
                                if (letter.key !in exits) {
                                    conversation.members.forEach { exits[it.key] = animation }
                                    model.move(conversation.members, animation.action)
                                    scope.launch {
                                        try {
                                            animation.finish()
                                        } finally {
                                            conversation.members.forEach { exits.remove(it.key) }
                                        }
                                    }
                                }
                            },
                        ) {
                            val weight =
                                if (conversation.unread) FontWeight.Bold else FontWeight.Normal
                            Row(
                                Modifier.fillMaxWidth()
                                    .semantics {
                                        if (conversation.unread) stateDescription = "Unread"
                                    }
                                    .background(
                                        if (checked) MaterialTheme.colorScheme.secondaryContainer
                                        else Color.Transparent
                                    )
                                    .combinedClickable(
                                        enabled = enabled && exit == null,
                                        onLongClickLabel = if (checked) "Deselect" else "Select",
                                        onLongClick = ::toggle,
                                    ) {
                                        if (selecting) toggle() else model.open(conversation)
                                    }
                                    .padding(vertical = 15.dp)
                                    .padding(end = 18.dp)
                            ) {
                                SenderIcon(conversation, checked, enabled && exit == null, ::toggle)
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            conversation.participants,
                                            Modifier.weight(1f).padding(end = 8.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 16.sp,
                                            fontWeight = weight,
                                        )
                                        if (conversation.messages.size > 1)
                                            Text(
                                                conversation.messages.size.toString(),
                                                Modifier.padding(end = 8.dp),
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        if (conversation.messages.any { it.files.isNotEmpty() })
                                            Icon(
                                                painterResource(R.drawable.paperclip),
                                                "Has attachments",
                                                Modifier.padding(end = 4.dp).size(16.dp),
                                            )
                                        if (conversation.unread)
                                            Spacer(
                                                Modifier.padding(end = 6.dp)
                                                    .size(7.dp)
                                                    .background(
                                                        MaterialTheme.colorScheme.primary,
                                                        CircleShape,
                                                    )
                                                    .testTag("unread-dot")
                                            )
                                        Text(
                                            date(latest.time),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 13.sp,
                                            fontWeight = weight,
                                        )
                                    }
                                    val detailSize = 14.sp
                                    Text(
                                        latest.title,
                                        Modifier.padding(top = 2.dp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = detailSize,
                                        lineHeight = 21.sp,
                                        fontWeight = weight,
                                    )
                                    key(latest.key) {
                                        val preview by
                                            produceState(model.cachedPreview(latest)) {
                                                model.previews(latest).collect { value = it }
                                            }
                                        // Reserve the third line while the cached body loads.
                                        Text(
                                            preview.orEmpty(),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = detailSize,
                                            lineHeight = 20.sp,
                                            fontWeight = FontWeight.Normal,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(
                            Modifier.testTag("message-divider"),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                    if (model.more && !search)
                        item {
                            TextButton(
                                model::loadMore,
                                Modifier.fillMaxWidth(),
                                enabled,
                            ) {
                                Text("Load older messages")
                            }
                        }
                }
            }
        }
    }
}

@Composable
private fun FolderButton(folder: Folder, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
    Surface(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.padding(horizontal = 2.dp).widthIn(min = 48.dp),
        shape = CircleShape,
        border = FilterChipDefaults.filterChipBorder(enabled, selected),
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        contentColor = if (enabled) label else colors.onSurface.copy(alpha = 0.38f),
    ) {
        Box(
            Modifier.heightIn(min = 32.dp).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                folder.label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
    }
}

@Composable
private fun SenderHeader(letter: Letter, modifier: Modifier) {
    Row(modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(42.dp).background(letter.senderColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                letter.initial,
                fontSize = 19.sp,
                color = Color.White,
            )
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (letter.folder == Folder.Sent) "To " else "") + letter.sender,
                    Modifier.weight(1f, fill = false),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = if (letter.seen) FontWeight.Medium else FontWeight.Bold,
                    fontSize = 16.sp,
                )
                Text(
                    date(letter.time, true),
                    Modifier.padding(start = 8.dp),
                    maxLines = 1,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (letter.name.isNotBlank() && letter.address.isNotBlank())
                Text(
                    letter.address,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
    }
}

@Composable
fun Reader(model: MailModel, letter: Letter, inset: Dp) {
    val session = model.reader ?: return
    val multiple = session.messages.size > 1
    val members = session.messages.filter { it.folder == session.conversation.anchor.folder }
    val back = { model.closeReader() }
    BackHandler { back() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Back(back)
        Spacer(Modifier.weight(1f))
        if (SwipeAction.Archive.availableIn(members.first().folder)) {
            IconButton({ model.move(members, SwipeAction.Archive) }, enabled = !model.busy) {
                Icon(painterResource(R.drawable.archive), "Archive")
            }
        }
        if (SwipeAction.Delete.availableIn(members.first().folder)) {
            Tool(Icons.Default.Delete, "Delete", !model.busy) {
                model.move(members, SwipeAction.Delete)
            }
        }
    }
    ZoomableReaderPage(session) {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 8.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = inset + 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SelectionContainer {
                    Text(
                        letter.title,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
            }
            items(session.messages.asReversed(), key = { it.key }) { item ->
                val state = session.display(item, model.imageTrust.allows(item))
                ReaderMessage(model, session, item, state, multiple)
            }
        }
    }
}

@Composable
private fun ReadStatusOption(model: MailModel, letter: Letter, close: () -> Unit) {
    DropdownMenuItem(
        text = { Text(if (letter.seen) "Mark unread" else "Mark read") },
        enabled = !model.busy,
        onClick = {
            close()
            model.toggle(letter)
        },
    )
}

@Composable
private fun ReaderMessage(
    model: MailModel,
    session: ReaderSession,
    letter: Letter,
    display: MessageDisplay,
    multiple: Boolean,
) {
    val key = letter.key
    val expanded = session.expanded[key] == true
    val message = session.bodies[key]
    val failure = session.failures[key]
    if (expanded && message == null && failure == null && letter.key != model.opened?.key) {
        LaunchedEffect(session, key) { model.loadExpanded(session, letter) }
    }
    Column(
        Modifier.fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceContainerLowest,
                MaterialTheme.shapes.large,
            )
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val header = Modifier.weight(1f)
            SenderHeader(
                letter,
                if (multiple)
                    header
                        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                        .clickable(
                            onClickLabel = if (expanded) "Collapse message" else "Expand message"
                        ) {
                            session.expanded[key] = !expanded
                        }
                else header,
            )
            MessageFormatMenu(
                message,
                display,
                letter.imageSender,
                !model.busy,
                actions = { close ->
                    ReadStatusOption(model, letter, close)
                    if (multiple) {
                        @Composable
                        fun Option(title: String, enabled: Boolean = true, action: () -> Unit) {
                            DropdownMenuItem(
                                text = { Text(title) },
                                enabled = !model.busy && enabled,
                                onClick = {
                                    close()
                                    action()
                                },
                            )
                        }
                        Option("Reply", Draft.replyTo(letter).to.isNotBlank()) {
                            model.reply(letter)
                        }
                        Option("Reply all") { model.reply(letter, all = true) }
                        Option("Forward", message != null) {
                            model.draft =
                                Draft.forward(
                                    letter,
                                    requireNotNull(message).message,
                                    date(letter.time, true),
                                )
                        }
                        for (action in
                            SwipeAction.entries.filter { it.availableIn(letter.folder) }) {
                            Option(action.name) { model.move(listOf(letter), action) }
                        }
                    }
                },
            ) { sender, allow ->
                model.trustImages(letter.owner, sender, allow)
            }
        }
        if (!expanded) {
            val cached by
                produceState(model.cachedPreview(letter), key) {
                    model.previews(letter).collect { value = it }
                }
            val preview =
                message?.message?.text?.lineSequence()?.firstOrNull { it.isNotBlank() } ?: cached
            if (!preview.isNullOrBlank()) {
                Text(
                    preview,
                    Modifier.padding(start = 54.dp, top = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (expanded) {
            SelectionContainer {
                Column {
                    MessageImageBanner(message, display)
                    val body = message?.message
                    if (body?.invitation != null) InvitationCard(model, letter, body.invitation)
                    else if (
                        body?.calendarChecked != true &&
                            (body?.files ?: letter.files).calendarPart() != null &&
                            failure == null &&
                            (body != null ||
                                model.opening ||
                                key in session.jobs ||
                                key != model.opened?.key)
                    ) {
                        OutlinedCard(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                            Text(
                                "Loading calendar invitation…",
                                Modifier.padding(12.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                    if (message != null) MessageContent(message, display)
                    else if (
                        failure != null ||
                            (letter.key == model.opened?.key &&
                                !model.opening &&
                                key !in session.jobs)
                    )
                        TextButton({
                            session.failures.remove(key)
                            model.loadExpanded(session, letter)
                        }) {
                            Text("Message unavailable. Retry")
                        }
                    else if (multiple)
                        Text("Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            message?.message?.let { MessageFiles(model, letter, it) }
        }
    }
}

@Composable
internal fun MailActions(model: MailModel, draft: Draft?, letter: Letter?) {
    val palette = LocalBrevPalette.current
    val actionContent = palette.onActions
    val enabled = !model.busy
    val buttonColors =
        ButtonDefaults.textButtonColors(
            contentColor = actionContent,
            disabledContentColor = actionContent.copy(alpha = 0.38f),
        )
    Surface(
        modifier = Modifier.padding(16.dp),
        shape = CircleShape,
        color = palette.actions,
        contentColor = actionContent,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(
                horizontal = 6.dp,
                vertical = if (draft == null && letter == null) 6.dp else 3.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                draft != null -> {
                    AttachButton(model)
                    TextButton(
                        onClick = { model.send(draft) },
                        enabled =
                            enabled &&
                                draft.to.isNotBlank() &&
                                (draft.body.isNotBlank() ||
                                    draft.files.isNotEmpty() ||
                                    draft.forwarded.isNotEmpty()),
                        colors = buttonColors,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (model.busy && model.sendWindow == null) "Sending…" else "Send")
                    }
                }
                letter == null -> {
                    IconButton(
                        onClick = {
                            model.draft =
                                Draft(
                                    model.draftOwner?.takeIf { model.draftList }
                                        ?: model.selected
                                        ?: model.accounts.first().key
                                )
                        },
                        enabled = enabled,
                    ) {
                        Icon(Icons.Default.Edit, "Compose")
                    }
                }
                else -> {
                    IconButton(
                        onClick = { model.reply(letter) },
                        enabled = enabled && Draft.replyTo(letter).to.isNotBlank(),
                    ) {
                        Icon(painterResource(R.drawable.reply), "Reply")
                    }
                    TextButton(
                        onClick = { model.reply(letter, all = true) },
                        enabled = enabled,
                        colors = buttonColors,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(painterResource(R.drawable.reply_all), null)
                        Spacer(Modifier.width(6.dp))
                        Text("Reply all")
                    }
                    IconButton(
                        onClick = {
                            model.body?.message?.let {
                                model.draft = Draft.forward(letter, it, date(letter.time, true))
                            }
                        },
                        enabled = enabled && model.body != null,
                    ) {
                        Icon(painterResource(R.drawable.forward), "Forward")
                    }
                }
            }
        }
    }
}

@Composable
fun Composer(model: MailModel, draft: Draft, inset: Dp) {
    var owner by remember { mutableStateOf(draft.from) }
    var recipient by remember { mutableStateOf(draft.to) }
    var cc by remember { mutableStateOf(draft.cc) }
    var subject by remember { mutableStateOf(draft.subject) }
    var body by remember { mutableStateOf(draft.body) }
    var switcher by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val bodyFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (draft.quote != null) bodyFocus.requestFocus()
    }
    fun update() {
        model.draft =
            draft.copy(from = owner, to = recipient, cc = cc, subject = subject, body = body)
    }
    fun close() {
        model.sendWindow?.let {
            it.undo()
            return
        }
        if (model.busy) return
        model.closeDraft()
    }
    BackHandler { close() }
    if (discard)
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text("Discard message?") },
            confirmButton = { TextButton({ model.discardDraft() }) { Text("Discard") } },
            dismissButton = { TextButton({ discard = false }) { Text("Keep writing") } },
        )
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tool(Icons.Default.Close, "Close", !model.busy, ::close)
            Column(Modifier.weight(1f)) {
                Text("New message", fontWeight = FontWeight.SemiBold)
                model.draftStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
            TextButton({ discard = true }, enabled = !model.busy) { Text("Discard") }
        }
        Column(
            Modifier.padding(bottom = inset)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            Box {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(!model.busy) { switcher = true }
                        .padding(vertical = 16.dp)
                ) {
                    Text(
                        "From",
                        Modifier.width(64.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(owner, Modifier.weight(1f))
                    Icon(Icons.Default.ArrowDropDown, "Select sender")
                }
                DropdownMenu(expanded = switcher, onDismissRequest = { switcher = false }) {
                    model.accounts.forEach { account ->
                        DropdownMenuItem(
                            text = { Text(account.address) },
                            onClick = {
                                owner = account.key
                                update()
                                switcher = false
                            },
                        )
                    }
                }
            }
            @Composable
            fun field(
                label: String,
                value: String,
                keyboard: KeyboardOptions,
                change: (String) -> Unit,
            ) {
                HorizontalDivider()
                BasicTextField(
                    value,
                    {
                        change(it)
                        update()
                    },
                    Modifier.fillMaxWidth()
                        .padding(vertical = 16.dp)
                        .then(
                            if (label.isEmpty())
                                Modifier.focusRequester(bodyFocus).semantics {
                                    contentDescription = "Message body"
                                }
                            else Modifier
                        ),
                    enabled = !model.busy,
                    singleLine = label.isNotEmpty(),
                    keyboardOptions = keyboard,
                    textStyle =
                        MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { input ->
                        Row {
                            if (label.isNotEmpty())
                                Text(
                                    label,
                                    Modifier.width(64.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            Box(
                                Modifier.weight(1f)
                                    .then(
                                        if (label.isEmpty())
                                            Modifier.heightIn(
                                                min = if (draft.quote == null) 180.dp else 96.dp
                                            )
                                        else Modifier
                                    )
                            ) {
                                if (value.isEmpty() && label.isEmpty())
                                    Text(
                                        "Write a message",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                input()
                            }
                        }
                    },
                )
            }
            RecipientField(model, owner, recipient) {
                recipient = it
                update()
            }
            cc?.let { value ->
                RecipientField(model, owner, value, label = "Cc") {
                    cc = it
                    update()
                }
            }
            field("Subject", subject, KeyboardOptions.Default) { subject = it }
            DraftFiles(model, draft)
            field("", body, KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)) {
                body = it
            }
            draft.quote?.let { quote ->
                ReplyQuote(quote, enabled = !model.busy) {
                    model.draft = draft.copy(quote = null)
                }
            }
        }
    }
}

@Composable
private fun ReplyQuote(quote: String, enabled: Boolean, remove: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.weight(1f)) {
            Text(if (expanded) "Hide quoted message" else "Show quoted message")
        }
        TextButton(onClick = remove, enabled = enabled) {
            Text("Remove quote")
        }
    }
    if (expanded) {
        SelectionContainer {
            Text(
                quote,
                Modifier.padding(bottom = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
