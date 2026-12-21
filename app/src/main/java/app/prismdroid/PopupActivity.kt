package app.prismdroid

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Small popup over the other app (Chrome share, Firefox external downloader)
class PopupActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Store.init(this)
        val text = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val url = Regex("(https?://|magnet:)\\S+").find(text)?.value ?: return finish()
        val torrent = url.startsWith("magnet:") || url.substringBefore('?').endsWith(".torrent", true)
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                var info by remember { mutableStateOf<FileInfo?>(null) }
                var video by remember { mutableStateOf(false) }
                LaunchedEffect(url) {
                    if (!torrent) info = withContext(Dispatchers.IO) { runCatching { Engine.info(url) }.getOrElse { FileInfo("", -1, "", it.message ?: "Error") } }
                }
                if (video || info?.let { it.type.startsWith("text/html") || it.error.isNotEmpty() } == true)
                    FormatDialog(url, null, { add(url, it) }, onBrowse = { browse(url) }) { finish() }
                else AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("PrismDroid") },
                    text = {
                        Column {
                            val i = info
                            if (torrent) Text("Torrent", fontWeight = FontWeight.Bold)
                            else if (i == null) LinearProgressIndicator()
                            else {
                                if (i.name.isNotEmpty()) Text(i.name, fontWeight = FontWeight.Bold)
                                if (i.size > 0) Text("%.1f MB".format(i.size / 1048576.0))
                                if (i.error.isNotEmpty()) Text(i.error)
                            }
                            Text(url, maxLines = 2, fontSize = 11.sp)
                        }
                    },
                    confirmButton = { TextButton({ add(url, if (torrent) "torrent" else ""); finish() }) { Text("Download") } },
                    dismissButton = {
                        Row {
                            if (!torrent) TextButton({ video = true }) { Text("Video/MP3") }
                            TextButton({ finish() }) { Text("Cancel") }
                        }
                    }
                )
            }
        }
    }

    private fun browse(url: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra("browse", url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun add(url: String, format: String) {
        val id = System.currentTimeMillis()
        Store.items.value = listOf(Item(id, url, format = format)) + Store.items.value
        Store.save()
        DownloadService.send(this, "start", id)
        Toast.makeText(this, "Added to downloads", Toast.LENGTH_SHORT).show()
    }
}
