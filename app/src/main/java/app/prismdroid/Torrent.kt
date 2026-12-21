package app.prismdroid

import android.content.Context
import kotlinx.coroutines.*
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.io.IOException
import java.net.URL

object Torrent {
    private val session by lazy { SessionManager().apply { start() } }

    suspend fun run(c: Context, id: Long): Unit = withContext(Dispatchers.IO) {
        val d = Store.get(id) ?: return@withContext
        val dir = Video.dir(c, id).apply { mkdirs() }
        val meta = File(dir, "meta.torrent")
        val data = File(dir, "data").apply { mkdirs() }
        if (!meta.exists()) {
            val bytes = if (d.url.startsWith("magnet:")) session.fetchMagnet(d.url, 60, c.cacheDir)
                else URL(d.url).readBytes()
            meta.writeBytes(bytes ?: throw IOException("No peers found for magnet"))
        }
        ensureActive()
        val info = TorrentInfo.bdecode(meta.readBytes())
        Store.edit(id) { it.copy(name = info.name()) }
        session.downloadRateLimit(Store.limit * 1024)
        session.download(info, data)
        var handle = session.find(info.infoHash())
        try {
            var waited = 0
            while (handle == null) {
                if (++waited > 20) throw IOException("Torrent could not start")
                delay(500)
                handle = session.find(info.infoHash())
            }
            while (true) {
                val s = handle!!.status()
                if (s.isFinished) break
                val percent = (s.progress() * 100).toLong().coerceIn(0, 99)
                Store.edit(id) { it.copy(size = 100, parts = listOf(Part(0, 99, percent))) }
                delay(1000)
            }
        } finally { handle?.let { session.remove(it) } }
        delay(2000) // let libtorrent close the files
        try {
            data.walk().filter { it.isFile && !it.name.startsWith(".") }.toList().forEach {
                Engine.publish(c, d.copy(name = it.name), it)
            }
        } catch (e: Exception) {
            Store.edit(id) { it.copy(uri = null) }
            throw e
        }
        Store.edit(id) { it.copy(size = 100, parts = listOf(Part(0, 99, 100))) }
        dir.deleteRecursively()
    }
}
