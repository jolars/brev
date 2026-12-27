package co.jolars.brev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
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

private fun date(time: Long, full: Boolean = false): String {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Accounts(model: MailModel, close: () -> Unit) {
    var removing by remember { mutableStateOf<Account?>(null) }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
            Heading("Accounts")
            model.accounts.forEach { account ->
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Badge(account.provider)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(account.provider.label, fontWeight = FontWeight.Medium)
                        Text(account.address, fontSize = 14.sp)
                    }
                    Tool(Icons.Default.Close, "Remove ${account.address}") { removing = account }
                }
            }
            HorizontalDivider()
            TextButton(
                onClick = {
                    close()
                    model.notice = null
                    model.adding = true
                }
            ) {
                Icon(Icons.Default.Add, null)
                Text("Add account")
            }
            Spacer(Modifier.height(20.dp))
        }
        removing?.let { account ->
            AlertDialog(
                onDismissRequest = { removing = null },
                title = { Text("Remove account?") },
                text = {
                    Text(
                        "Remove ${account.address} from this device? Mail on the server will be unchanged."
                    )
                },
                confirmButton = {
                    TextButton({
                        close()
                        model.remove(account)
                    }) {
                        Text("Remove")
                    }
                },
                dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun TrustedSenders(model: MailModel, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Trusted senders") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Brev loads remote images automatically for these addresses. Images can reveal when you open mail, and sender addresses can be spoofed."
                )
                if (model.accounts.all { model.imageTrust.senders(it.key).isEmpty() }) {
                    Text(
                        "No trusted senders. Use the three-dot menu in an HTML message to add one.",
                        Modifier.padding(top = 16.dp),
                    )
                }
                model.accounts.forEach { account ->
                    val senders = model.imageTrust.senders(account.key)
                    if (senders.isNotEmpty()) {
                        Text(
                            account.address,
                            Modifier.padding(top = 20.dp, bottom = 8.dp),
                            fontWeight = FontWeight.SemiBold,
                        )
                        HorizontalDivider()
                        senders.sorted().forEach { sender ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(sender, Modifier.weight(1f))
                                Tool(Icons.Default.Close, "Remove $sender", !model.busy) {
                                    model.trustImages(account.key, sender, false)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Done") } },
    )
}

@Composable
private fun StorageDialog(model: MailModel, close: () -> Unit) {
    var settings by remember { mutableStateOf(model.fetchSettings) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Local mail") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Brev keeps all headers. Choose how much message content to keep offline. The first download can use a lot of data."
                )
                IntervalMenu(
                    "Keep message bodies",
                    settings.retention,
                    Retention.entries,
                    { it.label },
                ) {
                    settings = settings.copy(retention = requireNotNull(it))
                }
                HorizontalDivider()
                model.accounts.forEach { account ->
                    IntervalMenu(
                        account.address,
                        settings.bodyOverrides[account.key],
                        Retention.entries,
                        { it.label },
                        settings.retention,
                    ) { choice ->
                        val overrides =
                            if (choice == null) settings.bodyOverrides - account.key
                            else settings.bodyOverrides + (account.key to choice)
                        settings = settings.copy(bodyOverrides = overrides)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                model.setFetchSettings(settings)
                close()
            }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun FetchDialog(model: MailModel, close: () -> Unit) {
    var settings by remember { mutableStateOf(model.fetchSettings) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Automatic fetching") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Android may delay inbox checks to save battery.")
                IntervalMenu("Default", settings.default, FetchInterval.entries, { it.label }) {
                    settings = settings.copy(default = requireNotNull(it))
                }
                HorizontalDivider()
                model.accounts.forEach { account ->
                    IntervalMenu(
                        account.address,
                        settings.overrides[account.key],
                        FetchInterval.entries,
                        { it.label },
                        settings.default,
                    ) { interval ->
                        val overrides =
                            if (interval == null) settings.overrides - account.key
                            else settings.overrides + (account.key to interval)
                        settings = settings.copy(overrides = overrides)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                model.setFetchSettings(settings)
                close()
            }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun <T> IntervalMenu(
    label: String,
    current: T?,
    choices: List<T>,
    labelOf: (T) -> String,
    default: T? = null,
    choose: (T?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Column(Modifier.fillMaxWidth().clickable { expanded = true }.padding(vertical = 14.dp)) {
            Text(label, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    current?.let(labelOf) ?: "Use default (${default?.let(labelOf)})",
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(Icons.Default.ArrowDropDown, null)
            }
        }
        DropdownMenu(expanded, { expanded = false }) {
            if (default != null)
                DropdownMenuItem(
                    text = { Text("Use default") },
                    onClick = {
                        choose(null)
                        expanded = false
                    },
                )
            choices.forEach { interval ->
                DropdownMenuItem(
                    text = { Text(labelOf(interval)) },
                    onClick = {
                        choose(interval)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun SendDelayDialog(model: MailModel, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Send delay") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text("Choose how long you have to undo sending an email.")
                SendDelay.entries.forEach { option ->
                    val selected = model.sendDelay == option
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected,
                            role = Role.RadioButton,
                        ) {
                            model.chooseSendDelay(option)
                            close()
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null)
                        Text(option.label, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Inbox(model: MailModel, listState: LazyListState, openDrawer: () -> Unit, inset: Dp) {
    var sendDelay by rememberSaveable { mutableStateOf(false) }
    var accounts by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var gestures by rememberSaveable { mutableStateOf(false) }
    var trustedSenders by rememberSaveable { mutableStateOf(false) }
    var storage by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    val search = model.query.isNotBlank()
    val focus = LocalFocusManager.current
    fun clearSearch() {
        model.query = ""
        focus.clearFocus()
    }
    val exits = remember(listState) { mutableStateMapOf<String, SwipeExit>() }
    val scope = rememberCoroutineScope()
    val rows by remember(model, listState) { derivedStateOf { model.mailboxRows(exits.keys) } }
    val enabled = !model.busy
    fun refresh() = model.refreshCurrentFolder { listState.requestScrollToItem(0) }
    if (accounts) Accounts(model) { accounts = false }
    if (gestures) SwipeDialog(model) { gestures = false }
    if (sendDelay) SendDelayDialog(model) { sendDelay = false }
    if (trustedSenders) TrustedSenders(model) { trustedSenders = false }
    if (storage) StorageDialog(model) { storage = false }
    if (fetching) FetchDialog(model) { fetching = false }
    BackHandler(model.query.isNotEmpty()) { clearSearch() }
    Box(Modifier.fillMaxSize()) {
        Column {
            Row(
                Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tool(Icons.Default.Menu, "Mailboxes", enabled) {
                    focus.clearFocus()
                    openDrawer()
                }
                val colors = MaterialTheme.colorScheme
                BasicTextField(
                    value = model.query,
                    onValueChange = { model.query = it },
                    modifier =
                        Modifier.weight(1f)
                            .padding(vertical = 6.dp)
                            .background(colors.surfaceContainerHigh, CircleShape)
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Search mail" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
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
                Box {
                    Tool(Icons.Default.Settings, "Settings", enabled) {
                        focus.clearFocus()
                        settings = true
                    }
                    DropdownMenu(settings, { settings = false }) {
                        DropdownMenuItem(
                            text = { Text("Accounts") },
                            onClick = {
                                settings = false
                                accounts = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Trusted senders") },
                            onClick = {
                                settings = false
                                trustedSenders = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Conversation view") },
                            trailingIcon = {
                                Switch(checked = model.threaded, onCheckedChange = null)
                            },
                            onClick = {
                                model.setConversationView(!model.threaded)
                                settings = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Local mail") },
                            onClick = {
                                settings = false
                                storage = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Send delay") },
                            trailingIcon = { Text(model.sendDelay.label) },
                            onClick = {
                                settings = false
                                sendDelay = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Swipe gestures") },
                            onClick = {
                                settings = false
                                gestures = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Automatic fetching") },
                            onClick = {
                                settings = false
                                fetching = true
                            },
                        )
                    }
                }
            }
            Row(
                Modifier.horizontalScroll(key(model.folder.custom) { rememberScrollState() })
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val shortcuts =
                    if (model.folder.custom) listOf(model.folder) + Folder.entries
                    else Folder.entries
                shortcuts.forEach { folder ->
                    FilterChip(
                        selected = model.folder == folder,
                        enabled = enabled,
                        label = {
                            Text(
                                folder.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 180.dp),
                            )
                        },
                        onClick = {
                            focus.clearFocus()
                            model.refresh(target = folder)
                        },
                        shape = CircleShape,
                    )
                }
            }
            HorizontalDivider()
            PullToRefreshBox(
                isRefreshing = model.refreshing,
                onRefresh = ::refresh,
                modifier = Modifier.background(MaterialTheme.colorScheme.surface),
            ) {
                LazyColumn(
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
                        SwipeRow(
                            model,
                            letter,
                            exit,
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
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(enabled && exit == null) { model.open(conversation) }
                                    .padding(vertical = 15.dp)
                                    .padding(end = 18.dp)
                            ) {
                                Box(
                                    Modifier.width(20.dp).padding(top = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (conversation.unread)
                                        Box(
                                            Modifier.size(7.dp)
                                                .background(
                                                    MaterialTheme.colorScheme.primary,
                                                    CircleShape,
                                                )
                                        )
                                }
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            conversation.participants,
                                            Modifier.weight(1f).padding(end = 8.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 16.sp,
                                            fontWeight =
                                                if (!conversation.unread) FontWeight.Normal
                                                else FontWeight.Bold,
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
                                        Text(
                                            date(latest.time),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSize = 13.sp,
                                        )
                                    }
                                    Text(
                                        latest.title,
                                        Modifier.padding(top = 3.dp),
                                        maxLines = if (conversation.messages.size > 1) 1 else 2,
                                        overflow = TextOverflow.Ellipsis,
                                        lineHeight = 21.sp,
                                        color =
                                            if (!conversation.unread)
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            else MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (conversation.messages.size > 1) {
                                        val preview by
                                            produceState<String?>(null, latest.key) {
                                                value = model.preview(latest)
                                            }
                                        if (!preview.isNullOrBlank())
                                            Text(
                                                preview.orEmpty(),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                fontSize = 14.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(Modifier.testTag("message-divider"))
                    }
                    if (model.more && !search)
                        item {
                            TextButton(
                                { model.refresh(loadMore = true) },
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
private fun DarkSenderHeader(letter: Letter) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(42.dp).background(Color(0xffc2c7d2), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                letter.sender
                    .trim()
                    .let { it.substring(0, it.offsetByCodePoints(0, 1)) }
                    .uppercase(),
                fontSize = 19.sp,
                color = Color(0xff232630),
            )
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (letter.folder == Folder.Sent) "To " else "") + letter.sender,
                    Modifier.weight(1f, fill = false),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                )
                Text(
                    date(letter.time, true),
                    Modifier.padding(start = 8.dp),
                    fontSize = 12.sp,
                    color = Color(0xffb6b9c3),
                )
            }
            if (letter.name.isNotBlank())
                Text(
                    letter.address,
                    color = Color(0xffb6b9c3),
                    fontSize = 14.sp,
                )
        }
    }
}

@Composable
fun Reader(model: MailModel, letter: Letter, inset: Dp) {
    val dark = isSystemInDarkTheme()
    val session = model.reader ?: return
    val multiple = session.messages.size > 1
    val members = session.messages.filter { it.folder == session.conversation.anchor.folder }
    val display = session.display(letter, model.imageTrust.allows(letter))
    val back = { model.closeReader() }
    BackHandler { back() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Back(back)
        Spacer(Modifier.weight(1f))
        if (!multiple)
            TextButton({ model.toggle(letter) }, enabled = !model.busy) {
                Text(if (letter.seen) "Mark unread" else "Mark read")
            }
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
        if (!multiple)
            MessageFormatMenu(model.body, display, letter.imageSender, !model.busy) { sender, allow
                ->
                model.trustImages(letter.owner, sender, allow)
            }
    }
    if (!dark) HorizontalDivider()
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = if (dark) 8.dp else 20.dp),
        contentPadding = PaddingValues(top = if (dark) 12.dp else 20.dp, bottom = inset + 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SelectionContainer {
                Text(
                    letter.title,
                    modifier =
                        if (dark) Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        else Modifier,
                    fontSize = if (dark) 22.sp else 25.sp,
                    lineHeight = if (dark) 30.sp else 32.sp,
                    fontWeight = if (dark) FontWeight.Normal else FontWeight.SemiBold,
                )
            }
        }
        items(session.messages, key = { it.key }) { item ->
            val state = session.display(item, model.imageTrust.allows(item))
            ReaderMessage(model, session, item, state, multiple, dark)
        }
    }
}

@Composable
private fun ReaderMessage(
    model: MailModel,
    session: ReaderSession,
    letter: Letter,
    display: MessageDisplay,
    multiple: Boolean,
    dark: Boolean,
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
            .then(
                if (dark) Modifier.background(Color(0xff101115), RoundedCornerShape(18.dp))
                else Modifier
            )
            .padding(
                horizontal = if (dark) 16.dp else 0.dp,
                vertical = if (expanded) 16.dp else 4.dp,
            )
    ) {
        if (multiple) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f)
                        .clickable { session.expanded[key] = !expanded }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (expanded) Icons.Default.KeyboardArrowUp
                        else Icons.Default.KeyboardArrowDown,
                        if (expanded) "Collapse message" else "Expand message",
                    )
                    Column(Modifier.weight(1f).padding(start = 6.dp)) {
                        Text(
                            if (letter.folder == Folder.Sent) "Me to " + letter.sender
                            else letter.sender,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = if (letter.seen) FontWeight.Medium else FontWeight.Bold,
                        )
                        if (expanded && letter.name.isNotBlank())
                            Text(letter.address, fontSize = 13.sp)
                        Text(
                            date(letter.time, true),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                MessageFormatMenu(
                    message,
                    display,
                    letter.imageSender,
                    !model.busy,
                    actions = { close ->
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
                            model.draft = Draft.replyTo(letter)
                        }
                        Option("Reply all") { model.replyAll(letter) }
                        Option("Forward", message != null) {
                            model.draft =
                                Draft.forward(
                                    letter,
                                    requireNotNull(message).message,
                                    date(letter.time, true),
                                )
                        }
                        Option(if (letter.seen) "Mark unread" else "Mark read") {
                            model.toggle(letter)
                        }
                        for (action in
                            SwipeAction.entries.filter { it.availableIn(letter.folder) }) {
                            Option(action.name) { model.move(listOf(letter), action) }
                        }
                    },
                ) { sender, allow ->
                    model.trustImages(letter.owner, sender, allow)
                }
            }
            if (!dark) HorizontalDivider()
        } else if (dark) DarkSenderHeader(letter)
        else {
            Text(
                (if (letter.folder == Folder.Sent) "To " else "") + letter.sender,
                fontWeight = FontWeight.Medium,
            )
            if (letter.name.isNotBlank()) Text(letter.address, fontSize = 14.sp)
            Text(
                date(letter.time, true),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            SelectionContainer {
                Column {
                    MessageImageBanner(message, display)
                    message?.message?.invitation?.let { InvitationCard(model, letter, it) }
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
    val dark = isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val actionContent = if (dark) colors.onSurface else colors.inverseOnSurface
    val enabled = !model.busy
    val buttonColors =
        ButtonDefaults.textButtonColors(
            contentColor = actionContent,
            disabledContentColor = actionContent.copy(alpha = 0.38f),
        )
    Surface(
        modifier = Modifier.padding(16.dp),
        shape = CircleShape,
        color = if (dark) colors.surfaceContainerHighest else colors.inverseSurface,
        contentColor = actionContent,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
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
                        Text(if (model.busy) "Sending…" else "Send")
                    }
                }
                letter == null -> {
                    TextButton(
                        onClick = {
                            model.draft = Draft(model.selected ?: model.accounts.first().key)
                        },
                        enabled = enabled,
                        colors = buttonColors,
                    ) {
                        Icon(Icons.Default.Edit, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Compose")
                    }
                }
                else -> {
                    IconButton(
                        onClick = { model.draft = Draft.replyTo(letter) },
                        enabled =
                            enabled &&
                                (if (letter.folder == Folder.Sent) letter.address else letter.reply)
                                    .isNotBlank(),
                    ) {
                        Icon(painterResource(R.drawable.reply), "Reply")
                    }
                    TextButton(
                        onClick = { model.replyAll(letter) },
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
        if (
            body.isBlank() &&
                recipient.isBlank() &&
                cc.isNullOrBlank() &&
                subject.isBlank() &&
                draft.files.isEmpty() &&
                draft.forwarded.isEmpty()
        )
            model.draft = null
        else discard = true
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
            Text("New message", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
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
                    Modifier.fillMaxWidth().padding(vertical = 16.dp),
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
                                        if (label.isEmpty()) Modifier.heightIn(min = 180.dp)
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
        }
    }
}
