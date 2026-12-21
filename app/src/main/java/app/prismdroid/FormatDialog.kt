package app.prismdroid

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

fun label(key: String): String {
    if (key == "mp3") return "MP3"
    val h = key.substringBefore('.')
    val ext = key.substringAfter('.').uppercase()
    return if (h == "0") ext else "${h}p $ext"
}

@Composable
fun FormatDialog(
    url: String, known: List<String>?, onPick: (String) -> Unit,
    media: List<Media> = emptyList(), onMedia: (Media, String) -> Unit = { _, _ -> },
    onBrowse: (() -> Unit)? = null, onDismiss: () -> Unit
) {
    val c = LocalContext.current
    var found by remember(url) { mutableStateOf(known) }
    LaunchedEffect(url, known) {
        if (known != null) found = known
        else if (media.isEmpty()) found = Video.detect(c, url)
    }
    val hidden = media.flatMap { it.children }.toSet()
    val list = media.filter { it.url !in hidden }

    @Composable fun row(title: String, info: String, run: () -> Unit) = TextButton({ run(); onDismiss() }, Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Text(title, fontWeight = FontWeight.Bold)
            if (info.isNotEmpty()) Text(info, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                list.forEach { m ->
                    val name = m.url.substringBefore('?').substringAfterLast('/')
                    if (m.kind == "m3u8" || m.kind == "mpd") {
                        if (m.heights.isEmpty()) row("${m.kind.uppercase()} → MP4", name) { onMedia(m, "0.mp4") }
                        else m.heights.forEach { h -> row("${h}p MP4", name) { onMedia(m, "$h.mp4") } }
                    } else {
                        val res = if (m.height > 0) "${m.height}p " else ""
                        val mb = if (m.size > 0) "%.1f MB · ".format(m.size / 1048576.0) else ""
                        row(res + m.kind.uppercase(), mb + name) { onMedia(m, "") }
                    }
                }
                found?.forEach { f -> row(label(f), "") { onPick(f) } }
                if (found == null && list.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (found?.isEmpty() == true && list.isEmpty()) Text("No video detected\n" + Video.error)
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } },
        dismissButton = { if (onBrowse != null) TextButton({ onBrowse(); onDismiss() }) { Text("Play in browser") } }
    )
}
