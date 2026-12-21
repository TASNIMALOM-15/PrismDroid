package app.prismdroid

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Calendar

object Scheduler {
    private fun intent(c: Context, id: Long) = PendingIntent.getForegroundService(
        c, 0,
        Intent(c, DownloadService::class.java).setAction("start").setData(Uri.parse("prism://$id")).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun cancel(c: Context, id: Long) = c.getSystemService(AlarmManager::class.java).cancel(intent(c, id))

    fun pick(c: Context, id: Long) {
        val now = Calendar.getInstance()
        TimePickerDialog(c, { _, h, m ->
            val at = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0) }
            if (at.timeInMillis <= System.currentTimeMillis()) at.add(Calendar.DATE, 1)
            val alarms = c.getSystemService(AlarmManager::class.java)
            if (Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) {
                Toast.makeText(c, "Allow alarms in app settings", Toast.LENGTH_LONG).show()
            } else {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.timeInMillis, intent(c, id))
                Store.edit(id) { it.copy(status = "Scheduled %02d:%02d".format(h, m), error = null) }
                Store.save()
            }
        }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true).show()
    }
}

@Composable
fun ChecksumDialog(uri: String, onDismiss: () -> Unit) {
    val c = LocalContext.current
    var hash by remember { mutableStateOf("Calculating…") }
    var expected by remember { mutableStateOf("") }
    LaunchedEffect(uri) {
        hash = withContext(Dispatchers.IO) {
            runCatching {
                val md = MessageDigest.getInstance("SHA-256")
                c.contentResolver.openInputStream(Uri.parse(uri))!!.use { input ->
                    val buf = ByteArray(65536)
                    while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }.getOrDefault("Cannot read file")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("SHA-256") },
        text = {
            Column {
                Text(hash)
                OutlinedTextField(expected, { expected = it }, label = { Text("Expected hash") })
                if (expected.isNotBlank() && hash.length == 64)
                    Text(if (expected.trim().equals(hash, true)) "Match" else "Mismatch")
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } }
    )
}
