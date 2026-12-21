@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.prismdroid

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.res.painterResource
import android.text.format.DateUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val Rays = listOf(0xFF7C66F0, 0xFF4F7BE8, 0xFF2196F3, 0xFF14B1CE, 0xFF10B48B, 0xFF4CAF38, 0xFFE0A21B, 0xFFEF5B6C).map { Color(it) }
private val Green = Color(0xFF5BA88C)
private val Amber = Color(0xFFB7791F)
private val Types = listOf(
    "Video" to "mp4 mkv webm avi mov", "Music" to "mp3 m4a flac wav ogg", "Documents" to "pdf doc docx txt epub xlsx",
    "Programs" to "apk exe msi", "Compressed" to "zip rar 7z gz tar zst iso", "Images" to "jpg jpeg png gif webp"
)
private fun category(n: String): String {
    val e = n.substringAfterLast('.', "").lowercase()
    return Types.firstOrNull { e in it.second.split(" ") }?.first ?: "Other"
}
private fun matches(d: Item, f: String) = when (f) {
    "All" -> true
    "Unfinished" -> d.status != "Done"
    "Active" -> d.status == "Running" || d.status == "Retrying"
    "Waiting" -> d.status == "Queued" || d.status == "Paused" || d.status.startsWith("Waiting") || d.status.startsWith("Scheduled")
    "Completed" -> d.status == "Done"
    "Failed" -> d.status == "Failed"
    else -> category(d.name) == f
}
private fun color(s: String, primary: Color) = when (s) {
    "Done" -> Green
    "Paused" -> Amber
    "Failed" -> Color(0xFFD64550)
    else -> primary
}

@Composable
private fun Bar(fraction: Float, color: Color, height: Int = 4) {
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    Canvas(Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(50))) {
        drawRect(track)
        drawRect(color, size = Size(size.width * fraction.coerceIn(0f, 1f), size.height))
    }
}

@Composable
private fun Graph(values: List<Long>) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(56.dp)) {
        val top = (values.maxOrNull() ?: 0L).coerceAtLeast(1L).toFloat()
        val line = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / 39
            val y = size.height * (0.95f - 0.9f * v / top)
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        drawPath(line, color, style = Stroke(2.dp.toPx()))
    }
}

@Composable
fun HomeScreen(onAdd: () -> Unit, onBrowser: () -> Unit, onSettings: () -> Unit, onView: (String, Boolean) -> Unit, onHash: (String) -> Unit) {
    val c = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val all by Store.items.collectAsState()
    var filter by remember { mutableStateOf("All") }
    var selected by remember { mutableStateOf<Long?>(null) }
    var totals by remember { mutableStateOf(listOf<Long>()) }
    var speeds by remember { mutableStateOf(mapOf<Long, List<Long>>()) } // per connection
    LaunchedEffect(Unit) {
        var last = emptyMap<Long, List<Long>>()
        var time = System.nanoTime()
        while (true) {
            delay(1000)
            val now = Store.items.value.filter { it.format.isEmpty() }.associate { d -> d.id to d.parts.map { it.done } }
            val t = System.nanoTime()
            val sec = (t - time) / 1e9
            speeds = now.mapValues { (id, l) -> l.mapIndexed { i, n -> ((n - (last[id]?.getOrNull(i) ?: n)).coerceAtLeast(0L) / sec).toLong() } }
            totals = (totals + speeds.values.sumOf { it.sum() }).takeLast(40)
            last = now; time = t
        }
    }
    fun bytes(n: Long) = android.text.format.Formatter.formatShortFileSize(c, n)
    fun speed(id: Long) = speeds[id]?.sum() ?: 0L

    ModalNavigationDrawer(drawerState = drawer, drawerContent = {
        ModalDrawerSheet(Modifier.width(270.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.icon), null, Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
                    Text("  Prism", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                @Composable fun entry(f: String, label: String) = NavigationDrawerItem(
                    { Text(label) }, filter == f, { filter = f; scope.launch { drawer.close() } },
                    Modifier.height(44.dp), badge = { Text("${all.count { matches(it, f) }}") }
                )
                entry("All", "All downloads"); entry("Unfinished", "Unfinished"); entry("Completed", "Finished")
                Text("CATEGORIES", Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall)
                (Types.map { it.first } + "Other").forEach { entry(it, it) }
                HorizontalDivider()
                Card {
                    Column(Modifier.padding(12.dp)) {
                        Text("TOTAL SPEED", style = MaterialTheme.typography.labelSmall)
                        Text("${bytes(totals.lastOrNull() ?: 0L)}/s", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Graph(totals)
                        Text("Limit ${if (Store.limit == 0) "Off" else "${Store.limit} KB/s"} · Peak ${bytes(totals.maxOrNull() ?: 0L)}/s", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ scope.launch { drawer.open() } }) { Icon(Icons.Outlined.Menu, "Menu") }
                Button(onAdd, shape = RoundedCornerShape(10.dp)) { Icon(Icons.Outlined.Add, "Add"); Text(" Add URL") }
                Spacer(Modifier.weight(1f))
                IconButton({ all.filter { it.status == "Paused" || it.status == "Failed" }.forEach { DownloadService.send(c, "start", it.id) } }) { Icon(Icons.Outlined.PlayArrow, "PlayArrow") }
                IconButton({ all.filter { matches(it, "Unfinished") && it.status != "Paused" && it.status != "Failed" }.forEach { DownloadService.send(c, "pause", it.id) } }) { Icon(Icons.Outlined.Pause, "Pause") }
            }
            val list = all.filter { matches(it, filter) }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(if (filter == "All") "All downloads" else filter, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("${list.size} items · ${all.count { matches(it, "Active") }} downloading · ${bytes(list.sumOf { it.size.coerceAtLeast(0L).takeIf { _ -> it.format.isEmpty() } ?: 0L })} total", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("All", "Active", "Waiting", "Completed", "Failed").forEach { f ->
                        FilterChip(filter == f, { filter = f }, { Text("$f ${all.count { matches(it, f) }}") })
                    }
                }
            }
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f)) {
                items(list, key = { it.id }) { d ->
                    var menu by remember { mutableStateOf(false) }
                    val fraction = if (d.status == "Done") 1f else if (d.size > 0) d.done.toFloat() / d.size else 0f
                    val tint = color(d.status, scheme.primary)
                    val kind = category(d.name)
                    Row(Modifier.clickable { selected = d.id }.padding(start = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(scheme.onSurface.copy(alpha = 0.07f)), Alignment.Center) {
                            Icon(mapOf("Video" to Icons.Outlined.Movie, "Music" to Icons.Outlined.MusicNote, "Documents" to Icons.Outlined.Description, "Programs" to Icons.Outlined.Apps, "Compressed" to Icons.Outlined.FolderZip, "Images" to Icons.Outlined.Image)[kind] ?: Icons.Outlined.InsertDriveFile, kind, tint = scheme.primary)
                        }
                        Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(d.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                            val host = if (d.url.startsWith("magnet:")) "BitTorrent" else android.net.Uri.parse(d.url).host.orEmpty()
                            Text("$host · $kind", maxLines = 1, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            Row {
                                Text("${(fraction * 100).toInt()}%", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                                Text(if (d.format.isNotEmpty() || d.size <= 0) "" else "${bytes(d.done)} / ${bytes(d.size)}", style = MaterialTheme.typography.labelSmall)
                            }
                            Bar(fraction, tint)
                            val s = speed(d.id)
                            var status = when (d.status) { "Running" -> "Downloading"; "Done" -> "Completed"; else -> d.status }
                            if (d.status == "Running" && s > 0) {
                                status += " · ${bytes(s)}/s"
                                if (d.size > 0) status += " · " + DateUtils.formatElapsedTime((d.size - d.done) / s) + " left"
                            }
                            Text(d.error ?: status, style = MaterialTheme.typography.labelSmall, color = tint)
                            Text(DateUtils.getRelativeTimeSpanString(d.id).toString(), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        }
                        Box {
                            IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "MoreVert") }
                            DropdownMenu(menu, { menu = false }) {
                                @Composable fun act(label: String, run: () -> Unit) = DropdownMenuItem({ Text(label) }, { menu = false; run() })
                                val u = d.uri
                                if (d.status == "Done") {
                                    if (u != null) { act("Open") { onView(u, false) }; act("Share") { onView(u, true) }; act("Checksum") { onHash(u) } }
                                } else if (d.status == "Paused" || d.status == "Failed") {
                                    act("Resume") { DownloadService.send(c, "start", d.id) }; act("Schedule") { Scheduler.pick(c, d.id) }
                                } else act("Pause") { DownloadService.send(c, "pause", d.id) }
                                act("Remove") { DownloadService.send(c, "delete", d.id) }
                            }
                        }
                    }
                    HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.07f))
                }
            }
            Text("${bytes(totals.lastOrNull() ?: 0L)}/s · ${all.count { matches(it, "Active") }} active · ${all.count { it.status == "Queued" }} queued",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
        }
    }

    all.find { it.id == selected }?.let { d ->
        var tab by remember { mutableIntStateOf(0) }
        ModalBottomSheet({ selected = null }) {
            Column(Modifier.padding(16.dp)) {
                Text(d.name, maxLines = 2, fontWeight = FontWeight.SemiBold)
                TabRow(tab) { listOf("Connections", "Speed", "Info").forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) } }
                Column(Modifier.height(320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.height(4.dp))
                    if (tab == 0) {
                        Text("File map · ${d.parts.size} segments", style = MaterialTheme.typography.labelSmall)
                        Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                            if (d.size > 0) d.parts.forEachIndexed { i, p ->
                                drawRect(Rays[i % 8], Offset(size.width * p.start / d.size, 0f), Size(size.width * p.done / d.size, size.height))
                            }
                        }
                        d.parts.forEachIndexed { i, p ->
                            val length = if (p.end >= 0) p.end - p.start + 1 else d.size
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("%02d".format(i + 1), style = MaterialTheme.typography.labelSmall)
                                Box(Modifier.weight(1f)) { Bar(if (length > 0) p.done.toFloat() / length else 0f, Rays[i % 8], 6) }
                                Text("${bytes(speeds[d.id]?.getOrNull(i) ?: 0L)}/s", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    } else if (tab == 1) {
                        Text("${bytes(speed(d.id))}/s", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Graph(totals)
                        Text("Graph shows total speed", style = MaterialTheme.typography.labelSmall)
                    } else Text("${d.url}\n\nStatus: ${d.status}\nSize: ${if (d.size > 0 && d.format.isEmpty()) bytes(d.size) else "—"}\nCategory: ${category(d.name)}")
                }
            }
        }
    }
}
