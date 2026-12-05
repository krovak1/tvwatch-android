package cz.marek.tvwatch

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

data class DlnaDevice(val name: String, val control: String)

/** Přehrání na televizi / přehrávači v síti přes DLNA (UPnP AVTransport). Bez cizích knihoven. */
object Dlna {
    private const val ST = "urn:schemas-upnp-org:service:AVTransport:1"

    private fun http(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 6000
        c.requestMethod = method
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        if (code >= 400) throw IllegalStateException("HTTP $code")
        return text
    }

    fun discover(totalMs: Int = 3000): List<DlnaDevice> {
        val locations = LinkedHashSet<String>()
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 500
                val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $ST\r\n\r\n").toByteArray()
                repeat(2) {
                    try {
                        s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("239.255.255.250"), 1900))
                    } catch (_: Exception) {
                    }
                }
                val end = System.currentTimeMillis() + totalMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val txt = String(p.data, 0, p.length)
                        Regex("(?im)^location:\\s*(\\S+)").find(txt)?.let { locations += it.groupValues[1] }
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        val res = ArrayList<DlnaDevice>()
        for (loc in locations) {
            try {
                val xml = http(loc)
                val name = Regex("<friendlyName>(.*?)</friendlyName>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim() ?: loc
                val svc = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
                    .map { it.groupValues[1] }.firstOrNull { it.contains("AVTransport") } ?: continue
                val ctl = Regex("<controlURL>(.*?)</controlURL>").find(svc)?.groupValues?.get(1)?.trim() ?: continue
                res += DlnaDevice(name, URL(URL(loc), ctl).toString())
            } catch (_: Exception) {
            }
        }
        return res
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun soap(d: DlnaDevice, action: String, args: String) {
        val body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$action xmlns:u=\"$ST\">" +
            "<InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"
        http(d.control, "POST", mapOf(
            "Content-Type" to "text/xml; charset=\"utf-8\"",
            "SOAPACTION" to "\"$ST#$action\"",
        ), body)
    }

    /** Pošle televizi adresu streamu a spustí ho. Vrací chybu, nebo null při úspěchu. */
    fun play(d: DlnaDevice, url: String, title: String): String? = try {
        val mime = if (url.substringBefore('?').lowercase().let { it.endsWith(".ts") || it.endsWith(".mpg") }) "video/mpeg" else "application/vnd.apple.mpegurl"
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>${esc(title)}</dc:title><upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:*\">${esc(url)}</res></item></DIDL-Lite>"
        soap(d, "SetAVTransportURI", "<CurrentURI>${esc(url)}</CurrentURI><CurrentURIMetaData>${esc(didl)}</CurrentURIMetaData>")
        soap(d, "Play", "<Speed>1</Speed>")
        null
    } catch (e: Exception) {
        "Televize odmítla přehrání (${e.message ?: e.javaClass.simpleName})"
    }

    fun stop(d: DlnaDevice) {
        try { soap(d, "Stop", "") } catch (_: Exception) {}
    }
}
