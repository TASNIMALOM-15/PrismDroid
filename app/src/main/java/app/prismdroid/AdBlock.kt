package app.prismdroid

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.URL
import kotlin.concurrent.thread
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

object AdBlock {
    private val hosts = ("doubleclick.net googlesyndication.com googleadservices.com googletagservices.com googletagmanager.com " +
        "google-analytics.com adservice.google.com amazon-adsystem.com adnxs.com adsrvr.org criteo.com criteo.net " +
        "taboola.com outbrain.com pubmatic.com rubiconproject.com openx.net moatads.com scorecardresearch.com " +
        "popads.net popcash.net propellerads.com adsterra.com exoclick.com juicyads.com trafficjunky.net mgid.com " +
        "revcontent.com smartadserver.com yieldmo.com inmobi.com applovin.com unityads.unity3d.com admob.com " +
        "hotjar.com onclickads.net adcash.com hilltopads.net clickadu.com").split(" ").toHashSet()

    @Volatile private var extra: Set<String> = emptySet()

    // Large community ad/tracker list, saved on the phone and refreshed weekly
    fun load(c: Context) = thread {
        val f = File(c.filesDir, "adhosts.txt")
        fun read() {
            if (f.exists()) extra = f.useLines { lines ->
                lines.filter { it.startsWith("0.0.0.0 ") }.map { it.substring(8).substringBefore(' ').trim() }
                    .filter { it != "0.0.0.0" }.toHashSet()
            }
        }
        runCatching { read() }
        if (extra.isEmpty() || System.currentTimeMillis() - f.lastModified() > 7 * 86_400_000L) runCatching {
            val tmp = File(c.filesDir, "adhosts.tmp")
            val con = URL("https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts").openConnection()
            con.connectTimeout = 15000; con.readTimeout = 30000
            con.getInputStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.renameTo(f)
            read()
        }
    }

    fun blocked(u: Uri): Boolean {
        var h = u.host ?: return false
        while ('.' in h) {
            if (h in hosts || h in extra) return true
            h = h.substringAfter('.')
        }
        return false
    }

    fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    // Hides ad boxes and skips YouTube video ads
    val script = """(function(){if(window.__ab)return;window.__ab=1;
var s=document.createElement('style');s.textContent='.adsbygoogle,ins.adsbygoogle,[id^=google_ads],[id^=div-gpt-ad],ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ad-slot-renderer,ytm-companion-ad-renderer,.ytp-ad-overlay-container,ytd-ad-slot-renderer,ytd-in-feed-ad-layout-renderer,#player-ads,#masthead-ad,.ad-banner,.ad-container,.ads-container,.advertisement,[class*=adsbygoogle],[id^=taboola],[id*=ScriptRoot],.trc_related_container,.OUTBRAIN,iframe[src*=doubleclick],iframe[src*=googlesyndication],[data-ad-slot],[data-ad-unit]{display:none!important}';
document.documentElement.appendChild(s);
if(location.hostname.indexOf('youtube.com')>=0)setInterval(function(){var v=document.querySelector('.ad-showing video');if(v){v.muted=true;v.playbackRate=16;if(isFinite(v.duration))v.currentTime=v.duration;window.__abm=1}else if(window.__abm){window.__abm=0;var m=document.querySelector('video');if(m){m.muted=false;m.playbackRate=1}}var b=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button');if(b)b.click()},500)})()"""
}
