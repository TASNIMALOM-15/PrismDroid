package app.prismdroid

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import android.content.Intent
import androidx.compose.ui.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var link by mutableStateOf("")

    private var themeMode by mutableIntStateOf(0)
    private var video by mutableStateOf<String?>(null)
    private val browser by lazy { Browser(this) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        themeMode = Store.theme
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        if (b == null) take(intent)
        setContent {
            val dark = themeMode == 1 || (themeMode == 0 && isSystemInDarkTheme())
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val colors = if (dark) darkColorScheme(primary = Color(0xFF8B82FF), onPrimary = Color.White, secondaryContainer = Color(0xFF2E2B55), background = Color(0xFF12131A), surface = Color(0xFF12131A))
                else lightColorScheme(primary = Color(0xFF5B4FE0), secondaryContainer = Color(0xFFE4E1FB), background = Color(0xFFFCFCFE), surface = Color(0xFFFCFCFE), surfaceContainerLow = Color(0xFFF0F1FB))
            MaterialTheme(colors) {
                Surface(Modifier.fillMaxSize()) {
                    val all by Store.items.collectAsState()
                    val active = all.count { it.status == "Running" }
                    Scaffold(bottomBar = {
                        if (page != 1 || !browser.hidden) Surface(color = MaterialTheme.colorScheme.surfaceContainer) { Row(Modifier.navigationBarsPadding().fillMaxWidth().height(44.dp)) {
                            listOf("Downloads" to Icons.Outlined.Download, "Browser" to Icons.Outlined.Language, "Settings" to Icons.Outlined.Settings)
                                .forEachIndexed { i, (name, icon) ->
                                    Box(Modifier.weight(1f).fillMaxHeight().clickable { page = i }, Alignment.Center) {
                                        BadgedBox({ if (i == 0 && active > 0) Badge { Text("$active") } }) {
                                            Icon(icon, name, tint = if (page == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                        } }
                    }) { pad ->
                        Box(Modifier.padding(pad).consumeWindowInsets(pad)) {
                            BackHandler(page != 0) { page = 0 }
                            when (page) {
                                1 -> BrowserScreen(browser, ::download) { page = 0 }
                                2 -> SettingsScreen(themeMode, { themeMode = it; Store.theme = it }) { page = 0 }
                                else -> HomeScreen({ adding = true }, { page = 1 }, { page = 2 }, ::view) { checking = it }
                            }
                        }
                    }
                    if (adding) AlertDialog(
                        onDismissRequest = { adding = false },
                        title = { Text("Add download") },
                        text = { OutlinedTextField(link, { link = it }, label = { Text("Link or magnet") }, maxLines = 3) },
                        confirmButton = { TextButton({ add(); adding = false }) { Text("Download") } },
                        dismissButton = { TextButton({ if (link.trim().startsWith("http")) { video = link.trim(); adding = false } }) { Text("Video/MP3") } }
                    )
                    checking?.let { u -> ChecksumDialog(u) { checking = null } }
                    video?.let { u -> FormatDialog(u, null, { download(u, it); link = "" }) { video = null } }
                }
            }
        }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }

    private fun take(i: Intent) {
        i.getStringExtra("browse")?.takeIf { it.startsWith("http") }?.let { browser.open(it); page = 1 }
        if (i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_VIEW) { adding = true; page = 0 }
        i.dataString?.takeIf { it.startsWith("magnet:") }?.let { link = it }
        i.getStringExtra(Intent.EXTRA_TEXT)?.let { t -> link = Regex("(https?://|magnet:)\\S+").find(t)?.value ?: "" }
    }

    private fun add() {
        val url = link.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("magnet:")) return
        download(url)
        link = ""
    }

    private fun download(url: String, format: String = "", ref: String = "") {
        val torrent = url.startsWith("magnet:") || url.substringBefore('?').endsWith(".torrent", true)
        val kind = if (format.isEmpty() && torrent) "torrent" else format
        val id = System.currentTimeMillis()
        Store.items.value = listOf(Item(id, url, format = kind, ref = ref)) + Store.items.value
        DownloadService.send(this, "start", id)
        android.widget.Toast.makeText(this, "Added to downloads", android.widget.Toast.LENGTH_SHORT).show()
    }

    private var checking by mutableStateOf<String?>(null)
    private var page by mutableIntStateOf(0)
    private var adding by mutableStateOf(false)

    private fun view(u: String, share: Boolean) {
        val uri = Uri.parse(u)
        val type = contentResolver.getType(uri) ?: "*/*"
        val i = if (share) Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            else Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(if (share) Intent.createChooser(i, null) else i) }
            .onFailure { Toast.makeText(this, "Cannot open file", Toast.LENGTH_SHORT).show() }
    }
}
