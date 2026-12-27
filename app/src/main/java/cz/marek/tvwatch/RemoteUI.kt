package cz.marek.tvwatch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Ovládání PC verze TV Watch v téže Wi-Fi síti. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcRemoteSheet(vm: AppVM, onClose: () -> Unit) {
    val pc = vm.pcInfo
    var host by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }

    // dokud je panel otevřený a PC vybraný, pravidelně se obnovuje stav (co hraje, hlasitost)
    LaunchedEffect(pc?.host) {
        if (pc == null) vm.pcDiscover()
        while (pc != null) { vm.pcRefresh(); delay(2000) }
    }

    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text("Ovládání PC", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (vm.pcMsg.isNotEmpty()) Text(vm.pcMsg, fontSize = 12.sp, color = Dim, modifier = Modifier.padding(vertical = 4.dp))

            if (pc == null) {
                Text("Na PC otevři TV Watch → Nastavení → Vzdálené ovládání a opiš PIN.", fontSize = 12.sp, color = Dim,
                    modifier = Modifier.padding(vertical = 6.dp))
                OutlinedTextField(pin, { pin = it }, label = { Text("PIN z PC") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Nalezené počítače", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    OutlinedButton(onClick = { vm.pcDiscover() }, enabled = !vm.pcScanning) {
                        Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text(if (vm.pcScanning) "Hledám…" else "Hledat")
                    }
                }
                vm.pcFound.forEach { p ->
                    ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                        headlineContent = { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(p.host, fontSize = 11.sp) },
                        leadingContent = { Icon(Icons.Default.Computer, null) },
                        trailingContent = { Button(onClick = { vm.pcConnect(p.host, pin, p.name) }, enabled = pin.isNotBlank()) { Text("Připojit") } },
                    )
                }
                OutlinedTextField(host, { host = it }, label = { Text("Nebo adresa PC (např. 192.168.1.20)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Button(onClick = { vm.pcConnect(host, pin) }, enabled = host.isNotBlank() && pin.isNotBlank(),
                    modifier = Modifier.padding(top = 8.dp)) { Text("Připojit") }
            } else {
                val st = vm.pcState
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                    headlineContent = { Text(pc.name, fontWeight = FontWeight.Medium) },
                    supportingContent = { Text(st?.title?.ifEmpty { "nic nehraje" } ?: "připojuji…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.Default.Computer, null) },
                    trailingContent = { TextButton(onClick = { vm.pcDisconnect() }) { Text("Odpojit") } },
                )
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { vm.pcSend("prev") }) { Icon(Icons.Default.SkipPrevious, "Předchozí") }
                    FilledIconButton(onClick = { vm.pcSend("toggle") }, modifier = Modifier.size(56.dp)) {
                        Icon(if (st?.playing == true) Icons.Default.Pause else Icons.Default.PlayArrow, "Přehrát/pauza")
                    }
                    FilledTonalIconButton(onClick = { vm.pcSend("next") }) { Icon(Icons.Default.SkipNext, "Další") }
                    FilledTonalIconButton(onClick = { vm.pcSend("fullscreen") }) { Icon(Icons.Default.Fullscreen, "Celá obrazovka") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { vm.pcSend("mute") }) {
                        Icon(if (st?.muted == true || (st?.volume ?: 1) == 0) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Ztlumit")
                    }
                    var v by remember(st?.volume) { mutableFloatStateOf((st?.volume ?: 50).toFloat()) }
                    Slider(v, { v = it }, Modifier.weight(1f), valueRange = 0f..100f, onValueChangeFinished = { vm.pcSend("volume", v.toInt()) })
                    Text("${v.toInt()}%", fontSize = 12.sp, modifier = Modifier.width(40.dp))
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Kanály z telefonu přehrávat na PC")
                        Text("Klepnutí na kanál ho spustí na PC (posílá se jen adresa streamu).", fontSize = 11.sp, color = Dim)
                    }
                    Switch(vm.remoteMode, { vm.enableRemoteMode(it) })
                }
                vm.current?.let { c ->
                    OutlinedButton(onClick = { vm.pcPlay(c) }, modifier = Modifier.padding(top = 8.dp)) {
                        Icon(Icons.Default.Cast, null); Spacer(Modifier.width(6.dp)); Text("Přehrát na PC: ${c.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Přehrát na televizi (DLNA)", fontWeight = FontWeight.Medium)
                    val t = vm.castTarget ?: vm.current
                    Text(if (t != null) "Kanál: ${t.name}" else "Nejdřív vyber kanál v seznamu.", fontSize = 11.sp, color = Dim)
                }
                OutlinedButton(onClick = { vm.tvDiscover() }, enabled = !vm.tvScanning) {
                    Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text(if (vm.tvScanning) "Hledám…" else "Hledat TV")
                }
            }
            if (vm.tvMsg.isNotEmpty()) Text(vm.tvMsg, fontSize = 12.sp, color = Dim, modifier = Modifier.padding(vertical = 4.dp))
            vm.tvFound.forEach { d ->
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                    headlineContent = { Text(d.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.Default.Tv, null) },
                    trailingContent = { Button(onClick = { vm.tvPlay(d) }) { Text("Přehrát") } },
                )
            }
            if (vm.tvFound.isNotEmpty()) TextButton(onClick = { vm.tvStop() }) { Text("Zastavit na televizi") }
        }
    }
}
