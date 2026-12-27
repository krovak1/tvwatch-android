package cz.marek.tvwatch

data class Channel(
    val name: String,
    val url: String,
    val group: String = "Ostatní",
    val logo: String = "",
    val tvgId: String = "",
    val country: String = "",
    val lang: String = "",
    val quality: String = "",
    val srcs: List<String> = emptyList(),
    val alts: List<String> = emptyList(),
)

data class Prog(val start: Long, val stop: Long, val title: String, val desc: String, val cat: String = "")

data class Source(
    val id: String,
    val name: String,
    val url: String,
    val cat: String,
    val cc: String = "",
    val lang: String = "",
    val isDefault: Boolean = false,
    val note: String = "",
    val custom: Boolean = false,
    val epg: String = "",
)

data class Filter(
    val srcs: Set<String> = emptySet(),
    val countries: Set<String> = emptySet(),
    val groups: Set<String> = emptySet(),
    val quality: Set<String> = emptySet(),
    val status: String = "all",   // all | ok | notdead | dead | unknown
    val sort: String = "list",    // list | name | name_desc | group | country | source | status | quality
    val epg: Boolean = false,
    val logo: Boolean = false,
) {
    fun activeCount(): Int =
        listOf(srcs, countries, groups, quality).count { it.isNotEmpty() } +
            (if (status != "all") 1 else 0) + (if (epg) 1 else 0) + (if (logo) 1 else 0)
}

data class Prefs(
    val enabled: Map<String, Boolean> = emptyMap(),
    val custom: List<Source> = emptyList(),
    val favs: List<String> = emptyList(),
    val lists: Map<String, List<String>> = emptyMap(),
    val filter: Filter = Filter(),
    val updateOnStart: Boolean = true,
    val hideDead: Boolean = true,
    val epgCountries: String = "cz,sk",
    val pcHost: String = "", val pcPort: Int = PcRemote.HTTP_PORT, val pcPin: String = "", val pcName: String = "",
    val theme: String = "dark",                  // dark / light / mussel
    val recent: List<String> = emptyList(),     // naposledy sledované (adresy), nejnovější první
    val cloud: String = "",                      // "" = připojený, "pc", "od", "off"
    val trouble: Map<String, Long> = emptyMap(), // kanály, které se při sledování sekaly: adresa → kdy
    val recOnly: Boolean = false,                // sdílet jen nahrávky
    val homeRows: List<Pair<String, Boolean>> = emptyList(),   // rozložení Domů
    val browsed: List<String> = emptyList(),   // země otevřené v Seznamech (zdroj se zapne sám)
)

enum class Section { ALL, FAV, LISTS, REC }
