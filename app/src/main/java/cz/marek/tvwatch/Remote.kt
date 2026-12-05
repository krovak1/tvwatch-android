package cz.marek.tvwatch

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

data class PcInfo(val name: String, val host: String, val port: Int = PcRemote.HTTP_PORT)

data class PcState(
    val title: String, val url: String, val playing: Boolean, val volume: Int, val muted: Boolean,
)

/** Klient pro ovládání PC verze TV Watch v téže Wi-Fi síti (HTTP API + UDP vyhledávání). */
object PcRemote {
    const val UDP_PORT = 47800
    const val HTTP_PORT = 47801

    /** Pošle broadcast a sbírá odpovědi počítačů s TV Watch. */
    fun discover(totalMs: Int = 2500): List<PcInfo> {
        val found = LinkedHashMap<String, PcInfo>()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 500
                val msg = "TVWATCH?".toByteArray()
                repeat(2) {
                    try {
                        s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), UDP_PORT))
                    } catch (_: Exception) {
                    }
                }
                val end = System.currentTimeMillis() + totalMs
                val buf = ByteArray(1024)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val o = JSONObject(String(p.data, 0, p.length))
                        if (o.optString("app") == "tvwatch") {
                            val host = p.address.hostAddress ?: continue
                            found[host] = PcInfo(o.optString("name", host), host, o.optInt("port", HTTP_PORT))
                        }
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        return found.values.toList()
    }

    /** Zavolá API počítače. Vrací JSON; při chybě {"ok":false,"error":"…"}. */
    fun call(pc: PcInfo, pin: String, path: String, body: JSONObject? = null): JSONObject {
        return try {
            val c = URL("http://${pc.host}:${pc.port}/api/$path").openConnection() as HttpURLConnection
            c.connectTimeout = 3000
            c.readTimeout = 10000
            c.setRequestProperty("X-Pin", pin)
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            if (code == 401) return JSONObject().put("ok", false).put("error", "Špatný PIN")
            val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
            JSONObject(text)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "Počítač nedostupný (${e.javaClass.simpleName})")
        }
    }

    fun state(o: JSONObject): PcState? {
        if (!o.optBoolean("ok")) return null
        val cur = o.optJSONObject("current")
        return PcState(cur?.optString("name") ?: "", cur?.optString("url") ?: "", o.optBoolean("playing"),
            o.optInt("volume", 50), o.optBoolean("muted"))
    }
}
