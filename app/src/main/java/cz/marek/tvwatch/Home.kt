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
    private val FILM = Regex("\\b(film|filmy|movie|movies|feature film|kino)\\b", RegexOption.IGNORE_CASE)
    private val SPORT = Regex("\\b(sport|sporty|sports|fotbal|futbal|football|soccer|hokej|hockey|tenis|tennis)\\b", RegexOption.IGNORE_CASE)

    val TITLES = linkedMapOf("now" to "Právě běží", "rec" to "Nahrávky ze serveru", "fav" to "Oblíbené kanály", "evening" to "Večer v televizi",
        "film" to "Filmy", "sport" to "Sport", "soon" to "Začíná za chvíli", "recent" to "Naposledy sledované")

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

    /** programs vrací program kanálu (nebo null); kanály se stejným programem se ukážou jednou. */
    fun rows(favs: List<String>, recent: List<String>, chans: List<Channel>, dead: (String) -> Boolean, programs: (Channel) -> List<Prog>?, now: Long,
        layout: List<Pair<String, Boolean>> = emptyList(), recs: List<HomeItem> = emptyList()): List<HomeRow> {
        val live = HashMap<String, Channel>()
        for (c in chans) { live[c.url] = c; c.alts.forEach { live.putIfAbsent(it, c) } }
        val fav = favs.mapNotNull { live[it] }.distinctBy { it.url }
        val rec = recent.mapNotNull { live[it] }.distinctBy { it.url }
        val rest = chans.filter { !dead(it.url) }.sortedBy { when (it.country.uppercase()) { "CZ" -> 0; "SK" -> 1; else -> 2 } }
        val order = (fav + rec + rest).distinctBy { it.url }

        val (e0, tomorrow) = evening(now)
        val e1 = e0 + 2 * HOUR
        val nowR = ArrayList<HomeItem>(); val soon = ArrayList<HomeItem>(); val eve = ArrayList<HomeItem>()
        val film = ArrayList<HomeItem>(); val sport = ArrayList<HomeItem>()
        val used = java.util.IdentityHashMap<List<Prog>, Boolean>()
        for (c in order) {
            val list = programs(c) ?: continue
            if (list.isEmpty() || used.put(list, true) != null) continue
            var best: Prog? = null
            var hasSoon = false
            for (p in list) {
                if (p.stop <= now) continue
                if (p.start > now + 24 * HOUR && p.start >= e1) break
                if (p.start <= now) nowR += HomeItem(c, p)
                else if (p.start <= now + SOON && !hasSoon) { hasSoon = true; soon += HomeItem(c, p) }
                if (p.start in e0 until e1 && (best == null || p.stop - p.start > best.stop - best.start)) best = p
                if (p.start < now + 24 * HOUR && p.cat.isNotEmpty()) {
                    if (FILM.containsMatchIn(p.cat) && p.stop - p.start >= HOUR) film += HomeItem(c, p)
                    else if (SPORT.containsMatchIn(p.cat)) sport += HomeItem(c, p)
                }
            }
            if (best != null) eve += HomeItem(c, best)
        }
        for (l in listOf(soon, film, sport)) l.sortBy { it.prog!!.start }
        val all = listOf(
            HomeRow("now", "Právě běží", nowR), HomeRow("rec", "Nahrávky ze serveru", recs), HomeRow("fav", "Oblíbené kanály", fav.map { HomeItem(it, null) }),
            HomeRow("evening", if (tomorrow) "Zítra večer v televizi" else "Dnes večer v televizi", eve),
            HomeRow("film", "Filmy", film), HomeRow("sport", "Sport", sport), HomeRow("soon", "Začíná za chvíli", soon),
            HomeRow("recent", "Naposledy sledované", rec.map { HomeItem(it, null) }),
        ).associateBy { it.key }
        return layout(layout).mapNotNull { (k, on) -> all[k].takeIf { on } }.filter { it.items.isNotEmpty() }.map { r -> HomeRow(r.key, r.title, r.items.distinctBy { it.key }.take(LIMIT)) }
    }
}
