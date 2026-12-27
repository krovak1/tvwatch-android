package cz.marek.tvwatch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dateFmt = SimpleDateFormat("EEE d.M. HH:mm", Locale("cs"))
private val hourFmt = SimpleDateFormat("HH:mm", Locale("cs"))
private fun JSONObject.ms(k: String) = (optString(k).toDoubleOrNull() ?: 0.0).toLong() * 1000L
private fun size(o: JSONObject): String {
    val b = o.optString("size").toDoubleOrNull() ?: 0.0
    return if (b >= 1073741824) "%.1f GB".format(b / 1073741824) else "%.0f MB".format(b / 1048576)
}

/** Nahrávka na serveru, jak ji ukazují obrazovky. */
class RecItem(val id: String, val v: JSONObject, val want: Boolean, val seen: Float) {
    val name: String get() = v.optString("name")
    val ch: String get() = v.optString("ch")
    val inCloud get() = v.optString("cloud").isNotEmpty()
    val err: String get() = v.optString("err")
    val time get() = v.ms("t")
    fun cloudText() = when {
        inCloud -> if (want) "je v cloudu" else "maže se z cloudu"
        want && err.isNotEmpty() -> "⚠ $err"
        want && v.optInt("pct") > 0 -> "posílá se do cloudu ${v.optInt("pct")} %"
        want -> "čeká na odeslání do cloudu"
        else -> ""
    }
}

fun recItems(m: Map<String, Item>): List<RecItem> = m.entries.mapNotNull { (k, x) ->
    val v = x.v as? JSONObject
    if (v == null || Rules.kind(k) != "vid") null else {
        val id = k.substringAfter(':')
        val p = m["pos:$id"]?.v as? JSONArray
        RecItem(id, v, m["up:$id"]?.v == true, if (p != null && p.optInt(1) > 0) p.optInt(0).toFloat() / p.optInt(1) else 0f)
    }
}.sortedByDescending { it.time }

private class JobItem(val id: String, val j: JSONObject, val state: String, val msg: String)

private fun jobItems(m: Map<String, Item>, now: Long): List<JobItem> = m.entries.mapNotNull { (k, x) ->
    val j = x.v as? JSONObject
    if (j == null || Rules.kind(k) != "job" || j.ms("stop") < now - 86_400_000L) null else {
        val d = m["done:" + k.substringAfter(':')]?.v as? JSONObject
        val st = d?.optString("st").orEmpty()
        if (st == "ok") null else JobItem(k.substringAfter(':'), j, st, d?.optString("msg").orEmpty())
    }
}.sortedBy { it.j.ms("start") }

/** Co má server v plánu, jako karty na Domů. */
fun plannedItems(m: Map<String, Item>, chans: List<Channel>): List<HomeItem> = jobItems(m, System.currentTimeMillis()).filter { it.state != "err" }.mapNotNull { i ->
    val c = i.j.optJSONObject("ch") ?: return@mapNotNull null
    val u = c.optString("url")
    if (i.j.ms("stop") <= System.currentTimeMillis()) null
    else HomeItem(chans.firstOrNull { it.url == u || u in it.alts } ?: Channel(c.optString("name"), u, logo = c.optString("logo")), Prog(i.j.ms("start"), i.j.ms("stop"), i.j.optString("title"), "", "nahraje server"))
}

@Composable
private fun Head(t: String) = Text(t, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))

/** Záložka Nahrávky: co server nahrává, co má naplánované a hotové nahrávky. */
@Composable
fun RecordingsContent(vm: AppVM, onSettings: () -> Unit, modifier: Modifier) {
    val m = vm.shared
    val recs = remember(m) { recItems(m) }
    val jobs = remember(m, vm.nowMs) { jobItems(m, vm.nowMs) }
    val srv = remember(m) { vm.sync.server()?.second }
    var open by remember { mutableStateOf<RecItem?>(null) }
    var cancel by remember { mutableStateOf<JobItem?>(null) }
    LaunchedEffect(Unit) { vm.syncNow() }

    LazyColumn(modifier, contentPadding = PaddingValues(14.dp, 8.dp, 14.dp, 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "top") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (srv != null) "Server: ${srv.optString("name")}" else "Server pro nahrávání", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val msg = vm.recMsg.ifEmpty { vm.syncMsg }.ifEmpty { if (vm.syncBusy) "Načítám…" else if (vm.syncAt > 0) "Aktualizováno ${hourFmt.format(Date(vm.syncAt))}" else "" }
                    if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp, color = Dim)
                }
                IconButton(onClick = { vm.syncNow() }, enabled = !vm.syncBusy) { Icon(Icons.Default.Refresh, "Obnovit", tint = Accent) }
            }
        }
        if (srv == null) item(key = "none") {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, Border, RoundedCornerShape(14.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nahrávej na dálku", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("1. Doma na počítači otevři TV Watch → Nastavení → Cloud a server a zapni „Tento počítač je server“.\n" +
                    "2. Na počítači i tady připoj stejný cloud (pCloud nebo OneDrive).\n" +
                    "3. V programu klepni na pořad a vyber „Nahrát na serveru“.", fontSize = 13.sp, color = Dim)
                Button(onClick = onSettings) { Text("Připojit cloud") }
                if (vm.pcInfo != null) TextButton(onClick = { vm.pairServer() }) { Text("Připojit po domácí síti: ${vm.pcInfo?.name}") }
            }
        }
        val running = jobs.filter { it.state == "rec" }
        val planned = jobs.filter { it.state != "rec" }
        if (running.isNotEmpty()) {
            item(key = "h1") { Head("Probíhá") }
            items(running, key = { "j" + it.id }) { JobRow(it, vm.nowMs) { cancel = it } }
        }
        if (planned.isNotEmpty()) {
            item(key = "h2") { Head("Naplánováno") }
            items(planned, key = { "j" + it.id }) { JobRow(it, vm.nowMs) { cancel = it } }
        }
        if (srv != null) {
            item(key = "h3") { Head("Hotové nahrávky") }
            if (recs.isEmpty()) item(key = "e") { Text("Na serveru zatím nejsou žádné nahrávky.", color = Dim, fontSize = 13.sp) }
            items(recs, key = { "v" + it.id }) { r -> RecRow(vm, r) { open = r } }
        }
    }

    open?.let { old ->
        val r = recs.firstOrNull { it.id == old.id }
        if (r == null) open = null else AlertDialog(
            onDismissRequest = { open = null },
            title = { Text(r.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    Text(listOf(r.ch.takeIf { it != r.name }.orEmpty(), dateFmt.format(Date(r.time)), size(r.v)).filter { it.isNotEmpty() }.joinToString("  •  "), fontSize = 12.sp, color = Dim)
                    if (r.cloudText().isNotEmpty()) Text(r.cloudText(), fontSize = 13.sp, color = if (r.err.isNotEmpty() && r.want) Bad else Accent, modifier = Modifier.padding(top = 6.dp))
                    TextButton(onClick = { open = null; vm.playRec(r.id) }) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text(if (r.seen > 0f) "Pokračovat v přehrávání" else "Přehrát") }
                    when {
                        r.inCloud -> TextButton(onClick = { vm.wantCloud(r.id, false) }, enabled = r.want) { Icon(Icons.Default.Delete, null); Spacer(Modifier.width(8.dp)); Text("Smazat z cloudu") }
                        r.want && r.err.isEmpty() -> TextButton(onClick = { vm.wantCloud(r.id, false) }) { Icon(Icons.Default.Close, null); Spacer(Modifier.width(8.dp)); Text("Zastavit posílání") }
                        else -> TextButton(onClick = { vm.wantCloud(r.id, true) }) { Icon(Icons.Default.CloudUpload, null); Spacer(Modifier.width(8.dp)); Text("Poslat do cloudu") }
                    }
                    Text("Doma se přehrává přímo ze serveru. Mimo domov nahrávku nejdřív pošli do cloudu. Na serveru zůstane i po smazání z cloudu.", fontSize = 11.sp, color = Dim)
                }
            },
            confirmButton = { TextButton(onClick = { open = null }) { Text("Zavřít") } },
        )
    }
    cancel?.let { j ->
        AlertDialog(
            onDismissRequest = { cancel = null },
            title = { Text(if (j.state == "rec") "Zastavit nahrávání?" else "Zrušit nahrávání?") },
            text = { Text(j.j.optString("title")) },
            confirmButton = { TextButton(onClick = { vm.cancelJob(j.id); cancel = null }) { Text(if (j.state == "rec") "Zastavit" else "Zrušit nahrávání") } },
            dismissButton = { TextButton(onClick = { cancel = null }) { Text("Nechat") } },
        )
    }
}

@Composable
private fun JobRow(i: JobItem, now: Long, onCancel: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val c = i.j.optJSONObject("ch") ?: JSONObject()
    val a = i.j.ms("start")
    val b = i.j.ms("stop")
    Row(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface).border(1.dp, if (i.state == "rec") Bad else Border, shape).padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
        ChannelLogo(Channel(c.optString("name"), "", logo = c.optString("logo")), 46.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(i.j.optString("title"), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${c.optString("name")}  •  ${dateFmt.format(Date(a))}–${hourFmt.format(Date(b))}", fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val (t, col) = when (i.state) {
                "rec" -> "● server nahrává" to Bad
                "plan" -> "server má v plánu" to Ok
                "err" -> "⚠ ${i.msg}" to Bad
                else -> "čeká na server" to Dim
            }
            Text(t, fontSize = 12.sp, color = col, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (i.state == "rec") Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Border)) {
                Box(Modifier.fillMaxWidth(((now - a).toFloat() / (b - a).coerceAtLeast(1)).coerceIn(0f, 1f)).fillMaxHeight().background(Bad))
            }
        }
        IconButton(onClick = onCancel) { Icon(if (i.state == "rec") Icons.Default.Stop else Icons.Default.Close, "Zrušit", tint = Dim) }
    }
}

@Composable
private fun RecRow(vm: AppVM, r: RecItem, onMore: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val on = vm.vod == r.id
    Row(Modifier.fillMaxWidth().clip(shape).background(if (on) Sel else MaterialTheme.colorScheme.surface).border(1.dp, if (on) Accent else Border, shape)
        .clickable { vm.playRec(r.id) }.padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(11.dp)).background(tileBrush(r.ch.ifEmpty { r.name })), Alignment.Center) { Icon(Icons.Default.PlayArrow, null, tint = Color.White) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(r.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (on) Accent else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(r.ch.takeIf { it != r.name }.orEmpty(), dateFmt.format(Date(r.time)), size(r.v)).filter { it.isNotEmpty() }.joinToString("  •  "), fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.cloudText().isNotEmpty()) Text(r.cloudText(), fontSize = 12.sp, color = if (r.want && r.err.isNotEmpty()) Bad else Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (r.seen > 0f) Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Border)) { Box(Modifier.fillMaxWidth(r.seen.coerceIn(0f, 1f)).fillMaxHeight().background(accentBrush())) }
        }
        if (r.inCloud) Icon(Icons.Default.CloudDone, "V cloudu", Modifier.size(18.dp), tint = Accent)
        IconButton(onClick = onMore) { Icon(Icons.Default.MoreVert, "Možnosti", tint = Dim) }
    }
}

/** Nahrání pořadu na serveru: tlačítko v podrobnostech pořadu. */
@Composable
fun OrderButton(vm: AppVM, c: Channel, p: Prog) {
    val m = vm.shared
    if (p.stop <= vm.nowMs || remember(m) { vm.sync.server() } == null) return
    val job = remember(m, p) { vm.sync.jobFor(c, p) }
    if (job == null) Button(onClick = { vm.order(c, p) }, modifier = Modifier.padding(top = 12.dp)) {
        Icon(Icons.Default.FiberManualRecord, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Nahrát na serveru")
    } else {
        val st = (m["done:$job"]?.v as? JSONObject)?.optString("st")
        Text(when (st) { "plan" -> "Server má pořad v plánu."; "rec" -> "Server pořad právě nahrává."; "ok" -> "Nahráno, najdeš ho v Nahrávkách."; else -> "Odesláno, čeká na server." },
            color = Ok, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        if (st != "ok") OutlinedButton(onClick = { vm.cancelJob(job) }, modifier = Modifier.padding(top = 6.dp)) { Text("Zrušit nahrávání") }
    }
}

/** Nastavení → Cloud a server (vnitřek karty). */
@Composable
fun CloudSettings(vm: AppVM) {
    vm.cloudRev
    val t = vm.sync.target()
    Text("Připoj v telefonu i v počítači stejný cloud. Společné pak budou oblíbené, seznamy, vybrané země, zdroje, naposledy sledované, rozložení Domů a nahrávky ze serveru. Všechno je ve složce ${Clouds.DIR}.", fontSize = 12.sp, color = Dim)
    vm.sync.clouds.forEach { c ->
        val wait = vm.loginId == c.id
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.title, fontWeight = FontWeight.SemiBold)
                Text(if (wait) "Dokonči přihlášení v prohlížeči…" else if (c.logged()) "Připojeno: " + c.user.ifEmpty { "účet" } else "Nepřipojeno", fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (c.logged() && !wait) OutlinedButton(onClick = { vm.signOut(c) }) { Text("Odpojit") }
            else Button(onClick = { vm.signIn(c) }, enabled = wait || vm.loginId.isEmpty()) { Text(if (wait) "Zrušit" else "Připojit") }
        }
    }
    if (vm.sync.clouds.count { it.logged() } > 1) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        vm.sync.clouds.forEach { c -> FilterChip(t?.id == c.id, { vm.setCloud(c.id) }, { Text(c.title) }) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text("Sdílet jen nahrávky")
            Text("Oblíbené, seznamy a vzhled zůstanou zvlášť, třeba pro jiného člena rodiny.", fontSize = 11.sp, color = Dim)
        }
        Switch(vm.prefs.recOnly, { vm.setRecOnly(it) })
    }
    if (t != null) {
        val msg = if (vm.syncBusy) "Synchronizuji…" else vm.syncMsg.ifEmpty { if (vm.syncAt > 0) "Synchronizováno ${hourFmt.format(Date(vm.syncAt))} přes ${t.title}" else "" }
        if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 8.dp))
        OutlinedButton(onClick = { vm.syncNow() }, enabled = !vm.syncBusy, modifier = Modifier.padding(top = 6.dp)) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Synchronizovat teď") }
    } else if (vm.syncMsg.isNotEmpty()) Text(vm.syncMsg, fontSize = 12.sp, color = Bad, modifier = Modifier.padding(top = 8.dp))
}

/** Které řady se na Domů ukážou a v jakém pořadí; společné s počítačem. */
@Composable
fun HomeLayoutDialog(vm: AppVM, onClose: () -> Unit) {
    var l by remember { mutableStateOf(Home.layout(vm.prefs.homeRows)) }
    fun move(i: Int, d: Int) { l = l.toMutableList().also { it.add(i + d, it.removeAt(i)) } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Upravit Domů") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(l, key = { it.first }) { r ->
                    val i = l.indexOf(r)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Home.TITLES[r.first] ?: r.first, Modifier.weight(1f), fontSize = 14.sp, color = if (r.second) MaterialTheme.colorScheme.onSurface else Dim)
                        IconButton(onClick = { move(i, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Výš") }
                        IconButton(onClick = { move(i, 1) }, enabled = i < l.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Níž") }
                        Switch(r.second, { on -> l = l.map { if (it.first == r.first) it.first to on else it } })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.setHomeRows(l); onClose() }) { Text("Uložit") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Zrušit") } },
    )
}
