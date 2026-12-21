package app.prismdroid

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import java.io.IOException
import android.os.IBinder
import kotlinx.coroutines.*

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val jobs = mutableMapOf<Long, Job>()
    private var ticker: Job? = null
    private var lastStart = 0

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
    }

    private fun note() = Notification.Builder(this, "dl")
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("${jobs.size} download(s) active")
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true).build()

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        startForeground(1, note())
        val id = i?.getLongExtra("id", 0) ?: 0
        if (id != 0L) Scheduler.cancel(this, id)
        when (i?.action) {
            "start" -> start(id)
            "pause" -> pause(id)
            "pump" -> {}
            "delete" -> {
                val old = jobs.remove(id)
                old?.cancel()
                Store.items.value = Store.items.value.filter { it.id != id }
                scope.launch { old?.join(); Store.partFile(this@DownloadService, id).delete(); Video.dir(this@DownloadService, id).deleteRecursively() }
            }
        }
        pump()
        Store.save()
        stopIfIdle()
        return START_NOT_STICKY
    }

    private fun start(id: Long) {
        if (jobs[id]?.isActive == true) return
        Store.edit(id) { it.copy(status = "Queued", error = null) }
    }

    private fun pump() {
        while (jobs.values.count { it.isActive } < Store.parallel) {
            val id = Store.items.value.lastOrNull { it.status == "Queued" }?.id ?: break
            launchJob(id)
        }
    }

    private fun blocked() = Store.wifiOnly && getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    private fun launchJob(id: Long) {
        val old = jobs[id]
        Store.edit(id) { it.copy(status = "Running") }
        jobs[id] = scope.launch {
            old?.join()
            var tries = 0
            while (true) {
                if (blocked()) {
                    Store.edit(id) { it.copy(status = "Waiting for Wi-Fi") }
                    while (blocked()) delay(3000)
                }
                Store.edit(id) { it.copy(status = "Running", error = null) }
                val before = Store.get(id)?.done ?: 0
                try {
                    coroutineScope {
                        val watch = launch { while (true) { delay(2000); if (blocked()) throw IOException("No Wi-Fi") } }
                        when (Store.get(id)?.format) {
                            "" -> Engine.run(this@DownloadService, id)
                            "torrent" -> Torrent.run(this@DownloadService, id)
                            else -> Video.run(this@DownloadService, id)
                        }
                        watch.cancel()
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (Store.get(id)?.uri == null) {
                        if (blocked()) continue
                        if ((Store.get(id)?.done ?: 0) > before) tries = 0
                        if (++tries <= 3) {
                            Store.edit(id) { it.copy(status = "Retrying") }
                            delay(tries * 3000L)
                            continue
                        }
                        Store.edit(id) { it.copy(status = "Failed", error = e.message) }
                        break
                    }
                }
                Store.edit(id) { it.copy(status = "Done") }
                break
            }
            jobs.remove(id); pump(); Store.save(); stopIfIdle()
        }
        if (ticker?.isActive != true) ticker = scope.launch {
            while (true) { delay(1000); Store.save() }
        }
    }

    private fun pause(id: Long) {
        // cancelled job stays in the map so a quick resume can wait for it
        jobs[id]?.cancel()
        Store.edit(id) { it.copy(status = "Paused") }
    }

    private fun stopIfIdle() {
        if (jobs.values.any { it.isActive }) {
            getSystemService(NotificationManager::class.java).notify(1, note())
        } else {
            ticker?.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastStart)
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Store.items.value.filter { it.status != "Done" && it.status != "Failed" && !it.status.startsWith("Scheduled") }.forEach { pause(it.id) }
        Store.save()
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        fun send(c: Context, action: String, id: Long) {
            c.startForegroundService(Intent(c, DownloadService::class.java).setAction(action).putExtra("id", id))
        }
    }
}
