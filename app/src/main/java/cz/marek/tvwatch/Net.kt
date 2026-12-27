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
    /** Přečte začátek odpovědi; u videa stačí kousek, playlist se přečte celý. */
    private fun InputStream.head(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) {
            val n = read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            if (out.size() >= 1500 && !String(out.toByteArray(), 0, minOf(out.size(), 4096), Charsets.ISO_8859_1).contains("#EXT")) break
        }
        return out.toByteArray()
    }

    private fun <T> get(url: String, max: Int, f: (ByteArray, HttpURLConnection) -> T): T {
        val c = Net.open(url, 6_000)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.use { f(it.head(max), c) }
        } finally { c.disconnect() }
    }

    /** Playlist nestačí: musí z něj jít stáhnout i kousek videa (nefunkční kanály často vrací playlist bez obrazu). */
    private fun plays(text: String, base: String, depth: Int): Boolean {
        val l = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (l.any { it.startsWith("#EXT-X-KEY") && (it.contains("SAMPLE-AES") || it.contains("widevine", true) || it.contains("playready", true)) }) return false      // chráněné vysílání
        val variants = l.indices.filter { l[it].startsWith("#EXT-X-STREAM-INF") && it + 1 < l.size && !l[it + 1].startsWith("#") }.map { l[it + 1] }
        if (variants.isNotEmpty()) return depth < 2 && variants.take(2).any { v ->
            try { get(URL(URL(base), v).toString(), 400_000) { b, c -> plays(String(b, Charsets.UTF_8), c.url.toString(), depth + 1) } } catch (_: IOException) { false }
        }
        val seg = l.lastOrNull { !it.startsWith("#") } ?: return false
        return get(URL(URL(base), seg).toString(), 1500) { b, c -> b.size >= 188 && !(c.contentType ?: "").startsWith("text/html", true) }
    }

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
                    val head = c.inputStream.use { it.head(400_000) }
                    if (head.isEmpty()) return false
                    val text = String(head, Charsets.UTF_8)
                    if (!text.take(4096).contains("#EXTM3U") && !text.take(4096).contains("#EXT-X"))
                        return !url.contains(".m3u8", true) && !ctype.contains("mpegurl") && !ctype.startsWith("text/html")
                    if (plays(text, c.url.toString(), 0)) return true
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

    private class LimitStream(ins: InputStream, private var left: Long) : java.io.FilterInputStream(ins) {
        private fun took(n: Int): Int { if (n > 0) { left -= n; if (left < 0) throw IOException("soubor EPG je příliš velký") }; return n }
        override fun read(): Int = super.read().also { if (it >= 0) took(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = took(super.read(b, off, len))
    }

    private fun langRank(l: String?): Int = when ((l ?: "").lowercase().take(2)) { "cs" -> 0; "sk" -> 1; else -> 2 }

    /**
     * Průběžně čte XMLTV (i .gz) a do [col] předá program jen těch stanic, které některý náš kanál chce.
     * Text se bere česky, jinak slovensky, jinak první uvedený. Vrací počet kanálů, které dostaly program.
     * Soubor poškozený uprostřed se využije aspoň po místo chyby.
     */
    fun parse(raw: InputStream, cc: String, col: EpgMatch.Collector, from: Long, to: Long, active: () -> Boolean = { true }): Int {
        val ins = BufferedInputStream(raw, 65536)
        ins.mark(4)
        val b0 = ins.read()
        val b1 = ins.read()
        ins.reset()
        val stream: InputStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(ins, 65536) else ins
        val p = Xml.newPullParser()
        p.setInput(LimitStream(stream, 700_000_000L), null)
        val wants = HashMap<String, List<Pair<String, Int>>>()
        val res = LinkedHashMap<String, MutableList<Prog>>()
        var id = ""
        var names = ArrayList<String>()
        var inProg = false
        var start = 0L
        var stop = 0L
        var title = ""; var titleRank = 9
        var desc = ""; var descRank = 9
        var cat = ""; var catRank = 9
        try {
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "channel" -> { id = p.getAttributeValue(null, "id") ?: ""; names = ArrayList() }
                        "display-name" -> names.add(p.nextText())
                        "programme" -> {
                            if (!active()) return 0
                            id = p.getAttributeValue(null, "channel") ?: ""
                            // soubory bez <channel> na začátku: párovat aspoň podle id
                            val w = wants.getOrPut(id) { col.wants(cc, id, emptyList()) }
                            start = 0; stop = 0; inProg = false
                            if (w.isNotEmpty()) {
                                start = ts(p.getAttributeValue(null, "start") ?: "")
                                stop = ts(p.getAttributeValue(null, "stop") ?: "")
                                inProg = start > 0 && stop > start && stop > from && start < to
                            }
                            title = ""; titleRank = 9; desc = ""; descRank = 9; cat = ""; catRank = 9
                        }
                        "title" -> if (inProg) {
                            val r = langRank(p.getAttributeValue(null, "lang"))
                            val t = p.nextText().trim()
                            if (r < titleRank && t.isNotEmpty()) { title = t; titleRank = r }
                        }
                        "desc" -> if (inProg) {
                            val r = langRank(p.getAttributeValue(null, "lang"))
                            val t = p.nextText().trim()
                            if (r < descRank && t.isNotEmpty()) { desc = t.take(1200); descRank = r }
                        }
                        "category" -> if (inProg) {
                            val r = langRank(p.getAttributeValue(null, "lang"))
                            val t = p.nextText().trim()
                            if (r < catRank && t.isNotEmpty()) { cat = t.take(60); catRank = r }
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    if (p.name == "channel") {
                        if (id.isNotEmpty()) wants[id] = col.wants(cc, id, names)
                    } else if (p.name == "programme" && inProg) {
                        res.getOrPut(id) { ArrayList() }.add(Prog(start, stop, title, desc, cat))
                        inProg = false
                    }
                }
                ev = p.next()
            }
        } catch (e: Exception) {
            if (res.isEmpty()) throw e
        }
        val now = System.currentTimeMillis()
        val got = HashSet<String>()
        for ((x, l) in res) {
            l.sortBy { it.start }
            val clean = ArrayList<Prog>(l.size)
            for (pr in l) if (clean.isEmpty() || pr.start >= clean.last().stop - 60_000) clean.add(pr)   // zdvojené pořady vynechat
            if (clean.last().stop <= now) continue            // starý soubor
            for ((ck, rank) in wants[x] ?: continue) { col.offer(ck, rank, clean); got += ck }
        }
        return got.size
    }

    fun fetch(url: String, cc: String, col: EpgMatch.Collector, from: Long, to: Long, active: () -> Boolean = { true }): Int {
        val c = Net.open(url, 30_000)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            if (c.contentLengthLong > 60_000_000) throw IOException("soubor EPG je příliš velký")
            return c.inputStream.use { parse(it, cc, col, from, to, active) }
        } finally {
            c.disconnect()
        }
    }
}
