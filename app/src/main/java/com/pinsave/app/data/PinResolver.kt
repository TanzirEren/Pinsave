package com.pinsave.app.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** A not-yet-verified media item: candidate URLs for one photo/video. */
data class RawItem(val thumb: String?, val opts: List<MediaOption>)

object PinResolver {
    const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Mobile Safari/537.36"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
            .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 32 })
            .build()
    }

    /** Request builder with the headers each CDN expects. */
    fun cdn(url: String): Request.Builder {
        val ig = url.contains("cdninstagram.com") || url.contains("fbcdn.net")
        val ref = if (ig) "https://www.instagram.com/" else "https://www.pinterest.com/"
        return Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Referer", ref)
            .header("Origin", ref.trimEnd('/'))
            .header("Accept", "*/*")
    }

    fun isPinLink(u: String): Boolean {
        val h = runCatching { Uri.parse(u).host }.getOrNull()?.lowercase() ?: return false
        return h == "pin.it" || h.contains("pinterest.")
    }

    fun extractLinks(text: String): List<String> =
        Regex("""https?://[^\s"'<>]+""").findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ';') }
            .filter { isPinLink(it) || InstaResolver.isInstaLink(it) }
            .distinct().toList()

    fun extractLink(text: String): String? = extractLinks(text).firstOrNull()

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

    private fun getRetry(url: String, tries: Int = 3): Pair<String, String> {
        var last: IOException? = null
        for (i in 0 until tries) {
            try { return get(url) } catch (e: IOException) { last = e; Thread.sleep(400L * (i + 1)) }
        }
        throw last ?: IOException("Network error")
    }

    private fun getText(url: String): Pair<String, String> {
        client.newCall(cdn(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            return r.request.url.toString() to (r.body?.string() ?: "")
        }
    }

    private fun fetchApi(id: String): JSONObject? {
        val data = JSONObject()
            .put("options", JSONObject().put("id", id).put("field_set_key", "unauth_react_main_pin").put("add_vase", true))
            .put("context", JSONObject()).toString()
        val api = "https://www.pinterest.com/resource/PinResource/get/?source_url=" +
                URLEncoder.encode("/pin/$id/", "UTF-8") + "&data=" + URLEncoder.encode(data, "UTF-8")
        val (_, body) = get(api, "application/json", mapOf(
            "X-Requested-With" to "XMLHttpRequest",
            "X-Pinterest-PWS-Handler" to "www/pin/[id].js"
        ))
        return JSONObject(body).optJSONObject("resource_response")?.optJSONObject("data")
    }

    suspend fun resolve(link: String): PinInfo = withContext(Dispatchers.IO) {
        val idRegex = Regex("""/pin/(?:[^/]*--)?(\d+)""")
        var html: String? = null
        var id: String? = idRegex.find(link)?.groupValues?.get(1)
        if (id == null) {   // short pin.it link: follow the redirect first
            val (fu, h) = getRetry(link)
            html = h
            id = idRegex.find(fu)?.groupValues?.get(1) ?: idRegex.find(h)?.groupValues?.get(1)
                    ?: throw IllegalStateException("Couldn't find a pin in this link")
        }
        val pinId: String = id

        // fast path: straight to the JSON API (no page download)
        val api = runCatching { fetchApi(pinId) }.getOrNull()
        var pin: JSONObject? = api
        var items: List<MediaItem> = if (api != null) build(itemsFromPin(api)) else emptyList()

        // fallback: parse the page itself
        if (items.isEmpty()) {
            val h = html ?: runCatching { getRetry(link).second }.getOrDefault("")
            html = h
            val fromPage = runCatching {
                Regex("""<script id="__PWS_(?:INITIAL_PROPS|DATA)__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
                    .find(h)?.let { findPin(JSONObject(it.groupValues[1]), pinId) }
            }.getOrNull()
            if (fromPage != null) {
                if (pin == null) pin = fromPage
                items = build(itemsFromPin(fromPage))
            }
            if (items.isEmpty()) items = build(rawScan(h))
        }
        if (items.isEmpty()) throw IllegalStateException("No downloadable media found. The pin may be private or removed.")
        items = items.mapIndexed { i, it -> it.copy(index = i) }

        val p = pin
        val h = html.orEmpty()
        val title = p?.optString("title").orEmpty().ifBlank { p?.optString("grid_title").orEmpty() }
            .ifBlank { p?.optString("description").orEmpty().lineSequence().firstOrNull().orEmpty() }
            .ifBlank { if (h.isNotEmpty()) metaOf(h, "og:title") else "" }
            .ifBlank { "Pinterest pin $pinId" }
        val thumb = items.first().thumb
        PinInfo(pinId, link, title.take(120), thumb, items, "pinterest", p?.optJSONObject("pinner")?.optString("username").orEmpty())
    }

    private suspend fun build(raw: List<RawItem>): List<MediaItem> = coroutineScope {
        raw.mapIndexed { i, r -> async { finalizeItem(r, i) } }.awaitAll().filterNotNull()
    }

    // ---------- verify candidates and turn them into downloadable options ----------
    suspend fun finalizeItem(r: RawItem, idx: Int): MediaItem? = coroutineScope {
        if (r.opts.isNotEmpty() && r.opts.all { it.isImage }) {
            val checked = r.opts.map { o -> async { validate(o, 300L) } }.awaitAll()
            val best = checked.firstOrNull { it != null } ?: r.opts.first()
            return@coroutineScope MediaItem(idx, r.thumb ?: best.url, listOf(best))
        }
        val mp4 = r.opts.filter { !it.hls && !it.isImage }
        val hls = r.opts.filter { it.hls }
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
        if (out.isEmpty()) null else MediaItem(idx, r.thumb, out)
    }

    private fun derive(hls: String): List<String> {
        val base = hls.replace("/hls/", "/720p/")
        return listOf(base.replace(Regex("""_\d+w?\.m3u8$"""), ".mp4"), base.replace(".m3u8", ".mp4")).distinct()
    }

    /** Confirms the link really serves media (not an error page) and reads its true size. */
    private fun validate(o: MediaOption, minBytes: Long = 20_000L): MediaOption? = runCatching {
        client.newCall(cdn(o.url).header("Range", "bytes=0-0").build()).execute().use { r ->
            val total = when (r.code) {
                206 -> r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                200 -> r.header("Content-Length")?.toLongOrNull() ?: -1L
                else -> return@runCatching null
            }
            val ct = r.header("Content-Type").orEmpty()
            if (ct.contains("text") || ct.contains("html") || ct.contains("xml") || (total in 0..minBytes)) null
            else o.copy(size = total)
        }
    }.getOrNull()

    // ---------- HLS playlists ----------
    private suspend fun expandHls(h: MediaOption): List<MediaOption> = coroutineScope {
        val (finalUrl, text) = getText(h.url)
        if (!text.contains("#EXTM3U")) throw IOException("Bad playlist")
        if (!text.contains("#EXT-X-STREAM-INF")) return@coroutineScope listOf(parseMedia(finalUrl, h.width, h.height, 0L, text))
        val lines = text.lines().map { it.trim() }
        val specs = mutableListOf<List<Any>>()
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
                if (j < lines.size) specs.add(listOf(URI(finalUrl).resolve(lines[j]).toString(), w, hh, bw))
                i = j
            }
            i++
        }
        specs.map { s -> async { runCatching { parseMedia(s[0] as String, s[1] as Int, s[2] as Int, s[3] as Long, null) }.getOrNull() } }
            .awaitAll().filterNotNull()
    }

    private fun headSize(url: String): Long {
        client.newCall(cdn(url).head().build()).execute().use { r -> return r.header("Content-Length")?.toLongOrNull() ?: -1L }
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
        // real size: measure a few segments and extrapolate (far more accurate than bandwidth guesses)
        val sample = if (segs.size <= 5) segs else listOf(segs[0], segs[segs.size / 4], segs[segs.size / 2], segs[segs.size * 3 / 4], segs.last())
        val sizes = sample.mapNotNull { runCatching { headSize(it) }.getOrNull() }.filter { it > 1000 }
        val size = when {
            sizes.isNotEmpty() -> (sizes.average() * segs.size).toLong()
            bandwidth > 0 && dur > 0 -> (bandwidth * dur / 8).toLong()
            else -> -1L
        }
        return MediaOption(fu, w, h, size, hls = true, estimated = true, segments = segs, initUrl = initUrl, duration = dur)
    }

    // ---------- JSON -> items ----------
    fun metaOf(html: String, prop: String): String {
        val r1 = Regex("""<meta[^>]+(?:property|name)=["']$prop["'][^>]+content=["']([^"']*)["']""")
        val r2 = Regex("""<meta[^>]+content=["']([^"']*)["'][^>]+(?:property|name)=["']$prop["']""")
        return (r1.find(html) ?: r2.find(html))?.groupValues?.get(1)?.replace("&amp;", "&")?.replace("&quot;", "\"").orEmpty()
    }

    private fun findPin(n: Any?, id: String): JSONObject? {
        when (n) {
            is JSONObject -> {
                if (n.optString("id") == id && (n.has("videos") || n.has("story_pin_data") || n.has("images") || n.has("carousel_data"))) return n
                for (k in n.keys()) findPin(n.opt(k), id)?.let { return it }
            }
            is JSONArray -> for (i in 0 until n.length()) findPin(n.opt(i), id)?.let { return it }
        }
        return null
    }

    private fun itemsFromPin(pin: JSONObject): List<RawItem> {
        val out = mutableListOf<RawItem>()
        // 1) carousel pins: several photos/videos
        val slots = pin.optJSONObject("carousel_data")?.optJSONArray("carousel_slots")
        if (slots != null) for (i in 0 until slots.length()) slots.optJSONObject(i)?.let { itemFromObj(it) }?.let { out.add(it) }
        if (out.isNotEmpty()) return out
        // 2) story pins: one item per page
        val pages = pin.optJSONObject("story_pin_data")?.optJSONArray("pages")
        if (pages != null) for (i in 0 until pages.length()) {
            val blocks = pages.optJSONObject(i)?.optJSONArray("blocks") ?: continue
            var item: RawItem? = null
            for (j in 0 until blocks.length()) {
                val b = blocks.optJSONObject(j) ?: continue
                b.optJSONObject("video")?.let { v -> itemFromObj(v)?.let { item = it } }
                if (item != null) break
                if (b.has("image")) b.optJSONObject("image")?.let { im -> imageItem(im)?.let { item = it } }
            }
            item?.let { out.add(it) }
        }
        if (out.isNotEmpty()) return out
        // 3) a plain pin
        itemFromObj(pin)?.let { out.add(it) }
        return out
    }

    private fun itemFromObj(o: JSONObject): RawItem? {
        val vl = o.optJSONObject("videos")?.optJSONObject("video_list") ?: o.optJSONObject("video_list")
        if (vl != null) {
            val opts = fromVideoList(vl)
            if (opts.isNotEmpty()) {
                val thumb = vl.keys().asSequence().mapNotNull { vl.optJSONObject(it)?.optString("thumbnail") }.firstOrNull { it.isNotBlank() }
                    ?: o.optJSONObject("images")?.let { imageItem(it)?.thumb }
                return RawItem(thumb, opts)
            }
        }
        val im = o.optJSONObject("images") ?: return null
        return imageItem(im)
    }

    private fun collectImages(n: Any?, out: MutableList<MediaOption>, depth: Int = 0) {
        if (depth > 5) return
        when (n) {
            is JSONObject -> {
                val u = n.optString("url")
                if (u.startsWith("http") && (u.contains("pinimg.com") || Regex("""\.(jpe?g|png|webp|gif)""").containsMatchIn(u.substringBefore('?'))))
                    out.add(MediaOption(u, n.optInt("width"), n.optInt("height"), isImage = true))
                for (k in n.keys()) collectImages(n.opt(k), out, depth + 1)
            }
            is JSONArray -> for (i in 0 until n.length()) collectImages(n.opt(i), out, depth + 1)
        }
    }

    fun imageItem(node: JSONObject): RawItem? {
        val l = mutableListOf<MediaOption>()
        collectImages(node, l)
        val c = l.distinctBy { it.url }.sortedByDescending { it.width * it.height }.take(3)
        if (c.isEmpty()) return null
        return RawItem(c.last().url, c)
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

    private fun rawScan(html: String): List<RawItem> {
        val clean = html.replace("\\/", "/")
        val mp4 = Regex("""https://v[0-9]*\.pinimg\.com[^"'\s<>\\]+?\.mp4""").findAll(clean).map { it.value }.distinct().map { u ->
            val q = Regex("""/(\d{3,4})p/""").find(u)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            MediaOption(u, q, q)
        }.toList().sortedByDescending { it.quality }
        val m3u8 = Regex("""https://v[0-9]*\.pinimg\.com[^"'\s<>\\]+?\.m3u8""").findAll(clean).map { it.value }.distinct()
            .map { MediaOption(it, 720, 1280, hls = true) }.toList()
        val all = mp4 + m3u8
        return if (all.isEmpty()) emptyList() else listOf(RawItem(metaOf(html, "og:image").ifBlank { null }, all))
    }
}
