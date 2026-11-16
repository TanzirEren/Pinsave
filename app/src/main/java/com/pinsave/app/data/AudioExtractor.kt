package com.pinsave.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Copies the AAC audio track out of an MP4 into an .m4a file (no re-encoding, instant). */
object AudioExtractor {
    fun extract(src: File, dst: File): Boolean {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(src.path)
            var idx = -1
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { idx = i; break }
            }
            if (idx < 0) return false
            ex.selectTrack(idx)
            val mux = MediaMuxer(dst.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val track = mux.addTrack(ex.getTrackFormat(idx))
            mux.start()
            val buf = ByteBuffer.allocate(1 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                buf.clear()
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, n, ex.sampleTime, flags)
                mux.writeSampleData(track, buf, info)
                ex.advance()
            }
            mux.stop(); mux.release()
            return true
        } finally {
            ex.release()
        }
    }
}
