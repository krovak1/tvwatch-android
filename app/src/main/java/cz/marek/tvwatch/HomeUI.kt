package cz.marek.tvwatch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val clock: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)
private fun at(ms: Long) = clock.format(Date(ms))

private fun sameDay(a: Long, b: Long): Boolean {
    val x = Calendar.getInstance().also { it.timeInMillis = a }
    val y = Calendar.getInstance().also { it.timeInMillis = b }
    return x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR)
}

/** Domů: velká karta s kanálem a řady karet, které jdou posouvat do strany. */
@Composable
fun HomeContent(vm: AppVM, onLong: (Channel) -> Unit, onProgram: (Channel, Prog?) -> Unit, modifier: Modifier) {
    var rows by remember { mutableStateOf<List<HomeRow>>(emptyList()) }
    val chans = vm.channels
    val epg = vm.epg
    val favs = vm.prefs.favs
    val recent = vm.prefs.recent
    val now = vm.nowMs
    val m = vm.shared
    val lay = vm.prefs.homeRows
    var edit by remember { mutableStateOf(false) }
    val trouble = vm.prefs.trouble
    var good by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(chans, epg, favs, recent, now, m, lay, vm.healthRev, trouble) {
        val ok = vm.playable()
        good = ok
        rows = withContext(Dispatchers.Default) {
            Home.rows(favs, recent, chans, { it !in ok }, { epg[EpgMatch.chanKey(it)] }, System.currentTimeMillis(), lay,
                recItems(m).map { HomeItem(Channel(it.ch.ifEmpty { it.name }, "vid:" + it.id), Prog(it.time - it.v.optInt("dur").coerceAtLeast(60) * 1000L, it.time, it.name, "")) },
                plannedItems(m, chans))
        }
    }
    val day = remember(now / 60_000) { SimpleDateFormat("EEEE d. MMMM", Locale("cs")).format(Date(now)) }
    val hello = remember(now / 60_000) { Home.greeting(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }
    val last = rows.firstOrNull { it.key == "recent" }?.items?.firstOrNull()?.ch
    val hero = if (vm.current != null) null else last ?: chans.firstOrNull { good?.contains(it.url) == true }

    LazyColumn(modifier, contentPadding = PaddingValues(0.dp, 10.dp, 0.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item(key = "head") {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(hello, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(day, fontSize = 13.sp, color = Dim, maxLines = 1)
                }
                IconButton(onClick = { edit = true }) { Icon(Icons.Default.Edit, "Upravit Domů", tint = Dim) }
            }
        }
        // co hraje, je vidět v přehrávači nad tím; karta se nabízí, jen když nehraje nic
        if (hero != null) item(key = "hero") { Hero(vm, hero, if (last != null) "POKRAČOVAT" else "ZAČNĚTE TŘEBA TADY") { onProgram(hero, null) } }
        val checking = chans.isNotEmpty() && good != null && hero == null && vm.current == null
        if (chans.isEmpty() || epg.isEmpty() || checking) item(key = "hint") {
            Text(
                if (chans.isEmpty()) (if (vm.busy) "Kanály se načítají…" else "Zatím tu nejsou žádné kanály. Zkus v Nastavení zkontrolovat zdroje.")
                else if (checking) "Ověřuji, které kanály fungují. Postupně se tu objeví."
                else if (vm.epgBusy) "Televizní program se načítá, za chvíli se tu ukáže, co právě běží a co bude večer."
                else "Televizní program se zatím nepodařilo načíst.",
                Modifier.padding(horizontal = 14.dp), color = Dim, fontSize = 13.sp,
            )
        }
        items(rows, key = { it.key }) { r ->
            val channels = r.key == "fav" || r.key == "recent"
            Column(Modifier.fillMaxWidth()) {
                Text(r.title, Modifier.padding(horizontal = 14.dp), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                LazyRow(Modifier.fillMaxWidth().padding(top = 9.dp), contentPadding = PaddingValues(14.dp, 0.dp, 14.dp, 0.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(r.items, key = { it.key }) { i ->
                        val p = i.prog
                        if (r.key == "rec" && p != null) ProgCard(vm, i.ch, p, { vm.playRec(i.ch.url.removePrefix("vid:")) }, {})
                        else if (channels || p == null) ChannelCard(vm, i.ch, { vm.play(i.ch) }, { onLong(i.ch) })
                        else ProgCard(vm, i.ch, p, { if (p.start <= vm.nowMs) vm.play(i.ch) else onProgram(i.ch, p) }, { onLong(i.ch) })
                    }
                }
            }
        }
    }
    if (edit) HomeLayoutDialog(vm) { edit = false }
}

@Composable
private fun Hero(vm: AppVM, c: Channel, caption: String, onProgram: () -> Unit) {
    val now = vm.nowProg(c)
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
            .background(tileGlow(c.name)).border(1.dp, Border, shape).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChannelLogo(c, 78.dp)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(caption, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Dim, maxLines = 1)
                Text(now?.title ?: c.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(if (now != null) "${c.name}  •  ${at(now.start)}–${at(now.stop)}" else c.group, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (now != null) Progress(vm, now, Modifier.padding(top = 12.dp))
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.height(42.dp).clip(RoundedCornerShape(21.dp)).background(accentBrush()).clickable { vm.play(c) }.padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp), tint = Color.White)
                Text("Sledovat", Modifier.padding(start = 6.dp), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
            }
            OutlinedButton(onClick = onProgram, modifier = Modifier.height(42.dp)) { Text("Program", maxLines = 1) }
        }
    }
}

@Composable
private fun Progress(vm: AppVM, p: Prog, modifier: Modifier) {
    val f = ((vm.nowMs - p.start).toFloat() / (p.stop - p.start).coerceAtLeast(1)).coerceIn(0f, 1f)
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Border)) {
        Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(accentBrush()))
    }
}

/** Karta pořadu: barevný pruh s kanálem, pod ním název a čas. */
@Composable
private fun ProgCard(vm: AppVM, c: Channel, p: Prog, onClick: () -> Unit, onLong: () -> Unit) {
    val live = p.start <= vm.nowMs && vm.nowMs < p.stop
    val on = live && vm.current?.url == c.url
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.width(228.dp).height(158.dp).clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, if (on) Accent else Border, shape).combinedClickable(onClick = onClick, onLongClick = onLong),
    ) {
        Box(Modifier.fillMaxWidth().height(80.dp).background(tileBrush(c.name)).padding(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (c.logo.isNotEmpty()) ChannelLogo(c, 36.dp)
                Text(c.name, Modifier.padding(start = if (c.logo.isNotEmpty()) 10.dp else 0.dp), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val wait = (p.start - vm.nowMs) / 60_000
            Text(
                if (c.url.startsWith("vid:")) "nahráno" else if (live) "ještě ${((p.stop - vm.nowMs) / 60_000).coerceAtLeast(1)} min" else if (wait <= 90) "za ${wait.coerceAtLeast(1)} min" else at(p.start),
                Modifier.align(Alignment.BottomStart).clip(RoundedCornerShape(9.dp)).background(Color(0x78000000)).padding(horizontal = 8.dp, vertical = 1.dp),
                color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            )
        }
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp)) {
            Text(p.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val day = if (!live && !sameDay(p.start, vm.nowMs)) "zítra " else ""
            if (c.url.startsWith("vid:")) Text(SimpleDateFormat("EEEE d.M. HH:mm", Locale("cs")).format(Date(p.stop)), fontSize = 12.sp, color = Dim, maxLines = 1)
            else Text("$day${at(p.start)}–${at(p.stop)}" + if (p.cat.isNotEmpty()) "  •  ${p.cat}" else "", fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (live) Progress(vm, p, Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun ChannelCard(vm: AppVM, c: Channel, onClick: () -> Unit, onLong: () -> Unit) {
    val now = vm.nowProg(c)
    val on = vm.current?.url == c.url
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.width(140.dp).height(140.dp).clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, if (on) Accent else Border, shape).combinedClickable(onClick = onClick, onLongClick = onLong),
    ) {
        Box(Modifier.fillMaxWidth().height(80.dp).background(tileBrush(c.name)), Alignment.Center) {
            if (c.logo.isNotEmpty()) ChannelLogo(c, 56.dp)
            else Text(initials(c.name), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(c.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(now?.title ?: c.group, fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) Progress(vm, now, Modifier.padding(top = 5.dp))
        }
    }
}
