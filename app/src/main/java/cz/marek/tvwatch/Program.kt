package cz.marek.tvwatch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val tf: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)
private fun t(ms: Long) = tf.format(Date(ms))
private val dayFmt = SimpleDateFormat("EEE d.M.", Locale("cs"))

private fun dayStart(offset: Int): Long {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
    c.add(Calendar.DAY_OF_YEAR, offset)
    return c.timeInMillis
}

private fun mins(ms: Long) = ((ms) / 60000).toInt()

/** Celoobrazovkový TV program: přehled „teď a dál“ a program jednoho kanálu na dny dopředu. */
@Composable
fun ProgramScreen(vm: AppVM, initial: Channel?, focus: Prog? = null, onClose: () -> Unit) {
    var sel by remember { mutableStateOf(initial) }
    Dialog(
        onDismissRequest = { if (sel != null && initial == null) sel = null else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize().background(bgBrush()), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
            val c = sel
            if (c == null) NowNextList(vm, onOpen = { sel = it }, onClose = onClose)
            else ChannelSchedule(vm, c, focus, onBack = { if (initial == null) sel = null else onClose() }, onPlayed = onClose)
        }
    }
}

@Composable
private fun NowNextList(vm: AppVM, onOpen: (Channel) -> Unit, onClose: () -> Unit) {
    val now = vm.nowMs
    val rows = remember(vm.visible, vm.epg) { vm.visible.filter { vm.epgFor(it) != null } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Zavřít") }
            Column(Modifier.weight(1f)) {
                Text("TV program", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(if (vm.epgBusy) "načítám program… (${rows.size})" else "${rows.size} kanálů s programem • respektuje aktivní filtry", fontSize = 11.sp, color = Dim)
            }
        }
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Column(Modifier.padding(24.dp)) {
                    Text(if (vm.epgBusy) "Načítám program…" else "Žádný kanál nemá EPG.", color = Dim)
                    Spacer(Modifier.height(8.dp))
                    Text(vm.epgInfo, color = Dim, fontSize = 11.sp)
                    if (!vm.epgBusy) Button(onClick = { vm.reloadEpg() }, modifier = Modifier.padding(top = 12.dp)) { Text("Znovu načíst EPG") }
                }
            }
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp, 6.dp, 14.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.url }) { c ->
                val list = vm.epgFor(c) ?: emptyList()
                val cur = list.firstOrNull { it.start <= now && now < it.stop }
                val nxt = list.firstOrNull { it.start >= now }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, Border, RoundedCornerShape(14.dp)).clickable { onOpen(c) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChannelLogo(c, 46.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.name, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (cur != null) {
                            Text(cur.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val p = ((now - cur.start).toFloat() / (cur.stop - cur.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { p }, Modifier.fillMaxWidth().padding(vertical = 3.dp).height(3.dp))
                            Text("${t(cur.start)}–${t(cur.stop)} • zbývá ${mins(cur.stop - now)} min", fontSize = 11.sp, color = Dim)
                        } else Text("— žádný údaj o aktuálním pořadu —", fontSize = 12.sp, color = Dim)
                        if (nxt != null) Text("Dál ${t(nxt.start)}  ${nxt.title}", fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { vm.play(c); onClose() }) { Icon(Icons.Default.PlayArrow, "Přehrát", tint = Accent) }
                }
            }
        }
    }
}

@Composable
private fun ChannelSchedule(vm: AppVM, c: Channel, focus: Prog?, onBack: () -> Unit, onPlayed: () -> Unit) {
    val now = vm.nowMs
    val all = vm.epgFor(c) ?: emptyList()
    var day by remember { mutableIntStateOf(if (focus == null) 0 else (0..3).lastOrNull { focus.start >= dayStart(it) } ?: 0) }
    var open by remember { mutableStateOf(focus) }
    val from = dayStart(day)
    val to = dayStart(day + 1)
    val progs = remember(all, day) { all.filter { it.stop > from && it.start < to } }
    val state = rememberLazyListState()
    LaunchedEffect(day, progs.size) {
        if (day == 0) {
            val i = progs.indexOfFirst { it.start <= now && now < it.stop }
            if (i > 0) state.scrollToItem(i)
        } else state.scrollToItem(0)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
            Text(c.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { vm.toggleFav(c) }) {
                Icon(if (vm.isFav(c)) Icons.Default.Star else Icons.Default.StarBorder, "Oblíbené", tint = if (vm.isFav(c)) Color(0xFFFFC107) else Dim)
            }
            Button(onClick = { vm.play(c); onPlayed() }) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Sledovat") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in 0..3) {
                val label = when (d) { 0 -> "Dnes"; 1 -> "Zítra"; else -> dayFmt.format(Date(dayStart(d))) }
                FilterChip(day == d, { day = d }, { Text(label) })
            }
        }
        if (progs.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Pro tento den není program.", color = Dim) }
        } else LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            items(progs, key = { it.start }) { p ->
                val live = p.start <= now && now < p.stop
                val past = p.stop <= now
                Column(
                    Modifier.fillMaxWidth()
                        .background(if (live) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable { open = p }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t(p.start), color = if (live) Accent else Dim, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.title, fontWeight = if (live) FontWeight.Bold else FontWeight.Normal, color = if (past) Dim else Color.Unspecified, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${t(p.start)}–${t(p.stop)} • ${mins(p.stop - p.start)} min", fontSize = 11.sp, color = Dim)
                        }
                        if (!past && remember(vm.shared, p) { vm.sync.jobFor(c, p) } != null) Text("●", color = Bad, modifier = Modifier.padding(end = 6.dp))
                        if (live) Text("TEĎ", fontSize = 11.sp, color = Color.White, modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Accent).padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    if (live) {
                        val pr = ((now - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                        LinearProgressIndicator(progress = { pr }, Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp))
                    }
                }
                HorizontalDivider(color = Surface2)
            }
        }
    }

    open?.let { p ->
        AlertDialog(
            onDismissRequest = { open = null },
            title = { Text(p.title) },
            text = {
                Column {
                    Text("${t(p.start)}–${t(p.stop)} • ${mins(p.stop - p.start)} min", color = Dim, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(p.desc.ifBlank { "Bez popisu." }, modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()))
                    OrderButton(vm, c, p)
                }
            },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Zavřít") } },
        )
    }
}
