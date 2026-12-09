package com.pinsave.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.pinsave.app.R
import com.pinsave.app.data.Storage

@Composable
fun PinsaveApp(vm: MainViewModel) {
    val ctx = LocalContext.current
    var hasStorage by remember { mutableStateOf(Storage.hasAccess(ctx)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hasStorage = Storage.hasAccess(ctx) }

    val legacyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasStorage = Storage.hasAccess(ctx) }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val grant: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 30) ctx.startActivity(Storage.allFilesIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else legacyPerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    val snack = remember { SnackbarHostState() }
    LaunchedEffect(vm.toast) { vm.toast?.let { snack.showSnackbar(it); vm.toast = null } }

    val bg = MaterialTheme.colorScheme.background
    val layer = rememberGraphicsLayer()
    var contentOrigin by remember { mutableStateOf(Offset.Zero) }

    Box(Modifier.fillMaxSize().background(bg)) {
        // Screen content is recorded into a layer so the nav bar can blur what's behind it
        Box(
            Modifier.fillMaxSize()
                .onGloballyPositioned { contentOrigin = it.positionInRoot() }
                .drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }
        ) {
            AnimatedContent(
                targetState = vm.tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally { w -> w / 4 * dir } + fadeIn()) togetherWith
                            (slideOutHorizontally { w -> -w / 4 * dir } + fadeOut())
                },
                label = "tab"
            ) { t ->
                when (t) {
                    0 -> HomeScreen(vm, hasStorage, grant)
                    1 -> HistoryScreen(vm)
                    else -> SettingsScreen(vm, hasStorage, grant)
                }
            }
        }

        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp))

        if (vm.showLogin) InstaLoginScreen { c ->
            vm.showLogin = false
            if (c != null) vm.saveIgCookie(c)
        }

        GlassNavBar(
            selected = vm.tab, onSelect = { vm.tab = it },
            layer = layer, contentOrigin = contentOrigin, bg = bg,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

private val navIcons = listOf(R.drawable.ic_home, R.drawable.ic_history, R.drawable.ic_settings)
private val navLabels = listOf("Home", "History", "Settings")

@Composable
fun GlassNavBar(
    selected: Int, onSelect: (Int) -> Unit,
    layer: GraphicsLayer, contentOrigin: Offset, bg: Color, modifier: Modifier = Modifier
) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val navShape = RoundedCornerShape(50)
    val cs = MaterialTheme.colorScheme
    val tint = cs.surface.copy(alpha = 0.42f)

    Box(
        modifier
            .navigationBarsPadding()
            .padding(horizontal = 28.dp, vertical = 14.dp)
            .fillMaxWidth().height(68.dp)
            .shadow(14.dp, navShape, ambientColor = cs.primary.copy(alpha = 0.35f), spotColor = cs.primary.copy(alpha = 0.35f))
            .onGloballyPositioned { origin = it.positionInRoot() }
    ) {
        // blurred backdrop
        Box(
            Modifier.matchParentSize()
                .graphicsLayer {
                    this.shape = navShape
                    clip = true
                    if (Build.VERSION.SDK_INT >= 31) renderEffect = BlurEffect(60f, 60f, TileMode.Clamp)
                }
                .drawBehind {
                    drawRect(bg)
                    translate(-(origin.x - contentOrigin.x), -(origin.y - contentOrigin.y)) { drawLayer(layer) }
                    drawRect(tint)
                }
        )
        Box(Modifier.matchParentSize().border(1.dp, cs.onSurface.copy(alpha = 0.12f), navShape))

        Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            navIcons.forEachIndexed { i, icon ->
                val sel = i == selected
                val weight by animateFloatAsState(if (sel) 1.7f else 1f, spring(dampingRatio = 0.75f, stiffness = 400f), label = "w")
                val pill by animateColorAsState(if (sel) cs.primary else Color.Transparent, label = "pill")
                val fg by animateColorAsState(if (sel) cs.onPrimary else cs.onSurface.copy(alpha = 0.75f), label = "fg")
                Row(
                    Modifier.weight(weight).fillMaxHeight()
                        .background(pill, RoundedCornerShape(50))
                        .clickable(remember { MutableInteractionSource() }, null) { onSelect(i) },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(painterResource(icon), navLabels[i], tint = fg, modifier = Modifier.size(24.dp))
                    if (sel) {
                        Spacer(Modifier.width(6.dp))
                        Text(navLabels[i], color = fg, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}
