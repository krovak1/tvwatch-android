package cz.marek.tvwatch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
private fun Collection<String>.toJson(): JSONArray = JSONArray().also { a -> forEach { a.put(it) } }

class Store(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("tvwatch", Context.MODE_PRIVATE)

    private fun filterToJson(f: Filter) = JSONObject()
        .put("srcs", f.srcs.toJson()).put("countries", f.countries.toJson())
        .put("groups", f.groups.toJson()).put("quality", f.quality.toJson())
        .put("status", f.status).put("sort", f.sort).put("epg", f.epg).put("logo", f.logo)

    private fun filterFrom(o: JSONObject?): Filter {
        if (o == null) return Filter()
        fun set(k: String) = o.optJSONArray(k)?.strings()?.toSet() ?: emptySet()
        return Filter(set("srcs"), set("countries"), set("groups"), set("quality"),
            o.optString("status", "all"), o.optString("sort", "list"), o.optBoolean("epg"), o.optBoolean("logo"))
    }

    fun save(p: Prefs) {
        val o = JSONObject()
        val en = JSONObject(); p.enabled.forEach { (k, v) -> en.put(k, v) }
        o.put("enabled", en)
        val cu = JSONArray()
        p.custom.forEach { cu.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("cc", it.cc).put("epg", it.epg)) }
        o.put("custom", cu)
        o.put("favs", p.favs.toJson())
        val li = JSONObject(); p.lists.forEach { (k, v) -> li.put(k, v.toJson()) }
        o.put("lists", li)
        o.put("filter", filterToJson(p.filter))
        o.put("updateOnStart", p.updateOnStart).put("hideDead", p.hideDead).put("epgCountries", p.epgCountries)
        o.put("browsed", p.browsed.toJson()).put("theme", p.theme).put("recent", p.recent.toJson()).put("cloud", p.cloud).put("recOnly", p.recOnly)
        o.put("trouble", JSONObject().also { t -> p.trouble.forEach { (k, v) -> t.put(k, v) } })
        o.put("homeRows", JSONArray().also { a -> p.homeRows.forEach { (k, on) -> a.put(JSONArray().put(k).put(on)) } })
        o.put("pcHost", p.pcHost).put("pcPort", p.pcPort).put("pcPin", p.pcPin).put("pcName", p.pcName)
        sp.edit().putString("prefs", o.toString()).apply()
    }

    fun load(): Prefs = try {
        val o = JSONObject(sp.getString("prefs", "{}") ?: "{}")
        val en = o.optJSONObject("enabled")
        val li = o.optJSONObject("lists")
        Prefs(
            enabled = en?.keys()?.asSequence()?.associateWith { en.getBoolean(it) } ?: emptyMap(),
            custom = o.optJSONArray("custom")?.let { a ->
                (0 until a.length()).map {
                    val c = a.getJSONObject(it)
                    Source(c.getString("id"), c.getString("name"), c.getString("url"), Sources.CAT_CUSTOM,
                        cc = c.optString("cc"), isDefault = true, custom = true, epg = c.optString("epg"))
                }
            } ?: emptyList(),
            favs = o.optJSONArray("favs")?.strings() ?: emptyList(),
            lists = li?.keys()?.asSequence()?.associateWith { li.getJSONArray(it).strings() } ?: emptyMap(),
            filter = filterFrom(o.optJSONObject("filter")),
            updateOnStart = o.optBoolean("updateOnStart", true),
            hideDead = o.optBoolean("hideDead", true),
            epgCountries = o.optString("epgCountries", "cz,sk"),
            browsed = o.optJSONArray("browsed")?.strings() ?: emptyList(),
            recent = o.optJSONArray("recent")?.strings() ?: emptyList(),
            theme = o.optString("theme", "dark"),
            trouble = o.optJSONObject("trouble")?.let { t -> t.keys().asSequence().associateWith { t.optLong(it) } } ?: emptyMap(),
            cloud = o.optString("cloud"), recOnly = o.optBoolean("recOnly"),
            homeRows = Home.rowsFrom(o.optJSONArray("homeRows")),
            pcHost = o.optString("pcHost"), pcPort = o.optInt("pcPort", PcRemote.HTTP_PORT),
            pcPin = o.optString("pcPin"), pcName = o.optString("pcName"),
        )
    } catch (_: Exception) {
        Prefs()
    }

    // --- mezipaměť zdrojů a výsledků kontroly ---
    private val dir get() = File(ctx.filesDir, "cache").also { it.mkdirs() }
    fun srcFile(id: String) = File(dir, "src_$id.m3u")
    private val healthFile get() = File(dir, "health.json")

    fun saveHealth(h: Map<String, Boolean>) {
        try {
            val o = JSONObject()
            h.forEach { (k, v) -> o.put(k, v) }
            healthFile.writeText(o.toString())
        } catch (_: Exception) {
        }
    }

    fun loadHealth(): Map<String, Boolean> = try {
        val o = JSONObject(healthFile.readText())
        o.keys().asSequence().associateWith { o.getBoolean(it) }
    } catch (_: Exception) {
        emptyMap()
    }
}
