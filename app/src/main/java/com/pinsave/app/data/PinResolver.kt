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

    suspend fun resolve(input: String): PinInfo = withContext(Dispatchers.IO) {
        val link = extractLink(input) ?: throw IllegalArgumentException("That doesn't look like a Pinterest link")
        val (finalUrl, html) = get(link)
        val idRegex = Regex("""/pin/(?:[^/]*--)?(\d+)""")
        val id = idRegex.find(finalUrl)?.groupValues?.get(1)
            ?: idRegex.find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Couldn't find a pin in this link")

        var pin: JSONObject? = null
        var opts: List<MediaOption> = emptyList()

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
            if (p != null) { pin = p; opts = extractOptions(p) }
        }

        // 2) JSON embedded in the page
        if (opts.isEmpty()) {
            runCatching {
                val m = Regex("""<script id="__PWS_(?:INITIAL_PROPS|DATA)__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)
                if (m != null) {
                    val p = findPin(JSONObject(m.groupValues[1]), id)
                    if (p != null) { pin = p; opts = extractOptions(p) }
                }
            }
        }

        // 3) Raw scan of the page for pinimg video files
        if (opts.isEmpty()) opts = rawScan(html)

        val p = pin
        if (opts.isEmpty() && p != null) {
            val orig = p.optJSONObject("images")?.optJSONObject("orig")
            val u = orig?.optString("url").orEmpty()
            if (u.isNotBlank()) opts = listOf(MediaOption(u, orig!!.optInt("width"), orig.optInt("height"), isImage = true))
        }
        if (opts.isEmpty()) throw IllegalStateException("No downloadable video found. The pin may be private, an image-only pin, or removed.")

        val title = p?.optString("title").orEmpty().ifBlank { p?.optString("grid_title").orEmpty() }
            .ifBlank { meta(html, "og:title") }.ifBlank { "Pinterest video $id" }
        val thumb = p?.optJSONObject("videos")?.optJSONObject("video_list")?.let { vl ->
            vl.keys().asSequence().mapNotNull { vl.optJSONObject(it)?.optString("thumbnail") }.firstOrNull { it.isNotBlank() }
        } ?: p?.optJSONObject("images")?.optJSONObject("orig")?.optString("url")?.takeIf { it.isNotBlank() }
        ?: meta(html, "og:image").ifBlank { null }

        // fetch file sizes in parallel
        val sized = coroutineScope {
            opts.map { o -> async { o.copy(size = runCatching { headSize(o.url) }.getOrDefault(-1L)) } }.awaitAll()
        }
        PinInfo(id, link, title.take(120), thumb, sized)
    }

    private fun headSize(url: String): Long {
        val req = Request.Builder().url(url).head().header("User-Agent", UA).build()
        client.newCall(req).execute().use { r -> return r.header("Content-Length")?.toLongOrNull() ?: -1L }
    }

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
        var hls: String? = null
        for (k in vl.keys()) {
            val o = vl.optJSONObject(k) ?: continue
            val u = o.optString("url")
            if (u.isBlank()) continue
            if (u.contains(".m3u8")) { hls = u; continue }
            if (!u.contains(".mp4")) continue
            val opt = MediaOption(u, o.optInt("width"), o.optInt("height"))
            val cur = byQ[opt.quality]
            if (cur == null || opt.width * opt.height > cur.width * cur.height) byQ[opt.quality] = opt
        }
        val h = hls
        if (byQ.isEmpty() && h != null) {
            return listOf(MediaOption(h.replace("/hls/", "/720p/").replace(".m3u8", ".mp4"), 720, 1280))
        }
        return byQ.values.sortedByDescending { it.quality }
    }

    private fun rawScan(html: String): List<MediaOption> {
        val urls = Regex("""https:\\?/\\?/v[0-9]*\.pinimg\.com[^"'\s<>]+?\.mp4""").findAll(html)
            .map { it.value.replace("\\/", "/") }.distinct().toList()
        return urls.map { u ->
            val q = Regex("""/(\d{3,4})p/""").find(u)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            MediaOption(u, q, q)
        }.sortedByDescending { it.quality }
    }
}
