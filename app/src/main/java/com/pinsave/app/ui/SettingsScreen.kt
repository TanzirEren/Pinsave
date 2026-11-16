package com.pinsave.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pinsave.app.R
import com.pinsave.app.data.Storage

@Composable
fun SettingsScreen(vm: MainViewModel, hasStorage: Boolean, onGrant: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val s = vm.settings
    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 130.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Settings", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = cs.primary)

        Section("Download") {
            SwitchRow("Auto paste", "Detect a Pinterest link in your clipboard when you open the app", s.autoPaste) { vm.updateSettings(s.copy(autoPaste = it)) }
            SwitchRow("Auto fetch", "Load video info right after a link is detected", s.autoFetch) { vm.updateSettings(s.copy(autoFetch = it)) }
            SwitchRow("Instant download", "Start downloading as soon as info is loaded", s.instant) { vm.updateSettings(s.copy(instant = it)) }
            ChoiceRow("Default quality", listOf("Auto" to "auto", "Highest" to "highest", "Lowest" to "lowest"), s.quality) { vm.updateSettings(s.copy(quality = it)) }
            ChoiceRow("Speed (parallel connections)", listOf("4" to "4", "8" to "8", "16" to "16"), s.connections.toString()) { vm.updateSettings(s.copy(connections = it.toInt())) }
        }

        Section("Storage") {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_folder), null, tint = cs.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Save location", fontWeight = FontWeight.SemiBold)
                    Text(Storage.PATH, fontSize = 12.sp, color = cs.onSurfaceVariant)
                    Text(if (hasStorage) "Access granted" else "Access not granted", fontSize = 12.sp, color = if (hasStorage) cs.primary else cs.error)
                }
                if (!hasStorage) Button(onClick = onGrant, shape = CircleShape) { Text("Allow") }
            }
        }

        Section("Appearance") {
            ChoiceRow("Theme", listOf("System" to "system", "Light" to "light", "Dark" to "dark"), s.theme) { vm.updateSettings(s.copy(theme = it)) }
        }

        Section("About") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Pinsave 1.0.0", fontWeight = FontWeight.SemiBold)
                Text("Made by TENIx · com.pinsave.in", fontSize = 12.sp, color = cs.onSurfaceVariant)
                Text("Only download content you have the right to save.", fontSize = 12.sp, color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
        Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
            Column(content = content)
        }
    }
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, onChange)
    }
}

@Composable
private fun ChoiceRow(title: String, options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().background(cs.surfaceVariant, CircleShape).padding(4.dp)) {
            options.forEach { (label, value) ->
                val sel = value == selected
                val bg by animateColorAsState(if (sel) cs.primary else androidx.compose.ui.graphics.Color.Transparent, label = "c")
                val fg by animateColorAsState(if (sel) cs.onPrimary else cs.onSurfaceVariant, label = "f")
                Box(Modifier.weight(1f).height(38.dp).clip(CircleShape).background(bg).clickable { onSelect(value) }, contentAlignment = Alignment.Center) {
                    Text(label, color = fg, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }
    }
}
