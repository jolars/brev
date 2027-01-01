package co.jolars.brev

import android.content.Context
import android.content.Intent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

private val mailTags =
    Safelist.relaxed()
        .addTags(
            "style",
            "center",
            "font",
            "section",
            "article",
            "header",
            "footer",
            "main",
            "figure",
            "figcaption",
            "s",
            "strike",
            "del",
            "ins",
            "mark",
            "small",
            "big",
            "hr",
            "wbr",
            "address",
            "time",
        )
        .addAttributes(
            ":all",
            "style",
            "class",
            "id",
            "dir",
            "lang",
            "align",
            "valign",
            "bgcolor",
            "width",
            "height",
            "color",
            "face",
            "size",
            "border",
            "cellpadding",
            "cellspacing",
            "background",
        )
        .removeProtocols("img", "src", "http", "https")
        .addProtocols("img", "src", "https", "data")
        .addProtocols(":all", "background", "https", "data")

// Apply the reader palette to the document itself. A WebView background alone
// cannot cover white table cells, legacy bgcolor attributes or inline text colors.
private val darkCardColor = darkPalette.colors.surfaceContainerLowest.toArgb() and 0xffffff
private val darkReaderStyle =
    """
<meta name="color-scheme" content="dark">
<style>
html:root,html body {color-scheme:dark;background-color:#${"%06x".format(darkCardColor)}!important;color:#e5e6eb!important}
body {font:15px/1.5 sans-serif}
html body * {background-color:transparent!important;color:inherit!important;border-color:#444751!important}
html body a[href],html body a[href] * {color:#aecbfa!important}
html body a[href] {text-decoration:underline;text-underline-offset:2px}
html body small,html body footer,html body blockquote,html body [class~="footer"],
html body [style*="color:#666" i],html body [style*="color: #666" i],
html body [style*="color:#777" i],html body [style*="color: #777" i] {color:#b6b9c3!important}
html body pre,html body code {background-color:#24262e!important;color:#e1e6f4!important}
html body pre {white-space:pre-wrap}
html body blockquote {margin-inline:0;padding-inline-start:12px;border-inline-start:3px solid #444751}
</style>
"""

internal class MailHtml private constructor(private val markup: String, val remoteImages: Boolean) {
    fun document(images: Boolean, dark: Boolean = false): String {
        val sources = if (images) "data: https:" else "data:"
        // Leave the initial scale to WebView's overview mode. A fixed scale clips
        // desktop-width tables, while device-width keeps responsive mail at 1:1.
        return """<!doctype html><html><head>
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src $sources; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
        <meta name="referrer" content="no-referrer">
        <meta name="viewport" content="width=device-width">
        <style>body{margin:0;overflow-wrap:anywhere}img{max-width:100%;height:auto}</style>
        ${if(dark)darkReaderStyle else ""}
        </head><body>$markup</body></html>"""
    }

    companion object {
        fun prepare(html: String, inline: Map<String, String> = emptyMap()): MailHtml? {
            val source = Jsoup.parse(html)
            source.select("script,iframe,object,embed,svg,template,noscript,video,audio").remove()
            // Keep the sender's styles, but discard document-level navigation and resource hints.
            val body = source.body()
            val wrapper = body.appendElement("div")
            body.attributes().forEach { wrapper.attr(it.key, it.value) }
            body.childNodes().toList().filter { it !== wrapper }.forEach { wrapper.appendChild(it) }
            source.head().select("style").reversed().forEach { body.prependChild(it) }
            source.select("img[src], [background]").forEach { el ->
                for (attr in listOf("src", "background")) {
                    if (el.attr(attr).startsWith("cid:", true)) {
                        val id =
                            java.net.URLDecoder.decode(
                                el.attr(attr).drop(4).replace("+", "%2B"),
                                "UTF-8",
                            )
                        inline[id]?.let { el.attr(attr, it) }
                    }
                    if (el.attr(attr).startsWith("//")) el.attr(attr, "https:" + el.attr(attr))
                }
            }
            val clean = Cleaner(mailTags).clean(source)
            clean.outputSettings().prettyPrint(false)
            val content = clean.body()
            if (content.text().isBlank() && content.selectFirst("img[src], [background]") == null)
                return null
            val markup = content.html()
            val remote =
                content.select("img[src], [background]").any {
                    it.attr("src").startsWith("https:", true) ||
                        it.attr("background").startsWith("https:", true)
                } || markup.contains("url(", true)
            return MailHtml(markup, remote)
        }
    }
}

// Publish the text and the selected representation together. A null display
// means plain text is final, never that HTML preparation is still pending.
internal data class ReaderBody(val message: MessageBody, val display: MailHtml?)

internal suspend fun MessageBody.prepareReader(): ReaderBody {
    val source = html ?: return ReaderBody(this, null)
    val display =
        withContext(Dispatchers.Default) {
            runCatching { MailHtml.prepare(source, inline) }.getOrNull()
        }
    return ReaderBody(this, display)
}

internal class MessageDisplay(val trusted: Boolean = false) {
    var originalColors by mutableStateOf(false)
    var plain by mutableStateOf(false)
    var images by mutableStateOf(trusted)
    var failed by mutableStateOf(false)
}

@Composable
internal fun MessageFormatMenu(
    content: ReaderBody?,
    state: MessageDisplay,
    sender: String?,
    enabled: Boolean,
    actions: (@Composable (() -> Unit) -> Unit)? = null,
    trust: (String, Boolean) -> Unit,
) {
    if (actions == null && (content?.display == null || state.failed)) return
    var expanded by remember(state) { mutableStateOf(false) }
    Box {
        Tool(Icons.Default.MoreVert, "Message options") { expanded = true }
        DropdownMenu(expanded, { expanded = false }) {
            actions?.invoke { expanded = false }
            if (content?.display == null || state.failed) return@DropdownMenu
            DropdownMenuItem(
                text = { Text(if (state.plain) "Show HTML" else "Plain text") },
                onClick = {
                    expanded = false
                    state.plain = !state.plain
                },
            )
            if (LocalBrevPalette.current.dark && !state.plain) {
                DropdownMenuItem(
                    text = {
                        Text(if (state.originalColors) "Use dark colors" else "Original colors")
                    },
                    onClick = {
                        expanded = false
                        state.originalColors = !state.originalColors
                    },
                )
            }
            if (sender != null && !state.plain && (content.display.remoteImages || state.trusted)) {
                DropdownMenuItem(
                    enabled = enabled,
                    text = {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(
                                if (state.trusted) "Block images from this sender"
                                else "Always show images from this sender"
                            )
                            Text(
                                sender,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        trust(sender, !state.trusted)
                    },
                )
            }
        }
    }
}

@Composable
internal fun MessageImageBanner(content: ReaderBody?, state: MessageDisplay) {
    if (content?.display?.remoteImages != true || state.images || state.plain || state.failed) {
        Spacer(Modifier.height(16.dp))
        return
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(R.drawable.image), null)
            Text(
                "Remote images blocked",
                Modifier.weight(1f).padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = { state.images = true },
                modifier = Modifier.widthIn(max = 144.dp),
            ) {
                Text("Show images")
            }
        }
    }
}

@Composable
internal fun MessageContent(
    content: ReaderBody,
    state: MessageDisplay,
    render: @Composable (MailHtml, Boolean, () -> Unit) -> Unit = { html, images, fail ->
        HtmlView(html, images, LocalBrevPalette.current.dark && !state.originalColors, fail)
    },
) {
    val display = content.display
    if (display == null || state.plain || state.failed) {
        Text(content.message.text, fontSize = 17.sp, lineHeight = 26.sp)
        return
    }
    key(state, state.images, display, state.originalColors, LocalBrevPalette.current.dark) {
        render(display, state.images) { state.failed = true }
    }
}

@Composable
private fun HtmlView(display: MailHtml, images: Boolean, dark: Boolean, fail: () -> Unit) {
    val viewContext = androidx.compose.ui.platform.LocalContext.current
    val web = remember { runCatching { ReaderWebView(viewContext) }.getOrNull() }
    if (web == null) {
        LaunchedEffect(Unit) { fail() }
    } else {
        var ready by remember { mutableStateOf(false) }
        AndroidView(
            // Keep the first Chromium frame inside the body as its height changes.
            modifier =
                Modifier.fillMaxWidth().wrapContentHeight().graphicsLayer {
                    clip = true
                    alpha = if (ready) 1f else 0f
                },
            factory = {
                web.setBackgroundColor(
                    if (dark) android.graphics.Color.TRANSPARENT else android.graphics.Color.WHITE
                )
                web.settings.apply {
                    javaScriptEnabled = false
                    allowContentAccess = false
                    allowFileAccess = false
                    domStorageEnabled = false
                    blockNetworkLoads = !images
                    blockNetworkImage = !images
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    setSupportZoom(false)
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
                web.setDownloadListener { _, _, _, _, _ -> }
                web.webViewClient =
                    object : WebViewClient() {
                        private var requested = false

                        // Page load callbacks can precede the first drawable frame.
                        private fun revealWhenDrawn(view: WebView) {
                            if (requested) return
                            requested = true
                            view.postVisualStateCallback(
                                0,
                                object : WebView.VisualStateCallback() {
                                    override fun onComplete(requestId: Long) {
                                        ready = true
                                    }
                                },
                            )
                        }

                        override fun onPageCommitVisible(view: WebView, url: String) {
                            revealWhenDrawn(view)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            // Some WebView implementations skip commit callbacks for data URLs.
                            revealWhenDrawn(view)
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean {
                            if (
                                request.isForMainFrame &&
                                    request.hasGesture() &&
                                    request.url.scheme in setOf("https", "http")
                            ) {
                                runCatching {
                                    view.context.startActivity(
                                        Intent(Intent.ACTION_VIEW, request.url)
                                            .addCategory(Intent.CATEGORY_BROWSABLE)
                                    )
                                }
                            }
                            return true
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            if (request.isForMainFrame) fail()
                        }

                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: RenderProcessGoneDetail,
                        ): Boolean {
                            fail()
                            return true
                        }
                    }
                val data =
                    Base64.getEncoder().encodeToString(display.document(images, dark).toByteArray())
                web.loadData(data, "text/html; charset=utf-8", "base64")
                web
            },
            onRelease = { it.destroy() },
        )
    }
}

private class ReaderWebView(context: Context) : WebView(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var tapCancelled = false

    init {
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        // The surrounding reader handles scrolling and zooming.
        super.requestDisallowInterceptTouchEvent(false)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tapCancelled = false
            }
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (
                    !tapCancelled &&
                        (event.pointerCount > 1 || dx * dx + dy * dy > touchSlop * touchSlop)
                ) {
                    tapCancelled = true
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.onTouchEvent(cancel)
                    cancel.recycle()
                }
                // Chromium gets taps, but never a drag it could scroll or fling.
                return true
            }
        }
        return tapCancelled || super.onTouchEvent(event)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        event.actionMasked != MotionEvent.ACTION_SCROLL && super.onGenericMotionEvent(event)

    override fun scrollTo(x: Int, y: Int) = super.scrollTo(0, 0)

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        // Chromium can update the native view offset without calling scrollTo.
        if (x != 0 || y != 0) super.scrollTo(0, 0) else super.onScrollChanged(x, y, oldX, oldY)
    }
}
