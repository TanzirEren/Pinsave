package com.pinsave.app.ui

import android.app.Application
import android.media.MediaScannerConnection
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pinsave.app.Notifier
import com.pinsave.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.net.UnknownHostException

sealed interface UiState {
    object Idle : UiState
    object Loading : UiState
    data class Error(val msg: String) : UiState
    data class Ready(val info: PinInfo) : UiState
}

sealed interface DlState {
    object None : DlState
    data class Running(val progress: Float, val done: Long, val total: Long, val speed: Long, val item: Int = 1, val count: Int = 1) : DlState
    data class Done(val paths: List<String>, val audio: Boolean) : DlState
    data class Failed(val msg: String) : DlState
}

data class BatchState(val total: Int, val current: Int, val ok: Int, val failed: Int)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    private val store = Store(ctx)

    var tab by mutableStateOf(0)
    var input by mutableStateOf("")
    var state by mutableStateOf<UiState>(UiState.Idle)
    var dl by mutableStateOf<DlState>(DlState.None)
    var batch by mutableStateOf<BatchState?>(null)
    var toast by mutableStateOf<String?>(null)
    var device by mutableStateOf(DeviceProfile.read(ctx))
    var settings by mutableStateOf(store.loadSettings())
    var igCookie by mutableStateOf(store.igCookie)
    var showLogin by mutableStateOf(false)

    // selection state for the current post
    var quality by mutableStateOf(0)
    var suggestedQuality by mutableStateOf<Int?>(null)
    var selectedItems by mutableStateOf<Set<Int>>(emptySet())
    var audioMode by mutableStateOf(false)

    val history = mutableStateListOf<HistoryItem>().apply { addAll(store.loadHistory()) }

    private var job: Job? = null
    private var dlJob: Job? = null
    private var batchJob: Job? = null
    private var lastClip: String? = null
    private var lastStamp = 0L

    // smart cache: re-fetching a link you already opened is instant
    private val cache = object : LinkedHashMap<String, Pair<Long, PinInfo>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, PinInfo>>?): Boolean = size > 25
    }

    private class NoAudioException : Exception("This video has no audio track")

    fun updateSettings(s: AppSettings) { settings = s; store.saveSettings(s) }

    fun saveIgCookie(c: String?) {
        igCookie = c; store.igCookie = c; cache.clear()
        if (c == null) runCatching { CookieManager.getInstance().removeAllCookies(null) }
        toast = if (c == null) "Logged out of Instagram" else "Instagram connected ✓"
    }

    fun clearCaches() {
        cache.clear()
        runCatching { ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() } }
        toast = "Cache cleared"
    }

    // ---------- link input ----------
    fun paste(clip: String?) {
        if (clip.isNullOrBlank()) { toast = "Clipboard is empty"; return }
        input = clip.trim()
        if (PinResolver.extractLink(input) == null) { toast = "No Pinterest or Instagram link in clipboard"; return }
        if (PinResolver.extractLinks(input).size == 1) fetch()
    }

    fun onClipboard(clip: String?) {
        if (!settings.autoPaste || clip.isNullOrBlank()) return
        val link = PinResolver.extractLink(clip) ?: return
        if (link == lastClip || link == PinResolver.extractLink(input)) return
        lastClip = link
        if (dl is DlState.Running || batch != null) return
        tab = 0
        input = clip.trim()
        if (settings.autoFetch && PinResolver.extractLinks(input).size == 1) fetch()
    }

    fun onShared(text: String) {
        lastClip = PinResolver.extractLink(text)
        tab = 0
        input = text.trim()
        if (PinResolver.extractLinks(input).size == 1) fetch()
    }

    fun clearInput() {
        if (dl is DlState.Running || batch != null) { toast = "Download in progress"; return }
        input = ""; state = UiState.Idle; dl = DlState.None; job?.cancel()
    }

    fun redownload(link: String) { tab = 0; input = link; fetch() }

    // ---------- fetch ----------
    private suspend fun resolveRetry(link: String): PinInfo {
        cache[link]?.takeIf { System.currentTimeMillis() - it.first < 15 * 60_000L }?.let { return it.second }
        var n = 0
        while (true) {
            try {
                val info = Resolver.resolve(link, igCookie)
                cache[link] = System.currentTimeMillis() to info
                return info
            } catch (e: CancellationException) { throw e }
            catch (e: java.io.IOException) { if (++n >= 3) throw e; delay(600L * n) }
        }
    }

    private fun qualityFor(info: PinInfo): Int {
        val qs = info.qualities
        return when (settings.quality) {
            "highest" -> qs.firstOrNull() ?: 0
            "lowest" -> qs.lastOrNull() ?: 0
            else -> DeviceProfile.read(ctx).suggest(qs) ?: 0
        }
    }

    fun fetch() {
        val link = PinResolver.extractLink(input)
        if (link == null) { toast = "Paste a valid Pinterest or Instagram link first"; return }
        if (dl is DlState.Running || batch != null) { toast = "Wait for the current download to finish"; return }
        job?.cancel()
        state = UiState.Loading
        dl = DlState.None
        job = viewModelScope.launch {
            try {
                val info = resolveRetry(link)
                device = DeviceProfile.read(ctx)
                suggestedQuality = device.suggest(info.qualities)
                quality = qualityFor(info)
                selectedItems = info.items.map { it.index }.toSet()
                audioMode = false
                state = UiState.Ready(info)
                if (settings.instant) startDownload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = UiState.Error(friendly(e))
            }
        }
    }

    private fun friendly(e: Throwable): String = when (e) {
        is UnknownHostException -> "No internet connection"
        is java.net.SocketTimeoutException -> "Connection timed out. Try again."
        is java.io.IOException -> "Network problem (${e.message ?: "connection lost"}). Tap Download to retry."
        else -> e.message ?: "Something went wrong"
    }

    // ---------- selection helpers ----------
    fun toggleItem(i: Int) { selectedItems = if (i in selectedItems) selectedItems - i else selectedItems + i }
    fun selectAll(info: PinInfo) { selectedItems = info.items.map { it.index }.toSet() }
    fun selectNone() { selectedItems = emptySet() }

    private fun chosen(info: PinInfo, q: Int, audio: Boolean): List<MediaOption> =
        info.items.filter { it.index in selectedItems && (!audio || it.isVideo) }
            .map { if (!it.isVideo) it.options.first() else if (audio) it.lowest() else it.pick(q) }

    private fun sizeText(opts: List<MediaOption>): String {
        val sum = opts.sumOf { it.size.coerceAtLeast(0) }
        if (sum <= 0) return ""
        return (if (opts.any { it.estimated }) "~" else "") + fmtSize(sum)
    }

    fun chipSize(info: PinInfo, q: Int): String = sizeText(chosen(info, q, false))
    fun selectionSize(info: PinInfo): String = sizeText(chosen(info, quality, audioMode))

    // ---------- download ----------
    private fun stamp(): Long { val t = maxOf(System.currentTimeMillis(), lastStamp + 1); lastStamp = t; return t }

    private suspend fun retry(times: Int, block: suspend () -> Unit) {
        var n = 0
        while (true) {
            try { block(); return }
            catch (e: CancellationException) { throw e }
            catch (e: java.io.IOException) { if (++n >= times) throw e; delay(700) }
        }
    }

    private fun candidatesFor(item: MediaItem, q: Int, audio: Boolean): List<MediaOption> {
        if (!item.isVideo) return item.options
        val first = if (audio) item.lowest() else item.pick(q)
        return listOf(first) + item.options.filter { it != first && !it.isImage }.sortedBy { Math.abs(it.quality - first.quality) }
    }

    private suspend fun fetchOne(info: PinInfo, opt: MediaOption, audio: Boolean, dir: File, n: Int, total: Int): File {
        val ext = when {
            opt.isImage -> {
                val u = opt.url.substringBefore('?').lowercase()
                when { u.endsWith(".png") -> "png"; u.endsWith(".gif") -> "gif"; u.endsWith(".webp") -> "webp"; else -> "jpg" }
            }
            audio -> "m4a"
            else -> "mp4"
        }
        val tag = if (total > 1) "_${n + 1}" else ""
        val finalFile = File(dir, "Pinsave_${info.id}${tag}_${if (audio) "audio" else opt.label}.$ext")
        if (finalFile.exists() && finalFile.length() > 0) {      // already downloaded: instant
            dl = DlState.Running((n + 1f) / total, 0, 0, 0, n + 1, total)
            return finalFile
        }
        val work = if (audio) File(ctx.cacheDir, "tmp_${info.id}_$n.mp4") else finalFile

        var lastBytes = 0L; var lastT = System.nanoTime(); var speed = 0L
        val cb: (Long, Long) -> Unit = { d, t ->
            val now = System.nanoTime()
            if (now - lastT >= 500_000_000L) {
                val inst = ((d - lastBytes) * 1_000_000_000L / (now - lastT)).coerceAtLeast(0)
                speed = if (speed == 0L) inst else (speed * 0.6 + inst * 0.4).toLong()
                lastBytes = d; lastT = now
            }
            val frac = if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else 0f
            val overall = (n + frac) / total
            dl = DlState.Running(overall, d, t, speed, n + 1, total)
            Notifier.update(ctx, "Pinsave", "${(overall * 100).toInt()}% · ${fmtSize(speed)}/s", (overall * 100).toInt())
        }

        var out: File = work
        retry(2) {
            lastBytes = 0L; lastT = System.nanoTime(); speed = 0L
            if (opt.hls) out = HlsDownloader.download(opt, work, settings.connections, ctx.cacheDir, cb)
            else { Downloader.download(opt.url, work, settings.connections, cb); out = work }
        }
        if (audio) {
            val ok = runCatching { AudioExtractor.extract(out, finalFile) }.getOrDefault(false)
            out.delete()
            if (!ok) { finalFile.delete(); throw NoAudioException() }
            return finalFile
        }
        return out
    }

    /** Downloads the given items one by one; if a quality fails it quietly tries the next best one. */
    private suspend fun downloadItems(info: PinInfo, items: List<MediaItem>, q: Int, audio: Boolean): List<File> {
        val dir = Storage.dir(if (settings.subfolders) info.platform.replaceFirstChar { it.uppercase() } else null)
        val files = mutableListOf<File>()
        var lastErr: Throwable? = null
        for ((n, item) in items.withIndex()) {
            dl = DlState.Running(n.toFloat() / items.size, 0, 0, 0, n + 1, items.size)
            val cands = candidatesFor(item, q, audio)
            var got: File? = null
            var used: MediaOption? = null
            for ((idx, opt) in cands.withIndex()) {
                try {
                    got = fetchOne(info, opt, audio, dir, n, items.size)
                    used = opt
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NoAudioException) {
                    lastErr = e; break
                } catch (e: Throwable) {
                    lastErr = e
                    if (idx < cands.lastIndex) toast = "${opt.label} unavailable, trying ${cands[idx + 1].label}…"
                }
            }
            val f = got
            if (f != null) {
                files.add(f)
                history.add(0, HistoryItem(stamp(), info.id, info.title, item.thumb ?: info.thumb, f.path,
                    if (audio) "Audio" else (used?.label ?: ""), f.length(), audio, info.sourceUrl, info.platform))
                MediaScannerConnection.scanFile(ctx, arrayOf(f.path), null, null)
            }
        }
        store.saveHistory(history)
        if (files.isEmpty()) throw (lastErr ?: Exception("Download failed"))
        if (files.size < items.size) toast = "${files.size} of ${items.size} saved"
        return files
    }

    private fun canDownload(): Boolean {
        if (!Storage.hasAccess(ctx)) { toast = "Allow storage access first to save into /Pin"; return false }
        if (settings.wifiOnly && DeviceProfile.read(ctx).network == "Mobile data") { toast = "Wi-Fi only mode is on"; return false }
        return true
    }

    fun startDownload() {
        val info = (state as? UiState.Ready)?.info ?: return
        if (dl is DlState.Running || batch != null || !canDownload()) return
        val sel = info.items.filter { it.index in selectedItems }
        if (sel.isEmpty()) { toast = "Select at least one item"; return }
        val audio = audioMode && sel.any { it.isVideo }
        val work = if (audio) sel.filter { it.isVideo } else sel

        dl = DlState.Running(0f, 0, 0, 0, 1, work.size)
        Notifier.start(ctx)
        dlJob = viewModelScope.launch {
            try {
                val files = downloadItems(info, work, quality, audio)
                dl = DlState.Done(files.map { it.path }, audio)
                Notifier.done(ctx, "Saved to Pin", if (files.size == 1) files[0].name else "${files.size} files saved")
            } catch (e: CancellationException) {
                dl = DlState.None
                throw e
            } catch (e: Throwable) {
                dl = DlState.Failed(friendly(e))
            } finally {
                Notifier.stop(ctx)
            }
        }
    }

    fun cancelDownload() { dlJob?.cancel(); dl = DlState.None; Notifier.stop(ctx) }

    // ---------- batch queue: many links, one tap ----------
    fun startBatch() {
        val links = PinResolver.extractLinks(input)
        if (links.size < 2 || dl is DlState.Running || batch != null || !canDownload()) return
        batch = BatchState(links.size, 1, 0, 0)
        state = UiState.Idle
        dl = DlState.None
        Notifier.start(ctx)
        batchJob = viewModelScope.launch {
            var ok = 0; var bad = 0
            try {
                for ((i, link) in links.withIndex()) {
                    batch = BatchState(links.size, i + 1, ok, bad)
                    try {
                        val info = resolveRetry(link)
                        downloadItems(info, info.items, qualityFor(info), false)
                        ok++
                    } catch (e: CancellationException) { throw e }
                    catch (e: Throwable) { bad++ }
                }
                toast = "Batch done: $ok saved, $bad failed"
                input = ""
            } catch (e: CancellationException) {
                toast = "Batch cancelled"
                throw e
            } finally {
                batch = null; dl = DlState.None; Notifier.stop(ctx)
            }
        }
    }

    fun cancelBatch() { batchJob?.cancel() }

    // ---------- history ----------
    fun removeHistory(item: HistoryItem, deleteFile: Boolean) {
        if (deleteFile) runCatching { File(item.path).delete() }
        history.remove(item); store.saveHistory(history)
    }

    fun clearHistory() { history.clear(); store.saveHistory(history) }
}
