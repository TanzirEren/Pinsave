package com.pinsave.app.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object PinResolver {
    const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Mobile Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** Request builder with the headers Pinterest's CDN expects. */
    fun cdn(url: String): Request.Builder = Request.Builder().url(url)
        .header("User-Agent", UA)
        .header("Referer", "https://www.pinterest.com/")
        .header("Origin", "https://www.pinterest.com")
        .header("Accept", "*/*")

    fun extractLink(text: String): String? =
        Regex("""https?://[^\s"'<>]+""").findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ';') }
            .firstOrNull { isPinLink(it) }

    fun isPinLink(u: String): Boolean {
        val h = runCatching { Uri.parse(u).host }.getOrNull()?.lowercase() ?: return false
        return h == "pin.it" || h.contains("pinterest.")
    }

    private fun get(url: String, accept: String = "text/html,*/*", extra: Map<String, String> = emptyMap()): Pair<String, String> {
        val b = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Accept", accept)
            .header("Accept-Language", "en-US,en;q=0.9")
        extra.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            return r.request.url.toString() to (r.body?.string() ?: "")
        }
    }

    private fun getText(url: String): Pair<String, String> {
        client.newCall(cdn(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.request.url.toString() to (r.body?.string() ?: "")
        }
    }

    suspend fun resolve(input: String): PinInfo = withContext(Dispatchers.IO) {
        val link = extractLink(input) ?: throw IllegalArgumentException("That doesn't look like a Pinterest link")
        val (finalUrl, html) = get(link)
        val idRegex = Regex("""/pin/(?:[^/]*--)?(\d+)""")
        val id = idRegex.find(finalUrl)?.groupValues?.get(1)
            ?: idRegex.find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Couldn't find a pin in this link")

        val raw = LinkedHashMap<String, MediaOption>()
        fun add(l: List<MediaOption>) { l.forEach { raw.putIfAbsent(it.url, it) } }
        var pin: JSONObject? = null

        // 1) Pinterest's own resource endpoint
        runCatching {
            val data = JSONObject()
                .put("options", JSONObject().put("id", id).put("field_set_key", "unauth_react_main_pin").put("add_vase", true))
                .put("context", JSONObject()).toString()
            val api = "https://www.pinterest.com/resource/PinResource/get/?source_url=" +
                    URLEncoder.encode("/pin/$id/", "UTF-8") + "&data=" + URLEncoder.encode(data, "UTF-8")
            val (_, body) = get(api, "application/json", mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "X-Pinterest-PWS-Handler" to "www/pin/[id].js"
            ))
            val p = JSONObject(body).optJSONObject("resource_response")?.optJSONObject("data")
            if (p != null) { pin = p; add(extractOptions(p)) }
        }

        // 2) JSON embedded in the page
        runCatching {
            val m = Regex("""<script id="__PWS_(?:INITIAL_PROPS|DATA)__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)
            if (m != null) {
                val p = findPin(JSONObject(m.groupValues[1]), id)
                if (p != null) { if (pin == null) pin = p; add(extractOptions(p)) }
            }
        }

        // 3) raw scan of the page
        add(rawScan(html))

        val p = pin
        val opts = finalize(raw.values.toList(), p)
        if (opts.isEmpty()) throw IllegalStateException("No downloadable video found. The pin may be private, image-only, or removed.")

        val title = p?.optString("title").orEmpty().ifBlank { p?.optString("grid_title").orEmpty() }
            .ifBlank { meta(html, "og:title") }.ifBlank { "Pinterest video $id" }
        val thumb = p?.optJSONObject("videos")?.optJSONObject("video_list")?.let { vl ->
            vl.keys().asSequence().mapNotNull { vl.optJSONObject(it)?.optString("thumbnail") }.firstOrNull { it.isNotBlank() }
        } ?: p?.optJSONObject("images")?.optJSONObject("orig")?.optString("url")?.takeIf { it.isNotBlank() }
        ?: meta(html, "og:image").ifBlank { null }

        PinInfo(id, link, title.take(120), thumb, opts)
    }

    // ---------- turn raw candidates into verified, downloadable options ----------
    private suspend fun finalize(raw: List<MediaOption>, pin: JSONObject?): List<MediaOption> = coroutineScope {
        val mp4 = raw.filter { !it.hls && !it.isImage }
        val hls = raw.filter { it.hls }

        var out: List<MediaOption> = mp4.map { o -> async { validate(o) } }.awaitAll().filterNotNull()

        if (out.isEmpty() && hls.isNotEmpty()) {
            val derived = hls.flatMap { h -> derive(h.url).map { MediaOption(it, h.width, h.height) } }.distinctBy { it.url }
            out = derived.map { o -> async { validate(o) } }.awaitAll().filterNotNull()
        }

        if (out.isEmpty() && hls.isNotEmpty()) {
            val byQ = HashMap<Int, MediaOption>()
            for (h in hls) {
                runCatching { expandHls(h) }.getOrNull()?.forEach { o ->
                    val c = byQ[o.quality]
                    if (c == null || o.size > c.size) byQ[o.quality] = o
                }
                if (byQ.isNotEmpty()) break
            }
            out = byQ.values.sortedByDescending { it.quality }
        }

        if (out.isEmpty() && pin != null) {
            val orig = pin.optJSONObject("images")?.optJSONObject("orig")
            val u = orig?.optString("url").orEmpty()
            if (u.isNotBlank()) out = listOf(MediaOption(u, orig!!.optInt("width"), orig.optInt("height"), isImage = true))
        }
        out
    }

    private fun derive(hls: String): List<String> {
        val base = hls.replace("/hls/", "/720p/")
        return listOf(
            base.replace(Regex("""_\d+w?\.m3u8$"""), ".mp4"),
            base.replace(".m3u8", ".mp4")
        ).distinct()
    }

    /** Checks the link really serves a video (not an error page) and reads its size. */
    private fun validate(o: MediaOption): MediaOption? = runCatching {
        client.newCall(cdn(o.url).header("Range", "bytes=0-0").build()).execute().use { r ->
            val total = when (r.code) {
                206 -> r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                200 -> r.header("Content-Length")?.toLongOrNull() ?: -1L
                else -> return@runCatching null
            }
            val ct = r.header("Content-Type").orEmpty()
            if (ct.contains("text") || ct.contains("html") || ct.contains("xml") || (total in 0..20_000L)) null
            else o.copy(size = total)
        }
    }.getOrNull()

    // ---------- HLS playlists ----------
    private fun expandHls(h: MediaOption): List<MediaOption> {
        val (finalUrl, text) = getText(h.url)
        if (!text.contains("#EXTM3U")) throw IOException("Bad playlist")
        if (!text.contains("#EXT-X-STREAM-INF")) return listOf(parseMedia(finalUrl, h.width, h.height, 0L, text))
        val lines = text.lines().map { it.trim() }
        val list = mutableListOf<MediaOption>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("""BANDWIDTH=(\d+)""").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val res = Regex("""RESOLUTION=(\d+)x(\d+)""").find(l)
                val w = res?.groupValues?.get(1)?.toIntOrNull() ?: h.width
                val hh = res?.groupValues?.get(2)?.toIntOrNull() ?: h.height
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].startsWith("#"))) j++
                if (j < lines.size) {
                    val vurl = URI(finalUrl).resolve(lines[j]).toString()
                    runCatching { parseMedia(vurl, w, hh, bw, null) }.getOrNull()?.let { list.add(it) }
                }
                i = j
            }
            i++
        }
        return list
    }

    private fun parseMedia(url: String, w: Int, h: Int, bandwidth: Long, pre: String?): MediaOption {
        val (fu, text) = if (pre != null) url to pre else getText(url)
        if (text.contains("METHOD=AES")) throw IOException("Encrypted stream")
        var dur = 0.0
        var initUrl: String? = null
        val segs = mutableListOf<String>()
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF:") -> dur += l.removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: 0.0
                l.startsWith("#EXT-X-MAP:") -> Regex("""URI="([^"]+)"""").find(l)?.groupValues?.get(1)?.let { initUrl = URI(fu).resolve(it).toString() }
                l.isBlank() || l.startsWith("#") -> {}
                else -> segs.add(URI(fu).resolve(l).toString())
            }
        }
        if (segs.isEmpty()) throw IOException("Empty playlist")
        val size = if (bandwidth > 0 && dur > 0) (bandwidth * dur / 8).toLong() else -1L
        return MediaOption(fu, w, h, size, hls = true, estimated = true, segments = segs, initUrl = initUrl, duration = dur)
    }

    // ---------- JSON helpers ----------
    private fun meta(html: String, prop: String): String {
        val r1 = Regex("""<meta[^>]+(?:property|name)=["']$prop["'][^>]+content=["']([^"']*)["']""")
        val r2 = Regex("""<meta[^>]+content=["']([^"']*)["'][^>]+(?:property|name)=["']$prop["']""")
        return (r1.find(html) ?: r2.find(html))?.groupValues?.get(1)?.replace("&amp;", "&")?.replace("&quot;", "\"").orEmpty()
    }

    private fun findPin(n: Any?, id: String): JSONObject? {
        when (n) {
            is JSONObject -> {
                if (n.optString("id") == id && (n.has("videos") || n.has("story_pin_data") || n.has("images"))) return n
                for (k in n.keys()) findPin(n.opt(k), id)?.let { return it }
            }
            is JSONArray -> for (i in 0 until n.length()) findPin(n.opt(i), id)?.let { return it }
        }
        return null
    }

    private fun extractOptions(pin: JSONObject): List<MediaOption> {
        val lists = mutableListOf<JSONObject>()
        pin.optJSONObject("videos")?.optJSONObject("video_list")?.let { lists.add(it) }
        val pages = pin.optJSONObject("story_pin_data")?.optJSONArray("pages")
        if (pages != null) for (i in 0 until pages.length()) {
            val blocks = pages.optJSONObject(i)?.optJSONArray("blocks") ?: continue
            for (j in 0 until blocks.length()) {
                blocks.optJSONObject(j)?.optJSONObject("video")?.optJSONObject("video_list")?.let { lists.add(it) }
            }
        }
        for (vl in lists) {
            val r = fromVideoList(vl)
            if (r.isNotEmpty()) return r
        }
        return emptyList()
    }

    private fun fromVideoList(vl: JSONObject): List<MediaOption> {
        val byQ = HashMap<Int, MediaOption>()
        val hls = mutableListOf<MediaOption>()
        for (k in vl.keys()) {
            val o = vl.optJSONObject(k) ?: continue
            val u = o.optString("url")
            if (u.isBlank()) continue
            if (u.contains(".m3u8")) { hls.add(MediaOption(u, o.optInt("width"), o.optInt("height"), hls = true)); continue }
            if (!u.contains(".mp4")) continue
            val opt = MediaOption(u, o.optInt("width"), o.optInt("height"))
            val cur = byQ[opt.quality]
            if (cur == null || opt.width * opt.height > cur.width * cur.height) byQ[opt.quality] = opt
        }
        return byQ.values.sortedByDescending { it.quality } + hls
    }

    private fun rawScan(html: String): List<MediaOption> {
        val clean = html.replace("\\/", "/")
        val mp4 = Regex("""https://v[0-9]*\.pinimg\.com[^"'\s<>\\]+?\.mp4""").findAll(clean).map { it.value }.distinct().map { u ->
            val q = Regex("""/(\d{3,4})p/""").find(u)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            MediaOption(u, q, q)
        }.toList()
        val m3u8 = Regex("""https://v[0-9]*\.pinimg\.com[^"'\s<>\\]+?\.m3u8""").findAll(clean).map { it.value }.distinct()
            .map { MediaOption(it, 720, 1280, hls = true) }.toList()
        return mp4.sortedByDescending { it.quality } + m3u8
    }
}
