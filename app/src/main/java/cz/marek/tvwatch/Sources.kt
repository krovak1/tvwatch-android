package cz.marek.tvwatch

import java.security.MessageDigest

object Sources {
    const val FREETV = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
    private const val IPTVORG = "https://iptv-org.github.io/iptv/"

    const val CAT_RECOMMENDED = "Doporučené"
    const val CAT_COUNTRY = "Země (iptv-org)"
    const val CAT_LANG = "Jazyky (iptv-org)"
    const val CAT_TOPIC = "Kategorie (iptv-org)"
    const val CAT_BIG = "Velké seznamy"
    const val CAT_CUSTOM = "Vlastní zdroje"
    val CATEGORY_ORDER = listOf(CAT_RECOMMENDED, CAT_COUNTRY, CAT_LANG, CAT_TOPIC, CAT_BIG, CAT_CUSTOM)

    private val COUNTRY_NAMES = mapOf(
        "CZ" to "Česko", "SK" to "Slovensko", "DE" to "Německo", "AT" to "Rakousko", "PL" to "Polsko",
        "HU" to "Maďarsko", "UK" to "Velká Británie", "GB" to "Velká Británie", "US" to "USA", "FR" to "Francie",
        "ES" to "Španělsko", "IT" to "Itálie", "CH" to "Švýcarsko", "NL" to "Nizozemsko", "BE" to "Belgie",
        "DK" to "Dánsko", "SE" to "Švédsko", "NO" to "Norsko", "FI" to "Finsko", "IE" to "Irsko",
        "PT" to "Portugalsko", "GR" to "Řecko", "TR" to "Turecko", "UA" to "Ukrajina", "RU" to "Rusko",
        "RO" to "Rumunsko", "BG" to "Bulharsko", "HR" to "Chorvatsko", "SI" to "Slovinsko", "RS" to "Srbsko",
        "CA" to "Kanada", "AU" to "Austrálie", "IN" to "Indie", "JP" to "Japonsko", "KR" to "Korea",
        "CN" to "Čína", "BR" to "Brazílie", "MX" to "Mexiko", "AR" to "Argentina", "CL" to "Chile",
        "AL" to "Albánie", "BA" to "Bosna a Hercegovina", "BY" to "Bělorusko", "LT" to "Litva",
        "LV" to "Lotyšsko", "EE" to "Estonsko", "MK" to "Severní Makedonie", "AE" to "SAE",
        "SA" to "Saúdská Arábie", "EG" to "Egypt", "IR" to "Írán", "IL" to "Izrael", "NZ" to "Nový Zéland",
        "MT" to "Malta",
    )
    private val IPTV_COUNTRIES = listOf(
        "cz", "sk", "de", "at", "pl", "hu", "uk", "us", "fr", "es", "it", "ch", "nl", "be", "dk", "se",
        "no", "fi", "ie", "pt", "gr", "tr", "ua", "ru", "ro", "bg", "hr", "si", "rs", "ca", "au",
    )
    private val IPTV_LANGS = linkedMapOf(
        "ces" to "Čeština", "slk" to "Slovenština", "eng" to "Angličtina", "deu" to "Němčina", "pol" to "Polština",
        "hun" to "Maďarština", "fra" to "Francouzština", "spa" to "Španělština", "ita" to "Italština", "rus" to "Ruština",
    )
    private val IPTV_CATS = linkedMapOf(
        "news" to "Zprávy", "sports" to "Sport", "movies" to "Filmy", "series" to "Seriály", "music" to "Hudba",
        "kids" to "Děti", "documentary" to "Dokumenty", "entertainment" to "Zábava", "science" to "Věda",
        "education" to "Vzdělávání", "culture" to "Kultura", "family" to "Rodina", "cooking" to "Vaření",
        "travel" to "Cestování", "weather" to "Počasí", "animation" to "Animované",
    )

    fun normCc(c: String): String = c.trim().uppercase().let { if (it == "GB") "UK" else it }

    /** Seznamy zemí: klíč ("c:CZSK", "c:CZ", …) a popisek. Česko+Slovensko dohromady první, pak CZ, SK, ostatní podle abecedy. */
    val countryLists: List<Pair<String, String>> by lazy {
        val rest = IPTV_COUNTRIES.map { it.uppercase() }.filter { it != "CZ" && it != "SK" }
            .sortedBy { countryName(it).lowercase() }
        listOf("c:CZSK" to "CZ + SK", "c:CZ" to "Česko", "c:SK" to "Slovensko") +
            rest.map { "c:$it" to countryName(it) }
    }

    fun listCountries(key: String): Set<String> = when (val c = key.removePrefix("c:")) {
        "CZSK" -> setOf("CZ", "SK")
        else -> setOf(normCc(c))
    }

    fun countryName(code: String): String =
        if (code.isBlank()) "neuvedeno" else COUNTRY_NAMES[code.uppercase()] ?: code.uppercase()

    /** Odkaz na stránku souboru na GitHubu (…/blob/…) převede na přímý odkaz (raw). */
    fun rawUrl(u: String): String {
        val t = u.trim()
        Regex("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$").find(t)?.let {
            return "https://raw.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}/${it.groupValues[3].substringBefore('#')}"
        }
        Regex("^https?://gist\\.github\\.com/([^/]+)/([0-9a-f]+)/?$").find(t)?.let {
            return "https://gist.githubusercontent.com/${it.groupValues[1]}/${it.groupValues[2]}/raw"
        }
        return t
    }

    fun customId(name: String, url: String): String {
        val d = MessageDigest.getInstance("MD5").digest("$name|$url".toByteArray())
        return "c-" + d.joinToString("") { "%02x".format(it) }.take(8)
    }

    val catalog: List<Source> by lazy {
        val items = ArrayList<Source>()
        items += Source("freetv", "Free-TV (svět, ~2 200 kanálů)", FREETV, CAT_RECOMMENDED, isDefault = true,
            note = "Kurátorský seznam volně dostupných TV; obsahuje i Česko a Slovensko, kódy zemí a EPG ID.")
        for (cc in IPTV_COUNTRIES) {
            items += Source("iptvorg-cc-$cc", countryName(cc), "${IPTVORG}countries/$cc.m3u", CAT_COUNTRY,
                cc = cc.uppercase(), isDefault = cc == "cz" || cc == "sk", note = "iptv-org – kanály dané země.")
        }
        for ((code, nm) in IPTV_LANGS) {
            items += Source("iptvorg-lang-$code", nm, "${IPTVORG}languages/$code.m3u", CAT_LANG, lang = code,
                note = "iptv-org – kanály podle jazyka.")
        }
        for ((code, nm) in IPTV_CATS) {
            items += Source("iptvorg-cat-$code", nm, "${IPTVORG}categories/$code.m3u", CAT_TOPIC,
                note = "iptv-org – kanály podle tématu (celý svět).")
        }
        items += Source("iptvorg-all", "iptv-org – všechny kanály", "${IPTVORG}index.m3u", CAT_BIG,
            note = "Desetitisíce kanálů z celého světa. Načítání i kontrola funkčnosti potrvá déle.")
        items
    }
}
