package cz.marek.tvwatch

import org.json.JSONArray
import java.util.Calendar

/** Položka na Domů: kanál, u pořadů i pořad. */
class HomeItem(val ch: Channel, val prog: Prog?) {
    val key get() = ch.url + "|" + (prog?.start ?: 0L)
}

class HomeRow(val key: String, val title: String, val items: List<HomeItem>)

/** Výběr pořadů a kanálů pro Domů. Stejná pravidla jako TV Watch pro PC. Bez Compose, testuje se na JVM. */
object Home {
    private const val LIMIT = 24
    private const val HOUR = 3600_000L
    private const val SOON = 45 * 60_000L
    private fun w(x: String) = "(?:^|[^a-z0-9])(?:$x)(?:$|[^a-z0-9])"
    /** Žánr podle programu, v pořadí, v jakém se zkouší (na textu bez diakritiky). */
    private val GENRES = listOf(
        "sport" to "sport|fotbal|futbal|football|soccer|hokej|hockey|tenis|tennis|atletik|cyklist|biatlon|lyzov",
        "kids" to "detsk|deti|pohadk|rozpravk|kids|children|animovan|cartoon",
        "docs" to "dokument|documentar|prirod|cestopis|nature",
        "series" to "serial|series|sitcom|soap|telenovel",
        "film" to w("film|filmy|movie|movies|kino|drama|komedie|thriller|western"),
        "news" to "zprav|spravod|news|publicist|aktualit",
        "music" to "hudb|hudobn|music|koncert").map { it.first to Regex(it.second) }
    /** Když program žánr neuvádí, rozhodne zaměření kanálu. */
    private val CHANNELS = listOf(
        "sport" to "sport|arena",
        "kids" to "decko|ct ?:d|jojko|disney|nick|minimax|kids|junior|" + w("rik"),
        "docs" to "docu|dokument|discovery|history|viasat|spektrum|national geo|nat geo|travel",
        "film" to "cinema|film|kino|movie",
        "news" to "news|zpravy|ta3|cnn|24(?:$|[^0-9])",
        "music" to "ocko|music|hudba|slagr|rebel|mtv|" + w("hit")).map { it.first to Regex(it.second) }
    private val marks = Regex("\\p{Mn}+")
    private val known = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val GENRE_ROWS = listOf("film", "series", "sport", "kids", "docs", "news", "music")

    private fun match(s: String, chan: Boolean): String = known.getOrPut("$chan$s") {
        val p = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(marks, "")
        (if (chan) CHANNELS else GENRES).firstOrNull { it.second.containsMatchIn(p) }?.first ?: ""
    }

    fun genre(name: String, p: Prog): String {
        val g = if (p.cat.isNotEmpty()) match(p.cat, false) else match(name, true)
        return if (g == "film" && p.stop - p.start < HOUR) "" else g
    }

    val TITLES = linkedMapOf("now" to "Právě běží", "fav" to "Oblíbené kanály", "soon" to "Začíná za chvíli", "rec" to "Nahrávky ze serveru", "evening" to "Večer v televizi",
        "late" to "Pozdě večer", "film" to "Filmy", "series" to "Seriály", "sport" to "Sport", "kids" to "Pro děti", "docs" to "Dokumenty", "news" to "Zprávy", "music" to "Hudba",
        "plan" to "Naplánované nahrávky", "recent" to "Naposledy sledované")

    fun rowsFrom(a: JSONArray?): List<Pair<String, Boolean>> = (0 until (a?.length() ?: 0)).mapNotNull { i -> a!!.optJSONArray(i)?.let { it.optString(0) to it.optBoolean(1, true) } }

    /** Uložené pořadí řad; neznámé se vynechají a nové přidají na své místo. */
    fun layout(saved: List<Pair<String, Boolean>>): List<Pair<String, Boolean>> {
        val out = saved.filter { it.first in TITLES }.distinctBy { it.first }.toMutableList()
        TITLES.keys.forEachIndexed { i, k -> if (out.none { it.first == k }) out.add(minOf(i, out.size), k to true) }
        return out
    }

    fun greeting(h: Int) = when (h) {
        in 5..8 -> "Dobré ráno"
        in 9..11 -> "Dobré dopoledne"
        in 12..17 -> "Dobré odpoledne"
        in 18..22 -> "Dobrý večer"
        else -> "Dobrou noc"
    }

    /** Začátek hlavního vysílacího času a jestli je to až zítra (pozdě večer se nabídne zítřek). */
    fun evening(now: Long): Pair<Long, Boolean> {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        val tomorrow = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE) >= 21 * 60 + 30
        if (tomorrow) c.add(Calendar.DAY_OF_YEAR, 1)
        c.set(Calendar.HOUR_OF_DAY, 19); c.set(Calendar.MINUTE, 45); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis to tomorrow
    }

    /** dead = kanál teď nefunguje nebo není ověřený; na Domů se neukáže v žádné řadě. programs vrací program kanálu (nebo null); kanály se stejným programem se ukážou jednou. */
    fun rows(favs: List<String>, recent: List<String>, chans: List<Channel>, dead: (String) -> Boolean, programs: (Channel) -> List<Prog>?, now: Long,
        layout: List<Pair<String, Boolean>> = emptyList(), recs: List<HomeItem> = emptyList(), plan: List<HomeItem> = emptyList()): List<HomeRow> {
        val live = HashMap<String, Channel>()
        for (c in chans) { live[c.url] = c; c.alts.forEach { live.putIfAbsent(it, c) } }
        val fav = favs.mapNotNull { live[it] }.distinctBy { it.url }.filter { !dead(it.url) }
        val rec = recent.mapNotNull { live[it] }.distinctBy { it.url }.filter { !dead(it.url) }
        val rest = chans.filter { !dead(it.url) }.sortedBy { when (it.country.uppercase()) { "CZ" -> 0; "SK" -> 1; else -> 2 } }
        val order = (fav + rec + rest).distinctBy { it.url }

        val (e0, tomorrow) = evening(now)
        val e1 = e0 + 2 * HOUR
        val e2 = e1 + 5 * HOUR / 2
        val nowR = ArrayList<HomeItem>(); val soon = ArrayList<HomeItem>(); val eve = ArrayList<HomeItem>()
        val lateL = ArrayList<HomeItem>()
        val genres = GENRE_ROWS.associateWith { ArrayList<HomeItem>() }
        val used = java.util.IdentityHashMap<List<Prog>, Boolean>()
        for (c in order) {
            val list = programs(c) ?: continue
            if (list.isEmpty() || used.put(list, true) != null) continue
            var best: Prog? = null
            var late: Prog? = null
            var hasSoon = false
            val count = HashMap<String, Int>()
            for (p in list) {
                if (p.stop <= now) continue
                if (p.start > now + 24 * HOUR && p.start >= e2) break
                if (p.start <= now) nowR += HomeItem(c, p)
                else if (p.start <= now + SOON && !hasSoon) { hasSoon = true; soon += HomeItem(c, p) }
                if (p.start in e0 until e1 && (best == null || p.stop - p.start > best.stop - best.start)) best = p
                if (p.start in e1 until e2 && (late == null || p.stop - p.start > late.stop - late.start)) late = p
                if (p.start < now + 24 * HOUR) {
                    val g = genre(c.name, p)
                    // nejvýš tři pořady z jednoho kanálu, ať je z čeho vybírat
                    if (g.isNotEmpty() && (count[g] ?: 0) < 3) { count[g] = (count[g] ?: 0) + 1; genres.getValue(g) += HomeItem(c, p) }
                }
            }
            if (best != null) eve += HomeItem(c, best)
            if (late != null) lateL += HomeItem(c, late)
        }
        for (l in genres.values + listOf(soon)) l.sortBy { it.prog!!.start }
        val all = listOf(
            HomeRow("now", "Právě běží", nowR), HomeRow("rec", "Nahrávky ze serveru", recs), HomeRow("fav", "Oblíbené kanály", fav.map { HomeItem(it, null) }),
            HomeRow("evening", if (tomorrow) "Zítra večer v televizi" else "Dnes večer v televizi", eve),
            HomeRow("late", TITLES.getValue("late"), lateL), HomeRow("plan", TITLES.getValue("plan"), plan), HomeRow("soon", "Začíná za chvíli", soon),
            HomeRow("recent", "Naposledy sledované", rec.map { HomeItem(it, null) }),
        ).plus(genres.map { (k, l) -> HomeRow(k, TITLES.getValue(k), l) }).associateBy { it.key }
        return layout(layout).mapNotNull { (k, on) -> all[k].takeIf { on } }.filter { it.items.isNotEmpty() }.map { r -> HomeRow(r.key, r.title, r.items.distinctBy { it.key }.take(LIMIT)) }
    }
}
