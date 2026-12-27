package cz.marek.tvwatch

import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Párování kanálů s programem (EPG). Stejná pravidla má PC verze (epgmatch.py) – měnit v obou.
 * - český program má přednost, potom slovenský; cizí jen pro kanály z dané země,
 * - nic se neodhaduje podle začátku názvu („Nova Fun“ se už nemíchá do „Nova“),
 * - program kanálu je vždy z jediného zdroje.
 */
object EpgMatch {
    private val QUAL = setOf("hd", "fhd", "uhd", "sd", "4k", "hq", "hevc", "h265", "h264", "1080p", "720p", "576p", "540p", "480p", "360p")
    private val FEEDS = setOf("", "sd", "hd", "fhd", "uhd", "4k", "czechia", "czechrepublic", "slovakia", "cz", "sk")
    private val PRE = listOf("televizia", "televize", "tv")
    private val SUF = listOf("television", "televizia", "televize", "channel", "tv")
    private val CANON = mapOf("cinemax1" to "cinemax", "discoverytlc" to "tlc")
    private val ALIASES: Map<String, List<String>> = mapOf(
        "ctd" to "ctdecko ctdctart", "ctdecko" to "ctd ctdctart", "ctart" to "ctdctart", "ctdctart" to "ctdecko ctart",
        "ct4" to "ctsport", "ctsport" to "ct4", "ct4sport" to "ctsport",
        "jednotka" to "stv1 rtvs1 stvr1 rtvsjednotka stvrjednotka", "stvr1" to "jednotka", "rtvs1" to "jednotka",
        "stvrjednotka" to "jednotka", "rtvsjednotka" to "jednotka",
        "dvojka" to "stv2 rtvs2 stvr2 rtvsdvojka stvrdvojka", "stvr2" to "dvojka", "rtvs2" to "dvojka",
        "stvrdvojka" to "dvojka", "rtvsdvojka" to "dvojka",
        "stvr24" to "rtvs24 24", "rtvs24" to "stvr24 24", "24" to "rtvs24 stvr24",
        "sport" to "rtvssport stvrsport", "stvrsport" to "rtvssport sport", "rtvssport" to "sport stvrsport",
        "novainternational" to "novaint novaintl", "primafamily" to "prima",
        "vychodoceska" to "v1tv v1", "v1" to "v1tv",
        "nationalgeographic" to "ngc natgeo", "natgeo" to "nationalgeographic ngc",
        "nationalgeographicwild" to "ngcwild natgeowild", "natgeowild" to "nationalgeographicwild ngcwild",
        "investigationdiscovery" to "id", "eurosport" to "eurosport1", "eurosport1" to "eurosport",
        "crimeandinvestigation" to "crimeandinv", "klasik" to "markizaklasik", "jojplus" to "plus",
        "cnninternational" to "cnn cnnintleurope", "cnn" to "cnnintleurope",
    ).mapValues { it.value.split(' ') }

    private val MARKS = Regex("\\p{Mn}+")
    private val SYMBOLS = Regex("\\p{So}+")
    private val BRACKETS = Regex("[(\\[].*?[)\\]]")
    private val BRACKET = Regex("[()\\[\\]]")
    private val SEP = Regex("[^\\p{L}\\p{N}]+")
    private val ID_CC = Regex("\\.([A-Za-z]{2})$")
    private val cache = ConcurrentHashMap<String, String>()

    /** „ČT 1 HD (1080p) Ⓢ“ → „ct1“ */
    fun norm(s: String): String = cache[s] ?: run {
        val a = Normalizer.normalize(s.replace(SYMBOLS, "").lowercase(), Normalizer.Form.NFKD).replace(MARKS, "")
        val b = a.replace(BRACKETS, " ").replace("+", " plus ").split(SEP).filter { it.isNotEmpty() && it !in QUAL }
            .joinToString("").replace("slagr", "slager")
        val r = CANON[b] ?: b
        if (cache.size > 40_000) cache.clear()
        cache[s] = r
        r
    }

    /** Bez slov TV / Televize / Channel: „tvnova“ → „nova“ */
    fun loose(k0: String): String {
        var k = k0
        PRE.firstOrNull { k.startsWith(it) && k.length - it.length >= 3 }?.let { k = k.removePrefix(it) }
        SUF.firstOrNull { k.endsWith(it) && k.length - it.length >= 3 }?.let { k = k.removeSuffix(it) }
        return k
    }

    /** „CT1.cz@SD“ → („CT1“, „CZ“, „sd“) */
    fun splitId(tid: String): Triple<String, String, String> {
        val base = tid.trim().substringBefore('@')
        val feed = tid.trim().substringAfter('@', "").trim().lowercase()
        val m = ID_CC.find(base) ?: return Triple(base, "", feed)
        return Triple(base.substring(0, m.range.first), Sources.normCc(m.groupValues[1]), feed)
    }

    /** Pořadí zemí, ve kterých se program hledá. */
    fun countriesFor(country: String, tid: String): List<String> {
        val idcc = splitId(tid).second
        val cc = if (idcc == "CZ" || idcc == "SK") idcc else Sources.normCc(country.substringBefore(';'))
        return when {
            cc == "CZ" || cc == "SK" -> listOf("CZ", "SK", "")
            cc.isNotEmpty() -> listOf(cc, "")
            idcc.isNotEmpty() -> listOf(idcc, "")
            else -> listOf("CZ", "SK", "")
        }
    }

    class Key(val tier: Int, val key: String, val only: String)

    fun chanKeys(c: Channel): List<Key> {
        val out = ArrayList<Key>()
        fun add(tier: Int, k: String, only: String = "") {
            if (k.length >= 2 && out.none { it.key == k && it.only == only }) out += Key(tier, k, only)
        }
        val (base, idcc, feed) = splitId(c.tvgId)
        val names = arrayListOf(norm(c.name))
        // „Cinemax.cz@Romania“ je jiná verze kanálu – id se nepoužije
        if (base.isNotEmpty() && feed in FEEDS && names[0] != "ctdctart") names += norm(base)
        for (k in names) { add(0, k); add(0, loose(k)) }
        val cc = idcc.ifEmpty { c.country.uppercase() }
        for (k in names) if ((cc == "CZ" || cc == "SK") && k.endsWith(cc.lowercase()) && k.length >= 5) add(1, k.dropLast(2), cc)
        for (k in names) for (a in ALIASES[k] ?: ALIASES[loose(k)] ?: emptyList()) add(2, a)
        return out
    }

    fun epgKeys(id: String, names: List<String>): Set<String> {
        val ks = LinkedHashSet<String>()
        for (n in listOf(splitId(id).first) + names) {
            val k = norm(n.replace(BRACKET, " "))          // „France 24 (FR)“ není „France 24“
            for (x in listOf(k, loose(k))) if (x.length >= 2) ks += x
        }
        return ks
    }

    fun chanKey(c: Channel) = c.name + "|" + c.tvgId + "|" + c.country

    /** Vybere pro každý kanál nejlepší program z postupně načítaných zdrojů. */
    class Collector(chans: List<Channel>) {
        /** (země, klíč názvu) → kanály, které takový program chtějí; rank = pořadí vhodnosti */
        private val index = HashMap<String, MutableList<Pair<String, Int>>>()
        private val bestRank = HashMap<String, Int>()
        val best = HashMap<String, List<Prog>>()
        private val first = HashMap<String, String>()

        init {
            for (c in chans) {
                val ck = chanKey(c)
                if (first.containsKey(ck)) continue
                val ccs = countriesFor(c.country, c.tvgId)
                first[ck] = ccs[0]
                chanKeys(c).forEachIndexed { i, k ->
                    ccs.forEachIndexed { j, cc ->
                        if (k.only.isEmpty() || k.only == cc)
                            index.getOrPut("$cc|${k.key}") { ArrayList() }.add(ck to (k.tier * 1000 + j * 100 + minOf(i, 99)))
                    }
                }
            }
        }

        fun wants(cc: String, id: String, names: List<String>): List<Pair<String, Int>> {
            val r = HashMap<String, Int>()
            for (k in epgKeys(id, names)) for ((ck, rank) in index["$cc|$k"] ?: continue)
                if (rank < (r[ck] ?: Int.MAX_VALUE)) r[ck] = rank
            return r.filter { (ck, rank) -> rank < (bestRank[ck] ?: Int.MAX_VALUE) }.toList()
        }

        fun offer(ck: String, rank: Int, progs: List<Prog>) {
            if (progs.isNotEmpty() && rank < (bestRank[ck] ?: Int.MAX_VALUE)) { bestRank[ck] = rank; best[ck] = progs }
        }

        fun missing(cc: String) = first.any { (ck, c) -> c == cc && ck !in best }
    }
}
