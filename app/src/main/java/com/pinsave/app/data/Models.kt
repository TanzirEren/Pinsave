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
    val sizeLabel: String get() = fmtSize(size).let { if (it.isBlank()) "" else if (estimated) "~$it" else it }
    val quality: Int get() = if (isImage) 0 else (minOf(width, height).takeIf { it > 0 } ?: height)
    val label: String get() = if (isImage) "Image" else "${quality}p"
}

data class PinInfo(
    val id: String,
    val sourceUrl: String,
    val title: String,
    val thumb: String?,
    val options: List<MediaOption>
)

data class HistoryItem(
    val time: Long,
    val pinId: String,
    val title: String,
    val thumb: String?,
    val path: String,
    val label: String,
    val size: Long,
    val audio: Boolean,
    val sourceUrl: String
)

data class AppSettings(
    val autoPaste: Boolean = true,
    val autoFetch: Boolean = true,
    val instant: Boolean = false,
    val connections: Int = 8,
    val quality: String = "auto",   // auto | highest | lowest
    val theme: String = "system"    // system | light | dark
)

fun fmtSize(b: Long): String = when {
    b <= 0 -> ""
    b < 1024 * 1024 -> "${b / 1024} KB"
    else -> String.format("%.1f MB", b / 1048576.0)
}
