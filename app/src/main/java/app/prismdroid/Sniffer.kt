package app.prismdroid

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class Media(val url: String, val kind: String, val size: Long, val height: Int, val heights: List<Int>, val children: List<String>, val ref: String)

// Watches what the page actually loads, so any played video or audio is found
object Sniffer {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val known = listOf("m3u8", "mpd", "mp4", "webm", "mkv", "mov", "mp3", "m4a", "aac", "ogg", "flv", "3gp")

    fun check(t: Tab, url: String, headers: Map<String, String>, height: Int = 0, playing: Boolean = false) {
        if (!url.startsWith("http")) return
        val u = Uri.parse(url)
        // YouTube streams are split pieces; the page detector handles that site
        if (u.host?.endsWith("googlevideo.com") == true) return
        val ext = u.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext == "ts" || ext == "m4s") return
        // Players ask for byte ranges, which reveals media URLs without an extension
        if (ext !in known && !playing && headers.keys.none { it.equals("Range", true) }) return
        if (!t.seen.add(url)) return
        val page = t.page
        val ref = headers["Referer"] ?: page
        pool.execute {
            val m = runCatching { probe(url, ext, ref, headers["User-Agent"] ?: Store.agent, height) }.getOrNull() ?: return@execute
            main.post { if (t.page == page && t.media.size < 60) t.media.add(m) }
        }
    }

    private fun probe(url: String, ext: String, ref: String, agent: String, height: Int): Media? {
        fun open(range: Boolean) = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000; readTimeout = 10000
            if (agent.isNotEmpty()) setRequestProperty("User-Agent", agent)
            if (ref.isNotEmpty()) setRequestProperty("Referer", ref)
            CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
            if (range) setRequestProperty("Range", "bytes=0-0")
        }
        val h = open(true)
        val code: Int
        val type: String
        val size: Long
        try {
            code = h.responseCode
            type = h.contentType?.lowercase().orEmpty()
            size = if (code == 206) h.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1 else h.contentLengthLong
        } finally { h.disconnect() }
        if (code !in 200..299 || type.startsWith("text/html") || "mp2t" in type || "iso.segment" in type) return null
        val kind = when {
            "mpegurl" in type || ext == "m3u8" -> "m3u8"
            "dash+xml" in type || ext == "mpd" -> "mpd"
            ext in known -> ext
            type.startsWith("video/") -> type.substringAfter('/').substringBefore(';').removePrefix("x-")
            type.startsWith("audio/") -> if ("mpeg" in type) "mp3" else "m4a"
            else -> return null
        }
        if (kind != "m3u8" && kind != "mpd") {
            return if (size in 0..150_000) null else Media(url, kind, size, height, emptyList(), emptyList(), ref)
        }
        val g = open(false)
        val text = try { g.inputStream.bufferedReader().use { it.readText() } } finally { g.disconnect() }
        val pattern = if (kind == "m3u8") Regex("RESOLUTION=\\d+x(\\d+)") else Regex("\\bheight=\"(\\d+)\"")
        val heights = pattern.findAll(text).map { it.groupValues[1].toInt() }.distinct().sortedDescending().toList()
        val lines = text.lines()
        val children = lines.indices.mapNotNull { i ->
            val l = lines[i]
            val child = if (l.startsWith("#EXT-X-STREAM-INF")) lines.getOrNull(i + 1)
                else if (l.startsWith("#EXT-X-MEDIA")) Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1) else null
            child?.trim()?.let { URL(URL(url), it).toString() }
        }
        return Media(url, kind, -1, 0, heights, children, ref)
    }

    // Reads the address and resolution of the video elements on the page
    val script = "(function(){return Array.from(document.querySelectorAll('video,audio')).map(function(v){return [v.currentSrc||'',v.videoHeight||0]})})()"
}
