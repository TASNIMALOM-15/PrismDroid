package app.prismdroid

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException

object Video {
    private var ready = false
    var error = ""

    @Synchronized private fun init(c: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(c)
        FFmpeg.getInstance().init(c)
        runCatching { YoutubeDL.getInstance().updateYoutubeDL(c, YoutubeDL.UpdateChannel.STABLE) }
        ready = true
    }

    fun dir(c: Context, id: Long) = File(c.filesDir, "v$id")

    // Returns only what yt-dlp really finds: "height.ext" keys, plus "mp3" if there is audio
    suspend fun detect(c: Context, url: String): List<String> = withContext(Dispatchers.IO) {
        error = ""
        runCatching {
            init(c.applicationContext)
            ensureActive()
            val info = YoutubeDL.getInstance().getInfo(YoutubeDLRequest(url).apply { addOption("--no-playlist") })
            val all = info.formats.orEmpty()
            val videos = all.filter { it.vcodec != "none" && it.height > 0 && it.ext != null && it.ext != "mhtml" }
                .map { it.height to it.ext!! }.distinct()
                .sortedWith(compareByDescending<Pair<Int, String>> { it.first }.thenBy { it.second })
                .map { "${it.first}.${it.second}" }
            // Direct files often carry no height or codec data
            val plain = if (videos.isEmpty()) listOfNotNull(info.ext?.takeIf { it in listOf("mp4", "webm", "mkv", "mov") }?.let { "0.$it" }) else emptyList()
            val audio = all.any { it.acodec != null && it.acodec != "none" } || info.ext in listOf("mp3", "m4a")
            videos + plain + if (audio) listOf("mp3") else emptyList()
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            error = e.message?.lines()?.lastOrNull { it.isNotBlank() }.orEmpty().take(200)
            emptyList()
        }
    }

    suspend fun run(c: Context, id: Long) = withContext(Dispatchers.IO) {
        val d = Store.get(id) ?: return@withContext
        init(c.applicationContext)
        ensureActive()
        val dir = dir(c, id).apply { mkdirs() }
        val r = YoutubeDLRequest(d.url).apply {
            addOption("--no-playlist")
            addOption("--no-mtime")
            if (d.ref.isNotEmpty()) {
                addOption("--referer", d.ref)
                if (Store.agent.isNotEmpty()) addOption("--user-agent", Store.agent)
                android.webkit.CookieManager.getInstance().getCookie(d.url)?.let { addOption("--add-header", "Cookie:$it") }
            }
            addOption("-o", "${dir.path}/%(title).80B.%(ext)s")
            addOption("-N", minOf(Store.connections, 16).toString())
            if (Store.limit > 0) addOption("--limit-rate", "${Store.limit}K")
            if (d.format == "mp3") {
                addOption("-x"); addOption("--audio-format", "mp3")
            } else {
                val h = d.format.substringBefore('.').toIntOrNull() ?: 0
                val ext = d.format.substringAfter('.', "mp4")
                if (h > 0) {
                    val audio = if (ext == "webm") "webm" else "m4a"
                    addOption("-f", "bv*[height=$h][ext=$ext]+ba[ext=$audio]/bv*[height=$h][ext=$ext]+ba/b[height=$h][ext=$ext]/bv*[height<=$h]+ba/b")
                }
                if (ext == "mp4" || ext == "webm") addOption("--merge-output-format", ext)
            }
        }
        val process = "p$id"
        val stopper = launch { try { awaitCancellation() } finally { YoutubeDL.getInstance().destroyProcessById(process) } }
        try {
            YoutubeDL.getInstance().execute(r, process, callback = { p, _, _ ->
                if (p >= 0) Store.edit(id) { it.copy(size = 100, parts = listOf(Part(0, 99, p.toLong()))) }
            })
        } catch (e: Exception) {
            ensureActive()
            throw IOException(e.message?.lines()?.lastOrNull { it.isNotBlank() } ?: "Video download failed")
        } finally { stopper.cancel() }
        ensureActive()
        val out = dir.listFiles()?.filterNot { it.name.endsWith(".part") || it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() } ?: throw IOException("No file downloaded")
        Store.edit(id) { it.copy(name = out.name, size = 100, parts = listOf(Part(0, 99, 100))) }
        Engine.publish(c, Store.get(id) ?: return@withContext, out)
        dir.deleteRecursively()
    }
}
