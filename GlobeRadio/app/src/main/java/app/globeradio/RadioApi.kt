package app.globeradio

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.cos
import kotlin.math.sin

class Station(val name: String, val url: String, val country: String,
              val lat: Float, val lon: Float, val info: String) {
    private val la = Math.toRadians(lat.toDouble()); private val lo = Math.toRadians(lon.toDouble())
    val x = (cos(la) * sin(lo)).toFloat(); val y = sin(la).toFloat(); val z = (cos(la) * cos(lo)).toFloat()
}

/** Radio Browser (open community database): https://api.radio-browser.info */
object RadioApi {
    private val hosts = listOf("https://de1.api.radio-browser.info", "https://nl1.api.radio-browser.info",
        "https://at1.api.radio-browser.info")
    private const val Q = "/json/stations/search?has_geo_info=true&hidebroken=true&order=clickcount&reverse=true&limit=4000"

    fun load(cache: File): List<Station> {
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 86_400_000L)
            readCache(cache).takeIf { it.isNotEmpty() }?.let { return it }
        for (h in hosts) try {
            val l = fetch(h + Q)
            if (l.isNotEmpty()) { writeCache(cache, l); return l }
        } catch (_: Exception) {}
        return if (cache.exists()) readCache(cache) else emptyList()
    }

    private fun fetch(u: String): List<Station> {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 25000; c.setRequestProperty("User-Agent", "GlobeRadio/1.0")
        val out = ArrayList<Station>(4000); val seen = HashSet<String>()
        JsonReader(c.inputStream.bufferedReader()).use { r ->
            r.beginArray()
            while (r.hasNext()) {
                var n = ""; var url = ""; var cn = ""; var la = Double.NaN; var lo = Double.NaN; var codec = ""; var br = ""
                r.beginObject()
                while (r.hasNext()) {
                    val k = r.nextName()
                    if (r.peek() == JsonToken.NULL || k !in KEYS) { r.skipValue(); continue }
                    val v = r.nextString()
                    when (k) { "name" -> n = v.trim().replace('\t', ' '); "url_resolved" -> url = v
                        "country" -> cn = v; "geo_lat" -> la = v.toDoubleOrNull() ?: Double.NaN
                        "geo_long" -> lo = v.toDoubleOrNull() ?: Double.NaN; "codec" -> codec = v; "bitrate" -> br = v }
                }
                r.endObject()
                if (n.isNotEmpty() && url.startsWith("http") && !la.isNaN() && !lo.isNaN() && (la != 0.0 || lo != 0.0)
                    && seen.add(url)) out += Station(n, url, cn, la.toFloat(), lo.toFloat(),
                        listOf(cn, listOf(codec, if (br != "0") br + "k" else "").filter { it.isNotEmpty() }.joinToString(" "))
                            .filter { it.isNotEmpty() }.joinToString(" · "))
            }
        }
        return out
    }

    private val KEYS = setOf("name", "url_resolved", "country", "geo_lat", "geo_long", "codec", "bitrate")

    private fun writeCache(f: File, l: List<Station>) = f.bufferedWriter().use { w ->
        l.forEach { w.write("${it.name}\t${it.url}\t${it.country}\t${it.lat}\t${it.lon}\t${it.info}\n") } }

    private fun readCache(f: File): List<Station> = try {
        f.useLines { it.mapNotNull { s -> s.split('\t').takeIf { p -> p.size == 6 }?.let { p ->
            Station(p[0], p[1], p[2], p[3].toFloat(), p[4].toFloat(), p[5]) } }.toList() }
    } catch (_: Exception) { emptyList() }
}
