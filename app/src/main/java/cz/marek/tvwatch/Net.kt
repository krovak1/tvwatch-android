package cz.marek.tvwatch

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.GregorianCalendar
import java.util.TimeZone
import java.util.zip.GZIPInputStream

object Net {
    const val UA = "Mozilla/5.0 (Linux; Android 14) TVWatch/1.0"

    /** Otevře URL a ručně následuje přesměrování (včetně http → https). */
    fun open(url: String, timeoutMs: Int): HttpURLConnection {
        var u = url
        for (i in 0 until 6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", UA)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) throw IOException("přesměrování bez cíle")
                u = URL(URL(u), loc).toString()
            } else {
                return c
            }
        }
        throw IOException("příliš mnoho přesměrování")
    }

    fun text(url: String): String {
        val c = open(url, 25_000)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }
}

object Health {
    /** true = funguje, false = nefunguje, null = nelze ověřit (rtmp, udp, rtsp …). */
    fun check(url: String): Boolean? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        for (attempt in 0..1) {
            try {
                val c = Net.open(url, 6_000)
                try {
                    val code = c.responseCode
                    if (code in listOf(401, 403, 404, 410, 451)) return false
                    if (code !in 200..299) continue
                    val ctype = (c.contentType ?: "").lowercase()
                    val buf = ByteArray(4096)
                    val n = c.inputStream.read(buf)
                    if (n <= 0) return false
                    val head = String(buf, 0, n, Charsets.ISO_8859_1)
                    return if (url.contains(".m3u8", true) || ctype.contains("mpegurl")) {
                        head.contains("#EXTM3U") || head.contains("#EXT-X")
                    } else {
                        !ctype.startsWith("text/html")
                    }
                } finally {
                    c.disconnect()
                }
            } catch (_: Exception) {
            }
        }
        return false
    }
}

object Epg {
    private fun ts(s: String): Long {
        val t = s.trim()
        if (t.length < 14) return 0
        return try {
            val cal = GregorianCalendar(TimeZone.getTimeZone("UTC"))
            cal.clear()
            cal.set(
                t.substring(0, 4).toInt(), t.substring(4, 6).toInt() - 1, t.substring(6, 8).toInt(),
                t.substring(8, 10).toInt(), t.substring(10, 12).toInt(), t.substring(12, 14).toInt(),
            )
            var ms = cal.timeInMillis
            val rest = t.substring(14).trim()
            if (rest.length >= 5 && (rest[0] == '+' || rest[0] == '-')) {
                val sign = if (rest[0] == '-') -1 else 1
                val h = rest.substring(1, 3).toInt()
                val m = rest.substring(3, 5).toInt()
                ms -= sign * (h * 60 + m) * 60_000L
            }
            ms
        } catch (_: Exception) {
            0
        }
    }

    fun normId(s: String) = s.trim().lowercase().substringBefore('@')

    /**
     * Streamově načte XMLTV (i .gz). Kanály XMLTV se přiřadí k našim buď podle id (idKeys),
     * nebo podle zobrazovaného názvu (nameKeys). Výsledek je pod našimi klíči.
     */
    fun parse(
        raw: InputStream,
        idKeys: Map<String, String>,
        nameKeys: Map<String, List<String>>,
        from: Long, to: Long,
    ): Map<String, List<Prog>> {
        val ins = BufferedInputStream(raw)
        ins.mark(4)
        val b0 = ins.read()
        val b1 = ins.read()
        ins.reset()
        val stream: InputStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(ins) else ins
        val p = Xml.newPullParser()
        p.setInput(stream, null)
        val res = HashMap<String, MutableList<Prog>>()
        val xmlToKeys = HashMap<String, List<String>>()
        var curId = ""
        var names = ArrayList<String>()
        var ch = ""
        var keys: List<String> = emptyList()
        var start = 0L
        var stop = 0L
        var title = ""
        var desc = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "channel" -> { curId = p.getAttributeValue(null, "id") ?: ""; names = ArrayList() }
                    "display-name" -> names.add(p.nextText())
                    "programme" -> {
                        ch = (p.getAttributeValue(null, "channel") ?: "").trim().lowercase()
                        keys = xmlToKeys[ch] ?: idKeys[normId(ch)]?.let { listOf(it) } ?: emptyList()
                        start = ts(p.getAttributeValue(null, "start") ?: "")
                        stop = ts(p.getAttributeValue(null, "stop") ?: "")
                        title = ""
                        desc = ""
                    }
                    "title" -> if (title.isEmpty()) title = p.nextText()
                    "desc" -> if (desc.isEmpty()) desc = p.nextText()
                }
            } else if (ev == XmlPullParser.END_TAG) {
                if (p.name == "channel") {
                    val k = LinkedHashSet<String>()
                    idKeys[normId(curId)]?.let { k.add(it) }
                    for (n in names + curId.substringBefore('.')) {
                        val nn = M3u.norm(n)
                        if (nn.isEmpty()) continue
                        nameKeys[nn]?.let { k.addAll(it) }
                    }
                    if (k.isEmpty()) {
                        // poslední možnost: shoda na začátek názvu ("ct1" ↔ "ct1sport"), ale ne "ct2" ↔ "ct24"
                        for (n in names + curId.substringBefore('.')) {
                            val nn = M3u.norm(n)
                            if (nn.length < 3) continue
                            for ((nk, ks) in nameKeys) {
                                if (nk.length < 3 || nk == nn) continue
                                val (a, b) = if (nk.length < nn.length) nk to nn else nn to nk
                                if (b.startsWith(a) && b.length - a.length <= 3 && !b[a.length].isDigit()) { k.addAll(ks); break }
                            }
                            if (k.isNotEmpty()) break
                        }
                    }
                    if (k.isNotEmpty()) xmlToKeys[curId.trim().lowercase()] = k.toList()
                } else if (p.name == "programme") {
                    if (keys.isNotEmpty() && stop > from && start < to && start > 0) {
                        val pr = Prog(start, stop, title.trim(), desc.trim())
                        for (k in keys) res.getOrPut(k) { ArrayList() }.add(pr)
                    }
                }
            }
            ev = p.next()
        }
        res.values.forEach { l -> l.sortBy { it.start } }
        return res
    }

    fun fetch(
        url: String, idKeys: Map<String, String>, nameKeys: Map<String, List<String>>, from: Long, to: Long,
    ): Map<String, List<Prog>> {
        val c = Net.open(url, 30_000)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { parse(it, idKeys, nameKeys, from, to) }
        } finally {
            c.disconnect()
        }
    }
}
