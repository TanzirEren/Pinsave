package com.pinsave.app.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger

private data class IgResult(val title: String, val author: String, val thumb: String?, val items: List<RawItem>)

/**
 * Instagram posts, reels and carousels. Tries several public routes in turn
 * (embed page, GraphQL, link preview); with an optional logged-in session it uses the app API,
 * which is the most reliable.
 */
object InstaResolver {
    private const val APP_ID = "936619743392459"
    private const val MOBILE_UA = "Instagram 275.0.0.27.98 Android (33/13; 420dpi; 1080x2340; Google/google; Pixel 7; panther; tensor; en_US; 458229237)"
    private const val BOT_UA = "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"
    private val CODE_RE = Regex("""instagr(?:\.am|am\.com)/(?:[^/?#]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
    private val STORY_RE = Regex("""instagram\.com/stories/[^/]+/(\d+)""")

    fun isInstaLink(u: String): Boolean {
        val h = runCatching { Uri.parse(u).host }.getOrNull()?.lowercase() ?: return false
        return h == "instagr.am" || h == "instagram.com" || h.endsWith(".instagram.com")
    }

    private fun shortcodeToId(code: String): String {
        val c = if (code.length > 28) code.dropLast(28) else code
        val alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var id = BigInteger.ZERO
        for (ch in c) id = id.multiply(BigInteger.valueOf(64)).add(BigInteger.valueOf(alpha.indexOf(ch).toLong()))
        return id.toString()
    }

    suspend fun resolve(link: String, cookie: String?): PinInfo = withContext(Dispatchers.IO) {
        val code = CODE_RE.find(link)?.groupValues?.get(1)
        val storyId = STORY_RE.find(link)?.groupValues?.get(1)
        if (code == null && storyId == null) throw IllegalArgumentException("Open a specific Instagram post, reel or story and copy its link")
        val id = code ?: storyId!!
        val loggedIn = !cookie.isNullOrBlank()
        val expectVideo = link.contains("/reel") || link.contains("/tv/")

        var res: IgResult? = null
        if (loggedIn) res = runCatching { viaMobileApi(storyId ?: shortcodeToId(code!!), cookie!!) }.getOrNull()
        if (res == null && code != null) {
            res = runCatching { viaEmbed(code, expectVideo) }.getOrNull()
            if (res == null) res = runCatching { viaGraphql(code, cookie) }.getOrNull()
            if (res == null) res = runCatching { viaPage(link, expectVideo, cookie) }.getOrNull()
        }
        val loginMsg = if (loggedIn) "Couldn't read this Instagram post. It may be private (follow the account first) or removed."
        else "Instagram needs a login for this post. Open Settings → Instagram → Log in, then try again."
        val r = res ?: throw IllegalStateException(loginMsg)
        val items = coroutineScope {
            r.items.mapIndexed { i, raw -> async { PinResolver.finalizeItem(raw, i) } }.awaitAll().filterNotNull()
        }
        if (items.isEmpty()) throw IllegalStateException(loginMsg)
        PinInfo(id, link, r.title, r.thumb ?: items.first().thumb, items.mapIndexed { i, it -> it.copy(index = i) }, "instagram", r.author)
    }

    // ---------- strategies ----------
    private fun http(req: Request): String =
        PinResolver.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.string() ?: ""
        }

    private fun viaMobileApi(mediaId: String, cookie: String): IgResult {
        val body = http(Request.Builder().url("https://i.instagram.com/api/v1/media/$mediaId/info/")
            .header("User-Agent", MOBILE_UA).header("X-IG-App-ID", APP_ID)
            .header("Accept-Language", "en-US").header("Cookie", cookie).build())
        val item = JSONObject(body).optJSONArray("items")?.optJSONObject(0) ?: throw IOException("empty")
        return parseNode(item) ?: throw IOException("no media")
    }

    private fun viaEmbed(code: String, expectVideo: Boolean): IgResult? {
        val html = http(Request.Builder().url("https://www.instagram.com/p/$code/embed/captioned/")
            .header("User-Agent", PinResolver.UA).header("Accept-Language", "en-US,en;q=0.9").build())
        val keys = setOf("shortcode_media", "xdt_shortcode_media")

        Regex(""""contextJSON":"((?:[^"\\]|\\.)*)"""").find(html)?.let { m ->
            runCatching {
                val node = findKey(JSONObject(unesc(m.groupValues[1])), keys)
                node?.let { parseNode(it) }?.let { return it }
            }
        }
        Regex("""__additionalDataLoaded\('extra',(\{.*?\})\);""", RegexOption.DOT_MATCHES_ALL).find(html)?.let { m ->
            runCatching {
                val node = findKey(JSONObject(m.groupValues[1]), keys)
                node?.let { parseNode(it) }?.let { return it }
            }
        }
        val video = Regex(""""video_url":"((?:[^"\\]|\\.)*)"""").find(html)?.groupValues?.get(1)?.let { unesc(it) }
        val display = Regex(""""display_url":"((?:[^"\\]|\\.)*)"""").find(html)?.groupValues?.get(1)?.let { unesc(it) }
        if (!video.isNullOrBlank()) {
            return IgResult("Instagram video", "", display, listOf(RawItem(display, listOf(MediaOption(video, 0, 0)))))
        }
        if (expectVideo || html.contains("GraphVideo") || html.contains("\"is_video\":true")) return null
        val img = display ?: Regex("""class="EmbeddedMediaImage"[^>]*src="([^"]+)"""").find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
        if (img.isNullOrBlank()) return null
        return IgResult("Instagram photo", "", img, listOf(RawItem(img, listOf(MediaOption(img, 0, 0, isImage = true)))))
    }

    private fun viaGraphql(code: String, cookie: String?): IgResult? {
        val vars = JSONObject().put("shortcode", code).put("fetch_tagged_user_count", JSONObject.NULL)
            .put("hoisted_comment_id", JSONObject.NULL).put("hoisted_reply_id", JSONObject.NULL).toString()
        val b = Request.Builder().url("https://www.instagram.com/graphql/query")
            .post(FormBody.Builder().add("doc_id", "8845758582119845").add("variables", vars).build())
            .header("User-Agent", PinResolver.UA).header("X-IG-App-ID", APP_ID).header("X-ASBD-ID", "129477")
            .header("Origin", "https://www.instagram.com").header("Referer", "https://www.instagram.com/p/$code/")
        if (!cookie.isNullOrBlank()) b.header("Cookie", cookie)
        val node = findKey(JSONObject(http(b.build())), setOf("xdt_shortcode_media", "shortcode_media")) ?: return null
        return parseNode(node)
    }

    private fun viaPage(link: String, expectVideo: Boolean, cookie: String?): IgResult? {
        val b = Request.Builder().url(link).header("User-Agent", BOT_UA).header("Accept-Language", "en-US,en;q=0.9")
        if (!cookie.isNullOrBlank()) b.header("Cookie", cookie)
        val html = http(b.build())
        val video = PinResolver.metaOf(html, "og:video").ifBlank { PinResolver.metaOf(html, "og:video:secure_url") }
        val image = PinResolver.metaOf(html, "og:image")
        val title = PinResolver.metaOf(html, "og:title").ifBlank { "Instagram media" }.take(100)
        if (video.isNotBlank()) return IgResult(title, "", image.ifBlank { null }, listOf(RawItem(image.ifBlank { null }, listOf(MediaOption(video, 0, 0)))))
        if (expectVideo || image.isBlank()) return null
        return IgResult(title, "", image, listOf(RawItem(image, listOf(MediaOption(image, 0, 0, isImage = true)))))
    }

    // ---------- parsing (handles both the web and the app API shapes) ----------
    private fun unesc(s: String): String = JSONObject("{\"v\":\"$s\"}").getString("v")
    private fun str(o: JSONObject, k: String): String = if (o.isNull(k)) "" else o.optString(k)

    private fun findKey(n: Any?, keys: Set<String>, depth: Int = 0): JSONObject? {
        if (depth > 12) return null
        when (n) {
            is JSONObject -> {
                for (k in keys) n.optJSONObject(k)?.let { return it }
                for (k in n.keys()) findKey(n.opt(k), keys, depth + 1)?.let { return it }
            }
            is JSONArray -> for (i in 0 until n.length()) findKey(n.opt(i), keys, depth + 1)?.let { return it }
        }
        return null
    }

    private fun parseNode(n: JSONObject): IgResult? {
        val items = mutableListOf<RawItem>()
        val cm = n.optJSONArray("carousel_media")
        val edges = n.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        when {
            cm != null && cm.length() > 0 ->
                for (i in 0 until cm.length()) cm.optJSONObject(i)?.let { itemFromMobile(it) }?.let { items.add(it) }
            edges != null && edges.length() > 0 ->
                for (i in 0 until edges.length()) edges.optJSONObject(i)?.optJSONObject("node")?.let { itemFromWeb(it) }?.let { items.add(it) }
            n.has("image_versions2") || n.has("video_versions") -> itemFromMobile(n)?.let { items.add(it) }
            else -> itemFromWeb(n)?.let { items.add(it) }
        }
        if (items.isEmpty()) return null
        val cap = n.optJSONObject("caption")?.let { str(it, "text") }
            ?: n.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")?.optJSONObject(0)?.optJSONObject("node")?.let { str(it, "text") }
            ?: ""
        val author = n.optJSONObject("user")?.let { str(it, "username") }
            ?: n.optJSONObject("owner")?.let { str(it, "username") } ?: ""
        val title = cap.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(100)
            ?: if (author.isNotBlank()) "Instagram post by @$author" else "Instagram media"
        return IgResult(title, author, items.first().thumb, items)
    }

    private fun itemFromMobile(m: JSONObject): RawItem? {
        val cands = m.optJSONObject("image_versions2")?.optJSONArray("candidates")
        val imgs = (0 until (cands?.length() ?: 0)).mapNotNull { i ->
            val c = cands!!.optJSONObject(i) ?: return@mapNotNull null
            val u = str(c, "url")
            if (u.isBlank()) null else MediaOption(u, c.optInt("width"), c.optInt("height"), isImage = true)
        }.sortedByDescending { it.width * it.height }
        val thumb = imgs.lastOrNull { it.width >= 300 }?.url ?: imgs.firstOrNull()?.url
        val vids = m.optJSONArray("video_versions")
        if (vids != null && vids.length() > 0) {
            val byQ = LinkedHashMap<Int, MediaOption>()
            for (i in 0 until vids.length()) {
                val v = vids.optJSONObject(i) ?: continue
                val u = str(v, "url")
                if (u.isBlank()) continue
                val o = MediaOption(u, v.optInt("width"), v.optInt("height"))
                if (!byQ.containsKey(o.quality)) byQ[o.quality] = o
            }
            if (byQ.isNotEmpty()) return RawItem(thumb, byQ.values.sortedByDescending { it.quality })
        }
        if (imgs.isEmpty()) return null
        return RawItem(thumb, imgs.take(2))
    }

    private fun itemFromWeb(node: JSONObject): RawItem? {
        val display = str(node, "display_url")
        val dims = node.optJSONObject("dimensions")
        val w = dims?.optInt("width") ?: 0
        val h = dims?.optInt("height") ?: 0
        val vurl = str(node, "video_url")
        if (vurl.isNotBlank()) return RawItem(display.ifBlank { null }, listOf(MediaOption(vurl, w, h)))
        val res = node.optJSONArray("display_resources")
        val fromRes = (0 until (res?.length() ?: 0)).mapNotNull { i ->
            val r = res!!.optJSONObject(i) ?: return@mapNotNull null
            val u = str(r, "src")
            if (u.isBlank()) null else MediaOption(u, r.optInt("config_width"), r.optInt("config_height"), isImage = true)
        }.sortedByDescending { it.width }
        val opts = (listOf(MediaOption(display, w, h, isImage = true)) + fromRes).filter { it.url.isNotBlank() }.distinctBy { it.url }.take(3)
        if (opts.isEmpty()) return null
        val thumb = fromRes.lastOrNull { it.width >= 300 }?.url ?: display.ifBlank { opts.first().url }
        return RawItem(thumb, opts)
    }
}
