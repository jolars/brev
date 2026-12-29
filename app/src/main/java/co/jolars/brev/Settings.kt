package co.jolars.brev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

private enum class Setting {
    Accounts,
    Fetching,
    Storage,
    Gestures,
    Delay,
    Trusted,
}

@Composable
internal fun Settings(model: MailModel, inset: Dp, back: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<Setting?>(null) }
    val close = { selected = null }
    BackHandler(onBack = back)
    when (selected) {
        Setting.Accounts -> Accounts(model, close)
        Setting.Fetching -> FetchDialog(model, close)
        Setting.Storage -> StorageDialog(model, close)
        Setting.Gestures -> SwipeDialog(model, close)
        Setting.Delay -> SendDelayDialog(model, close)
        Setting.Trusted -> TrustedSenders(model, close)
        null -> Unit
    }

    val settings = model.fetchSettings
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Surface(color = colors.background, contentColor = colors.onBackground) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Back(back)
                Text(
                    "Settings",
                    Modifier.padding(start = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
            }
        }
        HorizontalDivider()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = inset + 20.dp)) {
            @Composable
            fun Section(title: String) {
                Text(
                    title,
                    Modifier.padding(start = 20.dp, top = 22.dp, bottom = 6.dp).semantics {
                        heading()
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                )
            }

            @Composable
            fun Entry(setting: Setting, title: String, detail: String) {
                ListItem(
                    headlineContent = { Text(title) },
                    supportingContent = { Text(detail) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    modifier =
                        Modifier.clickable(enabled = !model.busy) { selected = setting }
                            .padding(horizontal = 4.dp),
                )
            }

            Section("Mailboxes")
            Entry(
                Setting.Accounts,
                "Accounts",
                model.accounts.singleOrNull()?.address ?: "${model.accounts.size} accounts",
            )
            Entry(Setting.Fetching, "Automatic fetching", "Default · ${settings.default.label}")
            Entry(Setting.Storage, "Local mail", "Message bodies · ${settings.retention.label}")
            HorizontalDivider()
            Section("Reading and writing")
            ListItem(
                headlineContent = { Text("Conversation view") },
                supportingContent = { Text("Group replies from the same account") },
                trailingContent = { Switch(checked = model.threaded, onCheckedChange = null) },
                modifier =
                    Modifier.toggleable(
                            value = model.threaded,
                            role = Role.Switch,
                            onValueChange = model::setConversationView,
                        )
                        .padding(horizontal = 4.dp),
            )
            ListItem(
                headlineContent = { Text("Fuzzy search") },
                supportingContent = {
                    Text("Allow one typo in searches of four or more characters")
                },
                trailingContent = { Switch(checked = model.fuzzySearch, onCheckedChange = null) },
                modifier =
                    Modifier.toggleable(
                            value = model.fuzzySearch,
                            role = Role.Switch,
                            onValueChange = model::chooseFuzzySearch,
                        )
                        .padding(horizontal = 4.dp),
            )
            Entry(
                Setting.Gestures,
                "Swipe gestures",
                "Left · ${model.swipes.left.name}     Right · ${model.swipes.right.name}",
            )
            Entry(Setting.Delay, "Send delay", model.sendDelay.label)
            HorizontalDivider()
            Section("Privacy")
            Entry(Setting.Trusted, "Trusted senders", "Manage automatic image loading")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Accounts(model: MailModel, close: () -> Unit) {
    var editing by remember { mutableStateOf<Account?>(null) }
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
                        TextButton(onClick = { editing = account }, enabled = !model.busy) {
                            Text("Special folders")
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        }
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
        editing?.let { account ->
            SpecialFolders(model, account, { editing = null }) { catalog, overrides ->
                editing = null
                close()
                model.mapFolders(account.key, catalog, overrides)
            }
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
private fun SpecialFolders(
    model: MailModel,
    account: Account,
    close: () -> Unit,
    save: (FolderCatalog, Map<Folder, Folder>) -> Unit,
) {
    var overrides by remember { mutableStateOf(account.folders) }
    var selecting by remember { mutableStateOf<Folder?>(null) }
    var catalog by remember { mutableStateOf<FolderCatalog?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            catalog = model.folderCatalog(account.key)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val choices = catalog
    val role = selecting
    val back = { if (role == null) close() else selecting = null }
    AlertDialog(
        onDismissRequest = back,
        title = { Text(role?.let { "$it folder" } ?: "Special folders") },
        text = {
            key(role) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(account.address, style = MaterialTheme.typography.bodyMedium)
                    if (failed) {
                        Text("Could not load folders. Check your connection.")
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                    } else if (choices == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
                    } else if (role == null) {
                        for (item in Folder.special) {
                            ListItem(
                                headlineContent = { Text(item.label) },
                                supportingContent = {
                                    Text(overrides[item]?.label ?: choices.automaticLabel(item))
                                },
                                trailingContent = {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                                },
                                colors =
                                    ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable { selecting = item },
                            )
                        }
                        if (choices.conflict(overrides)) {
                            Text(
                                "Choose a different folder for each purpose.",
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (account.provider !in listOf(Provider.Fastmail, Provider.Posteo)) {
                            Text(
                                "Your provider saves sent mail. The Sent setting only changes where Brev looks for it."
                            )
                        }
                    } else {
                        Column(Modifier.selectableGroup()) {
                            for (option in listOf(null) + choices.available) {
                                val selected = option == overrides[role]
                                Row(
                                    Modifier.fillMaxWidth()
                                        .selectable(selected, role = Role.RadioButton) {
                                            overrides =
                                                if (option == null) overrides - role
                                                else overrides + (role to option)
                                            selecting = null
                                        }
                                        .heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected, onClick = null)
                                    Text(
                                        option?.label ?: choices.automaticLabel(role),
                                        Modifier.padding(start = 12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (role == null && choices != null) {
                TextButton(
                    onClick = { save(choices, overrides) },
                    enabled =
                        !model.busy && account.folders != overrides && !choices.conflict(overrides),
                ) {
                    Text("Save")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = back) { Text(if (role == null) "Cancel" else "Back") }
        },
    )
}

private fun FolderCatalog.automaticLabel(role: Folder) =
    automatic[role]?.let { "Automatic (${it.label})" } ?: "Automatic (not found)"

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
