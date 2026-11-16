package com.pinsave.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Downloads an HLS stream: all segments in parallel, joined, then remuxed into a normal .mp4. */
object HlsDownloader {
    suspend fun download(
        opt: MediaOption, dest: File, connections: Int, cacheDir: File,
        onProgress: (done: Long, total: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val work = File(cacheDir, "hls_${System.nanoTime()}").also { it.mkdirs() }
        val ts = File(work, "all.ts")
        try {
            val urls = listOfNotNull(opt.initUrl) + opt.segments
            val total = urls.size
            val bytes = AtomicLong(0)
            val segs = AtomicInteger(0)
            val sem = Semaphore(connections.coerceIn(2, 16))

            coroutineScope {
                val ticker = launch {
                    while (isActive) {
                        val d = bytes.get(); val s = segs.get()
                        val est = if (s > 0) maxOf(d, d * total / s) else maxOf(opt.size, d + 1_000_000L)
                        onProgress(d, est)
                        delay(150)
                    }
                }
                urls.mapIndexed { i, u ->
                    async {
                        sem.withPermit {
                            fetchSeg(u, File(work, "s$i")) { bytes.addAndGet(it) }
                            segs.incrementAndGet()
                        }
                    }
                }.awaitAll()
                ticker.cancel()
            }
            coroutineContext.ensureActive()

            ts.outputStream().buffered().use { out ->
                for (i in urls.indices) {
                    val s = File(work, "s$i")
                    s.inputStream().use { it.copyTo(out) }
                    s.delete()
                }
            }
            onProgress(bytes.get(), bytes.get())
            dest.parentFile?.mkdirs()
            if (dest.exists()) dest.delete()
            try {
                Remuxer.toMp4(ts, dest)
                dest
            } catch (e: Exception) {
                // Device can't remux: keep the raw transport stream so the user still gets the video
                dest.delete()
                val raw = File(dest.parentFile, dest.nameWithoutExtension + ".ts")
                ts.copyTo(raw, true)
                raw
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private suspend fun fetchSeg(url: String, f: File, onBytes: (Long) -> Unit) {
        var attempt = 0
        while (true) {
            var got = 0L
            try {
                val call = PinResolver.client.newCall(PinResolver.cdn(url).build())
                val h = coroutineContext.job.invokeOnCompletion { if (it != null) call.cancel() }
                try {
                    call.execute().use { r ->
                        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                        r.body!!.byteStream().use { inp ->
                            f.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = inp.read(buf); if (n < 0) break
                                    out.write(buf, 0, n); got += n; onBytes(n.toLong())
                                }
                            }
                        }
                    }
                    return
                } finally { h.dispose() }
            } catch (e: IOException) {
                onBytes(-got)
                coroutineContext.ensureActive()
                if (++attempt >= 4) throw e
                delay(400L * attempt)
            }
        }
    }
}
