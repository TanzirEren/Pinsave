package com.pinsave.app.ui

import android.app.Application
import android.media.MediaScannerConnection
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
    data class Running(val progress: Float, val done: Long, val total: Long, val speed: Long) : DlState
    data class Done(val path: String, val audio: Boolean) : DlState
    data class Failed(val msg: String) : DlState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    private val store = Store(ctx)

    var tab by mutableStateOf(0)
    var input by mutableStateOf("")
    var state by mutableStateOf<UiState>(UiState.Idle)
    var selected by mutableStateOf<MediaOption?>(null)
    var suggested by mutableStateOf<MediaOption?>(null)
    var audioMode by mutableStateOf(false)
    var dl by mutableStateOf<DlState>(DlState.None)
    var toast by mutableStateOf<String?>(null)
    var device by mutableStateOf(DeviceProfile.read(ctx))
    var settings by mutableStateOf(store.loadSettings())
    val history = mutableStateListOf<HistoryItem>().apply { addAll(store.loadHistory()) }

    private var job: Job? = null      // fetch job
    private var dlJob: Job? = null     // download job
    private var lastClip: String? = null

    fun updateSettings(s: AppSettings) { settings = s; store.saveSettings(s) }

    // ---------- link input ----------
    fun paste(clip: String?) {
        if (clip.isNullOrBlank()) { toast = "Clipboard is empty"; return }
        input = clip.trim()
        if (PinResolver.extractLink(input) == null) { toast = "No Pinterest link in clipboard"; return }
        fetch()
    }

    fun onClipboard(clip: String?) {
        if (!settings.autoPaste || clip.isNullOrBlank()) return
        val link = PinResolver.extractLink(clip) ?: return
        if (link == lastClip || link == PinResolver.extractLink(input)) return
        lastClip = link
        if (dl is DlState.Running) return
        tab = 0
        input = link
        if (settings.autoFetch) fetch()
    }

    fun onShared(text: String) {
        val link = PinResolver.extractLink(text)
        lastClip = link
        tab = 0
        input = link ?: text
        fetch()
    }

    fun clearInput() {
        if (dl is DlState.Running) { toast = "Download in progress"; return }
        input = ""; state = UiState.Idle; dl = DlState.None; selected = null; job?.cancel()
    }

    fun redownload(link: String) { tab = 0; input = link; fetch() }

    // ---------- fetch ----------
    fun fetch() {
        if (PinResolver.extractLink(input) == null) { toast = "Paste a valid Pinterest link first"; return }
        if (dl is DlState.Running) { toast = "Wait for the current download to finish"; return }
        job?.cancel()
        state = UiState.Loading
        dl = DlState.None
        job = viewModelScope.launch {
            try {
                val info = PinResolver.resolve(input)
                device = DeviceProfile.read(ctx)
                suggested = device.suggest(info.options)
                val vids = info.options.filter { !it.isImage }
                selected = when (settings.quality) {
                    "highest" -> vids.maxByOrNull { it.quality } ?: info.options.first()
                    "lowest" -> vids.minByOrNull { it.quality } ?: info.options.first()
                    else -> suggested ?: info.options.first()
                }
                audioMode = false
                state = UiState.Ready(info)
                if (settings.instant) startDownload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = UiState.Error(friendly(e))
            }
        }
    }

    private fun friendly(e: Exception) = when (e) {
        is UnknownHostException -> "No internet connection"
        is java.net.SocketTimeoutException -> "Connection timed out. Try again."
        is java.io.IOException -> "Network problem (${e.message ?: "connection lost"}). Tap Download to retry."
        else -> e.message ?: "Something went wrong"
    }

    // ---------- download ----------
    private class NoAudioException : Exception("This video has no audio track")

    private suspend fun retry(times: Int, block: suspend () -> Unit) {
        var n = 0
        while (true) {
            try { block(); return }
            catch (e: CancellationException) { throw e }
            catch (e: java.io.IOException) { if (++n >= times) throw e; delay(700) }
        }
    }

    private suspend fun fetchOne(info: PinInfo, opt: MediaOption, audio: Boolean, dir: File): File {
        val ext = when {
            opt.isImage -> when { opt.url.contains(".gif") -> "gif"; opt.url.contains(".png") -> "png"; else -> "jpg" }
            audio -> "m4a"
            else -> "mp4"
        }
        val finalFile = File(dir, "Pinsave_${info.id}_${if (audio) "audio" else opt.label}.$ext")
        val work = if (audio) File(ctx.cacheDir, "tmp_${info.id}.mp4") else finalFile

        var lastBytes = 0L; var lastT = System.nanoTime(); var speed = 0L
        val cb: (Long, Long) -> Unit = { d, t ->
            val now = System.nanoTime()
            if (now - lastT >= 500_000_000L) {
                val inst = ((d - lastBytes) * 1_000_000_000L / (now - lastT)).coerceAtLeast(0)
                speed = if (speed == 0L) inst else (speed * 0.6 + inst * 0.4).toLong()
                lastBytes = d; lastT = now
            }
            val p = if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else 0f
            dl = DlState.Running(p, d, t, speed)
            Notifier.update(ctx, "Pinsave", "${(p * 100).toInt()}% · ${fmtSize(speed)}/s", (p * 100).toInt())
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

    fun startDownload() {
        val info = (state as? UiState.Ready)?.info ?: return
        if (dl is DlState.Running) return
        if (!Storage.hasAccess(ctx)) { toast = "Allow storage access first to save into /Pin"; return }

        val audio = audioMode
        val vids = info.options.filter { !it.isImage }
        val first = if (audio) (vids.minByOrNull { it.quality } ?: info.options.first()) else (selected ?: info.options.first())
        // if the chosen quality fails, quietly try the others (closest quality first)
        val rest = info.options.filter { it != first }.sortedBy { if (audio) it.quality else Math.abs(it.quality - first.quality) }
        val candidates = listOf(first) + rest
        val dir = Storage.dir()

        dl = DlState.Running(0f, 0, first.size, 0)
        Notifier.start(ctx)
        dlJob = viewModelScope.launch {
            try {
                var lastErr: Exception? = null
                var result: File? = null
                var usedLabel = ""
                for ((idx, opt) in candidates.withIndex()) {
                    try {
                        result = fetchOne(info, opt, audio, dir)
                        usedLabel = if (audio) "Audio" else opt.label
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NoAudioException) {
                        lastErr = e; break
                    } catch (e: Exception) {
                        lastErr = e
                        if (idx < candidates.lastIndex) {
                            toast = "${opt.label} unavailable, trying ${candidates[idx + 1].label}…"
                            dl = DlState.Running(0f, 0, candidates[idx + 1].size, 0)
                        }
                    }
                }
                val f = result
                if (f != null) {
                    MediaScannerConnection.scanFile(ctx, arrayOf(f.path), null, null)
                    history.add(0, HistoryItem(System.currentTimeMillis(), info.id, info.title, info.thumb, f.path,
                        usedLabel, f.length(), audio, info.sourceUrl))
                    store.saveHistory(history)
                    dl = DlState.Done(f.path, audio)
                    Notifier.done(ctx, "Saved to Pin", f.name)
                } else {
                    dl = DlState.Failed(friendly(lastErr ?: Exception("Download failed")))
                }
            } catch (e: CancellationException) {
                dl = DlState.None
                throw e
            } finally {
                Notifier.stop(ctx)
            }
        }
    }

    fun cancelDownload() { dlJob?.cancel(); dl = DlState.None; Notifier.stop(ctx) }

    // ---------- history ----------
    fun removeHistory(item: HistoryItem, deleteFile: Boolean) {
        if (deleteFile) runCatching { File(item.path).delete() }
        history.remove(item); store.saveHistory(history)
    }

    fun clearHistory() { history.clear(); store.saveHistory(history) }
}
