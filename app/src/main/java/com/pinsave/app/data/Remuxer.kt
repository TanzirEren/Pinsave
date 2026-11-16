package com.pinsave.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Re-wraps a MPEG-TS / fragmented-MP4 file into a normal .mp4 without re-encoding. */
object Remuxer {
    fun toMp4(src: File, dst: File) {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        try {
            ex.setDataSource(src.path)
            mux = MediaMuxer(dst.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val map = HashMap<Int, Int>()
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    ex.selectTrack(i)
                    map[i] = mux.addTrack(f)
                }
            }
            if (map.isEmpty()) throw IOException("No media tracks found")
            mux.start()
            val buf = ByteBuffer.allocate(4 shl 20)
            val info = MediaCodec.BufferInfo()
            var base = -1L
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val t = ex.sampleTime
                if (base < 0) base = t
                val track = map[ex.sampleTrackIndex]
                if (track != null) {
                    val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    info.set(0, n, (t - base).coerceAtLeast(0), flags)
                    mux.writeSampleData(track, buf, info)
                }
                ex.advance()
            }
            mux.stop()
        } finally {
            runCatching { mux?.release() }
            ex.release()
        }
    }
}
