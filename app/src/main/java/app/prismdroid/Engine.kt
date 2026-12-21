package app.prismdroid

import android.content.ContentValues
import android.content.Context
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

data class Part(val start: Long, val end: Long, val done: Long)
data class Item(
    val id: Long, val url: String, val name: String = "download", val size: Long = -1,
    val tag: String? = null, val parts: List<Part> = emptyList(),
    val status: String = "Paused", val error: String? = null, val uri: String? = null, val format: String = "", val ref: String = ""
) { val done get() = parts.sumOf { it.done } }

object Store {
    val items = MutableStateFlow<List<Item>>(emptyList())
    private var file: File? = null
    var agent = ""
    private var prefs: android.content.SharedPreferences? = null
    var connections: Int
        get() = prefs?.getInt("connections", 8) ?: 8
        set(v) { prefs?.edit()?.putInt("connections", v)?.apply() }
    var theme: Int
        get() = prefs?.getInt("theme", 1) ?: 1
        set(v) { prefs?.edit()?.putInt("theme", v)?.apply() }
    var folder: String // empty = Downloads
        get() = prefs?.getString("folder", "") ?: ""
        set(v) { prefs?.edit()?.putString("folder", v)?.apply() }
    var parallel: Int
        get() = prefs?.getInt("parallel", 3) ?: 3
        set(v) { prefs?.edit()?.putInt("parallel", v)?.apply() }
    var limit: Int // KB/s, 0 = off
        get() = prefs?.getInt("limit", 0) ?: 0
        set(v) { prefs?.edit()?.putInt("limit", v)?.apply() }
    var wifiOnly: Boolean
        get() = prefs?.getBoolean("wifi", false) ?: false
        set(v) { prefs?.edit()?.putBoolean("wifi", v)?.apply() }

    @Synchronized fun init(c: Context) {
        if (file != null) return
        agent = runCatching { WebSettings.getDefaultUserAgent(c) }.getOrDefault("")
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
        file = File(c.filesDir, "downloads.json")
        runCatching {
            val a = JSONArray(file!!.readText())
            items.value = List(a.length()) { i ->
                val o = a.getJSONObject(i)
                val p = o.getJSONArray("parts")
                Item(o.getLong("id"), o.getString("url"), o.getString("name"), o.getLong("size"),
                    o.optString("tag").ifEmpty { null },
                    List(p.length()) { p.getJSONArray(it).let { x -> Part(x.getLong(0), x.getLong(1), x.getLong(2)) } },
                    o.getString("status").let { if (it in listOf("Done", "Failed") || it.startsWith("Scheduled")) it else "Paused" },
                    uri = o.optString("uri").ifEmpty { null }, format = o.optString("format"), ref = o.optString("ref"))
            }
        }
    }

    @Synchronized fun save() {
        val f = file ?: return
        val a = JSONArray()
        items.value.forEach { d ->
            a.put(JSONObject().put("id", d.id).put("url", d.url).put("name", d.name).put("size", d.size)
                .put("tag", d.tag ?: "").put("status", d.status).put("uri", d.uri ?: "").put("format", d.format).put("ref", d.ref)
                .put("parts", JSONArray(d.parts.map { JSONArray(listOf(it.start, it.end, it.done)) })))
        }
        val tmp = File(f.path + ".tmp")
        tmp.writeText(a.toString()); tmp.renameTo(f)
    }

    fun edit(id: Long, f: (Item) -> Item) = items.update { l -> l.map { if (it.id == id) f(it) else it } }
    fun get(id: Long) = items.value.find { it.id == id }
    fun partFile(c: Context, id: Long) = File(c.filesDir, "$id.part")
}

class FileInfo(val name: String, val size: Long, val type: String, val error: String = "")

object Engine {
    private var next = 0L

    private suspend fun throttle(n: Int) {
        val rate = Store.limit * 1024L
        if (rate <= 0) return
        val wait = synchronized(this) {
            val now = System.nanoTime()
            next = maxOf(next, now) + n * 1_000_000_000L / rate
            next - now
        }
        delay(wait / 1_000_000)
    }

    // redirects are followed by hand so each host only gets its own cookies
    private fun open(url: String, range: String?, tag: String? = null, ref: String = ""): HttpURLConnection {
        var u = URL(url)
        repeat(8) {
            val h = u.openConnection() as HttpURLConnection
            h.instanceFollowRedirects = false
            h.connectTimeout = 15000; h.readTimeout = 15000
            h.setRequestProperty("Accept-Encoding", "identity")
            runCatching { CookieManager.getInstance().getCookie(u.toString()) }.getOrNull()?.let { h.setRequestProperty("Cookie", it) }
            if (Store.agent.isNotEmpty()) h.setRequestProperty("User-Agent", Store.agent)
            if (ref.isNotEmpty()) h.setRequestProperty("Referer", ref)
            if (range != null) h.setRequestProperty("Range", range)
            if (tag != null) h.setRequestProperty("If-Range", tag)
            if (h.responseCode !in listOf(301, 302, 303, 307, 308)) return h
            val to = h.getHeaderField("Location")
            h.disconnect()
            u = URL(u, to ?: throw IOException("Bad redirect"))
        }
        throw IOException("Too many redirects")
    }

    fun info(url: String): FileInfo {
        val h = open(url, "bytes=0-0")
        try {
            val code = h.responseCode
            if (code !in 200..299) return FileInfo("", -1, "", "HTTP $code (login may be needed)")
            val size = if (code == 206) h.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1 else h.contentLengthLong
            return FileInfo(URLUtil.guessFileName(h.url.toString(), h.getHeaderField("Content-Disposition"), h.contentType), size, h.contentType.orEmpty())
        } finally { h.disconnect() }
    }

    private fun probe(c: Context, d: Item) {
        val h = open(d.url, "bytes=0-0", ref = d.ref)
        try {
            val code = h.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val ranged = code == 206
            val size = if (ranged) h.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1
                else h.contentLengthLong
            val tag = h.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") } ?: h.getHeaderField("Last-Modified")
            val name = URLUtil.guessFileName(h.url.toString(), h.getHeaderField("Content-Disposition"), h.contentType)
            val n = if (ranged && size > 0) minOf(Store.connections.toLong(), (size + 999_999) / 1_000_000).toInt() else 1
            val parts = List(n) { i ->
                if (ranged && size > 0) Part(size * i / n, size * (i + 1) / n - 1, 0) else Part(0, -1, 0)
            }
            Store.partFile(c, d.id).delete()
            Store.edit(d.id) { it.copy(name = name, size = size, tag = tag, parts = parts) }
        } finally { h.disconnect() }
    }

    private suspend fun fetch(c: Context, id: Long, index: Int) = withContext(Dispatchers.IO) {
        val d = Store.get(id) ?: return@withContext
        val p = d.parts[index]
        val ranged = p.end >= 0
        var done = if (ranged) p.done else 0
        val want = p.end - p.start + 1
        if (ranged && done >= want) return@withContext
        val h = open(d.url, if (ranged) "bytes=${p.start + done}-${p.end}" else null, if (ranged) d.tag else null, d.ref)
        try {
            val code = h.responseCode
            if (code != if (ranged) 206 else 200) throw IOException(if (code == 200) "File changed on server; delete and add again" else "HTTP $code")
            RandomAccessFile(Store.partFile(c, id), "rw").use { out ->
                if (!ranged) out.setLength(0)
                out.seek(p.start + done)
                val buf = ByteArray(64 * 1024)
                h.inputStream.use { input ->
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        throttle(n)
                        Store.edit(id) { it.copy(parts = it.parts.mapIndexed { i, x -> if (i == index) x.copy(done = done) else x }) }
                    }
                }
            }
            if (ranged && done != want) throw IOException("Connection lost")
        } finally { h.disconnect() }
    }

    private fun publishTo(c: Context, d: Item, folder: String, file: File) {
        val r = c.contentResolver
        val tree = android.net.Uri.parse(folder)
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(d.name.substringAfterLast('.').lowercase()) ?: "application/octet-stream"
        val uri = DocumentsContract.createDocument(r, dir, mime, d.name) ?: throw IOException("Cannot save to folder")
        try {
            r.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) { DocumentsContract.deleteDocument(r, uri); throw e }
        file.delete()
        Store.edit(d.id) { it.copy(uri = uri.toString()) }
    }

    fun publish(c: Context, d: Item, file: File = Store.partFile(c, d.id)) {
        val folder = Store.folder
        if (folder.isNotEmpty()) return publishTo(c, d, folder, file)
        val r = c.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, d.name)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw IOException("Cannot save file")
        try {
            r.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            r.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { r.delete(uri, null, null); throw e }
        file.delete()
        Store.edit(d.id) { it.copy(uri = uri.toString()) }
    }

    suspend fun run(c: Context, id: Long) = withContext(Dispatchers.IO) {
        var d = Store.get(id) ?: return@withContext
        if (d.parts.isEmpty()) probe(c, d)
        d = Store.get(id) ?: return@withContext
        coroutineScope { d.parts.indices.forEach { launch { fetch(c, id, it) } } }
        d = Store.get(id) ?: return@withContext
        if (d.size >= 0 && d.done != d.size) throw IOException("Incomplete download")
        publish(c, d)
    }
}
