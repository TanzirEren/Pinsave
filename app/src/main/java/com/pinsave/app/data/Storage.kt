package com.pinsave.app.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File

object Storage {
    const val FOLDER = "Pin"
    const val PATH = "/storage/emulated/0/Pin"

    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun dir(sub: String? = null): File {
        val base = File(Environment.getExternalStorageDirectory(), FOLDER)
        return (if (sub.isNullOrBlank()) base else File(base, sub)).also { it.mkdirs() }
    }

    fun folderSize(): Long = runCatching {
        File(Environment.getExternalStorageDirectory(), FOLDER).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }.getOrDefault(0L)

    fun shareMany(ctx: Context, paths: List<String>) {
        if (paths.size == 1) return share(ctx, paths[0])
        val uris = ArrayList(paths.map { uri(ctx, it) })
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val clip = android.content.ClipData.newRawUri("", uris[0])
        for (k in 1 until uris.size) clip.addItem(android.content.ClipData.Item(uris[k]))
        i.clipData = clip
        runCatching { ctx.startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun allFilesIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))

    private fun mime(path: String) = when (path.substringAfterLast('.').lowercase()) {
        "mp4" -> "video/mp4"; "m4a" -> "audio/mp4"; "gif" -> "image/gif"; "png" -> "image/png"; else -> "image/jpeg"
    }

    private fun uri(ctx: Context, path: String) = FileProvider.getUriForFile(ctx, ctx.packageName + ".provider", File(path))

    fun open(ctx: Context, path: String) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri(ctx, path), mime(path))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }
    }

    fun share(ctx: Context, path: String) {
        val i = Intent(Intent.ACTION_SEND).setType(mime(path)).putExtra(Intent.EXTRA_STREAM, uri(ctx, path))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { ctx.startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
