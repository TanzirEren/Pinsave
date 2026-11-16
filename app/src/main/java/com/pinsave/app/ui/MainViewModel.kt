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
        else -> e.message ?: "Something went wrong"
    }

    // ---------- download ----------
    fun startDownload() {
        val info = (state as? UiState.Ready)?.info ?: return
        if (dl is DlState.Running) return
        if (!Storage.hasAccess(ctx)) { toast = "Allow storage access first to save into /Pin"; return }

        val vids = info.options.filter { !it.isImage }
        val opt = if (audioMode) (vids.minByOrNull { it.quality } ?: info.options.first())
        else (selected ?: info.options.first())
        val dir = Storage.dir()
        val ext = when {
            opt.isImage -> when { opt.url.contains(".gif") -> "gif"; opt.url.contains(".png") -> "png"; else -> "jpg" }
            audioMode -> "m4a"
            else -> "mp4"
        }
        val name = "Pinsave_${info.id}_${if (audioMode) "audio" else opt.label}.$ext"
        val finalFile = File(dir, name)

        dl = DlState.Running(0f, 0, opt.size, 0)
        Notifier.start(ctx)
        dlJob = viewModelScope.launch {
            try {
                val target = if (audioMode) File(ctx.cacheDir, "tmp_${info.id}.mp4") else finalFile
                var lastBytes = 0L; var lastT = System.nanoTime(); var speed = 0L
                Downloader.download(opt.url, target, settings.connections) { d, t ->
                    val now = System.nanoTime()
                    if (now - lastT >= 500_000_000L) {
                        val inst = ((d - lastBytes) * 1_000_000_000L / (now - lastT))
                        speed = if (speed == 0L) inst else (speed * 0.6 + inst * 0.4).toLong()
                        lastBytes = d; lastT = now
                    }
                    val p = if (t > 0) (d.toFloat() / t).coerceIn(0f, 1f) else 0f
                    dl = DlState.Running(p, d, t, speed)
                    Notifier.update(ctx, "Pinsave", "${(p * 100).toInt()}% · ${fmtSize(speed)}/s", (p * 100).toInt())
                }
                if (audioMode) {
                    val ok = AudioExtractor.extract(target, finalFile)
                    target.delete()
                    if (!ok) { finalFile.delete(); throw IllegalStateException("This video has no audio track") }
                }
                MediaScannerConnection.scanFile(ctx, arrayOf(finalFile.path), null, null)
                history.add(0, HistoryItem(System.currentTimeMillis(), info.id, info.title, info.thumb, finalFile.path,
                    if (audioMode) "Audio" else opt.label, finalFile.length(), audioMode, info.sourceUrl))
                store.saveHistory(history)
                dl = DlState.Done(finalFile.path, audioMode)
                Notifier.done(ctx, "Saved to Pin", name)
            } catch (e: CancellationException) {
                dl = DlState.None
                throw e
            } catch (e: Exception) {
                dl = DlState.Failed(friendly(e))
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
