package cz.marek.tvwatch

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Společný stav všech zařízení, stejný formát a pravidla jako state.py v PC verzi (tam je i popis klíčů).
 * Položka = čas změny v ms a hodnota; null znamená odebráno. U každého klíče vyhrává novější změna.
 */
class Item(val t: Long, val v: Any?)

object Rules {
    private const val DAY = 86_400_000L
    val NAME = Regex("stav-([A-Za-z0-9]{4,16})\\.json")
    private val REC = setOf("srv", "job", "done", "vid", "up")
    fun kind(k: String) = k.substringBefore(':')
    fun onlyRec(m: Map<String, Item>) = m.filterKeys { kind(it) in REC }

    /** Zápis hodnoty stejný jako json.dumps(sort_keys=True, ensure_ascii=False), aby shoda času dopadla všude stejně. */
    fun dump(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> v.keys().asSequence().toList().sorted().joinToString(", ", "{", "}") { quote(it) + ": " + dump(v.opt(it)) }
        is JSONArray -> (0 until v.length()).joinToString(", ", "[", "]") { dump(v.opt(it)) }
        is String -> quote(v)
        else -> v.toString()
    }

    private fun quote(s: String) = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t"); '\b' -> append("\\b"); '\u000c' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    fun same(a: Any?, b: Any?) = dump(a) == dump(b)

    fun merge(maps: List<Map<String, Item>>): Map<String, Item> {
        val out = HashMap<String, Item>()
        for (m in maps) for ((k, x) in m) {
            val o = out[k]
            if (o == null || x.t > o.t || x.t == o.t && higher(x.v, o.v)) out[k] = x
        }
        return out
    }

    private fun higher(a: Any?, b: Any?) = if ((a == null) != (b == null)) a != null else dump(a) > dump(b)

    fun prune(m: Map<String, Item>, now: Long): Map<String, Item> {
        val old = m.filter { kind(it.key) == "seen" && it.value.v != null }.values.map { it.t }.sortedDescending().getOrElse(39) { 0L }
        return m.filter { (k, x) ->
            when {
                x.v == null -> now - x.t < 120 * DAY
                kind(k) == "seen" -> x.t >= old
                kind(k) == "job" || kind(k) == "done" -> now - x.t < 60 * DAY
                kind(k) == "pos" -> now - x.t < 365 * DAY
                else -> true
            }
        }
    }

    private fun fits(k: String, v: Any): Boolean = when (kind(k)) {
        "fav", "seen" -> v is JSONObject && v.opt("name") is String && v.opt("url") is String
        "own", "srv", "done", "vid" -> v is JSONObject
        "job" -> v is JSONObject && v.optJSONObject("ch")?.opt("url") is String && v.opt("start") is Number && v.opt("stop") is Number
        "list", "pos" -> v is JSONArray
        "src", "up" -> v is Boolean
        else -> when (k) { "opt:countries", "opt:home" -> v is JSONArray; "opt:hide_dead" -> v is Boolean; "mob:theme", "pc:theme", "pc:accent" -> v is String; else -> true }
    }

    fun parse(o: JSONObject?): Map<String, Item> {
        val out = HashMap<String, Item>()
        val items = o?.optJSONObject("items") ?: return out
        for (k in items.keys()) {
            val a = items.opt(k) as? JSONArray ?: continue
            val t = a.opt(0)
            if (':' !in k || k.length >= 3000 || a.length() != 2 || t !is Number || t is Double) continue
            val v = a.opt(1).takeIf { it != JSONObject.NULL }
            if (v == null || fits(k, v)) out[k] = Item(t.toLong(), v)
        }
        return out
    }

    fun json(m: Map<String, Item>) = JSONObject().also { o -> m.toSortedMap().forEach { (k, x) -> o.put(k, JSONArray().put(x.t).put(x.v ?: JSONObject.NULL)) } }
    fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    fun newId() = "%x%04x".format(System.currentTimeMillis(), SecureRandom().nextInt(65536))
}

class SharedState(private val file: File, val name: String) {
    @Volatile var items: Map<String, Item> = emptyMap(); private set
    val dev: String
    val fresh: Boolean
    @Volatile var recOnly = false
    /** Zavolá se po každé změně; true = změnilo to tohle zařízení. */
    var changed: (Boolean) -> Unit = {}

    init {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull()
        items = Rules.parse(o)
        fresh = o == null
        dev = o?.optString("dev")?.takeIf { Regex("[A-Za-z0-9]{4,16}").matches(it) }
            ?: ByteArray(5).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }

    operator fun get(k: String): Any? = items[k]?.v
    fun obj(k: String) = get(k) as? JSONObject

    /** Položky jednoho druhu od nejnovější změny: jméno → hodnota. */
    fun all(kind: String): Map<String, Any> = items.filter { Rules.kind(it.key) == kind && it.value.v != null }.entries
        .sortedWith(compareBy({ -it.value.t }, { it.key })).associate { it.key.substringAfter(':') to it.value.v!! }
    fun objs(kind: String): Map<String, JSONObject> = all(kind).mapNotNull { (k, v) -> (v as? JSONObject)?.let { k to it } }.toMap()

    fun put(vararg p: Pair<String, Any?>) = putAll(p.toMap())

    /** at = pevný čas změny (první propojení: hodnoty z doby předtím nic v cloudu nepřebijí). */
    fun putAll(d: Map<String, Any?>, at: Long = 0): Boolean {
        synchronized(this) {
            val m = HashMap(items)
            var n = 0
            for ((k, v) in d) {
                val o = m[k]
                if (o == null && v == null || o != null && (at > 0 || Rules.same(o.v, v))) continue
                n++
                m[k] = Item(if (at > 0) at else maxOf(System.currentTimeMillis(), (o?.t ?: -1) + 1), v)
            }
            if (n == 0) return false
            items = m
            save()
        }
        changed(true)
        return true
    }

    fun export(): JSONObject = JSONObject().put("v", 1).put("device", name).put("type", "android").put("items", Rules.json(if (recOnly) Rules.onlyRec(items) else items))

    private fun save() {
        val t = File(file.path + ".tmp")
        t.writeText(JSONObject().put("dev", dev).put("items", Rules.json(items)).toString())
        t.renameTo(file)
    }

    /** Převezme novější změny ostatních. Vrací klíče, jejichž hodnota se tady změnila. */
    fun take(remotes: List<Map<String, Item>>): Set<String> {
        val diff: Set<String>
        synchronized(this) {
            val new = Rules.prune(Rules.merge(listOf(items) + if (recOnly) remotes.map { Rules.onlyRec(it) } else remotes), System.currentTimeMillis())
            diff = (new.keys + items.keys).filterTo(HashSet()) { !Rules.same(new[it]?.v, items[it]?.v) }
            val moved = new.size != items.size || new.any { (k, x) -> items[k]?.t != x.t }
            if (moved || diff.isNotEmpty()) { items = new; save() }
        }
        if (diff.isNotEmpty()) changed(false)
        return diff
    }

    fun limit(rec: Boolean) = synchronized(this) { recOnly = rec; items = Rules.onlyRec(items); save() }
}
