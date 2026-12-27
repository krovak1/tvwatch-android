package cz.marek.tvwatch

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

private val timeFmt: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)
private fun hm(ms: Long) = timeFmt.format(Date(ms))

@Composable
fun App(vm: AppVM, onPip: () -> Unit = {}) {
    val cfg = LocalConfiguration.current
    val ctx = LocalContext.current
    val tv = remember { (ctx.getSystemService(android.content.Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION }
    val landscape = cfg.screenWidthDp > cfg.screenHeightDp
    val tablet = cfg.smallestScreenWidthDp >= 600
    // vedle sebe: TV, na šířku, nebo opravdu široká obrazovka; tablet na výšku = přehrávač nahoře, seznam dole (ve sloupcích)
    val wide = tv || landscape || cfg.screenWidthDp >= 900
    val compactLandscape = landscape && cfg.screenHeightDp < 480 && !tv     // telefon na šířku
    val paneWidth = (cfg.screenWidthDp * 0.36f).dp.coerceIn(320.dp, 460.dp)
    var fullscreen by remember { mutableStateOf(false) }
    var showFilter by remember { mutableStateOf(false) }
    var showSources by remember { mutableStateOf(false) }
    var showPc by remember { mutableStateOf(false) }
    var program by remember { mutableStateOf<Pair<Channel?, Int>?>(null) }
    ApplyFullscreen(fullscreen)
    // Telefon: otočení na šířku při přehrávání = celá obrazovka, otočení zpět = návrat do seznamu
    LaunchedEffect(compactLandscape) { fullscreen = compactLandscape && vm.current != null }
    // Android TV: po výběru kanálu se rovnou přejde na celou obrazovku
    LaunchedEffect(vm.current?.url) { if ((tv || compactLandscape) && vm.current != null) fullscreen = true }
    KeepAwake(vm.current != null && (vm.playing || vm.buffering))
    androidx.activity.compose.BackHandler(enabled = fullscreen) { fullscreen = false }

    Surface(Modifier.fillMaxSize().background(bgBrush()), color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground) {
        if (vm.inPip) {
            PlayerPane(vm, true, {}, Modifier.fillMaxSize(), pip = true)
        } else if (fullscreen) {
            val fr = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
            PlayerPane(vm, true, { fullscreen = false },
                Modifier.fillMaxSize().focusRequester(fr).focusable().onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionUp, Key.ChannelUp -> { vm.step(-1); true }
                        Key.DirectionDown, Key.ChannelDown -> { vm.step(1); true }
                        Key.DirectionCenter, Key.Enter, Key.MediaPlayPause -> { vm.togglePlay(); true }
                        else -> false
                    }
                }, onPip = onPip)
        } else if (wide) {
            Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                ChannelPane(vm, { showFilter = true }, { showSources = true }, { showPc = true }, { program = null to ((program?.second ?: 0) + 1) }, Modifier.width(paneWidth).fillMaxHeight())
                PlayerPane(vm, false, { fullscreen = true }, Modifier.weight(1f).fillMaxHeight(), onPip = onPip, onProgram = { program = vm.current to 0 })
            }
        } else {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                PlayerPane(vm, false, { fullscreen = true }, Modifier.fillMaxWidth().aspectRatio(16f / 9f), onPip = onPip, onProgram = { program = vm.current to 0 })
                ChannelPane(vm, { showFilter = true }, { showSources = true }, { showPc = true }, { program = null to ((program?.second ?: 0) + 1) }, Modifier.weight(1f).fillMaxWidth(), grid = tablet)
            }
        }
    }
    if (showFilter) FilterSheet(vm) { showFilter = false }
    if (showSources) SourcesDialog(vm) { showSources = false }
    if (showPc) PcRemoteSheet(vm) { showPc = false; vm.castTarget = null }
    program?.let { (ch, k) -> key(k) { ProgramScreen(vm, ch) { program = null } } }
}

/** Dokud video hraje (nebo se načítá), displej nezhasne. */
@Composable
private fun KeepAwake(on: Boolean) {
    val act = LocalContext.current as? Activity ?: return
    DisposableEffect(on) {
        if (on) act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

@Composable
private fun ApplyFullscreen(on: Boolean) {
    val act = LocalContext.current as? Activity ?: return
    LaunchedEffect(on) {
        val c = WindowCompat.getInsetsController(act.window, act.window.decorView)
        if (on) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

// ------------------------------------------------------------------ seznam kanálů
@Composable
private fun ChannelPane(vm: AppVM, onFilter: () -> Unit, onSources: () -> Unit, onPc: () -> Unit, onProgram: () -> Unit, modifier: Modifier, grid: Boolean = false) {
    var menuFor by remember { mutableStateOf<Channel?>(null) }
    var newList by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(vm.query.isNotEmpty()) }
    val f = vm.prefs.filter
    val list = vm.visible

    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            if (searchOpen) {
                val fr = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
                OutlinedTextField(
                    value = vm.query, onValueChange = { vm.query = it },
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp).focusRequester(fr), singleLine = true,
                    placeholder = { Text("Hledat kanál…", maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    shape = RoundedCornerShape(24.dp),
                )
                IconButton(onClick = { vm.query = ""; searchOpen = false }) { Icon(Icons.Default.Close, "Zavřít hledání") }
            } else {
            IconButton(onClick = { searchOpen = true }) { Icon(Icons.Default.Search, "Hledat", tint = Dim) }
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.Default.SortByAlpha, "Řazení", tint = if (f.sort != "list") Accent else Dim)
                }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    for ((k, t) in SORTS) DropdownMenuItem(
                        text = { Text(t, color = if (f.sort == k) Accent else Color.Unspecified) },
                        onClick = { vm.setFilter(f.copy(sort = k)); sortMenu = false },
                    )
                }
            }
            IconButton(onClick = onFilter) {
                BadgedBox(badge = { if (f.activeCount() > 0) Badge { Text("${f.activeCount()}") } }) {
                    Icon(Icons.Default.FilterList, "Filtry")
                }
            }
            IconButton(onClick = onProgram) { Icon(Icons.Default.CalendarMonth, "TV program") }
            IconButton(onClick = onPc) { Icon(Icons.Default.Computer, "Ovládání PC", tint = if (vm.remoteMode) Accent else Dim) }
            IconButton(onClick = { vm.setTheme(nextTheme(vm.prefs.theme)) }) { Icon(Icons.Default.Palette, "Motiv", tint = Dim) }
            IconButton(onClick = onSources) { Icon(Icons.Default.Settings, "Zdroje") }
            }
        }

        TabRow(selectedTabIndex = vm.tab.ordinal, containerColor = Color.Transparent) {
            Tab(vm.tab == Section.ALL, { vm.tab = Section.ALL }, text = { Text("Vše") })
            Tab(vm.tab == Section.FAV, { vm.tab = Section.FAV }, text = { Text("Oblíbené") })
            Tab(vm.tab == Section.LISTS, { vm.tab = Section.LISTS }, text = { Text("Seznamy") })
        }

        if (vm.tab == Section.LISTS) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                vm.prefs.lists.keys.forEach { n ->
                    FilterChip(
                        selected = vm.listSel == "u:$n", onClick = { vm.selectList("u:$n") },
                        label = { Text("★ $n (${vm.prefs.lists[n]?.size ?: 0})") },
                        trailingIcon = if (vm.listSel == "u:$n") ({
                            Icon(Icons.Default.Close, "Smazat", Modifier.size(16.dp).clickable { vm.deleteList(n) })
                        }) else null,
                    )
                }
                AssistChip(onClick = { newList = true }, label = { Text("Nový") }, leadingIcon = { Icon(Icons.Default.Add, null) })
                for ((key, label) in Sources.countryLists) {
                    FilterChip(selected = vm.listSel == key, onClick = { vm.selectList(key) }, label = { Text(label) })
                }
            }
            Text(
                vm.listInfo(list.size), Modifier.padding(horizontal = 12.dp), fontSize = 11.sp, color = Dim,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }

        val prog = vm.progress
        if (vm.busy || vm.status.isNotEmpty()) {
            if (prog != null) LinearProgressIndicator(progress = { prog.first / prog.second.coerceAtLeast(1).toFloat() }, Modifier.fillMaxWidth())
            Text(
                "${vm.status}${if (list.isNotEmpty()) " • zobrazeno ${list.size}" else ""}",
                Modifier.padding(horizontal = 12.dp, vertical = 2.dp), fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(
                    when {
                        vm.busy && vm.channels.isEmpty() -> "Načítám kanály…"
                        vm.tab == Section.FAV -> "Zatím žádné oblíbené – podrž prst na kanálu."
                        vm.tab == Section.LISTS -> "V tomto seznamu nejsou žádné kanály."
                        else -> "Nic nenalezeno. Zkus upravit filtry nebo zdroje."
                    }, color = Dim, modifier = Modifier.padding(24.dp),
                )
            }
        } else {
            if (grid) {
                // tablet na výšku: kanály ve více sloupcích
                LazyVerticalGrid(GridCells.Adaptive(320.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(list, key = { it.url }) { c ->
                        ChannelRow(vm, c, vm.current?.url == c.url,
                            onClick = { vm.play(c) }, onLong = { menuFor = c })
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(list, key = { it.url }) { c ->
                        ChannelRow(vm, c, vm.current?.url == c.url,
                            onClick = { vm.play(c) }, onLong = { menuFor = c })
                    }
                }
            }
        }
    }

    menuFor?.let { c ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    TextButton(onClick = { vm.toggleFav(c) }) {
                        Icon(if (vm.isFav(c)) Icons.Default.Star else Icons.Default.StarBorder, null)
                        Spacer(Modifier.width(8.dp)); Text(if (vm.isFav(c)) "Odebrat z oblíbených" else "Přidat do oblíbených")
                    }
                    TextButton(onClick = { vm.castTarget = c; menuFor = null; onPc() }) {
                        Icon(Icons.Default.Tv, null)
                        Spacer(Modifier.width(8.dp)); Text("Přehrát na TV…")
                    }
                    if (vm.pcInfo != null) TextButton(onClick = { vm.pcPlay(c); menuFor = null }) {
                        Icon(Icons.Default.Computer, null)
                        Spacer(Modifier.width(8.dp)); Text("Přehrát na PC")
                    }
                    vm.prefs.lists.keys.forEach { n ->
                        TextButton(onClick = { vm.toggleInList(n, c) }) {
                            Icon(if (vm.inList(n, c)) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank, null)
                            Spacer(Modifier.width(8.dp)); Text(n)
                        }
                    }
                    TextButton(onClick = { newList = true }) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Nový seznam…")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menuFor = null }) { Text("Hotovo") } },
        )
    }
    if (newList) TextPrompt("Nový seznam", "Název", { newList = false }) { vm.createList(it); newList = false }
}

private val SORTS = listOf(
    "list" to "Pořadí ze zdroje", "name" to "Název A–Z", "name_desc" to "Název Z–A",
    "group" to "Skupina", "country" to "Země", "source" to "Zdroj", "status" to "Stav (funkční první)", "quality" to "Kvalita",
)

@Composable
private fun ChannelRow(vm: AppVM, c: Channel, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val h = vm.health[c.url]
    val now = vm.nowProg(c)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Sel else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Surface2), Alignment.Center) {
            if (c.logo.isNotEmpty()) AsyncImage(c.logo, null, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
            else Text(c.name.take(2).uppercase(), fontWeight = FontWeight.Bold, color = Dim)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, false))
                if (c.quality.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(c.quality, fontSize = 10.sp, color = Accent, modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Surface2).padding(horizontal = 4.dp))
                }
            }
            val sub = if (now != null) "${hm(now.start)}–${hm(now.stop)}  ${now.title}"
            else listOf(c.group, Sources.countryName(c.country)).filter { it.isNotEmpty() }.joinToString(" • ")
            Text(sub, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (vm.isFav(c)) Icon(Icons.Default.Star, null, Modifier.size(16.dp), tint = Color(0xFFFFC107))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(10.dp).clip(CircleShape).background(when (h) { true -> Ok; false -> Bad; null -> Dim }))
    }
}

// ------------------------------------------------------------------ přehrávač
@Composable
private fun PlayerPane(vm: AppVM, full: Boolean, onToggleFull: () -> Unit, modifier: Modifier, pip: Boolean = false, onPip: () -> Unit = {}, onProgram: () -> Unit = {}) {
    var controls by remember { mutableStateOf(true) }
    var tracksDlg by remember { mutableStateOf(false) }
    var stamp by remember { mutableIntStateOf(0) }
    LaunchedEffect(stamp, vm.playing, controls) {
        if (controls && vm.playing) { delay(4000); controls = false }
    }
    val c = vm.current

    Box(
        modifier.background(Color.Black).clickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) {
            controls = !controls; stamp++
        },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    player = vm.player
                    keepScreenOn = true
                }
            },
            update = { if (it.player !== vm.player) it.player = vm.player },
            onRelease = { it.player = null },        // jinak by každé přepnutí na celou obrazovku nechalo v paměti starý přehrávač
            modifier = Modifier.fillMaxSize(),
        )
        if (c == null) {
            Text("Vyber kanál ze seznamu", Modifier.align(Alignment.Center), color = Dim)
        }
        if (vm.buffering && c != null && vm.playerError == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        vm.playerError?.let {
            Text(it, Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(12.dp), color = Bad)
        }
        if (controls && !pip) {
            val now = c?.let { vm.nowProg(it) }
            val next = c?.let { vm.nextProg(it) }
            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color(0x99000000)).clickable { if (c != null) onProgram() }.padding(10.dp),
            ) {
                Text(c?.name ?: "", fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (now != null) Text("Teď: ${hm(now.start)}–${hm(now.stop)}  ${now.title}", fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (next != null) Text("Dál: ${hm(next.start)}  ${next.title}", fontSize = 11.sp, color = Color(0xFFBBBBBB), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
            ) {
                CtlBtn(Icons.Default.SkipPrevious, "Předchozí") { vm.step(-1); stamp++ }
                CtlBtn(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Přehrát/pauza") { vm.togglePlay(); stamp++ }
                CtlBtn(Icons.Default.SkipNext, "Další") { vm.step(1); stamp++ }
                CtlBtn(if (vm.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Ztlumit") { vm.toggleMute(); stamp++ }
                if (c != null) CtlBtn(if (vm.isFav(c)) Icons.Default.Star else Icons.Default.StarBorder, "Oblíbené") { vm.toggleFav(c); stamp++ }
                CtlBtn(Icons.Default.Subtitles, "Zvuk a titulky") { tracksDlg = true }
                CtlBtn(Icons.Default.PictureInPictureAlt, "Obraz v obraze") { onPip() }
                CtlBtn(if (full) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, "Celá obrazovka") { onToggleFull() }
            }
        }
    }
    if (tracksDlg && !pip) TracksDialog(vm) { tracksDlg = false }
}

@Composable
private fun CtlBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, desc, tint = Color.White) }
}

@Composable
private fun TracksDialog(vm: AppVM, onClose: () -> Unit) {
    val groups = vm.tracks.groups
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Zavřít") } },
        title = { Text("Zvuk a titulky") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val audio = groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                val text = groups.filter { it.type == C.TRACK_TYPE_TEXT }
                Text("Zvuk", color = Accent, fontWeight = FontWeight.Bold)
                if (audio.isEmpty()) Text("Žádné stopy", color = Dim)
                audio.forEach { g ->
                    for (i in 0 until g.length) {
                        val fm = g.getTrackFormat(i)
                        TextButton(onClick = { vm.selectTrack(g, i) }) {
                            Text((if (g.isTrackSelected(i)) "● " else "○ ") + (fm.label ?: fm.language ?: "Stopa ${i + 1}"))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Titulky", color = Accent, fontWeight = FontWeight.Bold)
                TextButton(onClick = { vm.disableText() }) { Text("Vypnuto") }
                text.forEach { g ->
                    for (i in 0 until g.length) {
                        val fm = g.getTrackFormat(i)
                        TextButton(onClick = { vm.selectTrack(g, i) }) {
                            Text((if (g.isTrackSelected(i)) "● " else "○ ") + (fm.label ?: fm.language ?: "Titulky ${i + 1}"))
                        }
                    }
                }
            }
        },
    )
}

// ------------------------------------------------------------------ filtry
@Composable
private fun FilterSheet(vm: AppVM, onClose: () -> Unit) {
    val f = vm.prefs.filter
    val ch = vm.channels
    val countries = remember(ch) { ch.map { it.country }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(60).map { it.key } }
    val groups = remember(ch) { ch.map { it.group }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(60).map { it.key } }
    val srcs = vm.allSources.filter { vm.isEnabled(it) }

    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Filtry", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.setFilter(Filter(sort = f.sort)) }) { Text("Vynulovat") }
            }
            Sect("Stav")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "Vše", "ok" to "Funkční", "notdead" to "Ne-nefunkční", "dead" to "Nefunkční", "unknown" to "Neověřené").forEach { (k, t) ->
                    FilterChip(f.status == k, { vm.setFilter(f.copy(status = k)) }, { Text(t) })
                }
            }
            Sect("Kvalita")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("4K", "FHD", "HD", "SD").forEach { q ->
                    FilterChip(q in f.quality, { vm.setFilter(f.copy(quality = f.quality.toggle(q))) }, { Text(q) })
                }
            }
            Sect("Další")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(f.epg, { vm.setFilter(f.copy(epg = !f.epg)) }, { Text("Má EPG") })
                FilterChip(f.logo, { vm.setFilter(f.copy(logo = !f.logo)) }, { Text("Má logo") })
            }
            Sect("Zdroj")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                srcs.forEach { s -> FilterChip(s.id in f.srcs, { vm.setFilter(f.copy(srcs = f.srcs.toggle(s.id))) }, { Text(s.name) }) }
            }
            Sect("Země")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                countries.forEach { cc -> FilterChip(cc in f.countries, { vm.setFilter(f.copy(countries = f.countries.toggle(cc))) }, { Text(Sources.countryName(cc)) }) }
            }
            Sect("Skupina")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                groups.forEach { g -> FilterChip(g in f.groups, { vm.setFilter(f.copy(groups = f.groups.toggle(g))) }, { Text(g) }) }
            }
        }
    }
}

private fun <T> Set<T>.toggle(x: T) = if (x in this) this - x else this + x

@Composable
private fun Sect(t: String) {
    Text(t, color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
}

// ------------------------------------------------------------------ zdroje
@Composable
private fun SourcesDialog(vm: AppVM, onClose: () -> Unit) {
    var add by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text("Zdroje a nastavení", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Sect("Vzhled")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PALETTES.forEach { p -> FilterChip(vm.prefs.theme == p.key, { vm.setTheme(p.key) }, { Text(p.label) }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Aktualizovat při spuštění", Modifier.weight(1f))
                Switch(vm.prefs.updateOnStart, { vm.setUpdateOnStart(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Skrýt nefunkční kanály", Modifier.weight(1f))
                Switch(vm.prefs.hideDead, { vm.setHideDead(it) })
            }
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.updateAll() }, enabled = !vm.busy) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Aktualizovat vše") }
                OutlinedButton(onClick = { add = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Přidat zdroj") }
            }
            Text(vm.epgInfo, fontSize = 11.sp, color = Dim, modifier = Modifier.padding(vertical = 4.dp))
            OutlinedButton(onClick = { vm.reloadEpg() }, enabled = !vm.epgBusy) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Znovu načíst EPG") }
            val ctx = LocalContext.current
            var crash by remember { mutableStateOf(CrashLog.read(ctx)) }
            if (crash.isNotEmpty()) {
                Sect("Aplikace naposledy spadla")
                Text(crash, fontSize = 10.sp, color = Dim, maxLines = 6, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("TV Watch", crash))
                    }) { Text("Kopírovat chybu") }
                    TextButton(onClick = { CrashLog.clear(ctx); crash = "" }) { Text("Smazat") }
                }
            }
            val all = vm.allSources
            Sources.CATEGORY_ORDER.forEach { cat ->
                val items = all.filter { it.cat == cat }
                if (items.isNotEmpty()) {
                    Sect(cat)
                    items.forEach { s ->
                        val (n, ts, err) = vm.srcStatus(s.id)
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name)
                                val info = when {
                                    err.isNotEmpty() -> "chyba: $err"
                                    n > 0 -> "$n kanálů • ${hm(ts)}"
                                    else -> s.note.ifEmpty { "nenačteno" }
                                }
                                Text(info, fontSize = 11.sp, color = if (err.isNotEmpty()) Bad else Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (s.custom) IconButton(onClick = { vm.removeCustom(s.id) }) { Icon(Icons.Default.Delete, "Odebrat") }
                            Switch(vm.isEnabled(s), { vm.setEnabled(s.id, it) })
                        }
                    }
                }
            }
        }
    }
    if (add) AddSourceDialog({ add = false }) { n, u, cc, e -> vm.addCustom(n, u, cc, e); add = false }
}

@Composable
private fun AddSourceDialog(onClose: () -> Unit, onAdd: (String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var cc by remember { mutableStateOf("") }
    var epg by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Přidat zdroj") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Název") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("URL playlistu (m3u/m3u8)") }, singleLine = true)
                OutlinedTextField(cc, { cc = it.take(2) }, label = { Text("Země (2 písmena, volitelně)") }, singleLine = true)
                OutlinedTextField(epg, { epg = it }, label = { Text("URL EPG (volitelně)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(name.trim(), url.trim(), cc.trim(), epg.trim()) }, enabled = name.isNotBlank() && url.startsWith("http")) { Text("Přidat") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Zrušit") } },
    )
}

@Composable
private fun TextPrompt(title: String, label: String, onClose: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose, title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, label = { Text(label) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onOk(t) }, enabled = t.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Zrušit") } },
    )
}
