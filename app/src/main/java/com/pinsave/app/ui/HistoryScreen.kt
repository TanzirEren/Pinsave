package com.pinsave.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pinsave.app.R
import com.pinsave.app.data.HistoryItem
import com.pinsave.app.data.Storage
import com.pinsave.app.data.fmtSize
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var confirmClear by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<HistoryItem?>(null) }

    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp).padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("History", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = cs.primary)
                Text("${vm.history.size} saved", fontSize = 13.sp, color = cs.onSurfaceVariant)
            }
            if (vm.history.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Clear all") }
        }
        Spacer(Modifier.height(12.dp))

        if (vm.history.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(bottom = 120.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(84.dp).background(cs.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_history), null, tint = cs.primary, modifier = Modifier.size(40.dp))
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("Nothing here yet", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("Your downloads will show up here", color = cs.onSurfaceVariant, fontSize = 14.sp)
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 130.dp)) {
                items(vm.history, key = { it.time }) { item ->
                    HistoryRow(item, onRedownload = { vm.redownload(item.sourceUrl) }, onDelete = { target = item })
                }
            }
        }
    }

    target?.let { item ->
        AlertDialog(
            onDismissRequest = { target = null },
            title = { Text("Remove from history?") },
            text = { Text("You can also delete the saved file from your phone.") },
            confirmButton = { TextButton(onClick = { vm.removeHistory(item, true); target = null }) { Text("Delete file too") } },
            dismissButton = { TextButton(onClick = { vm.removeHistory(item, false); target = null }) { Text("List only") } }
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?") },
            text = { Text("Files already saved in the Pin folder are kept.") },
            confirmButton = { TextButton(onClick = { vm.clearHistory(); confirmClear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun HistoryRow(item: HistoryItem, onRedownload: () -> Unit, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val exists = remember(item.path) { File(item.path).exists() }
    val date = remember(item.time) { SimpleDateFormat("d MMM · h:mm a", Locale.getDefault()).format(Date(item.time)) }

    Surface(shape = RoundedCornerShape(26.dp), color = cs.surface, shadowElevation = 2.dp) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(76.dp).clip(RoundedCornerShape(18.dp)).background(cs.primaryContainer)
                    .clickable(enabled = exists) { Storage.open(ctx, item.path) },
                contentAlignment = Alignment.Center
            ) {
                if (item.audio || item.thumb == null) Icon(painterResource(if (item.audio) R.drawable.ic_music else R.drawable.ic_video), null, tint = cs.primary)
                else AsyncImage(item.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (exists && !item.audio) Icon(painterResource(R.drawable.ic_play), null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(item.label, fmtSize(item.size)).filter { it.isNotBlank() }.joinToString(" · "), fontSize = 12.sp, color = cs.primary, fontWeight = FontWeight.Medium)
                Text(if (exists) date else "File missing · $date", fontSize = 11.sp, color = if (exists) cs.onSurfaceVariant else cs.error)
            }
            Column {
                if (exists) IconButton(onClick = { Storage.share(ctx, item.path) }, Modifier.size(36.dp)) {
                    Icon(painterResource(R.drawable.ic_share), "Share", tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                } else IconButton(onClick = onRedownload, Modifier.size(36.dp)) {
                    Icon(painterResource(R.drawable.ic_download), "Download again", tint = cs.primary, modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onDelete, Modifier.size(36.dp)) {
                    Icon(painterResource(R.drawable.ic_delete), "Delete", tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}
