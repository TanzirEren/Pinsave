package com.pinsave.app.ui

import android.content.ClipboardManager
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.pinsave.app.R
import com.pinsave.app.data.*

private fun clipText(ctx: android.content.Context): String? = runCatching {
    ctx.getSystemService(ClipboardManager::class.java).primaryClip
        ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
}.getOrNull()

@Composable
fun HomeScreen(vm: MainViewModel, hasStorage: Boolean, onGrant: () -> Unit) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 130.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // header
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.Image(painterResource(R.drawable.logo), null, Modifier.size(46.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Pinsave", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                Text("Pinterest videos, saved fast", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        LinkCard(vm, onPaste = { vm.paste(clipText(ctx)) })

        AnimatedVisibility(!hasStorage, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_folder), null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Storage access needed", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("To save into ${Storage.PATH}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                    }
                    Button(onClick = onGrant, shape = CircleShape) { Text("Allow") }
                }
            }
        }

        AnimatedContent(
            targetState = vm.state,
            transitionSpec = { (fadeIn(tween(300)) + slideInVertically { it / 8 }) togetherWith fadeOut(tween(150)) },
            contentKey = { it::class },
            label = "state"
        ) { st ->
            when (st) {
                UiState.Idle -> HowTo()
                UiState.Loading -> LoadingCard()
                is UiState.Error -> ErrorCard(st.msg) { vm.fetch() }
                is UiState.Ready -> ResultCard(vm, st.info)
            }
        }
    }
}

@Composable
private fun LinkCard(vm: MainViewModel, onPaste: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val hasLink = PinResolver.extractLink(vm.input) != null
    val scale by animateFloatAsState(if (hasLink) 1f else 0.985f, spring(dampingRatio = 0.4f, stiffness = 300f), label = "bump")
    val border by animateColorAsState(if (hasLink) cs.primary else cs.outline.copy(alpha = 0.6f), label = "border")
    val pulse = rememberInfiniteTransition(label = "pulse")
    val ps by pulse.animateFloat(1f, 1.07f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "ps")

    Surface(
        Modifier.fillMaxWidth().scale(scale),
        shape = RoundedCornerShape(32.dp), color = cs.surface, shadowElevation = 4.dp,
        border = BorderStroke(if (hasLink) 2.dp else 1.dp, border)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_link), null, tint = if (hasLink) cs.primary else cs.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                BasicTextField(
                    value = vm.input, onValueChange = { vm.input = it },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = cs.onSurface, fontSize = 15.sp),
                    cursorBrush = SolidColor(cs.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { vm.fetch() }),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (vm.input.isEmpty()) Text("Paste Pinterest link…", color = cs.onSurfaceVariant.copy(alpha = 0.7f), fontSize = 15.sp)
                            inner()
                        }
                    }
                )
                AnimatedVisibility(vm.input.isNotEmpty(), enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                    IconButton(onClick = { vm.clearInput() }, Modifier.size(32.dp)) {
                        Icon(painterResource(R.drawable.ic_close), "Clear", tint = cs.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(
                    onClick = onPaste, shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer),
                    modifier = Modifier.height(52.dp).scale(if (vm.input.isEmpty()) ps else 1f)
                ) {
                    Icon(painterResource(R.drawable.ic_paste), null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp)); Text("Paste", fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { vm.fetch() }, enabled = hasLink, shape = CircleShape,
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("Get video", fontWeight = FontWeight.Bold, fontSize = 16.sp) }
            }
        }
    }
}

@Composable
private fun HowTo() {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = cs.surface.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("How it works", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            listOf(
                "Open a pin in Pinterest and tap Share → Copy link (or share straight to Pinsave)",
                "Pinsave picks up the link automatically",
                "Choose quality or audio-only, then tap Download"
            ).forEachIndexed { i, t ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(26.dp).background(cs.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", color = cs.onPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(t, fontSize = 14.sp, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun LoadingCard() {
    val t = rememberInfiniteTransition(label = "load")
    val a by t.animateFloat(0.35f, 0.9f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16 / 10f).clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = a * 0.25f)))
        Box(Modifier.fillMaxWidth(0.7f).height(18.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = a * 0.25f)))
        Box(Modifier.fillMaxWidth(0.4f).height(14.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = a * 0.2f)))
    }
}

@Composable
private fun ErrorCard(msg: String, onRetry: () -> Unit) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Couldn't get this video", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
            Text(msg, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
            OutlinedButton(onClick = onRetry, shape = CircleShape) { Text("Try again") }
        }
    }
}

@Composable
private fun ResultCard(vm: MainViewModel, info: PinInfo) {
    val cs = MaterialTheme.colorScheme
    val dl = vm.dl
    val vids = info.options.filter { !it.isImage }
    val hasVideo = vids.isNotEmpty()

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = cs.surface, shadowElevation = 3.dp) {
            Column {
                Box(Modifier.fillMaxWidth().aspectRatio(16 / 10f).background(cs.primaryContainer)) {
                    AsyncImage(info.thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (hasVideo) Box(
                        Modifier.align(Alignment.Center).size(56.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Icon(painterResource(R.drawable.ic_play), null, tint = Color.White, modifier = Modifier.size(30.dp)) }
                }
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(info.title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    vm.suggested?.takeIf { hasVideo }?.let { s ->
                        Surface(shape = CircleShape, color = cs.primaryContainer) {
                            Text("★ Best for your phone: ${s.label}", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.onPrimaryContainer)
                        }
                        Text(vm.device.summary, fontSize = 12.sp, color = cs.onSurfaceVariant)
                    }
                }
            }
        }

        if (hasVideo) {
            ModeToggle(vm.audioMode) { if (dl !is DlState.Running) vm.audioMode = it }
            AnimatedContent(vm.audioMode, label = "mode", transitionSpec = { fadeIn() + scaleIn(initialScale = 0.96f) togetherWith fadeOut() }) { audio ->
                if (audio) {
                    Surface(shape = RoundedCornerShape(22.dp), color = cs.surface.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.ic_music), null, tint = cs.primary)
                            Spacer(Modifier.width(12.dp))
                            Text("Audio is extracted from the video as an .m4a file (AAC, no quality loss).", fontSize = 13.sp, color = cs.onSurfaceVariant)
                        }
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(vids) { o ->
                            QualityChip(o, vm.selected == o, vm.suggested == o) { if (dl !is DlState.Running) vm.selected = o }
                        }
                    }
                }
            }
        }

        DownloadArea(vm, dl, info)
    }
}

@Composable
private fun ModeToggle(audio: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(cs.surfaceVariant, CircleShape).padding(4.dp)) {
        listOf(false to ("Video" to R.drawable.ic_video), true to ("Audio" to R.drawable.ic_music)).forEach { (isAudio, pair) ->
            val sel = audio == isAudio
            val bg by animateColorAsState(if (sel) cs.primary else Color.Transparent, label = "seg")
            val fg by animateColorAsState(if (sel) cs.onPrimary else cs.onSurfaceVariant, label = "segfg")
            Row(
                Modifier.weight(1f).height(44.dp).background(bg, CircleShape).clip(CircleShape).clickable { onChange(isAudio) },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(pair.second), null, tint = fg, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(pair.first, color = fg, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun QualityChip(o: MediaOption, selected: Boolean, recommended: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) cs.primary else cs.surface, label = "chip")
    val fg by animateColorAsState(if (selected) cs.onPrimary else cs.onSurface, label = "chipfg")
    val scale by animateFloatAsState(if (selected) 1.05f else 1f, spring(dampingRatio = 0.5f), label = "chipscale")
    Column(
        Modifier.scale(scale).clip(RoundedCornerShape(22.dp)).background(bg)
            .border(1.dp, if (selected) cs.primary else cs.outline, RoundedCornerShape(22.dp))
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(o.label, color = fg, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text(o.sizeLabel.ifBlank { "—" }, color = fg.copy(alpha = 0.8f), fontSize = 12.sp)
        if (recommended) Text("★ Best", color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DownloadArea(vm: MainViewModel, dl: DlState, info: PinInfo) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    AnimatedContent(dl, contentKey = { it::class }, label = "dl",
        transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.92f)) togetherWith fadeOut() }) { d ->
        when (d) {
            is DlState.None, is DlState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d is DlState.Failed) Text(d.msg, color = cs.error, fontSize = 13.sp)
                val o = vm.selected
                val txt = if (vm.audioMode) "Download audio" else "Download ${o?.label ?: ""}${o?.sizeLabel?.let { s -> if (s.isNotBlank()) " · $s" else "" } ?: ""}"
                Button(onClick = { vm.startDownload() }, shape = CircleShape, modifier = Modifier.fillMaxWidth().height(60.dp)) {
                    Icon(painterResource(R.drawable.ic_download), null); Spacer(Modifier.width(10.dp))
                    Text(txt, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
            }
            is DlState.Running -> {
                val p by animateFloatAsState(d.progress, tween(200), label = "p")
                Box(Modifier.fillMaxWidth().height(60.dp).clip(CircleShape).background(cs.primaryContainer)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(p.coerceAtLeast(0.04f)).background(cs.primary))
                    Row(Modifier.fillMaxSize().padding(start = 22.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${(d.progress * 100).toInt()}%  ·  ${fmtSize(d.speed).ifBlank { "…" }}/s", fontWeight = FontWeight.Bold,
                            color = if (p > 0.45f) cs.onPrimary else cs.onPrimaryContainer, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.cancelDownload() }) {
                            Icon(painterResource(R.drawable.ic_close), "Cancel", tint = if (p > 0.9f) cs.onPrimary else cs.primary)
                        }
                    }
                }
            }
            is DlState.Done -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).background(cs.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_check), null, tint = cs.onPrimary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("Saved!", fontWeight = FontWeight.Bold)
                        Text(d.path.removePrefix("/storage/emulated/0/"), fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { Storage.open(ctx, d.path) }, shape = CircleShape, modifier = Modifier.weight(1f).height(52.dp)) {
                        Icon(painterResource(R.drawable.ic_play), null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)); Text("Open")
                    }
                    FilledTonalButton(onClick = { Storage.share(ctx, d.path) }, shape = CircleShape, colors = ButtonDefaults.filledTonalButtonColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer), modifier = Modifier.weight(1f).height(52.dp)) {
                        Icon(painterResource(R.drawable.ic_share), null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)); Text("Share")
                    }
                }
                TextButton(onClick = { vm.dl = DlState.None }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Download another quality") }
            }
        }
    }
}
