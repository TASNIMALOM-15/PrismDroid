package app.prismdroid

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.*
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

class Tab(val id: Int, val web: WebView) {
    var address by mutableStateOf("")
    var page by mutableStateOf("")
    var title by mutableStateOf("New tab")
    var progress by mutableIntStateOf(100)
    var group by mutableStateOf<Int?>(null)
    var formats by mutableStateOf<List<String>?>(null) // null = still checking
    var scan by mutableIntStateOf(0)
    var restored: String? = null
    val media = mutableStateListOf<Media>()
    val seen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
}

class Visit(val url: String, val title: String, val time: Long)

class Browser(private val c: Context) {
    val tabs = mutableStateListOf<Tab>()
    var current by mutableStateOf<Tab?>(null)
    var found by mutableStateOf<String?>(null)
    var held by mutableStateOf<String?>(null) // long-pressed link
    var hidden by mutableStateOf(false)
    var adBlock by mutableStateOf(true)
    private var ids = 0
    private var full: View? = null
    private var fullDone: WebChromeClient.CustomViewCallback? = null

    fun exitFull(): Boolean {
        val v = full ?: return false
        val a = c as Activity
        full = null
        (v.parent as? ViewGroup)?.removeView(v)
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(a.window, a.window.decorView).show(WindowInsetsCompat.Type.systemBars())
        fullDone?.onCustomViewHidden()
        fullDone = null
        return true
    }

    private val prefs = c.getSharedPreferences("browser", Context.MODE_PRIVATE)
    val history = mutableStateListOf<Visit>()
    private var restoring = true

    init {
        runCatching {
            val h = JSONArray(prefs.getString("history", "[]"))
            for (i in 0 until h.length()) h.getJSONObject(i).let { history.add(Visit(it.getString("url"), it.getString("title"), it.getLong("time"))) }
        }
        runCatching {
            val a = JSONArray(prefs.getString("tabs", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                ids = o.getInt("id") - 1
                open(o.getString("url"), o.optInt("group").takeIf { it > 0 })
                current?.title = o.getString("title")
                current?.restored = o.getString("url")
            }
            ids = tabs.maxOfOrNull { maxOf(it.id, it.group ?: 0) } ?: 0
            current = tabs.getOrNull(prefs.getInt("current", 0)) ?: current
        }
        restoring = false
        AdBlock.load(c.applicationContext)
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(r: WebResourceRequest) =
                if (adBlock && AdBlock.blocked(r.url)) AdBlock.empty() else null
        })
        if (tabs.isEmpty()) open()
    }

    private fun saveTabs() {
        if (restoring) return
        val a = JSONArray()
        tabs.forEach { a.put(JSONObject().put("id", it.id).put("url", it.page).put("title", it.title).put("group", it.group ?: 0)) }
        prefs.edit().putString("tabs", a.toString()).putInt("current", tabs.indexOf(current)).apply()
    }

    private fun saveHistory() {
        val a = JSONArray()
        history.forEach { a.put(JSONObject().put("url", it.url).put("title", it.title).put("time", it.time)) }
        prefs.edit().putString("history", a.toString()).apply()
    }

    private fun visit(url: String, title: String) {
        history.removeAll { it.url == url }
        history.add(0, Visit(url, title, System.currentTimeMillis()))
        while (history.size > 2000) history.removeAt(history.lastIndex)
        saveHistory()
    }

    fun clearHistory() { history.clear(); saveHistory() }

    fun open(url: String? = null, group: Int? = null) {
        val t = create()
        t.group = group
        val at = current?.let { tabs.indexOf(it) + 1 } ?: tabs.size
        tabs.add(at, t)
        current = t
        hidden = false
        if (url == null || !url.startsWith("http")) home(t) else { t.page = url; t.address = url; t.web.loadUrl(url) }
        saveTabs()
    }

    fun openInGroup(url: String) {
        val from = current ?: return
        val g = from.group ?: from.id.also { from.group = it }
        open(url, g)
    }

    fun select(t: Tab) { current = t; hidden = false; saveTabs() }

    fun close(t: Tab) {
        val i = tabs.indexOf(t)
        tabs.remove(t)
        if (current == t) current = tabs.getOrNull((i - 1).coerceAtLeast(0))
        (t.web.parent as? ViewGroup)?.removeView(t.web)
        t.web.destroy()
        if (tabs.isEmpty()) open() else saveTabs()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): Tab {
        val web = WebView(c)
        val t = Tab(++ids, web)
        web.layoutParams = ViewGroup.LayoutParams(-1, -1)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.webViewClient = object : WebViewClient() {
            @Volatile var blocking = true
            override fun onPageStarted(v: WebView, url: String, icon: Bitmap?) {
                blocking = adBlock
                hidden = false
                t.address = if (url.startsWith("http")) url else ""
            }
            override fun doUpdateVisitedHistory(v: WebView, url: String, isReload: Boolean) {
                val u = if (url.startsWith("http")) url else ""
                t.address = u
                if (u != t.page) { t.page = u; t.formats = null; t.media.clear(); t.seen.clear() }
                // Title arrives later; the URL stands in until then
                if (u.isNotEmpty() && !isReload && u != t.restored) visit(u, u)
                t.restored = null
                saveTabs()
            }
            override fun onPageFinished(v: WebView, url: String) {
                if (adBlock) v.evaluateJavascript(AdBlock.script, null)
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                if (blocking && !r.isForMainFrame && AdBlock.blocked(r.url)) return AdBlock.empty()
                if (!r.isForMainFrame && r.method == "GET") Sniffer.check(t, r.url.toString(), r.requestHeaders)
                return null
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) Toast.makeText(c, "Page error: ${e.description}", Toast.LENGTH_LONG).show()
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                if (r.url.scheme == "magnet") { found = r.url.toString(); true }
                else (r.url.scheme != "http" && r.url.scheme != "https") || (adBlock && AdBlock.blocked(r.url))
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) {
                t.progress = p
                if (adBlock && p > 30) v.evaluateJavascript(AdBlock.script, null)
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (full != null) { callback.onCustomViewHidden(); return }
                val a = c as Activity
                full = view
                fullDone = callback
                view.setBackgroundColor(Color.BLACK)
                (a.window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(-1, -1))
                a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
                // Portrait videos (shorts) stay upright; others turn sideways
                web.evaluateJavascript("(function(){var v=document.fullscreenElement;if(v&&v.tagName!='VIDEO')v=v.querySelector('video');return !!v&&v.videoHeight>v.videoWidth})()") {
                    if (full != null && it != "true") a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }
            override fun onHideCustomView() { exitFull() }
            override fun onReceivedTitle(v: WebView, title: String) {
                t.title = title
                val i = history.indexOfFirst { it.url == v.url }
                if (i >= 0) { history[i] = Visit(history[i].url, title, history[i].time); saveHistory() }
                saveTabs()
            }
        }
        web.setDownloadListener { url, _, _, _, _ -> offer(url) }
        var downY = 0f
        web.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) downY = e.rawY
            else if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                val dy = e.rawY - downY
                val limit = 48 * c.resources.displayMetrics.density
                if (dy > limit) hidden = false else if (dy < -limit) hidden = true
            }
            false
        }
        web.setOnLongClickListener {
            val hit = web.hitTestResult
            when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    web.requestFocusNodeHref(Handler(Looper.getMainLooper()) { m ->
                        m.data.getString("url")?.let { held = it }
                        true
                    }.obtainMessage())
                    true
                }
                WebView.HitTestResult.IMAGE_TYPE -> { held = hit.extra; true }
                else -> false
            }
        }
        return t
    }

    fun home(t: Tab) {
        val links = listOf("Google" to "https://www.google.com", "YouTube" to "https://m.youtube.com", "Archive" to "https://archive.org")
            .joinToString("") { "<p><a href='${it.second}'>${it.first}</a></p>" }
        t.title = "New tab"
        t.web.loadDataWithBaseURL(null, "<meta name='viewport' content='width=device-width'><body style='font:20px sans-serif;text-align:center'><h2>Prism Browser</h2>$links</body>", "text/html", "utf-8", null)
    }

    fun offer(url: String) {
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("magnet:")) found = url
        else Toast.makeText(c, "This link type is not supported", Toast.LENGTH_SHORT).show()
    }

    fun go() {
        val tab = current ?: return
        val t = tab.address.trim()
        if (t.isEmpty()) return
        tab.web.loadUrl(
            if (t.startsWith("http://") || t.startsWith("https://")) t
            else if ('.' in t && ' ' !in t) "https://$t"
            else "https://www.google.com/search?q=" + Uri.encode(t)
        )
        tab.web.requestFocus()
    }
}

@Composable
fun BrowserScreen(b: Browser, onDownload: (String, String, String) -> Unit, onClose: () -> Unit) {
    val tab = b.current ?: return
    val c = b.tabs.firstOrNull()?.web?.context ?: return
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    var list by remember { mutableStateOf(false) }
    var past by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf(false) }

    LaunchedEffect(tab.id, tab.page, tab.scan) {
        if (tab.page.isEmpty()) tab.formats = emptyList()
        else if (tab.formats == null) {
            delay(1200) // skip pages that are only redirecting
            tab.formats = Video.detect(c, tab.page)
        }
    }
    DisposableEffect(Unit) { onDispose { b.exitFull() } }
    LaunchedEffect(tab.id) {
        while (true) {
            tab.web.evaluateJavascript(Sniffer.script) { json ->
                runCatching {
                    val a = JSONArray(json)
                    for (i in 0 until a.length()) a.getJSONArray(i).let { Sniffer.check(tab, it.getString(0), emptyMap(), it.getInt(1), true) }
                }
            }
            delay(2000)
        }
    }
    BackHandler {
        if (b.exitFull()) return@BackHandler
        if (tab.web.canGoBack()) tab.web.goBack() else if (b.tabs.size > 1) b.close(tab) else onClose()
    }

    Column(Modifier.safeDrawingPadding()) {
        if (!b.hidden) Row(Modifier.height(46.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(Modifier.weight(1f).height(36.dp), RoundedCornerShape(14.dp), border = BorderStroke(1.dp, scheme.outlineVariant)) {
                Box(Modifier.padding(horizontal = 12.dp), Alignment.CenterStart) {
                    if (tab.address.isEmpty()) Text("Search or URL", fontSize = 14.sp, color = scheme.onSurfaceVariant)
                    BasicTextField(
                        tab.address, { tab.address = it }, Modifier.fillMaxWidth(), singleLine = true,
                        textStyle = LocalTextStyle.current.copy(fontSize = 14.sp, color = scheme.onSurface),
                        cursorBrush = SolidColor(scheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { b.go() })
                    )
                }
            }
            TextButton({ list = true }) { Text("${b.tabs.size}", fontWeight = FontWeight.Bold) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "Menu") }
                DropdownMenu(menu, { menu = false }) {
                    @Composable fun act(label: String, run: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; run() })
                    act("Back") { tab.web.goBack() }
                    act("Forward") { tab.web.goForward() }
                    act("Reload") { tab.formats = null; tab.media.clear(); tab.seen.clear(); tab.scan++; tab.web.reload() }
                    act("Home") { b.home(tab) }
                    act("New tab") { b.open() }
                    act("History") { past = true }
                    act("Close tab") { b.close(tab) }
                    act(if (b.adBlock) "Ad block: On" else "Ad block: Off") { b.adBlock = !b.adBlock; tab.web.reload() }
                }
            }
            val formats = tab.formats
            val count = (formats?.size ?: 0) + tab.media.size
            IconButton({
                if (count > 0) pick = true
                else if (formats != null) {
                    Toast.makeText(c, "No video detected. ${Video.error}", Toast.LENGTH_LONG).show()
                    if (tab.page.isNotEmpty()) { tab.formats = null; tab.scan++ }
                }
            }) {
                if (formats == null && count == 0) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else BadgedBox({ if (count > 0) Badge { Text("$count") } }) {
                    Icon(Icons.Outlined.Download, "Download video", tint = if (count == 0) scheme.outline else scheme.primary)
                }
            }
        }
        if (tab.progress < 100) LinearProgressIndicator({ tab.progress / 100f }, Modifier.fillMaxWidth().height(2.dp))
        key(tab.id) {
            AndroidView({ (tab.web.parent as? ViewGroup)?.removeView(tab.web); tab.web }, Modifier.weight(1f).fillMaxWidth().clipToBounds())
        }
        tab.group?.let { g ->
            Row(Modifier.fillMaxWidth().height(42.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    b.tabs.filter { it.group == g }.forEach { t ->
                        FilterChip(t == tab, { b.select(t) }, { Text(t.title, Modifier.widthIn(max = 110.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            Modifier.padding(horizontal = 3.dp),
                            trailingIcon = { Icon(Icons.Outlined.Close, "Close", Modifier.size(16.dp).clickable { b.close(t) }) })
                    }
                }
                IconButton({ b.open(group = g) }) { Icon(Icons.Outlined.Add, "New tab in group") }
            }
        }
    }

    if (list) AlertDialog(
        onDismissRequest = { list = false },
        title = { Text("Tabs") },
        text = {
            Column {
                b.tabs.toList().forEach { t ->
                    Row(Modifier.clickable { b.select(t); list = false }, verticalAlignment = Alignment.CenterVertically) {
                        Text((if (t.group != null) "▣ " else "") + t.title, Modifier.weight(1f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, fontWeight = if (t == tab) FontWeight.Bold else FontWeight.Normal)
                        IconButton({ b.close(t) }) { Icon(Icons.Outlined.Close, "Close") }
                    }
                }
            }
        },
        confirmButton = { TextButton({ b.open(); list = false }) { Text("New tab") } }
    )
    if (past) AlertDialog(
        onDismissRequest = { past = false },
        title = { Text("History") },
        text = {
            if (b.history.isEmpty()) Text("Empty")
            else LazyColumn {
                items(b.history) { h ->
                    Column(Modifier.fillMaxWidth().clickable { past = false; tab.web.loadUrl(h.url) }.padding(vertical = 6.dp)) {
                        Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(h.url, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = scheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton({ past = false }) { Text("Close") } },
        dismissButton = { TextButton({ b.clearHistory() }) { Text("Clear") } }
    )
    b.held?.let { url ->
        AlertDialog(
            onDismissRequest = { b.held = null },
            text = {
                Column {
                    Text(url, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton({ b.held = null; b.open(url) }) { Text("Open in new tab") }
                    TextButton({ b.held = null; b.openInGroup(url) }) { Text("Open in new tab in group") }
                    TextButton({ b.held = null; b.offer(url) }) { Text("Download link") }
                }
            },
            confirmButton = { TextButton({ b.held = null }) { Text("Cancel") } }
        )
    }
    if (pick) FormatDialog(tab.page, tab.formats, { onDownload(tab.page, it, "") }, tab.media, { m, f -> onDownload(m.url, f, m.ref) }) { pick = false }
    b.found?.let { url ->
        AlertDialog(
            onDismissRequest = { b.found = null },
            title = { Text("Download?") },
            text = { Text(url, maxLines = 4) },
            confirmButton = { TextButton({ onDownload(url, "", tab.page); b.found = null }) { Text("Download") } },
            dismissButton = { TextButton({ b.found = null }) { Text("Cancel") } }
        )
    }
}
