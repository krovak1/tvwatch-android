package cz.marek.tvwatch

import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

class CloudError(msg: String, val code: Int = 0) : IOException(msg)

/**
 * OneDrive (Microsoft Graph) a pCloud: přihlášení v prohlížeči a soubory ve složce Databáze/tvwatch.
 * Obě registrace patří Marku Chromému a jsou veřejné, bez tajného klíče; stejné má PC verze, AudioForge, NewsForge i Kinosál.
 * Bez knihoven Androidu, zkouší se na JVM. Volat mimo hlavní vlákno.
 */
object Clouds {
    const val DIR = "Databáze/tvwatch"
    const val VIDEO = "nahravky"
    const val GONE = 404
    const val AUTH = 401
    /** Adresa náhradního serveru při zkouškách na JVM; v aplikaci prázdná. */
    @Volatile var test = ""

    private val b64 = Base64.getUrlEncoder().withoutPadding()
    fun random(n: Int): String = b64.encodeToString(ByteArray(n).also { SecureRandom().nextBytes(it) })
    fun sha256(s: String): String = b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    fun query(vararg q: Pair<String, String>) = q.joinToString("&") { enc(it.first) + "=" + enc(it.second) }

    private fun params(s: String): Map<String, String> = s.split('&').filter { '=' in it }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    /** Počká na odpověď z prohlížeče na adrese localhost v tomto telefonu. port 0 = libovolný volný. */
    fun listen(port: Int, title: String, cancelled: () -> Boolean, start: (String) -> Unit): Map<String, String> {
        val srv = try { ServerSocket(port, 5, InetAddress.getByName("127.0.0.1")) } catch (_: IOException) { throw CloudError("Přihlášení teď nejde spustit, port $port používá jiná aplikace.") }
        srv.use {
            srv.soTimeout = 500
            start("http://localhost:${srv.localPort}")
            val end = System.currentTimeMillis() + 900_000
            var late = false                       // po probuzení uspané aplikace ještě vyřídit čekající spojení
            while (!cancelled()) {
                if (System.currentTimeMillis() > end) { if (late) break else late = true }
                val s = try { srv.accept() } catch (_: SocketTimeoutException) { continue }
                s.use {
                    it.soTimeout = 5000
                    val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                    val path = line.split(' ').getOrElse(1) { "/ne" }
                    val q = runCatching { params(path.substringAfter('?', "")) }.getOrDefault(emptyMap())
                    val ok = "code" in q || "access_token" in q
                    val done = ok || "error" in q
                    val hash = !done && path.substringBefore('?') == "/"      // pCloud vrací přihlášení za znakem #, který prohlížeč serveru neposílá; stránka ho předá sama
                    val text = if (ok) "Hotovo, $title je připojený." else if (hash) "Dokončuji přihlášení…" else "Přihlášení se nepovedlo."
                    val html = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>TV Watch</title>" +
                        "<body style='font:18px sans-serif;background:#0d1014;color:#e8ebf0;display:grid;place-items:center;height:90vh;text-align:center'>" +
                        "<div><h2>$text</h2><p><a style='color:#2dd4bf' href='tvwatch://zpet'>Zpět do TV Watch</a></div>" +
                        if (hash) "<script>if(location.hash.length>1)location.replace('/cb?'+location.hash.substring(1))</script>" else ""
                    val body = (if (done || hash) html else "").toByteArray()
                    runCatching {
                        it.getOutputStream().apply {
                            write(("HTTP/1.1 ${if (done || hash) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray())
                            write(body); flush()
                        }
                    }
                    if (done) return q
                }
            }
        }
        throw CloudError(if (cancelled()) "" else "Přihlášení vypršelo, zkus to znovu.")
    }

    fun check(q: Map<String, String>, state: String) {
        if (q["state"] != state) throw CloudError("Neplatná odpověď přihlášení.")
        if ("error" in q) throw CloudError(q["error_description"] ?: "Přístup nebyl povolen.")
    }

    /** Po návratu z prohlížeče může být aplikace ještě bez sítě → zkoušet, dokud se nepřipojí. */
    fun <T> online(cancelled: () -> Boolean, fn: () -> T): T {
        val end = System.currentTimeMillis() + 180_000
        while (true) {
            try { return fn() } catch (e: CloudError) { throw e } catch (e: IOException) {
                if (cancelled() || System.currentTimeMillis() > end) throw CloudError("Nejde se připojit k internetu.")
                Thread.sleep(1500)
            }
        }
    }

    fun call(url: String, method: String = "GET", body: ByteArray? = null, type: String = "", auth: String = "", timeout: Int = 30_000): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = minOf(timeout, 15_000); c.readTimeout = timeout
            c.requestMethod = method
            c.setRequestProperty("User-Agent", "TVWatch")
            if (auth.isNotEmpty()) c.setRequestProperty("Authorization", auth)
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                if (type.isNotEmpty()) c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val m = runCatching { JSONObject(read(c.errorStream)) }.getOrNull()?.let { o ->
                    o.optString("error_description").ifEmpty { o.optJSONObject("error")?.optString("message") ?: o.optString("error") } }.orEmpty()
                throw CloudError(m.lineSequence().first().ifEmpty { "Cloud odpověděl chybou $code." }, code)
            }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    private fun read(s: InputStream?) = s?.use { it.readBytes().decodeToString() }.orEmpty()
    fun form(vararg q: Pair<String, String>) = query(*q).toByteArray()
    const val FORM = "application/x-www-form-urlencoded"
}

abstract class Cloud(val id: String, val title: String, private val load: (String) -> String, private val store: (String, String?) -> Unit) {
    protected var acc: JSONObject
        get() = runCatching { JSONObject(load("ucet_$id")) }.getOrDefault(JSONObject())
        set(v) { store("ucet_$id", v.toString()) }
    val user: String get() = acc.optString("user")
    fun logged() = acc.length() > 0
    open fun logout() = store("ucet_$id", null)
    abstract fun login(open: (String) -> Unit, cancelled: () -> Boolean)
    /** Soubory ve složce: jméno → označení verze; složka, která ještě není, je prázdná. */
    abstract fun list(): Map<String, String>
    /** Přímá adresa souboru ke čtení nebo přehrání, platí několik hodin. */
    abstract fun link(name: String): String
    fun read(name: String): ByteArray = Clouds.call(link(name))
    abstract fun write(name: String, data: ByteArray)
}

class PCloud(load: (String) -> String, store: (String, String?) -> Unit) : Cloud("pc", "pCloud", load, store) {
    private val client = "FP1Y84oXQ18"
    private val port = 53682          // návratová adresa je u registrace napevno
    private val hosts = listOf("api.pcloud.com", "eapi.pcloud.com")
    private fun base(a: JSONObject) = Clouds.test.ifEmpty { "https://" + (a.optString("host").takeIf { it in hosts } ?: hosts[0]) }

    override fun login(open: (String) -> Unit, cancelled: () -> Boolean) {
        val state = Clouds.random(16)
        val q = Clouds.listen(port, title, cancelled) { back ->
            open("https://my.pcloud.com/oauth2/authorize?" + Clouds.query("client_id" to client, "response_type" to "token", "redirect_uri" to "$back/", "state" to state))
        }
        Clouds.check(q, state)
        val token = q["access_token"] ?: throw CloudError("pCloud nevrátil přihlášení.")
        // účet je buď v Evropě, nebo v USA; token se nesmí poslat nikam jinam
        val host = q["hostname"]?.takeIf { it in hosts } ?: hosts[if (q["locationid"] == "2") 1 else 0]
        val a = JSONObject().put("token", token).put("host", host)
        acc = a.put("user", Clouds.online(cancelled) { api("userinfo", a) }.optString("email"))
    }

    private fun check(o: JSONObject): JSONObject? = when (val r = o.optInt("result", -1)) {
        0 -> o
        1000, 2000, 2094, 2095 -> throw CloudError("Přihlášení k pCloudu vypršelo, připoj ho znovu.", Clouds.AUTH)
        2002, 2005, 2009, 2010, 2055 -> throw CloudError("Soubor v cloudu není.", Clouds.GONE)
        2008 -> throw CloudError("V pCloudu není místo.")
        4000, 5000, 5001 -> null
        else -> throw CloudError(o.optString("error").ifEmpty { "pCloud: chyba $r" }, r)
    }

    private fun api(method: String, a: JSONObject = acc, vararg q: Pair<String, String>): JSONObject {
        if (a.length() == 0) throw CloudError("pCloud není připojený.", Clouds.AUTH)
        for (n in 0..3) {
            check(JSONObject(Clouds.call("${base(a)}/$method", "POST", Clouds.form("access_token" to a.getString("token"), *q), Clouds.FORM).decodeToString()))?.let { return it }
            if (n < 3) Thread.sleep(1000L shl n)
        }
        throw CloudError("pCloud neodpovídá.")
    }

    override fun list(): Map<String, String> = try {
        val v = api("listfolder", acc, "path" to "/" + Clouds.DIR).getJSONObject("metadata").optJSONArray("contents")
        (0 until (v?.length() ?: 0)).map { v!!.getJSONObject(it) }.filter { !it.optBoolean("isfolder") }.associate { it.getString("name") to it.optString("hash").ifEmpty { it.optString("modified") } }
    } catch (e: CloudError) { if (e.code != Clouds.GONE) throw e; emptyMap() }

    override fun link(name: String): String {
        val o = api("getfilelink", acc, "path" to "/${Clouds.DIR}/$name")
        return (if (Clouds.test.isEmpty()) "https://" else "http://") + o.getJSONArray("hosts").getString(0) + o.getString("path")
    }

    override fun write(name: String, data: ByteArray) {
        val a = acc
        var cur = ""
        var id = ""
        for (part in Clouds.DIR.split('/')) { cur += "/$part"; id = api("createfolderifnotexists", a, "path" to cur).getJSONObject("metadata").optString("folderid") }
        val bd = "----tvwatch" + Clouds.random(12)
        val body = "--$bd\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray() + data + "\r\n--$bd--\r\n".toByteArray()
        // parametry v adrese: pCloud je potřebuje znát dřív, než začne číst obsah
        val u = "${base(a)}/uploadfile?" + Clouds.query("folderid" to id, "filename" to name, "nopartial" to "1", "access_token" to a.getString("token"))
        check(JSONObject(Clouds.call(u, "POST", body, "multipart/form-data; boundary=$bd").decodeToString())) ?: throw CloudError("pCloud neodpovídá.")
    }
}

class OneDrive(load: (String) -> String, store: (String, String?) -> Unit) : Cloud("od", "OneDrive", load, store) {
    private val client = "e42f2a6e-a6ac-4eb8-8a51-2e8083291ecc"
    private val scope = "Files.ReadWrite offline_access"
    private val json = "application/json"
    private val auth get() = Clouds.test.let { if (it.isEmpty()) "https://login.microsoftonline.com/common/oauth2/v2.0" else "$it/auth" }
    private val graph get() = Clouds.test.let { if (it.isEmpty()) "https://graph.microsoft.com/v1.0" else "$it/graph" }
    @Volatile private var access = "" to 0L

    override fun logout() { access = "" to 0L; super.logout() }

    override fun login(open: (String) -> Unit, cancelled: () -> Boolean) {
        val ver = Clouds.random(48)
        val state = Clouds.random(16)
        var back = ""
        val q = Clouds.listen(0, title, cancelled) {
            back = it
            open("$auth/authorize?" + Clouds.query("client_id" to client, "response_type" to "code", "redirect_uri" to back, "response_mode" to "query", "scope" to scope, "state" to state,
                "code_challenge" to Clouds.sha256(ver), "code_challenge_method" to "S256", "prompt" to "select_account"))
        }
        Clouds.check(q, state)
        val t = Clouds.online(cancelled) { token("grant_type" to "authorization_code", "code" to q["code"].orEmpty(), "redirect_uri" to back, "code_verifier" to ver) }
        acc = JSONObject().put("refresh", t.getString("refresh_token"))
        runCatching { api("$graph/me/drive?\$select=owner").optJSONObject("owner")?.optJSONObject("user") }.getOrNull()?.let { u ->
            acc = acc.put("user", u.optString("email").ifEmpty { u.optString("displayName") })
        }
    }

    private fun token(vararg f: Pair<String, String>): JSONObject {
        val t = JSONObject(Clouds.call("$auth/token", "POST", Clouds.form("client_id" to client, "scope" to scope, *f), Clouds.FORM).decodeToString())
        access = t.getString("access_token") to System.currentTimeMillis() + (t.optInt("expires_in", 3600) - 120) * 1000L
        return t
    }

    @Synchronized
    private fun bearer(): String {
        val a = acc
        if (a.length() == 0) throw CloudError("OneDrive není připojený.", Clouds.AUTH)
        if (System.currentTimeMillis() > access.second) {
            val t = try { token("grant_type" to "refresh_token", "refresh_token" to a.getString("refresh")) } catch (e: CloudError) {
                throw if (e.code == 400) CloudError("Přihlášení k OneDrivu vypršelo, připoj ho znovu.", Clouds.AUTH) else e
            }
            t.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { acc = a.put("refresh", it) }
        }
        return access.first
    }

    private fun api(url: String, method: String = "GET", body: ByteArray? = null): JSONObject {
        for (n in 0..3) try {
            val b = Clouds.call(url, method, body, json, "Bearer " + bearer())
            return if (b.isEmpty()) JSONObject() else JSONObject(b.decodeToString())
        } catch (e: CloudError) {
            if (e.code == 401 && n == 0 && logged()) access = "" to 0L
            else if (e.code in setOf(429, 503, 504) && n < 3) Thread.sleep(1500L shl n)
            else throw e
        }
        throw CloudError("OneDrive neodpovídá.")
    }

    private fun p(path: String) = "$graph/me/drive/root:/" + path.split('/').joinToString("/") { Clouds.enc(it) } + ":"

    override fun list(): Map<String, String> {
        val out = HashMap<String, String>()
        var url = p(Clouds.DIR) + "/children?\$top=200&\$select=name,cTag,file"
        try {
            while (url.isNotEmpty()) {
                val d = api(url)
                val v = d.optJSONArray("value")
                for (i in 0 until (v?.length() ?: 0)) v!!.getJSONObject(i).let { if (it.has("file")) out[it.getString("name")] = it.optString("cTag") }
                url = d.optString("@odata.nextLink")
            }
        } catch (e: CloudError) { if (e.code != Clouds.GONE) throw e }
        return out
    }

    override fun link(name: String): String = api(p("${Clouds.DIR}/$name")).optString("@microsoft.graph.downloadUrl").ifEmpty { throw CloudError("Soubor v cloudu není.", Clouds.GONE) }

    override fun write(name: String, data: ByteArray) {
        var cur = ""
        for (part in Clouds.DIR.split('/')) {
            val top = if (cur.isEmpty()) "$graph/me/drive/root" else p(cur)
            cur = "$cur/$part".trim('/')
            try { api(p(cur) + "?\$select=id") } catch (e: CloudError) {
                if (e.code != Clouds.GONE) throw e
                val b = JSONObject().put("name", part).put("folder", JSONObject()).put("@microsoft.graph.conflictBehavior", "fail").toString().toByteArray()
                try { api("$top/children", "POST", b) } catch (x: CloudError) { if (x.code != 409) throw x }        // 409: mezitím ji založilo jiné zařízení
            }
        }
        api(p("${Clouds.DIR}/$name") + "/content", "PUT", data)
    }
}
