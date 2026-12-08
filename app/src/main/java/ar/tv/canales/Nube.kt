package ar.tv.canales

import android.util.Base64
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Conexion entre las teles: una base Firebase Realtime Database (API REST, sin SDK).
 * Todo se guarda bajo una carpeta con nombre secreto, asi solo esta app la encuentra.
 *
 *   canales/{clave}       {n, u, g}   canales agregados por el admin (se ven en todas las teles)
 *   borrados/{clave}      "nombre"    canales que el admin saco
 *   dispositivos/{id}     {nombre, visto, canal, bloqueado}
 *   quitados/{id}         true        dispositivos que el admin quito (vuelven a pedir el nombre)
 */
object Nube {
    /** Carpeta secreta: viene del secret RAIZ_TELES al compilar. */
    private val RAIZ = BuildConfig.RAIZ_TELES.ifEmpty { "canalesar" }

    /** Servidor que viene en el APK (secret SERVIDOR_TELES); el admin lo puede cambiar desde la app. */
    val SERVIDOR_DEF: String = BuildConfig.SERVIDOR_TELES

    fun pedir(servidor: String, ruta: String, metodo: String, cuerpo: String? = null): String {
        val base = servidor.trim().trimEnd('/') + "/" + RAIZ
        val c = URL(if (ruta.isEmpty()) "$base.json" else "$base/$ruta.json").openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        if (metodo == "PATCH") {
            c.requestMethod = "POST"
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        } else {
            c.requestMethod = metodo
        }
        try {
            if (cuerpo != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(cuerpo.toByteArray()) }
            }
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** Las claves de Firebase no aceptan . # $ [ ] / : se usa el nombre en base64. */
    fun clave(nombre: String): String =
        Base64.encodeToString(nombre.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}
