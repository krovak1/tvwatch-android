package cz.marek.tvwatch

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
private fun dur(ms: Long) = (ms / 1000).let { s -> if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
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
    var focus by remember { mutableStateOf<Prog?>(null) }
    ApplyFullscreen(fullscreen)
    // Telefon: otočení na šířku při přehrávání = celá obrazovka, otočení zpět = návrat do seznamu
    LaunchedEffect(compactLandscape) { fullscreen = compactLandscape && vm.current != null }
    // Android TV: po výběru kanálu se rovnou přejde na celou obrazovku
    LaunchedEffect(vm.current?.url) { if ((tv || compactLandscape) && vm.current != null) fullscreen = true }
    KeepAwake(vm.current != null && (vm.playing || vm.buffering))
    androidx.activity.compose.BackHandler(enabled = fullscreen && !showSources) { fullscreen = false }
    androidx.activity.compose.BackHandler(enabled = showSources) { showSources = false }
    androidx.activity.compose.BackHandler(enabled = !vm.home && !fullscreen && !showSources) { vm.home = true }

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
        } else Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar(vm, { showFilter = true }, { showPc = true }, { showSources = true })
            val openProgram = { focus = null; program = null to ((program?.second ?: 0) + 1) }
            val openFor = { c: Channel, p: Prog? -> focus = p; program = c to 0 }
            val settings = { showSources = true }
            if ((vm.home || vm.tab == Section.REC) && vm.query.isBlank() && vm.current == null) {
                // nic nehraje: Domů přes celou šířku, prázdný přehrávač by jen zabíral místo
                ChannelPane(vm, { showPc = true }, openProgram, openFor, settings, Modifier.weight(1f).fillMaxWidth())
            } else if (wide) Row(Modifier.weight(1f).padding(end = 14.dp, bottom = 14.dp)) {
                ChannelPane(vm, { showPc = true }, openProgram, openFor, settings, Modifier.width(paneWidth).fillMaxHeight())
                PlayerPane(vm, false, { fullscreen = true }, Modifier.weight(1f).fillMaxHeight().padding(top = 6.dp).clip(RoundedCornerShape(18.dp)), onPip = onPip, onProgram = { focus = null; program = vm.current to 0 })
            } else {
                PlayerPane(vm, false, { fullscreen = true }, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(18.dp)), onPip = onPip, onProgram = { focus = null; program = vm.current to 0 })
                ChannelPane(vm, { showPc = true }, openProgram, openFor, settings, Modifier.weight(1f).fillMaxWidth(), grid = tablet)
            }
        }
        AnimatedVisibility(showSources, enter = slideInHorizontally { it }, exit = slideOutHorizontally { it }) { SettingsScreen(vm) { showSources = false } }
    }
    if (showFilter) FilterSheet(vm) { showFilter = false }
    if (showPc) PcRemoteSheet(vm) { showPc = false; vm.castTarget = null }
    program?.let { (ch, k) -> key(k) { ProgramScreen(vm, ch, focus) { program = null } } }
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

// ------------------------------------------------------------------ horní lišta
@Composable
private fun TopBar(vm: AppVM, onFilter: () -> Unit, onPc: () -> Unit, onSettings: () -> Unit) {
    var search by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val f = vm.prefs.filter
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (search || vm.query.isNotEmpty()) {
            val fr = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (search) runCatching { fr.requestFocus() } }
            SearchField(vm.query, "Hledat kanál…", { vm.query = it }, Modifier.weight(1f).focusRequester(fr))
            IconButton(onClick = { search = false; vm.query = "" }) { Icon(Icons.Default.Close, "Zavřít hledání", tint = Dim) }
        } else {
            val w = LocalConfiguration.current.screenWidthDp
            val small = Modifier.size(if (w < 400) 42.dp else 46.dp)
            Image(painterResource(R.drawable.ic_fg), null, Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(accentBrush()).scale(1.35f))
            Text(if (w < 340) "" else "TV Watch", fontWeight = FontWeight.Bold, fontSize = if (w < 400) 16.sp else 19.sp, softWrap = false, maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = 10.dp))
            IconButton(onClick = { search = true }, small) { Icon(Icons.Default.Search, "Hledat", tint = Dim) }
            Box {
                IconButton(onClick = { sortMenu = true }, small) { Icon(Icons.Default.SortByAlpha, "Řazení", tint = if (f.sort != "list") Accent else Dim) }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    for ((k, t) in SORTS) DropdownMenuItem(
                        text = { Text(t, fontWeight = if (f.sort == k) FontWeight.Bold else FontWeight.Normal) },
                        onClick = { vm.setFilter(f.copy(sort = k)); sortMenu = false },
                        trailingIcon = { if (f.sort == k) Icon(Icons.Default.Check, "vybráno", tint = Accent) },
                    )
                }
            }
            IconButton(onClick = onFilter, small) { Icon(Icons.Default.FilterList, "Filtry", tint = if (f.activeCount() > 0) Accent else Dim) }
            IconButton(onClick = onPc, small) { Icon(Icons.Default.Cast, "Ovládání PC a televize", tint = if (vm.remoteMode) Accent else Dim) }
            IconButton(onClick = onSettings, small) { Icon(Icons.Default.Settings, "Nastavení", tint = Dim) }
        }
    }
}

@Composable
private fun SearchField(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier) {
    BasicTextField(value, onChange, modifier.height(42.dp), singleLine = true, cursorBrush = SolidColor(Accent),
        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)) { inner ->
        Row(Modifier.fillMaxSize().clip(RoundedCornerShape(21.dp)).background(Surface2).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, null, tint = Dim, modifier = Modifier.size(18.dp))
            Box(Modifier.padding(start = 8.dp)) { if (value.isEmpty()) Text(hint, color = Dim, fontSize = 15.sp, maxLines = 1); inner() }
        }
    }
}

/** Logo kanálu, bez loga barevná dlaždice s iniciálami. */
@Composable
fun ChannelLogo(c: Channel, size: Dp) {
    val m = Modifier.size(size).clip(RoundedCornerShape(size * .24f))
    if (c.logo.isNotEmpty()) Box(m.background(Surface2), Alignment.Center) {
        AsyncImage(c.logo, null, Modifier.fillMaxSize().padding(size * .1f), contentScale = ContentScale.Fit)
    } else Box(m.background(tileBrush(c.name)), Alignment.Center) {
        val s = initials(c.name)
        Text(s, color = Color.White.copy(alpha = .9f), fontWeight = FontWeight.Bold, fontSize = (size.value * (if (s.length < 3) .36f else .26f)).sp, maxLines = 1)
    }
}

// ------------------------------------------------------------------ seznam kanálů
@Composable
private fun ChannelPane(vm: AppVM, onPc: () -> Unit, onProgram: () -> Unit, onOpen: (Channel, Prog?) -> Unit, onSettings: () -> Unit, modifier: Modifier, grid: Boolean = false) {
    var menuFor by remember { mutableStateOf<Channel?>(null) }
    var newList by remember { mutableStateOf(false) }
    val list = vm.visible
    val rec = !vm.home && vm.tab == Section.REC && vm.query.isBlank()
    val home = vm.home && vm.query.isBlank()          // hledání se vždy ukáže v seznamu kanálů

    Column(modifier) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
            @Composable fun T(on: Boolean, t: String, go: () -> Unit) = Box(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = go).padding(horizontal = 8.dp), Alignment.Center) {
                Text(t, maxLines = 1, softWrap = false, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (on) Accent else Dim, modifier = Modifier.padding(vertical = 13.dp))
                if (on) Box(Modifier.align(Alignment.BottomCenter).width(26.dp).height(3.dp).clip(CircleShape).background(accentBrush()))
            }
            T(home, "Domů") { vm.home = true; vm.query = "" }
            T(!home && vm.tab == Section.ALL, "Vše") { vm.home = false; vm.tab = Section.ALL }
            T(!home && vm.tab == Section.FAV, "Oblíbené") { vm.home = false; vm.tab = Section.FAV }
            T(!home && vm.tab == Section.LISTS, "Seznamy") { vm.home = false; vm.tab = Section.LISTS }
            T(false, "Program", onProgram)
            T(!home && vm.tab == Section.REC, "Nahrávky") { vm.home = false; vm.tab = Section.REC; vm.query = "" }
        }
        HorizontalDivider(color = Border)

        if (!home && vm.tab == Section.LISTS) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp),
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
                vm.listInfo(list.size), Modifier.padding(horizontal = 14.dp), fontSize = 11.sp, color = Dim,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }

        val prog = vm.progress
        if (vm.busy || (!home && !rec && vm.status.isNotEmpty())) {
            if (prog != null) LinearProgressIndicator(progress = { prog.first / prog.second.coerceAtLeast(1).toFloat() }, Modifier.fillMaxWidth().height(2.dp))
            Text(
                "${vm.status}${if (!home && list.isNotEmpty()) " • zobrazeno ${list.size}" else ""}",
                Modifier.padding(horizontal = 14.dp, vertical = 3.dp), fontSize = 11.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        if (home) HomeContent(vm, { menuFor = it }, onOpen, Modifier.fillMaxSize())
        else if (rec) RecordingsContent(vm, onSettings, Modifier.fillMaxSize())
        else if (list.isEmpty()) {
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
                LazyVerticalGrid(GridCells.Adaptive(320.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp, 8.dp, 14.dp, 16.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.url }) { c ->
                        ChannelRow(vm, c, vm.current?.url == c.url,
                            onClick = { vm.play(c) }, onLong = { menuFor = c })
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp, 8.dp, 14.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

private val TILES = mapOf(
    "tv" to grad(0xFF14B8A6, 0xFF0EA5E9), "guide" to grad(0xFFA855F7, 0xFFEC4899), "src" to grad(0xFF22C55E, 0xFF14B8A6),
    "cloud" to grad(0xFF38BDF8, 0xFF2563EB), "look" to grad(0xFFEC4899, 0xFFF59E0B), "bad" to grad(0xFFEF4444, 0xFFB91C1C),
)

private fun grad(a: Long, b: Long) = androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(a), Color(b)))

private val SORTS = listOf(
    "list" to "Pořadí ze zdroje", "name" to "Název A–Z", "name_desc" to "Název Z–A",
    "group" to "Skupina", "country" to "Země", "source" to "Zdroj", "status" to "Stav (funkční první)", "quality" to "Kvalita",
)

@Composable
private fun ChannelRow(vm: AppVM, c: Channel, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val h = vm.health[c.url]
    val now = vm.nowProg(c)
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (selected) Sel else MaterialTheme.colorScheme.surface)
            .border(1.dp, if (selected) Accent else Border, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogo(c, 46.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                    color = if (selected) Accent else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f, false))
                if (c.quality.isNotEmpty()) Text(c.quality, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Accent,
                    modifier = Modifier.padding(start = 7.dp).clip(RoundedCornerShape(8.dp)).background(Accent.copy(alpha = .16f)).padding(horizontal = 6.dp, vertical = 1.dp))
            }
            val sub = if (now != null) "${hm(now.start)}–${hm(now.stop)}  ${now.title}"
            else listOf(c.group, Sources.countryName(c.country)).filter { it.isNotEmpty() }.joinToString(" • ")
            Text(sub, fontSize = 12.sp, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                val p = ((vm.nowMs - now.start).toFloat() / (now.stop - now.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(3.dp).clip(CircleShape).background(Border)) {
                    Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(accentBrush()))
                }
            }
        }
        if (vm.isFav(c)) Icon(Icons.Default.Star, "Oblíbené", Modifier.padding(end = 8.dp).size(16.dp), tint = Color(0xFFFFC107))
        Box(Modifier.size(9.dp).clip(CircleShape).background(when (h) { true -> Ok; false -> Bad; null -> Border }))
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
        if (c == null) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), Arrangement.Center, Alignment.CenterHorizontally) {
            Box(Modifier.size(54.dp).clip(RoundedCornerShape(15.dp)).background(accentBrush()), Alignment.Center) { Icon(Icons.Default.Tv, null, Modifier.size(30.dp), tint = Color.White) }
            Text("Vyber kanál ze seznamu", Modifier.padding(top = 12.dp), color = Dim, fontSize = 14.sp)
        }
        if (vm.buffering && c != null && vm.playerError == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        vm.playerError?.let {
            Text(it, Modifier.align(Alignment.Center).background(Color(0xAA000000), RoundedCornerShape(8.dp)).padding(12.dp), color = Bad)
        }
        if (controls && !pip && c != null) {
            val now = c?.let { vm.nowProg(it) }
            val next = c?.let { vm.nextProg(it) }
            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color(0x99000000)).clickable { if (c != null) onProgram() }.padding(10.dp),
            ) {
                Text(c?.name ?: "", fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (now != null) Text("Teď: ${hm(now.start)}–${hm(now.stop)}  ${now.title}", fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (next != null) Text("Dál: ${hm(next.start)}  ${next.title}", fontSize = 11.sp, color = Color(0xFFBBBBBB), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (vm.vod != null && vm.vodDur > 0) Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 14.dp)) {
                var drag by remember { mutableStateOf<Float?>(null) }
                val at = drag ?: (vm.vodPos.toFloat() / vm.vodDur).coerceIn(0f, 1f)
                Slider(at, { drag = it; stamp++ }, valueRange = 0f..1f, onValueChangeFinished = { drag?.let { vm.seekTo((it * vm.vodDur).toLong()) }; drag = null })
                Text("${dur((at * vm.vodDur).toLong())} / ${dur(vm.vodDur)}", fontSize = 11.sp, color = Color.White, modifier = Modifier.padding(bottom = 4.dp))
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
            ) {
                val v = vm.vod != null
                CtlBtn(if (v) Icons.Default.Replay30 else Icons.Default.SkipPrevious, if (v) "O 30 s zpět" else "Předchozí") { vm.step(-1); stamp++ }
                Box(Modifier.size(44.dp).clip(CircleShape).background(accentBrush()).clickable { vm.togglePlay(); stamp++ }, Alignment.Center) {
                    Icon(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Přehrát/pauza", tint = Color.White)
                }
                CtlBtn(if (v) Icons.Default.Forward30 else Icons.Default.SkipNext, if (v) "O 30 s dál" else "Další") { vm.step(1); stamp++ }
                CtlBtn(if (vm.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "Ztlumit") { vm.toggleMute(); stamp++ }
                if (c != null && !v) CtlBtn(if (vm.isFav(c)) Icons.Default.Star else Icons.Default.StarBorder, "Oblíbené") { vm.toggleFav(c); stamp++ }
                CtlBtn(Icons.Default.Subtitles, "Zvuk a titulky") { tracksDlg = true }
                CtlBtn(Icons.Default.PictureInPictureAlt, "Obraz v obraze") { onPip() }
                CtlBtn(if (full) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, "Celá obrazovka") { onToggleFull() }
            }
        }
    }
    if (tracksDlg && !pip) TracksDialog(vm) { tracksDlg = false }
}

@Composable
private fun CtlBtn(icon: ImageVector, desc: String, onClick: () -> Unit) {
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

    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surface) {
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

// ------------------------------------------------------------------ nastavení a zdroje
@Composable
private fun SetCard(title: String, icon: ImageVector, tile: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface).border(1.dp, Border, shape).padding(16.dp)) {
        Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(TILES.getValue(tile)), Alignment.Center) { Icon(icon, null, Modifier.size(15.dp), tint = Color.White) }
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
        }
        content()
    }
}

@Composable
private fun Toggle(text: String, on: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f)); Switch(on, set)
}

@Composable
private fun SettingsScreen(vm: AppVM, onClose: () -> Unit) {
    var add by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var crash by remember { mutableStateOf(CrashLog.read(ctx)) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
                Text("Nastavení", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (crash.isNotEmpty()) SetCard("Aplikace naposledy spadla", Icons.Default.Warning, "bad") {
                    Text(crash, fontSize = 10.sp, color = Dim, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText("TV Watch", crash))
                        }) { Text("Kopírovat chybu") }
                        TextButton(onClick = { CrashLog.clear(ctx); crash = "" }) { Text("Smazat") }
                    }
                }
                SetCard("Vzhled", Icons.Default.Palette, "look") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (listOf("system" to "Podle telefonu") + PALETTES.map { it.key to it.label }).forEach { (k, n) ->
                            FilterChip(vm.prefs.theme == k, { vm.setTheme(k) }, { Text(n) })
                        }
                    }
                }
                SetCard("Cloud a server", Icons.Default.Cloud, "cloud") { CloudSettings(vm) }
                SetCard("Kanály", Icons.Default.Tv, "tv") {
                    Toggle("Aktualizovat při spuštění", vm.prefs.updateOnStart) { vm.setUpdateOnStart(it) }
                    Toggle("Skrýt nefunkční kanály", vm.prefs.hideDead) { vm.setHideDead(it) }
                    Button(onClick = { vm.updateAll() }, enabled = !vm.busy, modifier = Modifier.padding(top = 6.dp)) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Aktualizovat vše") }
                }
                SetCard("Program", Icons.Default.CalendarMonth, "guide") {
                    Text(vm.epgInfo, fontSize = 11.sp, color = Dim)
                    OutlinedButton(onClick = { vm.reloadEpg() }, enabled = !vm.epgBusy, modifier = Modifier.padding(top = 6.dp)) { Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Znovu načíst program") }
                }
                SetCard("Zdroje", Icons.Default.Public, "src") {
                    OutlinedButton(onClick = { add = true }) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text("Přidat zdroj") }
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
