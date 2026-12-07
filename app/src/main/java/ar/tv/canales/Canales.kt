package ar.tv.canales

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Fuente(val url: String, val userAgent: String?, val referer: String?)

data class Canal(val nombre: String, val fuentes: List<Fuente>)

/** Canal oficial de YouTube. [video] es el ultimo vivo conocido (puede estar viejo). */
data class CanalYoutube(val nombre: String, val handle: String, val enVivo: Boolean, val video: String?)

/** Carga y guarda en memoria la lista de canales. */
object Canales {
    /** Lista verificada a diario por GitHub Actions (rama por defecto del repo). */
    private const val BASE = "https://raw.githubusercontent.com/frand-bit/prueba/HEAD/playlist/"

    var lista: List<Canal> = emptyList()
        private set
    var youtube: List<CanalYoutube> = emptyList()
        private set

    /** Devuelve un texto que describe de donde salio la lista. Llamar fuera del hilo principal. */
    fun cargar(ctx: Context): String {
        val (m3u, origen) = archivo(ctx, "canales.m3u") { it.contains("#EXTINF") }
        lista = parsear(m3u)
        // YouTube solo para los canales que NO tienen senal m3u8 propia.
        val conM3u8 = lista.map { clave(it.nombre) }.toSet()
        youtube = try {
            parsearYoutube(archivo(ctx, "youtube.json") { it.trimStart().startsWith("[") }.first)
                .filter { clave(it.nombre) !in conM3u8 }
        } catch (e: Exception) {
            emptyList()
        }
        return origen
    }

    /** Baja el archivo de GitHub; si falla usa la copia guardada o la incluida en el APK. */
    private fun archivo(ctx: Context, nombre: String, valido: (String) -> Boolean): Pair<String, String> {
        val cache = File(ctx.filesDir, nombre)
        return try {
            val t = descargar(BASE + nombre)
            require(valido(t)) { "archivo invalido" }
            cache.writeText(t)
            t to "actualizada desde internet"
        } catch (e: Exception) {
            if (cache.exists()) cache.readText() to "sin conexion: usando la ultima lista guardada"
            else ctx.assets.open(nombre).bufferedReader().readText() to "sin conexion: usando la lista incluida"
        }
    }

    private fun parsearYoutube(texto: String): List<CanalYoutube> {
        val arr = org.json.JSONArray(texto)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            CanalYoutube(
                nombre = o.getString("nombre"),
                handle = o.getString("handle"),
                enVivo = o.optBoolean("en_vivo"),
                video = o.optString("video").takeIf { it.length == 11 },
            )
        }
    }

    private val PATRONES = listOf(
        Regex("""<link rel="canonical" href="https://www\.youtube\.com/watch\?v=([\w-]{11})""""),
        Regex("""<meta property="og:url" content="https://www\.youtube\.com/watch\?v=([\w-]{11})""""),
        Regex(""""videoDetails":\{"videoId":"([\w-]{11})""""),
    )

    /** El contador "personas mirando ahora" trae el ID del vivo en base64 dentro de entityKey. */
    private val ENTITY_KEY = Regex(
        """"videoViewCountRenderer":\{.{0,800}?"isLive":true.{0,300}?"entityKey":"([A-Za-z0-9_\-+/=%]+)"""",
        RegexOption.DOT_MATCHES_ALL,
    )

    private fun videoPorEntityKey(html: String): String? = try {
        val clave = java.net.URLDecoder.decode(ENTITY_KEY.find(html)!!.groupValues[1], "UTF-8")
            .replace('+', '-').replace('/', '_').trimEnd('=')
        val datos = android.util.Base64.decode(clave, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING)
        String(datos, 2, 11, Charsets.US_ASCII).takeIf { Regex("""[\w-]{11}""").matches(it) }
    } catch (e: Exception) {
        null
    }

    /** Busca el video en vivo actual del canal. Llamar fuera del hilo principal. */
    fun videoEnVivo(c: CanalYoutube): String? = try {
        val html = descargar("https://www.youtube.com/@${c.handle}/live")
        videoPorEntityKey(html) ?: PATRONES.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) }
    } catch (e: Exception) {
        null
    } ?: c.video

    /** "América TV" y "America TV", "TN - Todo Noticias" y "TN" -> misma clave. */
    private fun clave(nombre: String): String =
        java.text.Normalizer.normalize(nombre.substringBefore(" - ").lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .replace(Regex("""\s*(\([^)]*\)|\[[^]]*])"""), "")
            .removeSuffix(" tv")
            .trim()

    private fun descargar(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120.0 Safari/537.36")
        c.setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+1")
        c.connectTimeout = 8000
        c.readTimeout = 8000
        return try {
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    private val SUFIJOS = Regex("""\s*(\([^)]*\)|\[[^]]*])\s*""")

    /** Agrupa varias URLs del mismo canal (ej. "A24 (720p)" y "A24 (1080p)") en un solo Canal. */
    fun parsear(texto: String): List<Canal> {
        val grupos = LinkedHashMap<String, Pair<String, MutableList<Fuente>>>()
        var nombre: String? = null
        var ua: String? = null
        var ref: String? = null
        for (raw in texto.lineSequence()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF") -> {
                    nombre = l.substringAfter(",", "").trim()
                    ua = null; ref = null
                }
                l.startsWith("#EXTVLCOPT:http-user-agent=") -> ua = l.substringAfter("=")
                l.startsWith("#EXTVLCOPT:http-referrer=") -> ref = l.substringAfter("=")
                l.isNotEmpty() && !l.startsWith("#") && nombre != null -> {
                    val limpio = SUFIJOS.replace(nombre, " ").trim().ifEmpty { nombre }
                    val clave = limpio.lowercase()
                    grupos.getOrPut(clave) { limpio to mutableListOf() }.second.add(Fuente(l, ua, ref))
                    nombre = null
                }
            }
        }
        return grupos.values
            .map { (n, f) -> Canal(n, f) }
            .sortedBy { it.nombre.lowercase() }
    }
}
