package co.jolars.brev

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model by viewModels<MailModel>()

    private var incoming by mutableStateOf<Intent?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.isMailRequest) {
            setIntent(intent)
            incoming = intent
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("mailRequestHandled", incoming == null)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean("mailRequestHandled") != true && intent.isMailRequest)
            incoming = intent
        enableEdgeToEdge()
        setContent {
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                    for (dir in listOf("uploads", "exports")) {
                        File(cacheDir, dir)
                            .listFiles()
                            ?.filter { it.lastModified() < cutoff }
                            ?.forEach { it.deleteRecursively() }
                    }
                }
            }
            val request = incoming
            if (
                request != null &&
                    model.accounts.isNotEmpty() &&
                    !model.busy &&
                    model.accountsLoaded
            ) {
                LaunchedEffect(request) {
                    incoming = null
                    if (model.draft != null) {
                        model.showNotice(
                            "Finish your current draft before opening another message."
                        )
                        return@LaunchedEffect
                    }
                    val files = request.sharedFiles()
                    if (
                        files.any { uri ->
                            uri.scheme != "content" ||
                                checkUriPermission(
                                    uri,
                                    android.os.Process.myPid(),
                                    android.os.Process.myUid(),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                    ) {
                        model.showNotice(
                            "Cannot read the shared files. Attach them with the paperclip instead."
                        )
                        return@LaunchedEffect
                    }
                    val account = model.selected ?: model.accounts.first().key
                    model.draft =
                        try {
                            request.mailDraft(account)
                        } catch (_: IllegalArgumentException) {
                            model.showNotice("Could not open this email link.")
                            return@LaunchedEffect
                        }
                    if (files.isNotEmpty()) model.attach(files)
                }
            }
            val scheme =
                if (isSystemInDarkTheme())
                    darkColorScheme(
                        primary = Color(0xff9ed5bd),
                        onPrimary = Color(0xff00382d),
                        background = Color(0xff111816),
                        surface = Color(0xff111816),
                        surfaceContainerLow = Color(0xff1c2522),
                        onSurface = Color(0xffe6ece9),
                        onSurfaceVariant = Color(0xffaab9b2),
                    )
                else
                    lightColorScheme(
                        primary = Color(0xff374151),
                        onPrimary = Color.White,
                        primaryContainer = Color(0xffdce2eb),
                        onPrimaryContainer = Color(0xff202733),
                        secondary = Color(0xff4b5563),
                        secondaryContainer = Color(0xffd9dee6),
                        onSecondaryContainer = Color(0xff1f2630),
                        background = Color(0xffeff0f4),
                        onBackground = Color(0xff202124),
                        surface = Color.White,
                        onSurface = Color(0xff202124),
                        surfaceVariant = Color(0xffe6e8ed),
                        onSurfaceVariant = Color(0xff555960),
                        surfaceContainerLowest = Color.White,
                        surfaceContainerLow = Color.White,
                        surfaceContainer = Color.White,
                        surfaceContainerHigh = Color.White,
                        surfaceContainerHighest = Color(0xffe6e8ed),
                        surfaceTint = Color.Transparent,
                        inverseSurface = Color(0xff303238),
                        inverseOnSurface = Color.White,
                        outline = Color(0xff747880),
                        outlineVariant = Color(0xffd4d7de),
                    )
            MaterialTheme(colorScheme = scheme) { Brev(model) }
        }
    }
}

@Composable
fun Tool(icon: ImageVector, label: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled) { Icon(icon, label) }
}

@Composable
fun Back(action: () -> Unit) = Tool(Icons.AutoMirrored.Filled.ArrowBack, "Back", action = action)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        fontFamily = FontFamily.Serif,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        letterSpacing = (-0.8).sp,
    )
}

@Composable
internal fun Brev(model: MailModel) {
    val message = model.opened
    val draft = model.draft
    val density = LocalDensity.current
    var inset by remember { mutableStateOf(0.dp) }
    val positions = key(model.accounts.map { it.key }) { rememberSaveableStateHolder() }
    var selection by
        rememberSaveable(model.folder.name, model.selected, model.query) {
            mutableStateOf(emptySet<String>())
        }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val mailbox =
        !settingsOpen &&
            !model.adding &&
            model.accounts.isNotEmpty() &&
            draft == null &&
            message == null
    MailboxDrawer(model, mailbox) { openDrawer ->
        Surface(
            Modifier.fillMaxSize(),
            color =
                when {
                    mailbox && isSystemInDarkTheme() ->
                        MaterialTheme.colorScheme.surfaceContainerLow
                    mailbox -> MaterialTheme.colorScheme.background
                    message != null && draft == null && isSystemInDarkTheme() -> Color(0xff191a1f)
                    else -> MaterialTheme.colorScheme.surface
                },
            contentColor =
                if (mailbox) MaterialTheme.colorScheme.onBackground
                else MaterialTheme.colorScheme.onSurface,
        ) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Column {
                    val loading =
                        model.folderLoad != null ||
                            (model.busy &&
                                model.sendWindow == null &&
                                !model.refreshing &&
                                (!model.opening || (message != null && model.body == null)))
                    val showLoading by
                        produceState(false, loading, model.folderLoad, message?.key) {
                            value = false
                            if (loading) {
                                delay(250)
                                value = true
                            }
                        }
                    if (loading && showLoading)
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
                    else Spacer(Modifier.height(3.dp))
                    when {
                        !model.accountsLoaded ->
                            if (!model.busy) {
                                Column(Modifier.padding(24.dp)) {
                                    Heading("Can't open saved accounts")
                                    Text(
                                        "Unlock your phone and try again. Your saved accounts have not changed.",
                                        Modifier.padding(vertical = 16.dp),
                                    )
                                    Button(onClick = model::loadAccounts) { Text("Retry") }
                                }
                            }
                        model.adding || model.accounts.isEmpty() -> AddAccount(model)
                        draft != null -> Composer(model, draft, inset)
                        message != null -> Reader(model, message, inset)
                        settingsOpen -> Settings(model, inset) { settingsOpen = false }
                        else ->
                            positions.SaveableStateProvider(
                                "${model.folder.name}:${model.selected.orEmpty()}"
                            ) {
                                val listState =
                                    key(model.query, model.searchFilter) { rememberLazyListState() }
                                Inbox(
                                    model,
                                    listState,
                                    openDrawer,
                                    inset,
                                    selection,
                                    { selection = it },
                                ) {
                                    settingsOpen = true
                                }
                            }
                    }
                }
                Column(
                    Modifier.align(Alignment.BottomEnd).onSizeChanged {
                        inset = with(density) { it.height.toDp() }
                    },
                    horizontalAlignment = Alignment.End,
                ) {
                    if (
                        model.accountsLoaded &&
                            !model.adding &&
                            model.accounts.isNotEmpty() &&
                            ((mailbox && selection.isEmpty()) || message != null || draft != null)
                    )
                        MailActions(model, draft, message)
                    SlidingNotice(model.sendWindow) { SendCountdown(it) }
                    MailSnackbar(model)
                }
            }
        }
    }
}

@Composable
private fun <T : Any> SlidingNotice(value: T?, content: @Composable (T) -> Unit) {
    // The column is anchored at the bottom. Revealing the popup from its top
    // moves the popup and the actions above it by exactly the same distance.
    AnimatedVisibility(
        visible = value != null,
        enter = expandVertically(tween(280), expandFrom = Alignment.Top),
        exit = shrinkVertically(tween(220), shrinkTowards = Alignment.Top),
    ) {
        var last by remember { mutableStateOf(value) }
        if (value != null) SideEffect { last = value }
        val shown = value ?: last ?: return@AnimatedVisibility
        Box(Modifier.animateContentSize(tween(220))) { content(shown) }
    }
}

@Composable
private fun SendCountdown(window: SendWindow) {
    val colors =
        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inverseOnSurface)
    Snackbar(
        modifier = Modifier.padding(12.dp),
        action = {
            Row {
                TextButton(onClick = window::sendNow, colors = colors) { Text("Send now") }
                TextButton(onClick = window::undo, colors = colors) { Text("Undo") }
            }
        },
    ) {
        Text("Sending in ${window.remaining} s")
    }
}

@Composable
private fun MailSnackbar(model: MailModel) {
    val move = model.undoable
    val notice = model.notice
    // Keep the five-second move window visible even if a background request fails.
    val current =
        if (move != null)
            remember(move) {
                MailNotice(
                    if (move.destination == Folder.Archive) "Archived"
                    else "Moved to ${move.destination.label}"
                ) {
                    model.undo(move)
                }
            }
        else notice
    if (move == null && current != null) {
        LaunchedEffect(current) {
            delay(5000)
            if (model.notice === current) model.notice = null
        }
    }
    SlidingNotice(current) { popup ->
        key(popup) {
            Snackbar(
                modifier = Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                action =
                    popup.undo?.let { undo ->
                        {
                            TextButton(
                                onClick = {
                                    if (move != null || model.notice === popup) {
                                        if (model.notice === popup) model.notice = null
                                        undo()
                                    }
                                },
                                colors =
                                    ButtonDefaults.textButtonColors(
                                        contentColor = MaterialTheme.colorScheme.inverseOnSurface
                                    ),
                            ) {
                                Text("Undo")
                            }
                        }
                    },
                dismissAction =
                    if (popup.undo == null) {
                        {
                            Tool(Icons.Default.Close, "Dismiss") {
                                if (model.notice === popup) model.notice = null
                            }
                        }
                    } else null,
            ) {
                Text(popup.text)
            }
        }
    }
}

@Composable
fun Badge(provider: Provider) {
    val color =
        when (provider) {
            Provider.Ku -> Color(0xff8a3439)
            Provider.Fastmail -> Color(0xff306393)
            Provider.Posteo -> Color(0xff397149)
            Provider.Gmail -> Color(0xffa64726)
            Provider.Outlook -> Color(0xff415798)
        }
    Box(Modifier.size(44.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
        Text(
            provider.initials,
            fontSize = if (provider == Provider.Ku) 16.sp else 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

@Composable
private fun AddAccount(model: MailModel) {
    var provider by rememberSaveable { mutableStateOf<Provider?>(null) }
    val selected = provider
    val canClose = model.accounts.isNotEmpty()
    val back = {
        if (!model.busy) {
            model.notice = null
            if (selected == null) model.adding = false else provider = null
        }
    }
    BackHandler(selected != null || canClose, back)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected != null || canClose) Back(back)
            else Image(painterResource(R.drawable.post), null, Modifier.size(42.dp))
            Text(
                stringResource(R.string.app_name),
                Modifier.padding(start = 10.dp),
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
            )
        }
        Spacer(Modifier.height(44.dp))
        if (selected == null) {
            Heading("Add an account")
            Text(
                "Choose your email provider.",
                Modifier.padding(top = 6.dp, bottom = 28.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Provider.entries.forEach { option ->
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !model.busy) { provider = option }
                        .padding(vertical = 17.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Badge(option)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(option.label, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(
                            option.hint,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
            }
            HorizontalDivider()
            Row(Modifier.padding(vertical = 28.dp), verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Default.Lock,
                    null,
                    Modifier.padding(top = 2.dp).size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.account_privacy, stringResource(R.string.app_name)),
                    Modifier.padding(start = 10.dp),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else key(selected) { Credentials(model, selected) }
    }
}

@Composable
private fun Credentials(model: MailModel, provider: Provider) {
    var address by remember { mutableStateOf("") }
    var login by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    val microsoft = provider == Provider.Outlook
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            model.signedIn(it.data)
        }
    Heading(provider.label)
    val instructions =
        when (provider) {
            Provider.Ku ->
                "Use your sending address and KU login separately. This account uses IMAP and Exchange Web Services."
            Provider.Fastmail -> "Create an app password with mail access in Fastmail settings."
            Provider.Gmail ->
                "Use a Google app password for this device. Remove the spaces before signing in."
            Provider.Posteo -> "Use your Posteo email address and mailbox password."
            Provider.Outlook ->
                "Use a public Microsoft app registration for personal accounts with the redirect URI ${Outlook.redirect}."
        }
    Text(
        instructions,
        Modifier.padding(vertical = 16.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    @Composable
    fun field(label: String, value: String, hide: Boolean = false, change: (String) -> Unit) {
        OutlinedTextField(
            value,
            change,
            singleLine = true,
            label = { Text(label) },
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            enabled = !model.busy,
            shape = RoundedCornerShape(12.dp),
            visualTransformation =
                if (hide) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = if (hide) KeyboardType.Password else KeyboardType.Email
                ),
        )
    }
    field("Email address", address) { address = it }
    if (provider == Provider.Ku) field("KU login ending in @ku.dk", login) { login = it }
    if (provider == Provider.Fastmail) field("Login if different (optional)", login) { login = it }
    field(
        when (provider) {
            Provider.Outlook -> "Application (client) ID"
            Provider.Fastmail,
            Provider.Gmail -> "App password"
            else -> "Password"
        },
        secret,
        !microsoft,
    ) {
        secret = it
    }
    val valid =
        android.util.Patterns.EMAIL_ADDRESS.matcher(address.trim()).matches() &&
            secret.isNotBlank() &&
            (provider != Provider.Ku || login.trim().endsWith("@ku.dk", true))
    Button(
        enabled = valid && !model.busy,
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp).height(54.dp),
        shape = RoundedCornerShape(14.dp),
        onClick = {
            if (microsoft) {
                try {
                    launcher.launch(model.microsoft(address.trim(), secret.trim()))
                } catch (_: Exception) {
                    model.showNotice("Cannot open the Microsoft sign-in page.")
                }
            } else {
                model.connect(
                    Account(
                        provider,
                        address.trim(),
                        login.trim().ifBlank { address.trim() },
                        secret,
                    )
                )
            }
        },
    ) {
        Text(
            if (model.busy) "Connecting…"
            else if (microsoft) "Sign in with Microsoft" else "Connect",
            fontSize = 16.sp,
        )
    }
}
