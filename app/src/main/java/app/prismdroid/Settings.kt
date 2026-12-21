package app.prismdroid

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choice(title: String, options: List<Pair<Int, String>>, value: Int, pick: (Int) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) -> FilterChip(v == value, { pick(v) }, { Text(label) }) }
    }
}

@Composable
fun SettingsScreen(theme: Int, onTheme: (Int) -> Unit, onBack: () -> Unit) {
    val c = LocalContext.current
    var connections by remember { mutableIntStateOf(Store.connections) }
    var parallel by remember { mutableIntStateOf(Store.parallel) }
    var limit by remember { mutableIntStateOf(Store.limit) }
    var wifi by remember { mutableStateOf(Store.wifiOnly) }
    var folder by remember { mutableStateOf(Store.folder) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            folder = uri.toString(); Store.folder = folder
        }
    }
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IconButton(onBack) { Icon(Icons.Outlined.ArrowBack, "ArrowBack") }
        Choice("Connections (new downloads)", listOf(4, 8, 16, 32).map { it to "$it" }, connections) { connections = it; Store.connections = it }
        Choice("Parallel downloads", (1..5).map { it to "$it" }, parallel) { parallel = it; Store.parallel = it; DownloadService.send(c, "pump", 0) }
        Choice("Speed limit", listOf(0 to "Off", 512 to "512 KB/s", 1024 to "1 MB/s", 5120 to "5 MB/s"), limit) { limit = it; Store.limit = it }
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Wi-Fi only")
            Switch(wifi, { wifi = it; Store.wifiOnly = it })
        }
        Choice("Theme", listOf(0 to "System", 1 to "Dark", 2 to "Light"), theme, onTheme)
        Text("Save folder: " + if (folder.isEmpty()) "Downloads" else Uri.decode(folder).substringAfterLast(':'))
        Row {
            TextButton({ picker.launch(null) }) { Text("Change") }
            TextButton({ folder = ""; Store.folder = "" }) { Text("Reset") }
        }
    }
}
