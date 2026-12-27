package cz.marek.tvwatch

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.BehindLiveWindowException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private data class SrcData(val chans: List<Channel>, val epg: List<String>, val ts: Long, val err: String)

private const val TROUBLE = 3 * 86_400_000L

class AppVM(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    init { CrashLog.install(app) }

    // ---------------------------------------------------------------- nastavení
    var prefs by mutableStateOf(store.load()); private set

    private fun update(block: (Prefs) -> Prefs) {
        prefs = block(prefs)
        store.save(prefs)
        if (!applying) pushSoon()
    }

    val allSources: List<Source> get() = Sources.catalog + prefs.custom
    fun isEnabled(s: Source) = (prefs.enabled[s.id] ?: s.isDefault) ||
        (s.cat == Sources.CAT_COUNTRY && Sources.normCc(s.cc) in prefs.browsed)
    private fun enabledSources() = allSources.filter { isEnabled(it) }

    // ---------------------------------------------------------------- data
    private val srcData = ConcurrentHashMap<String, SrcData>()
    var channels by mutableStateOf<List<Channel>>(emptyList()); private set
    private var channelIndex: Map<String, Channel> = emptyMap()
    private var headerEpg: List<String> = emptyList()
    val health = mutableStateMapOf<String, Boolean>()
    /** Roste s každou dávkou výsledků kontroly, aby se Domů přepočítalo. */
    var healthRev by mutableIntStateOf(0); private set
    var epg by mutableStateOf<Map<String, List<Prog>>>(emptyMap()); private set
    var nowMs by mutableLongStateOf(System.currentTimeMillis()); private set
    private var epgTs = 0L

    var status by mutableStateOf("")
    var busy by mutableStateOf(false); private set
    var progress by mutableStateOf<Pair<Int, Int>?>(null); private set
    var epgInfo by mutableStateOf("EPG zatím nenačteno"); private set
    var epgBusy by mutableStateOf(false); private set

    // ---------------------------------------------------------------- UI stav
    var home by mutableStateOf(true)          // první záložka Domů
    var tab by mutableStateOf(Section.ALL)
    var query by mutableStateOf("")
    var listSel by mutableStateOf("c:CZSK")   // "c:CZSK" / "c:CZ" … = seznam země, "u:název" = vlastní seznam

    val visible: List<Channel> by derivedStateOf { computeVisible() }

    fun srcStatus(id: String): Triple<Int, Long, String> {
        val d = srcData[id] ?: return Triple(0, 0L, "")
        return Triple(d.chans.size, d.ts, d.err)
    }

    private fun computeVisible(): List<Channel> {
        val f = prefs.filter
        val q = query.trim().lowercase()
        val pool: List<Channel> = when (tab) {
            Section.FAV -> prefs.favs.mapNotNull { channelIndex[it] }.distinct()
            Section.LISTS ->
                if (listSel.startsWith("c:")) {
                    val ccs = Sources.listCountries(listSel)
                    channels.filter { Sources.normCc(it.country) in ccs }
                } else (prefs.lists[listSel.removePrefix("u:")] ?: emptyList()).mapNotNull { channelIndex[it] }.distinct()
            Section.ALL, Section.REC -> channels
        }
        val epgOk = epg.isNotEmpty()
        val rows = pool.filter { c ->
            val h = health[c.url]
            when {
                q.isNotEmpty() && !(c.name.lowercase().contains(q) || c.group.lowercase().contains(q) ||
                    Sources.countryName(c.country).lowercase().contains(q) || c.country.lowercase() == q) -> false
                (tab == Section.ALL || (tab == Section.LISTS && listSel.startsWith("c:"))) && prefs.hideDead && h == false -> false
                f.srcs.isNotEmpty() && c.srcs.none { it in f.srcs } -> false
                f.countries.isNotEmpty() && c.country !in f.countries -> false
                f.groups.isNotEmpty() && c.group !in f.groups -> false
                f.quality.isNotEmpty() && c.quality !in f.quality -> false
                f.status == "ok" && h != true -> false
                f.status == "dead" && h != false -> false
                f.status == "notdead" && h == false -> false
                f.status == "unknown" && h != null -> false
                f.logo && c.logo.isEmpty() -> false
                f.epg && epgOk && epgFor(c) == null -> false
                else -> true
            }
        }
        val rk = mapOf("4K" to 0, "FHD" to 1, "HD" to 2, "" to 3, "SD" to 4)
        return when (f.sort) {
            "name" -> rows.sortedBy { it.name.lowercase() }
            "name_desc" -> rows.sortedByDescending { it.name.lowercase() }
            "group" -> rows.sortedWith(compareBy({ it.group.lowercase() }, { it.name.lowercase() }))
            "country" -> rows.sortedWith(compareBy({ Sources.countryName(it.country).lowercase() }, { it.name.lowercase() }))
            "source" -> rows.sortedWith(compareBy({ it.srcs.firstOrNull() ?: "" }, { it.name.lowercase() }))
            "status" -> rows.sortedWith(compareBy({ when (health[it.url]) { true -> 0; null -> 1; else -> 2 } }, { it.name.lowercase() }))
            "quality" -> rows.sortedWith(compareBy({ rk[it.quality] ?: 3 }, { it.name.lowercase() }))
            else -> rows
        }
    }

    fun epgFor(c: Channel): List<Prog>? = epg[EpgMatch.chanKey(c)]
    fun nowProg(c: Channel): Prog? = epgFor(c)?.firstOrNull { it.start <= nowMs && nowMs < it.stop }
    fun nextProg(c: Channel): Prog? = epgFor(c)?.firstOrNull { it.start >= nowMs }

    // ---------------------------------------------------------------- úpravy nastavení
    fun setEnabled(id: String, on: Boolean) {
        update { it.copy(enabled = it.enabled + (id to on)) }
        if (on && srcData[id] == null) updateAll(only = setOf(id))
        else viewModelScope.launch { rebuild(); if (on) reloadEpg() }
    }

    fun addCustom(name: String, url: String, cc: String, epgUrl: String) {
        val id = Sources.customId(name, url)
        if (prefs.custom.any { it.id == id }) return
        val s = Source(id, name, Sources.rawUrl(url), Sources.CAT_CUSTOM, cc = cc.uppercase(), isDefault = true, custom = true, epg = epgUrl)
        update { it.copy(custom = it.custom + s, enabled = it.enabled + (id to true)) }
        updateAll(only = setOf(id))
    }

    fun removeCustom(id: String) {
        update { it.copy(custom = it.custom.filter { c -> c.id != id }, enabled = it.enabled - id) }
        srcData.remove(id)
        store.srcFile(id).delete()
        viewModelScope.launch { rebuild() }
    }

    fun setFilter(f: Filter) = update { it.copy(filter = f) }
    fun setUpdateOnStart(v: Boolean) = update { it.copy(updateOnStart = v) }
    fun setHideDead(v: Boolean) = update { it.copy(hideDead = v) }
    fun setTheme(k: String) = update { it.copy(theme = k) }

    fun isFav(c: Channel) = c.url in prefs.favs || c.alts.any { it in prefs.favs }
    fun toggleFav(c: Channel) = update {
        if (isFav(c)) it.copy(favs = it.favs.filter { u -> u != c.url && u !in c.alts })
        else it.copy(favs = it.favs + c.url)
    }

    fun createList(name: String) {
        val n = name.trim()
        if (n.isEmpty() || prefs.lists.containsKey(n)) return
        update { it.copy(lists = it.lists + (n to emptyList())) }
        listSel = "u:$n"
    }

    fun deleteList(name: String) {
        update { it.copy(lists = it.lists - name) }
        if (listSel == "u:$name") listSel = "c:CZSK"
    }

    /** Výběr seznamu v záložce Seznamy. Země, která není zapnutá, se sama zapne a stáhne. */
    fun selectList(key: String) {
        listSel = key
        if (!key.startsWith("c:")) return
        for (cc in Sources.listCountries(key)) {
            val src = Sources.catalog.firstOrNull { it.cat == Sources.CAT_COUNTRY && Sources.normCc(it.cc) == cc } ?: continue
            if (isEnabled(src)) continue
            update { it.copy(browsed = (it.browsed.filter { b -> b != cc } + cc).takeLast(5)) }
            updateAll(only = setOf(src.id))
        }
    }

    /** Řádek pod výběrem seznamu: počet kanálů, funkčních a nefunkčních. */
    fun listInfo(shown: Int): String {
        if (!listSel.startsWith("c:")) {
            val n = prefs.lists[listSel.removePrefix("u:")]?.size ?: 0
            return if (n == 0) "Seznam je prázdný – kanál přidáš dlouhým stiskem v záložce Vše." else "Vlastní seznam: $n kanálů"
        }
        val ccs = Sources.listCountries(listSel)
        val pool = channels.filter { Sources.normCc(it.country) in ccs }
        val names = ccs.joinToString(" + ") { Sources.countryName(it) }
        if (pool.isEmpty()) return if (busy) "Kanály země se načítají… ($names)" else "Žádné kanály pro: $names"
        val ok = pool.count { health[it.url] == true }
        val dead = pool.count { health[it.url] == false }
        return "$names: ${pool.size} kanálů • funkčních $ok • nefunkčních $dead" + if (shown != pool.size) " • zobrazeno $shown" else ""
    }

    fun toggleInList(name: String, c: Channel) = update {
        val cur = it.lists[name] ?: emptyList()
        val has = c.url in cur || c.alts.any { u -> u in cur }
        it.copy(lists = it.lists + (name to if (has) cur.filter { u -> u != c.url && u !in c.alts } else cur + c.url))
    }

    fun inList(name: String, c: Channel): Boolean {
        val cur = prefs.lists[name] ?: return false
        return c.url in cur || c.alts.any { it in cur }
    }

    // ---------------------------------------------------------------- načítání zdrojů
    private var updateJob: Job? = null
    private val extraJobs = ArrayList<Job>()      // jednotlivě přidané země a zdroje
    private var healthJob: Job? = null
    private var epgJob: Job? = null
    private var epgAgain = false
    /** Aplikace je vidět; na pozadí se kontrola kanálů pozastaví. */
    @Volatile var foreground = true

    init {
        health.putAll(store.loadHealth())
        viewModelScope.launch {
            // mezipaměť okamžitě
            withContext(Dispatchers.IO) {
                for (s in enabledSources()) {
                    val f = store.srcFile(s.id)
                    if (f.exists()) {
                        try {
                            val (ch, ep) = M3u.parse(f.readText())
                            srcData[s.id] = SrcData(ch, ep, f.lastModified(), "")
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            rebuild()
            if (prefs.updateOnStart || channels.isEmpty()) updateAll() else reloadEpg()
        }
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                nowMs = System.currentTimeMillis()
                // program starší než 3 hodiny (nebo prázdný) se sám obnoví
                if (foreground && !epgBusy && !busy && channels.isNotEmpty() && (epg.isEmpty() || nowMs - epgTs > 3 * 3600_000L) && nowMs - epgTs > 10 * 60_000L) reloadEpg()
            }
        }
    }

    /** Sloučí načtená data zapnutých zdrojů do jednoho seznamu. */
    suspend fun rebuild() {
        val enabled = enabledSources()
        val (merged, hdr) = withContext(Dispatchers.Default) {
            val byUrl = LinkedHashMap<String, Channel>()
            val epgs = LinkedHashSet<String>()
            for (s in enabled) {
                val d = srcData[s.id] ?: continue
                epgs.addAll(d.epg)
                for (c in d.chans) {
                    val ex = byUrl[c.url]
                    if (ex != null) {
                        if (s.id !in ex.srcs) byUrl[c.url] = ex.copy(srcs = ex.srcs + s.id)
                    } else {
                        byUrl[c.url] = c.copy(
                            srcs = listOf(s.id),
                            country = c.country.ifEmpty { s.cc },
                            lang = c.lang.ifEmpty { s.lang },
                        )
                    }
                }
            }
            M3u.merge(byUrl.values.toList(), health.toMap()) to epgs.toList()
        }
        val idx = HashMap<String, Channel>()
        for (c in merged) {
            idx[c.url] = c
            for (a in c.alts) idx.putIfAbsent(a, c)
        }
        channelIndex = idx
        headerEpg = hdr
        channels = merged
        if (!seeded) pushSoon()
    }

    fun updateAll(only: Set<String>? = null) {
        if (only == null) {
            updateJob?.cancel()
            extraJobs.forEach { it.cancel() }; extraJobs.clear()
        }
        val job = viewModelScope.launch {
            try {
                busy = true
                val list = enabledSources().filter { only == null || it.id in only }
                if (list.isEmpty()) { status = "Není zapnutý žádný zdroj kanálů."; return@launch }
                status = "Aktualizuji zdroje…"
                val done = AtomicInteger(0)
                progress = 0 to list.size
                val sem = Semaphore(4)
                coroutineScope {
                    list.map { s ->
                        async(Dispatchers.IO) {
                            sem.withPermit { loadSource(s) }
                            val n = done.incrementAndGet()
                            withContext(Dispatchers.Main) { progress = n to list.size }
                        }
                    }.awaitAll()
                }
                rebuild()
                val bad = list.filter { (srcData[it.id]?.err ?: "").isNotEmpty() }.map { it.name }
                status = "Načteno ${channels.size} kanálů ze ${list.size} zdrojů" +
                    if (bad.isNotEmpty()) " • nenačteno: " + bad.take(3).joinToString(", ") else ""
                reloadEpg()
                startHealth()
            } finally {
                // i po zrušení musí stav skončit, jinak by se už nic neobnovilo
                val me = coroutineContext[Job]
                if ((updateJob === me || updateJob?.isActive != true) && extraJobs.none { it !== me && it.isActive }) { busy = false; if (healthJob?.isActive != true) progress = null }
            }
        }
        if (only == null) updateJob = job else { extraJobs.removeAll { !it.isActive }; extraJobs += job }
    }

    private fun loadSource(s: Source) {
        try {
            val text = Net.text(Sources.rawUrl(s.url))
            val (ch, ep) = M3u.parse(text)
            if (ch.isEmpty()) throw IllegalStateException("v seznamu nejsou žádné kanály")
            store.srcFile(s.id).writeText(text)
            val extra = s.epg.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            srcData[s.id] = SrcData(ch, ep + extra, System.currentTimeMillis(), "")
        } catch (e: Exception) {
            val old = srcData[s.id]
            srcData[s.id] = SrcData(old?.chans ?: emptyList(), old?.epg ?: emptyList(), old?.ts ?: 0L, e.message ?: "chyba")
        }
    }

    // ---------------------------------------------------------------- kontrola funkčnosti
    private fun startHealth() {
        healthJob?.cancel()
        healthJob = viewModelScope.launch { checkHealth() }
    }

    /** Oblíbené první, pak Česko a Slovensko, pak zbytek. Při přehrávání běží jen 2 kontroly, na pozadí žádná. */
    private suspend fun checkHealth() {
        val favs = prefs.favs.toSet()
        val urls = channels.sortedBy { c ->
            when { c.url in favs -> 0; Sources.normCc(c.country) in setOf("CZ", "SK") -> 1; else -> 2 }
        }.map { it.url }
        val altsOf = channels.associate { it.url to it.alts }
        if (urls.isEmpty()) return
        status = "Kontrola funkčnosti kanálů…"
        val next = AtomicInteger(0)
        val done = AtomicInteger(0)
        val batch = ConcurrentHashMap<String, Boolean>()
        fun flush() {
            val snap = HashMap(batch)
            for ((k, v) in snap) batch.remove(k, v)
            if (snap.isNotEmpty()) { health.putAll(snap); healthRev++ }
            progress = done.get() to urls.size
        }
        progress = 0 to urls.size
        coroutineScope {
            val workers = List(12) { w ->
                launch(Dispatchers.IO) {
                    while (true) {
                        while (!foreground || (w >= 2 && playing)) delay(1000)
                        val i = next.getAndIncrement()
                        if (i >= urls.size) break
                        val r = Health.check(urls[i])
                        if (r != null) batch[urls[i]] = r
                        if (r == false) for (alt in altsOf[urls[i]].orEmpty()) {      // hlavní adresa nejde: vyzkoušet záložní, po kontrole se prohodí
                            val x = Health.check(alt) ?: continue
                            batch[alt] = x
                            if (x) break
                        }
                        done.incrementAndGet()
                    }
                }
            }
            // seznam se překresluje nejvýš jednou za 2 s, ne po každé dávce
            while (workers.any { it.isActive }) { delay(2000); flush() }
        }
        flush()
        val all = health.toMap()
        withContext(Dispatchers.IO) { store.saveHealth(all) }
        rebuild()
        val ok = urls.count { health[it] == true }
        val dead = urls.count { health[it] == false }
        status = "Kontrola dokončena: $ok funkčních, $dead nefunkčních."
        progress = null
    }

    // ---------------------------------------------------------------- EPG
    /** Česko a Slovensko vždy první; další země jen ty, které má uživatel zapnuté nebo v oblíbených. */
    private fun wantedCountries(): List<String> {
        val cc = LinkedHashSet(listOf("CZ", "SK"))
        prefs.epgCountries.split(',').forEach { cc += Sources.normCc(it) }
        enabledSources().forEach { cc += Sources.normCc(it.cc) }
        prefs.favs.mapNotNull { channelIndex[it] }.forEach { cc += Sources.normCc(it.country) }
        return cc.filter { it.length == 2 }
    }

    /** Spustí načtení programu. Když už běží, po dokončení se zopakuje (mezitím přibyly kanály). */
    fun reloadEpg() {
        if (epgJob?.isActive == true) { epgAgain = true; return }
        epgJob = viewModelScope.launch {
            try {
                epgBusy = true
                do { epgAgain = false; loadEpg() } while (epgAgain)
            } finally {
                epgBusy = false
            }
        }
    }

    private suspend fun loadEpg() {
        val chans = channels
        if (chans.isEmpty()) { epgInfo = "EPG: nejsou žádné kanály"; return }
        epgInfo = "EPG: stahuji…"
        val now = System.currentTimeMillis()
        val from = now - 6 * 3600_000L
        val to = now + 96 * 3600_000L

        // (země, adresy); u Česka a Slovenska se zkusí i další zdroj, dokud některý kanál nemá program
        val groups = ArrayList<Pair<String, List<String>>>()
        val want = wantedCountries()
        for (cc in want) {
            val c2 = if (cc == "UK") "GB" else cc
            groups += cc to listOf(
                "https://epgshare01.online/epgshare01/epg_ripper_${cc}1.xml.gz",
                "https://epg.pw/xmltv/epg_$c2.xml.gz",
            )
        }
        // hlavičky playlistů: soubory epgshare už máme podle zemí. Free-TV jich uvádí 101 včetně ALL_SOURCES
        // (celý svět, stovky MB) – ty telefon zahltily a míchaly do programu cizí jazyky.
        val extra = (headerEpg + enabledSources().flatMap { it.epg.split(',') }).map { it.trim() }
            .filter { it.startsWith("http") && !it.contains("epgshare01") && !it.contains("epg_ripper_") }.distinct().take(8)
        for (u in extra) groups += "" to listOf(u)

        val log = ArrayList<String>()
        val col = withContext(Dispatchers.Default) { EpgMatch.Collector(chans) }
        for ((cc, urls) in groups) {
            for (url in urls) {
                val short = url.substringAfterLast('/')
                val n = withContext(Dispatchers.IO) {
                    val job = coroutineContext[Job]
                    try {
                        Epg.fetch(url, cc, col, from, to) { job?.isActive != false }.also { log += "$short: $it kanálů" }
                    } catch (e: Exception) {
                        log += "$short: ${e.message ?: e.javaClass.simpleName}"
                        0
                    }
                }
                if (n > 0) epg = HashMap(col.best)
                if (if (cc == "CZ" || cc == "SK") !col.missing(cc) else n > 0) break
            }
        }
        // při výpadku všech zdrojů zůstane dosavadní program
        if (col.best.isNotEmpty()) epg = HashMap(col.best)
        epgTs = System.currentTimeMillis()
        epgInfo = "EPG: ${col.best.size} kanálů s programem • " + log.joinToString(" | ")
    }

    // ---------------------------------------------------------------- přehrávač
    val player: ExoPlayer = ExoPlayer.Builder(app)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply { playWhenReady = true }
    var current by mutableStateOf<Channel?>(null); private set
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(false); private set
    var muted by mutableStateOf(false); private set
    var inPip by mutableStateOf(false)
    var playerError by mutableStateOf<String?>(null); private set
    var tracks by mutableStateOf(Tracks.EMPTY); private set
    private var urlIdx = 0
    private var retries = 0           // pokusy o obnovení od posledního úspěšného přehrávání
    private var goodSince = 0L        // od kdy obraz plynule běží
    private var lastMove = 0L
    private var lastPos = -1L
    private var retryJob: Job? = null
    private var modeIdx = 0   // 0 = první odhad typu streamu, 1 = druhá možnost

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) { buffering = state == Player.STATE_BUFFERING }
            override fun onTracksChanged(t: Tracks) { tracks = t }
            override fun onPlayerError(error: PlaybackException) {
                if (current == null) return
                if (error.cause is BehindLiveWindowException && retries < 5) {
                    retries++
                    player.seekToDefaultPosition(); player.prepare(); return
                }
                recover(error.errorCodeName)
            }
        })
        viewModelScope.launch { while (true) { delay(1000); watchStream() } }
    }

    /** Hlídač: kanál má hrát, ale načítá se příliš dlouho nebo obraz stojí → spojení se obnoví. */
    private fun watchStream() {
        val now = System.currentTimeMillis()
        val waiting = retryJob?.isActive == true
        if (current == null || !player.playWhenReady || waiting || player.playbackState == Player.STATE_IDLE ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) { lastMove = now; return }
        if (player.playbackState == Player.STATE_ENDED) {
            if (player.isCurrentMediaItemSeekable && !player.isCurrentMediaItemLive && player.duration > 0) {   // běžné video skončilo
                if (vod != null) { vodPos = 0; savePos(done = true); player.pause() }
                return
            }
            recover("vysílání se přerušilo"); return
        }
        val pos = player.currentPosition
        if (vod != null && player.playbackState == Player.STATE_READY) {
            vodPos = pos; vodDur = player.duration.coerceAtLeast(0)
            if (now - posSaved > 60_000) savePos()
        }
        if (player.isPlaying && pos != lastPos) {
            lastPos = pos; lastMove = now
            if (goodSince == 0L) goodSince = now
            if (now - goodSince > 20_000) retries = 0
            val u = current?.url
            if (now - goodSince > 300_000 && u != null && u in prefs.trouble) update { it.copy(trouble = it.trouble - u) }      // pět minut bez výpadku
        } else if (now - lastMove > (if (goodSince > 0) 12_000 else 20_000)) recover("stream neodpovídá")
    }

    private var drops: List<Long> = emptyList()

    /** Kanál, který nejde pustit nebo během deseti minut třikrát vypadne, se na pár dní přestane nabízet na Domů. */
    private fun noteDrop(final: Boolean) {
        val now = System.currentTimeMillis()
        drops = drops.filter { now - it < 600_000 } + now
        val u = current?.url ?: return
        if ((final || drops.size >= 3) && vod == null) update { p -> p.copy(trouble = p.trouble.filterValues { now - it < TROUBLE } + (u to now)) }
    }

    /** Pro Domů: kanály ověřené kontrolou, které se v posledních dnech nesekaly. */
    fun playable(): Set<String> {
        val now = System.currentTimeMillis()
        val bad = prefs.trouble.filterValues { now - it < TROUBLE }.keys
        return health.filter { it.value && it.key !in bad }.keys.toSet()
    }

    /** Naplánuje další pokus: nejdřív stejná adresa, pak druhý typ streamu, pak záložní adresy, s rostoucí pauzou. */
    private fun recover(why: String) {
        val ch = current ?: return
        if (retryJob?.isActive == true) return
        vod?.let { v ->                    // nahrávka: nový odkaz (vypršel, nebo se změnila síť) a pokračovat od stejného místa
            if (retries++ >= 6) { player.stop(); playerError = "Nahrávku teď nejde přehrát ($why)"; return }
            retryJob = viewModelScope.launch { delay(minOf(8000L, 500L * retries * retries)); if (vod == v) openRec(v, vodPos) }
            return
        }
        val urls = listOf(ch.url) + ch.alts
        val played = goodSince > 0
        goodSince = 0
        noteDrop(false)
        if (retries >= urls.size * 2 + 2) {
            player.stop()
            playerError = "Kanál nejde přehrát ($why)"
            health[ch.url] = false
            noteDrop(true)
            return
        }
        retries++
        if (!(played && retries == 1)) {
            if (modeIdx == 0) modeIdx = 1 else { modeIdx = 0; urlIdx = (urlIdx + 1) % urls.size }
        }
        retryJob = viewModelScope.launch {
            delay(minOf(6000L, 300L * retries * retries))
            if (current?.url == ch.url && player.playWhenReady) startUrl(urls[urlIdx])
        }
    }

    /** Adresy bez koncovky (např. stream.php?ch=Nova) jsou většinou HLS – ExoPlayer je ale nepozná sám. */
    private fun looksProgressive(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return listOf(".ts", ".mp4", ".mkv", ".mp3", ".aac", ".flv", ".webm", ".avi").any { path.endsWith(it) }
    }

    private fun startUrl(url: String) {
        lastMove = System.currentTimeMillis(); lastPos = -1
        val hls = vod == null && (modeIdx == 0) != looksProgressive(url)
        val item = MediaItem.Builder().setUri(url).apply { if (hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
    }

    // ---------------------------------------------------------------- společný stav, cloud a server pro nahrávání
    private val secrets = Secrets(app)
    val sync = Sync(java.io.File(app.filesDir, "sync"), android.os.Build.MODEL ?: "Telefon",
        listOf(PCloud(secrets::secret, secrets::secret), OneDrive(secrets::secret, secrets::secret))) { prefs.cloud }
    /** Položky společného stavu pro obrazovky; vymění se po každé změně. */
    var shared by mutableStateOf<Map<String, Item>>(emptyMap()); private set
    var syncBusy by mutableStateOf(false); private set
    var syncMsg by mutableStateOf("")
    var syncAt by mutableLongStateOf(0L); private set
    /** Přihlašuje se tahle služba; prázdné = nic. */
    var loginId by mutableStateOf(""); private set
    /** Roste po přihlášení a odhlášení, aby se obrazovka překreslila. */
    var cloudRev by mutableIntStateOf(0); private set
    var recMsg by mutableStateOf("")
    @Volatile private var loginCancel = false
    private var applying = false
    @Volatile private var seeded = false
    private var syncJob: Job? = null
    private var pushJob: Job? = null
    private var syncLast = 0L

    init {
        sync.state.recOnly = prefs.recOnly
        shared = sync.state.items
        sync.state.changed = { mine ->
            viewModelScope.launch {
                shared = sync.state.items
                if (mine) syncSoon(4000)
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(5000)
                val wait = if (tab == Section.REC && !home) 45_000L else 300_000L
                if (foreground && !syncBusy && System.currentTimeMillis() - syncLast > wait) syncNow()
            }
        }
    }

    private fun linked() = sync.target() != null || sync.server() != null

    fun syncSoon(ms: Long) {
        syncJob?.cancel()
        syncJob = viewModelScope.launch { delay(ms); syncNow() }
    }

    fun syncNow() {
        syncLast = System.currentTimeMillis()
        if (syncBusy) { syncSoon(1500); return }
        viewModelScope.launch {
            syncBusy = true
            val diff = HashSet<String>()
            val err = withContext(Dispatchers.IO) {
                if (!linked() || !seeded && !prefs.recOnly) return@withContext ""      // nejdřív musí být ve stavu, co už tu je
                try {
                    sync.exchange()?.let { diff += it }
                    diff += sync.run()
                    if (sync.target() != null) syncAt = System.currentTimeMillis()
                    ""
                } catch (e: CloudError) { e.message.orEmpty() } catch (e: Exception) { if (e is java.io.IOException) "Nejde se připojit k internetu nebo ke cloudu." else "Synchronizace se nepovedla: ${e.message}" }
            }
            syncBusy = false
            syncMsg = err
            applyShared(diff)
        }
    }

    /** Naše nastavení jako položky společného stavu. */
    private fun collect(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        fun arr(l: Collection<Any>) = org.json.JSONArray().also { a -> l.forEach { a.put(it) } }
        out["opt:countries"] = arr(Sources.catalog.filter { it.cat == Sources.CAT_COUNTRY && (prefs.enabled[it.id] ?: it.isDefault) }.map { Sources.normCc(it.cc) }.sorted())
        out["opt:hide_dead"] = prefs.hideDead
        out["mob:theme"] = prefs.theme
        if (prefs.homeRows.isNotEmpty()) out["opt:home"] = arr(prefs.homeRows.map { (k, on) -> arr(listOf(k, on)) })
        fun known(u: String, kind: String): JSONObject = channelIndex[u]?.let { Sync.chan(it).put("url", u) } ?: sync.state.obj("$kind:$u") ?: JSONObject().put("name", u).put("url", u)
        prefs.favs.forEachIndexed { i, u -> out["fav:$u"] = known(u, "fav").put("o", i) }
        prefs.lists.forEach { (n, l) ->
            val old = sync.state["list:$n"] as? org.json.JSONArray
            val had = (0 until (old?.length() ?: 0)).mapNotNull { old!!.optJSONObject(it) }.associateBy { it.optString("url") }
            out["list:$n"] = arr(l.map { u -> had[u] ?: known(u, "fav").also { it.remove("o") } })
        }
        prefs.custom.forEach { out["own:" + it.id] = JSONObject().put("name", it.name).put("url", it.url).put("cc", it.cc).put("epg", it.epg) }
        Sources.catalog.forEach { s -> if (s.cat != Sources.CAT_COUNTRY && s.id != "freetv" && prefs.enabled[s.id] == true) out["src:" + s.id] = true }
        return out
    }

    private fun pushSoon() {
        pushJob?.cancel()
        pushJob = viewModelScope.launch { delay(700); push() }
    }

    /** Změny v nastavení přenese do společného stavu; co z nastavení zmizelo, se odebere. */
    private suspend fun push() {
        if (prefs.recOnly || channelIndex.isEmpty()) return
        val now = collect()
        val first = !seeded
        withContext(Dispatchers.IO) {
            if (first) {
                if (sync.state.fresh) {          // první spuštění: co už tu je, nepřebije nastavení z cloudu
                    sync.state.putAll(now, at = 1)
                    prefs.recent.forEachIndexed { i, u -> channelIndex[u]?.let { sync.state.putAll(mapOf("seen:$u" to Sync.chan(it)), at = (prefs.recent.size - i).toLong()) } }
                    seeded = true
                    return@withContext
                }
            }
            val d = LinkedHashMap<String, Any?>(now)
            // údaje kanálu se mění s každou aktualizací zdrojů; u oblíbených rozhoduje jen výběr a pořadí
            if (favOrder() == prefs.favs) d.keys.removeAll { it.startsWith("fav:") }
            for ((k, x) in sync.state.items) if (x.v != null && k !in now) when (Rules.kind(k)) {
                "fav", "list", "own" -> d[k] = null
                "src" -> if (x.v == true) d[k] = false
            }
            sync.state.putAll(d)
            seeded = true
        }
        if (first) syncSoon(300)
    }

    private fun favOrder() = sync.state.objs("fav").entries.sortedWith(compareBy({ it.value.optInt("o") }, { it.value.optString("name") })).map { it.key }

    /** Převezme změny ostatních zařízení do nastavení. */
    private suspend fun applyShared(diff: Set<String>) {
        if (diff.isEmpty() || prefs.recOnly) return
        val kinds = diff.map { Rules.kind(it) }.toSet()
        val st = sync.state
        var p = prefs
        fun strings(a: Any?) = (a as? org.json.JSONArray)?.let { l -> (0 until l.length()).map { l.getString(it) } } ?: emptyList()
        if ("fav" in kinds) p = p.copy(favs = favOrder())
        if ("list" in kinds) p = p.copy(lists = st.all("list").toSortedMap().mapValues { (_, v) ->
            (v as? org.json.JSONArray)?.let { l -> (0 until l.length()).mapNotNull { i -> l.optJSONObject(i)?.optString("url")?.ifEmpty { null } } } ?: emptyList() })
        if ("seen" in kinds) p = p.copy(recent = st.all("seen").keys.take(24))
        if ("own" in kinds) p = p.copy(custom = st.objs("own").map { (id, o) ->
            Source(id, o.optString("name"), o.optString("url"), Sources.CAT_CUSTOM, cc = o.optString("cc"), isDefault = true, custom = true, epg = o.optString("epg")) })
        val en = HashMap(p.enabled)
        diff.filter { it.startsWith("src:") }.forEach { en[it.substringAfter(':')] = st[it] == true }
        if ("opt:countries" in diff) strings(st["opt:countries"]).takeIf { it.isNotEmpty() }?.let { cc ->
            Sources.catalog.filter { it.cat == Sources.CAT_COUNTRY }.forEach { en[it.id] = Sources.normCc(it.cc) in cc } }
        p = p.copy(enabled = en)
        if ("opt:hide_dead" in diff) (st["opt:hide_dead"] as? Boolean)?.let { p = p.copy(hideDead = it) }
        if ("opt:home" in diff) (st["opt:home"] as? org.json.JSONArray)?.let { p = p.copy(homeRows = Home.rowsFrom(it)) }
        if ("mob:theme" in diff) (st["mob:theme"] as? String)?.let { p = p.copy(theme = it) }
        if (p == prefs) return
        fun on(x: Prefs) = (Sources.catalog + x.custom).filter { x.enabled[it.id] ?: it.isDefault }.map { it.id }.toSet()
        val src = on(p) != on(prefs) || p.custom != prefs.custom
        applying = true
        update { p }
        applying = false
        if (src) { rebuild(); updateAll() }
    }

    fun setHomeRows(l: List<Pair<String, Boolean>>) = update { it.copy(homeRows = l) }
    fun setCloud(id: String) { update { it.copy(cloud = id) }; sync.forget(); syncNow() }

    /** Jen nahrávky: seznamy, oblíbené a vzhled zůstanou každému jeho. */
    fun setRecOnly(on: Boolean) {
        if (on == prefs.recOnly) return
        update { it.copy(recOnly = on) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                sync.state.limit(on); sync.forget()
                if (!on) sync.state.putAll(collect(), at = 1)
            }
            shared = sync.state.items
            syncNow()
        }
    }

    fun signIn(c: Cloud) {
        if (loginId.isNotEmpty()) { loginCancel = true; return }
        val app = getApplication<Application>()
        loginId = c.id; loginCancel = false; syncMsg = ""
        LoginService.start(app)
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                try {
                    c.login({ u ->
                        viewModelScope.launch {
                            runCatching { app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                .onFailure { loginCancel = true }
                        }
                    }, { loginCancel })
                    ""
                } catch (e: CloudError) { e.message.orEmpty() } catch (e: Exception) { "Přihlášení se nepovedlo: ${e.message}" }
            }
            loginId = ""; cloudRev++
            LoginService.stop(app)
            if (msg.isEmpty() && c.logged()) { sync.forget(); syncNow() } else syncMsg = msg
        }
    }

    fun signOut(c: Cloud) { c.logout(); cloudRev++ }

    /** Připojení k serveru po domácí síti PINem, bez cloudu (sdílí se jen nahrávky). */
    fun pairServer() {
        val pc = pcInfo ?: return
        viewModelScope.launch {
            if (sync.target() == null && !prefs.recOnly) { update { it.copy(recOnly = true) }; withContext(Dispatchers.IO) { sync.state.limit(true) } }
            recMsg = "Připojuji…"
            recMsg = withContext(Dispatchers.IO) {
                try { sync.pair(pc.host, pc.port, prefs.pcPin); if (sync.server() != null) "" else "Na počítači není zapnutý server pro nahrávání." }
                catch (e: Exception) { e.message ?: "Nepovedlo se připojit." }
            }
            shared = sync.state.items
        }
    }

    /** Pořad nahraje server; vrací zprávu pro uživatele. */
    fun order(c: Channel, p: Prog): String = sync.order(c, p, sync.state.name).also { syncSoon(100) }
    fun cancelJob(id: String) { sync.state.put("job:$id" to null); syncSoon(100) }

    /** Kopie nahrávky v cloudu: poslat, zastavit posílání, smazat. Dělá to server. */
    fun wantCloud(vid: String, on: Boolean) {
        val v = sync.state.obj("vid:$vid") ?: return
        val d = HashMap<String, Any?>()
        d["up:$vid"] = if (on) true else null
        if (on && v.optString("err").isNotEmpty()) d["vid:$vid"] = JSONObject(v.toString()).put("err", "")
        sync.state.putAll(d)
        syncSoon(100)
    }

    // ---------------------------------------------------------------- přehrávání nahrávek
    /** Přehrávaná nahrávka ze serveru; null = živé vysílání. */
    var vod by mutableStateOf<String?>(null); private set
    var vodPos by mutableLongStateOf(0L); private set
    var vodDur by mutableLongStateOf(0L); private set
    private var posSaved = 0L

    fun playRec(vid: String) {
        savePos()
        enableRemoteMode(false)
        retryJob?.cancel()
        retries = 0; goodSince = 0
        val start = (sync.state["pos:$vid"] as? org.json.JSONArray)?.optInt(0) ?: 0
        retryJob = viewModelScope.launch { openRec(vid, start * 1000L) }
    }

    private suspend fun openRec(vid: String, at: Long) {
        val v = sync.state.obj("vid:$vid") ?: return
        recMsg = "Hledám nahrávku…"
        val r = withContext(Dispatchers.IO) { runCatching { sync.playUrl(vid) } }
        val u = r.getOrNull()
        if (u == null) {
            recMsg = r.exceptionOrNull()?.message ?: "Nahrávku nejde přehrát."
            if (vod == vid) playerError = recMsg
            return
        }
        recMsg = ""
        playerError = null
        posSaved = System.currentTimeMillis()
        vod = vid; vodPos = at; vodDur = v.optInt("dur") * 1000L
        current = Channel(v.optString("name"), u.first, if (u.second) "Nahrávka z cloudu" else "Nahrávka ze serveru")
        startUrl(u.first)
        if (at > 0) player.seekTo(at)
    }

    /** Místo, kde se skončilo, je společné: dokoukat jde i na jiném zařízení. */
    fun savePos(done: Boolean = false) {
        val v = vod ?: return
        posSaved = System.currentTimeMillis()
        if (vodPos < 5000 && !done) return
        val s = vodPos / 1000
        val d = vodDur / 1000
        sync.state.put("pos:$v" to org.json.JSONArray().put(if (done || d > 0 && s > d * .96) 0 else s).put(d))
    }

    // ---------------------------------------------------------------- ovládání PC
    var pcState by mutableStateOf<PcState?>(null); private set
    var pcMsg by mutableStateOf(""); private set
    var pcFound by mutableStateOf<List<PcInfo>>(emptyList()); private set
    var pcScanning by mutableStateOf(false); private set
    /** Když je zapnuto, kanály z telefonu se přehrávají na PC místo v telefonu. */
    var remoteMode by mutableStateOf(false); private set

    val pcInfo: PcInfo? get() = if (prefs.pcHost.isBlank()) null else PcInfo(prefs.pcName.ifBlank { prefs.pcHost }, prefs.pcHost, prefs.pcPort)

    fun pcDiscover() {
        if (pcScanning) return
        viewModelScope.launch {
            pcScanning = true; pcMsg = "Hledám počítače v síti…"
            val r = withContext(Dispatchers.IO) { PcRemote.discover() }
            pcFound = r
            pcMsg = if (r.isEmpty()) "Nic nenalezeno – zadej adresu ručně (je v Nastavení PC verze)." else ""
            pcScanning = false
        }
    }

    fun pcConnect(host: String, pin: String, name: String = "") {
        val h = host.trim()
        if (h.isEmpty()) return
        viewModelScope.launch {
            val pc = PcInfo(name.ifBlank { h }, h, PcRemote.HTTP_PORT)
            val o = withContext(Dispatchers.IO) { PcRemote.call(pc, pin.trim(), "state") }
            val st = PcRemote.state(o)
            if (st == null) { pcMsg = o.optString("error", "Nepodařilo se připojit"); return@launch }
            update { it.copy(pcHost = h, pcPort = pc.port, pcPin = pin.trim(), pcName = o.optString("name", name.ifBlank { h })) }
            pcState = st; pcMsg = ""
        }
    }

    fun pcDisconnect() {
        enableRemoteMode(false)
        update { it.copy(pcHost = "", pcPin = "", pcName = "") }
        pcState = null
    }

    fun enableRemoteMode(on: Boolean) {
        remoteMode = on && pcInfo != null
        if (remoteMode) player.pause()
    }

    private suspend fun pcCall(path: String, body: JSONObject? = null) {
        val pc = pcInfo ?: return
        val o = withContext(Dispatchers.IO) { PcRemote.call(pc, prefs.pcPin, path, body) }
        val st = PcRemote.state(o)
        if (st != null) { pcState = st; pcMsg = "" } else pcMsg = o.optString("error", "Chyba")
    }

    fun pcRefresh() { viewModelScope.launch { pcCall("state") } }

    fun pcSend(cmd: String, value: Int? = null) {
        val b = JSONObject().put("cmd", cmd)
        if (value != null) b.put("value", value)
        viewModelScope.launch { pcCall("cmd", b) }
    }

    /** Pošle kanál na PC (adresa streamu, obraz se nepřenáší). */
    fun pcPlay(c: Channel) {
        viewModelScope.launch {
            pcCall("play", JSONObject().put("url", c.url).put("name", c.name).put("logo", c.logo))
            if (pcMsg.isEmpty()) status = "Přehrávám na PC: ${c.name}"
        }
    }

    // ---------------------------------------------------------------- přehrání na TV (DLNA)
    var tvFound by mutableStateOf<List<DlnaDevice>>(emptyList()); private set
    var tvScanning by mutableStateOf(false); private set
    var tvMsg by mutableStateOf(""); private set
    /** Kanál vybraný v nabídce „Přehrát na TV…“ (jinak se použije právě přehrávaný). */
    var castTarget by mutableStateOf<Channel?>(null)
    private var tvActive: DlnaDevice? = null

    fun tvDiscover() {
        if (tvScanning) return
        viewModelScope.launch {
            tvScanning = true; tvMsg = "Hledám televize v síti…"
            val r = withContext(Dispatchers.IO) { Dlna.discover() }
            tvFound = r
            tvMsg = if (r.isEmpty()) "Nic nenalezeno. TV musí být zapnutá, na stejné Wi-Fi a mít zapnuté DLNA / Media Renderer." else ""
            tvScanning = false
        }
    }

    fun tvPlay(d: DlnaDevice) {
        val c = castTarget ?: current
        if (c == null) { tvMsg = "Nejdřív vyber kanál."; return }
        viewModelScope.launch {
            tvMsg = "Posílám na ${d.name}…"
            val err = withContext(Dispatchers.IO) { Dlna.play(d, c.url, c.name) }
            if (err == null) { tvActive = d; tvMsg = "Hraje na ${d.name}: ${c.name}"; player.pause() } else tvMsg = err
        }
    }

    fun tvStop() {
        val d = tvActive ?: return
        viewModelScope.launch { withContext(Dispatchers.IO) { Dlna.stop(d) }; tvMsg = "Zastaveno na ${d.name}"; tvActive = null }
    }

    fun play(c: Channel) {
        savePos()
        if (remoteMode && pcInfo != null) { pcPlay(c); return }
        retryJob?.cancel()
        retries = 0; goodSince = 0
        current = c
        urlIdx = 0
        modeIdx = 0
        playerError = null
        vod = null
        drops = emptyList()
        startUrl(c.url)
        if (!prefs.recOnly) sync.state.put("seen:" + c.url to Sync.chan(c))
        if (prefs.recent.firstOrNull() != c.url) update { it.copy(recent = (listOf(c.url) + it.recent.filter { u -> u != c.url }).take(24)) }
    }

    fun togglePlay() {
        val c = current
        if (player.isPlaying) player.pause()
        else if (c != null && (playerError != null || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED)) play(c)
        else player.play()
    }

    fun toggleMute() {
        muted = !muted
        player.volume = if (muted) 0f else 1f
    }

    fun seekBy(ms: Long) = seekTo(player.currentPosition + ms)
    fun seekTo(ms: Long) {
        val p = ms.coerceIn(0, player.duration.coerceAtLeast(0))
        vodPos = p; lastMove = System.currentTimeMillis()
        player.seekTo(p)
    }

    fun step(delta: Int) {
        if (vod != null) { seekBy(delta * 30_000L); return }
        val list = visible
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.url == current?.url }
        val n = if (i < 0) 0 else (i + delta + list.size) % list.size
        play(list[n])
    }

    fun selectTrack(g: Tracks.Group, index: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(g.type, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, index))
            .build()
    }

    fun disableText() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    override fun onCleared() {
        savePos()
        player.release()
    }
}
