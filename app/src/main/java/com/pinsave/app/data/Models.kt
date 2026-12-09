package com.pinsave.app.data

data class MediaOption(
    val url: String,
    val width: Int,
    val height: Int,
    val size: Long = -1,
    val isImage: Boolean = false,
    val hls: Boolean = false,
    val estimated: Boolean = false,
    val segments: List<String> = emptyList(),
    val initUrl: String? = null,
    val duration: Double = 0.0
) {
    val quality: Int get() = if (isImage) 0 else (minOf(width, height).takeIf { it > 0 } ?: maxOf(width, height))
    val label: String get() = if (isImage) "Image" else if (quality <= 0) "HD" else "${quality}p"
    val sizeLabel: String get() = fmtSize(size).let { if (it.isBlank()) "" else if (estimated) "~$it" else it }
}

/** One photo or video inside a post (a post can hold many). */
data class MediaItem(val index: Int, val thumb: String?, val options: List<MediaOption>) {
    val isVideo: Boolean get() = options.any { !it.isImage }
    private fun videos() = options.filter { !it.isImage }
    fun pick(q: Int): MediaOption {
        val v = videos()
        if (v.isEmpty()) return options.first()
        return v.filter { it.quality <= q }.maxByOrNull { it.quality } ?: v.minByOrNull { it.quality }!!
    }
    fun lowest(): MediaOption = videos().minByOrNull { it.quality } ?: options.first()
}

data class PinInfo(
    val id: String,
    val sourceUrl: String,
    val title: String,
    val thumb: String?,
    val items: List<MediaItem>,
    val platform: String = "pinterest",
    val author: String = ""
) {
    val qualities: List<Int> get() = items.flatMap { it.options.filter { o -> !o.isImage }.map { o -> o.quality } }.distinct().sortedDescending()
    val hasVideo: Boolean get() = qualities.isNotEmpty()
}

data class HistoryItem(
    val time: Long,
    val pinId: String,
    val title: String,
    val thumb: String?,
    val path: String,
    val label: String,
    val size: Long,
    val audio: Boolean,
    val sourceUrl: String,
    val platform: String = "pinterest"
)

data class AppSettings(
    val autoPaste: Boolean = true,
    val autoFetch: Boolean = true,
    val instant: Boolean = false,
    val connections: Int = 8,
    val quality: String = "auto",   // auto | highest | lowest
    val theme: String = "system",   // system | light | dark
    val wifiOnly: Boolean = false,
    val subfolders: Boolean = false
)

fun fmtSize(b: Long): String = when {
    b <= 0 -> ""
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${b / 1024} KB"
    b < 1024L * 1024 * 1024 -> String.format("%.1f MB", b / 1048576.0)
    else -> String.format("%.2f GB", b / 1073741824.0)
}
