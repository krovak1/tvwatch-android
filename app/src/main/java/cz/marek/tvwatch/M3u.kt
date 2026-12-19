package cz.marek.tvwatch

import java.text.Normalizer

object M3u {
    private val ATTR = Regex("([\\w-]+)=\"([^\"]*)\"")
    private val EPG_HDR = Regex("(?:x-tvg-url|url-tvg)=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
    private val SPLIT = Regex("[,\\s]+")
    private val Q4K = Regex("\\b(4k|uhd|2160p?)\\b", RegexOption.IGNORE_CASE)
    private val QFHD = Regex("\\b(fhd|1080[pi]?)\\b", RegexOption.IGNORE_CASE)
    private val QHD = Regex("\\b(hd|720p?)\\b", RegexOption.IGNORE_CASE)
    private val QSD = Regex("\\b(sd|576p?|480p?|360p?|240p?)\\b", RegexOption.IGNORE_CASE)
    private val MARKS = Regex("\\p{Mn}+")
    private val QUALWORDS = Regex("\\b(hd|fhd|uhd|4k|sd|hq|hevc|h265|h264|1080p|720p|576p|480p)\\b")
    private val BRACKETS = Regex("[(\\[].*?[)\\]]")
    private val NONALNUM = Regex("[^a-z0-9]+")

    fun detectQuality(name: String, url: String): String {
        val t = name + " " + url.takeLast(60)
        return when {
            Q4K.containsMatchIn(t) -> "4K"
            QFHD.containsMatchIn(t) -> "FHD"
            QHD.containsMatchIn(t) -> "HD"
            QSD.containsMatchIn(t) -> "SD"
            else -> ""
        }
    }

    /** Vrátí kanály a seznam EPG URL z hlavičky. */
    fun parse(text: String): Pair<List<Channel>, List<String>> {
        val out = ArrayList<Channel>()
        var epg: List<String> = emptyList()
        var attrs: Map<String, String>? = null
        var name = ""
        var group: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTM3U")) {
                epg = EPG_HDR.find(line)?.groupValues?.get(1)?.split(SPLIT)?.filter { it.isNotBlank() } ?: emptyList()
            } else if (line.startsWith("#EXTINF")) {
                attrs = ATTR.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                name = if (line.contains(',')) line.substringAfterLast(',').trim() else ""
                if (name.isEmpty()) name = attrs["tvg-name"] ?: ""
                group = null
            } else if (line.startsWith("#EXTGRP:")) {
                group = line.substringAfter(':').trim().ifEmpty { null }
            } else if (line.isNotEmpty() && !line.startsWith("#") && attrs != null) {
                val a = attrs
                val nm = name.ifEmpty { "Neznámý kanál" }
                out += Channel(
                    name = nm,
                    url = line,
                    group = group ?: (a["group-title"] ?: "").substringBefore(';').trim().ifEmpty { "Ostatní" },
                    logo = a["tvg-logo"] ?: "",
                    tvgId = a["tvg-id"] ?: "",
                    country = (a["tvg-country"] ?: "").substringBefore(';').trim().uppercase(),
                    lang = (a["tvg-language"] ?: "").substringBefore(';').trim().lowercase(),
                    quality = detectQuality(nm, line),
                )
                attrs = null
            }
        }
        return out to epg
    }

    fun norm(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")
        return n.replace(BRACKETS, "").replace(QUALWORDS, "").replace(NONALNUM, "")
    }

    /** Sloučí kanály se stejným názvem a zemí (HD/SD varianty, záložní URL). */
    fun merge(chans: List<Channel>, health: Map<String, Boolean>): List<Channel> {
        val groups = LinkedHashMap<String, MutableList<Channel>>()
        for (c in chans) {
            val k = norm(c.name).ifEmpty { c.url } + "|" + c.country
            groups.getOrPut(k) { ArrayList() }.add(c)
        }
        val qrank = mapOf("4K" to 0, "FHD" to 1, "HD" to 2, "" to 3, "SD" to 4)
        return groups.values.map { g ->
            if (g.size == 1) g[0] else {
                val sorted = g.sortedWith(
                    compareBy<Channel>({
                        when (health[it.url]) { true -> 0; null -> 1; else -> 2 }
                    }, { qrank[it.quality] ?: 3 })
                )
                val main = sorted[0]
                main.copy(
                    alts = sorted.drop(1).map { it.url }.filter { it != main.url },
                    srcs = g.flatMap { it.srcs }.distinct(),
                )
            }
        }
    }
}
