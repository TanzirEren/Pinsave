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
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Multi-connection (segmented) downloader: splits the file into N ranges and pulls them in parallel. */
object Downloader {
    private val client get() = PinResolver.client

    suspend fun download(url: String, dest: File, connections: Int, onProgress: (done: Long, total: Long) -> Unit) =
        withContext(Dispatchers.IO) {
            val (total, ranges) = probe(url)
            val tmp = File(dest.parentFile, dest.name + ".part")
            if (tmp.exists()) tmp.delete()
            try {
                if (!ranges || total < 1_000_000L || connections <= 1) single(url, tmp, total, onProgress)
                else multi(url, tmp, total, connections, onProgress)
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) { tmp.copyTo(dest, true); tmp.delete() }
            } catch (e: Throwable) {
                tmp.delete(); throw e
            }
        }

    private fun probe(url: String): Pair<Long, Boolean> {
        runCatching {
            client.newCall(PinResolver.cdn(url).header("Range", "bytes=0-0").build()).execute().use { r ->
                if (r.code == 206) {
                    val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
                    if (total > 0) return total to true
                }
            }
        }
        client.newCall(PinResolver.cdn(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Server refused the download (HTTP ${r.code})")
            return (r.header("Content-Length")?.toLongOrNull() ?: -1L) to false
        }
    }

    private suspend fun single(url: String, tmp: File, total: Long, onProgress: (Long, Long) -> Unit) {
        val req = PinResolver.cdn(url).build()
        val call = client.newCall(req)
        val h = coroutineContext.job.invokeOnCompletion { if (it != null) call.cancel() }
        try {
            call.execute().use { r ->
                if (!r.isSuccessful) throw IOException("Server returned HTTP ${r.code}")
                val t = if (total > 0) total else (r.body?.contentLength() ?: -1L)
                var done = 0L; var lastTick = 0L
                r.body!!.byteStream().use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            coroutineContext.ensureActive()
                            val now = System.nanoTime()
                            if (now - lastTick > 120_000_000L) { onProgress(done, t); lastTick = now }
                        }
                    }
                }
                onProgress(done, if (t > 0) t else done)
            }
        } finally { h.dispose() }
    }

    private suspend fun multi(url: String, tmp: File, total: Long, conns: Int, onProgress: (Long, Long) -> Unit) = coroutineScope {
        RandomAccessFile(tmp, "rw").use { it.setLength(total) }
        val done = AtomicLong(0)
        val chunk = maxOf(512L * 1024, total / (conns * 4))
        val count = ((total + chunk - 1) / chunk).toInt()
        val next = AtomicInteger(0)
        val ticker = launch { while (isActive) { onProgress(done.get(), total); delay(120) } }
        // workers pull small chunks from a shared queue, so fast connections never sit idle
        (0 until conns).map {
            async {
                while (true) {
                    val i = next.getAndIncrement()
                    if (i >= count) break
                    val s = i * chunk
                    fetchRange(url, tmp, s, minOf(total - 1, s + chunk - 1), done)
                }
            }
        }.awaitAll()
        ticker.cancel()
        onProgress(total, total)
    }

    private suspend fun fetchRange(url: String, file: File, start: Long, end: Long, done: AtomicLong) {
        var pos = start
        var attempts = 0
        while (pos <= end) {
            try {
                val req = PinResolver.cdn(url).header("Range", "bytes=$pos-$end").build()
                val call = client.newCall(req)
                val h = coroutineContext.job.invokeOnCompletion { if (it != null) call.cancel() }
                try {
                    call.execute().use { r ->
                        if (r.code != 206) throw IOException("HTTP ${r.code}")
                        RandomAccessFile(file, "rw").use { raf ->
                            raf.seek(pos)
                            val buf = ByteArray(64 * 1024)
                            val src = r.body!!.byteStream()
                            while (true) {
                                val n = src.read(buf); if (n < 0) break
                                raf.write(buf, 0, n); pos += n; done.addAndGet(n.toLong())
                                coroutineContext.ensureActive()
                            }
                        }
                    }
                } finally { h.dispose() }
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                if (++attempts > 3) throw e
                delay(500)
            }
        }
    }
}
