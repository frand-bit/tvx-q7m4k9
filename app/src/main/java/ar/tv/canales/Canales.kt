package ar.tv.canales

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer

data class Fuente(val url: String, val userAgent: String?, val referer: String?)

data class Canal(val nombre: String, val grupo: String?, val fuentes: List<Fuente>)

/** Carga y guarda en memoria la lista de canales. */
object Canales {
    /** Lista verificada a diario por GitHub Actions (rama por defecto del repo). */
    private const val URL_LISTA = "https://raw.githubusercontent.com/frand-bit/prueba/HEAD/playlist/canales.m3u"
    private const val ARCHIVO = "canales.m3u"

    var lista: List<Canal> = emptyList()
        private set

    /** Canales de la "lista compartida" que configura el admin (un link a un .m3u). */
    var compartidos: List<Canal> = emptyList()
        private set

    /** Baja la lista compartida (o usa la ultima guardada). Llamar fuera del hilo principal. */
    fun cargarCompartida(ctx: Context, url: String?): String {
        val cache = File(ctx.filesDir, "compartida.m3u")
        if (url.isNullOrBlank()) {
            cache.delete(); compartidos = emptyList(); return ""
        }
        val texto = try {
            descargar(url).also { require(it.contains("#EXTINF")) { "no es una lista m3u" }; cache.writeText(it) }
        } catch (e: Exception) {
            if (cache.exists()) cache.readText() else return "no se pudo bajar la lista compartida"
        }
        compartidos = parsear(texto)
        return "${compartidos.size} de la lista compartida"
    }

    /** Devuelve un texto que describe de donde salio la lista. Llamar fuera del hilo principal. */
    fun cargar(ctx: Context): String {
        val cache = File(ctx.filesDir, ARCHIVO)
        val (texto, origen) = try {
            val t = descargar(URL_LISTA)
            require(t.contains("#EXTINF")) { "lista vacia" }
            cache.writeText(t)
            t to "actualizada desde internet"
        } catch (e: Exception) {
            if (cache.exists()) cache.readText() to "sin conexion: usando la ultima lista guardada"
            else ctx.assets.open(ARCHIVO).bufferedReader().readText() to "sin conexion: usando la lista incluida"
        }
        lista = parsear(texto)
        return origen
    }

    private fun descargar(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        return try {
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    private val SUFIJOS = Regex("""\s*(\([^)]*\)|\[[^]]*])\s*""")
    private val GRUPO = Regex("""group-title="([^"]*)"""")
    private val MARCAS = Regex("""\p{M}+""")

    /** "Tierramía TV" y "Tierramia TV (720p)" -> misma clave, para agrupar señales del mismo canal. */
    private fun clave(nombre: String): String =
        Normalizer.normalize(nombre.lowercase(), Normalizer.Form.NFD)
            .replace(MARCAS, "")
            .removeSuffix(" tv")
            .trim()

    /** Agrupa varias URLs del mismo canal (ej. "A24 (720p)" y "A24 (1080p)") en un solo Canal. */
    fun parsear(texto: String): List<Canal> {
        val grupos = LinkedHashMap<String, Triple<String, String?, MutableList<Fuente>>>()
        var nombre: String? = null
        var grupo: String? = null
        var ua: String? = null
        var ref: String? = null
        for (raw in texto.lineSequence()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXTINF") -> {
                    nombre = l.substringAfterLast("\",", l.substringAfter(",", "")).trim()
                    grupo = GRUPO.find(l)?.groupValues?.get(1)
                    ua = null; ref = null
                }
                l.startsWith("#EXTVLCOPT:http-user-agent=") -> ua = l.substringAfter("=")
                l.startsWith("#EXTVLCOPT:http-referrer=") -> ref = l.substringAfter("=")
                l.isNotEmpty() && !l.startsWith("#") && nombre != null -> {
                    val limpio = SUFIJOS.replace(nombre, " ").trim().ifEmpty { nombre }
                    grupos.getOrPut(clave(limpio)) { Triple(limpio, grupo, mutableListOf()) }.third.add(Fuente(l, ua, ref))
                    nombre = null
                }
            }
        }
        return grupos.values
            .map { (n, g, f) -> Canal(n, g, f) }
            .sortedBy { clave(it.nombre) }
    }
}
