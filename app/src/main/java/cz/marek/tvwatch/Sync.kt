package cz.marek.tvwatch

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Synchronizace přes cloud a po domácí síti přímo se serverem, stejná pravidla jako sync.py. Bez Androidu; volat mimo hlavní vlákno. */
class Sync(private val dir: File, name: String, val clouds: List<Cloud>, private val chosen: () -> String) {
    val state = SharedState(File(dir.also { it.mkdirs() }, "stav.json"), name)
    private val index = File(dir, "verze.json")
    private val lan = HashMap<String, Pair<String, Long>>()        // server → (adresa, kdy ověřeno); prázdná = odsud není vidět

    fun target(): Cloud? = when (val c = chosen()) {
        "off" -> null
        else -> clouds.firstOrNull { it.id == c && it.logged() } ?: clouds.firstOrNull { it.logged() }
    }

    fun forget() { index.delete() }

    @Synchronized
    fun run(): Set<String> {
        val c = target() ?: return emptySet()
        val me = c.id + ":" + c.user
        val idx = runCatching { JSONObject(index.readText()) }.getOrNull()?.takeIf { it.optString("cloud") == me }
        val old = idx?.optJSONObject("v") ?: JSONObject()
        val seen = JSONObject()
        val own = "stav-${state.dev}.json"
        val there = c.list()
        val new = ArrayList<Map<String, Item>>()
        for ((n, tag) in there) {
            if (n == own || !Rules.NAME.matches(n)) continue
            if (tag.isEmpty() || old.optString(n) != tag) {
                val text = c.read(n).decodeToString()
                new += Rules.parse(runCatching { JSONObject(text) }.getOrNull() ?: continue)      // poškozený soubor ostatní nezdrží
            }
            seen.put(n, tag)
        }
        val diff = state.take(new)
        // vlastní soubor obsahuje i převzaté změny: když jiné zařízení skončí, nic se neztratí
        val out = state.export()
        val mark = Rules.sha1(Rules.dump(out))
        if (own !in there || idx?.optString("sent") != mark) c.write(own, out.toString().toByteArray())
        index.writeText(JSONObject().put("cloud", me).put("v", seen).put("sent", mark).toString())
        return diff
    }

    // ------------------------------------------------------------ server v domácí síti
    /** Server pro nahrávání je jen jeden: platí ten zapnutý naposledy. */
    fun server(): Pair<String, JSONObject>? = state.objs("srv").entries.maxWithOrNull(compareBy({ it.value.optInt("since") }, { it.key }))?.toPair()

    private fun http(url: String, body: ByteArray?, head: Pair<String, String>?, timeout: Int): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = minOf(timeout, 1500); c.readTimeout = timeout
            head?.let { c.setRequestProperty(it.first, it.second) }
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            return code to (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
        } finally { c.disconnect() }
    }

    fun lan(sid: String, maxAge: Long = 60_000): String {
        synchronized(lan) { lan[sid] }?.let { (a, t) -> if (System.currentTimeMillis() - t < maxAge) return a }
        val s = state.obj("srv:$sid")
        val ips = s?.optJSONArray("ips")
        var found = ""
        for (i in 0 until (ips?.length() ?: 0)) {
            val u = "http://${ips!!.getString(i)}:${s.optInt("port")}"
            // v cizí síti může mít stejnou adresu někdo jiný, proto se ověří označení
            val ok = runCatching { http("$u/api/hello", null, null, 1500).let { it.first == 200 && JSONObject(it.second).optString("dev") == sid } }.getOrDefault(false)
            if (ok) { found = u; break }
        }
        synchronized(lan) { lan[sid] = found to System.currentTimeMillis() }
        return found
    }

    fun lanForget() = synchronized(lan) { lan.clear() }

    /** Rovnou si vymění stav se serverem v síti; null = odsud není vidět. */
    fun exchange(): Set<String>? {
        val (sid, s) = server() ?: return null
        val u = lan(sid).ifEmpty { return null }
        return try {
            val (code, text) = http("$u/api/sync", state.export().toString().toByteArray(), "X-Key" to s.optString("key"), 10_000)
            if (code == 200) state.take(listOf(Rules.parse(JSONObject(text)))) else null
        } catch (_: Exception) { lanForget(); null }
    }

    /** První spojení se serverem PINem; klíč pro další spojení přijde ve společném stavu. */
    fun pair(host: String, port: Int, pin: String): Set<String> {
        val (code, text) = try { http("http://$host:$port/api/sync", state.export().toString().toByteArray(), "X-Pin" to pin, 10_000) }
            catch (_: IOException) { throw CloudError("Počítač není v síti vidět.") }
        if (code == 403) throw CloudError("Počítač není server pro nahrávání, nebo nesedí PIN.")
        if (code != 200) throw CloudError("Počítač odpověděl chybou $code.")
        return state.take(listOf(Rules.parse(JSONObject(text))))
    }

    /** Odkud nahrávku přehrát: doma přímo ze serveru, jinde z cloudu. Vrací adresu a jestli je z cloudu. */
    fun playUrl(vid: String): Pair<String, Boolean> {
        val v = state.obj("vid:$vid") ?: throw CloudError("Nahrávka už na serveru není.")
        val sid = v.optString("srv")
        val u = lan(sid)
        if (u.isNotEmpty()) return "$u/rec/$vid/${v.optString("file").substringAfterLast('.', "ts")}?k=${state.obj("srv:$sid")?.optString("key")}" to false
        val c = v.optString("cloud").ifEmpty { throw CloudError("Server odsud není vidět a nahrávka není v cloudu. Pošli ji tam a počkej, až se nahraje.") }
        val svc = clouds.first { it.id == c }
        if (!svc.logged()) throw CloudError("Připoj ${svc.title}, nahrávka je uložená tam.")
        return svc.link("${Clouds.VIDEO}/${v.optString("cfile")}") to true
    }

    // ------------------------------------------------------------ požadavky
    fun order(c: Channel, p: Prog, by: String): String {
        val (sid, s) = server() ?: return "Není nastavený žádný server."
        if (jobFor(c, p) != null) return "Pořad už je na serveru naplánovaný."
        state.put("job:" + Rules.newId() to JSONObject().put("ch", chan(c)).put("title", p.title).put("start", p.start / 1000).put("stop", p.stop / 1000).put("srv", sid).put("by", by))
        return "Nahraje ${s.optString("name")}: ${p.title}"
    }

    /** Požadavek na nahrání pořadu, který ještě neskončil chybou. */
    fun jobFor(c: Channel, p: Prog): String? = state.objs("job").entries.firstOrNull { (i, j) ->
        j.optString("start") == "${p.start / 1000}" && j.optJSONObject("ch")?.optString("url").let { it == c.url || it in c.alts } && state.obj("done:$i")?.optString("st") != "err"
    }?.key

    companion object {
        fun chan(c: Channel): JSONObject = JSONObject().put("name", c.name).put("url", c.url).put("group", c.group).put("logo", c.logo).put("tvg_id", c.tvgId)
            .put("country", c.country).put("alts", JSONArray().also { a -> c.alts.forEach { a.put(it) } })
    }
}
