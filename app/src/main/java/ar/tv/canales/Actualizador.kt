package ar.tv.canales

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Actualizacion de la app sin Downloader: GitHub publica version.json junto al APK.
 * Si hay una version mas nueva, la baja y abre el instalador de Android (un solo toque).
 */
object Actualizador {
    private val BASE = "https://github.com/${BuildConfig.REPO}/releases/download/ultima"

    /** [avisarSiNoHay]: true cuando lo pide el admin a mano. */
    /** Para no mostrar dos carteles iguales ni insistir si el usuario dijo "Despues". */
    private var mostrando = false
    private var pospuesta = 0
    private var ultimaBusqueda = 0L

    /** Busca si paso un rato desde la ultima vez (para llamarlo seguido sin gastar datos). */
    fun buscarCadaTanto(act: Activity) {
        if (System.currentTimeMillis() - ultimaBusqueda > 30 * 60_000L) buscar(act)
    }

    fun buscar(act: Activity, avisarSiNoHay: Boolean = false) {
        ultimaBusqueda = System.currentTimeMillis()
        Thread {
            var nueva = -1
            var error = ""
            // Hasta 3 intentos: al prender la tele el wifi a veces tarda en conectar.
            for (intento in 1..3) {
                try {
                    nueva = JSONObject(bajarTexto("$BASE/version.json?t=${System.currentTimeMillis()}")).optInt("version", 0)
                    break
                } catch (e: Exception) {
                    error = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
                    Thread.sleep(4000L * intento)
                }
            }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                when {
                    nueva > BuildConfig.VERSION_CODE && (avisarSiNoHay || nueva > pospuesta) -> ofrecer(act, nueva)
                    !avisarSiNoHay -> {}
                    nueva < 0 -> Toast.makeText(act, "No se pudo buscar la actualización ($error)", Toast.LENGTH_LONG).show()
                    else -> Toast.makeText(act, "Ya tenés la última versión (${BuildConfig.VERSION_NAME})", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun ofrecer(act: Activity, nueva: Int) {
        if (mostrando || act.isFinishing) return
        mostrando = true
        AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("⬆ Hay una versión nueva")
            .setMessage("Tenés la versión ${BuildConfig.VERSION_NAME} y está la 1.$nueva.\n¿La instalo ahora? (tarda menos de un minuto)")
            .setPositiveButton("Actualizar") { _, _ -> descargar(act) }
            .setNegativeButton("Después") { _, _ -> pospuesta = nueva }
            .setOnDismissListener { mostrando = false }
            .show()
    }

    private fun descargar(act: Activity) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            // Muchas Android TV no tienen esta pantalla de ajustes: si no existe, abrir otra no puede cerrar la app.
            val abrio = abrirSiExiste(act, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
                || abrirSiExiste(act, Intent(Settings.ACTION_SECURITY_SETTINGS))
                || abrirSiExiste(act, Intent(Settings.ACTION_SETTINGS))
            Toast.makeText(act,
                if (abrio) "Activá \"Permitir de esta fuente\" (o \"Orígenes desconocidos\") para Canales AR y volvé a la app"
                else "En Ajustes → Seguridad activá \"Orígenes desconocidos\" para Canales AR", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(act, "Descargando actualización…", Toast.LENGTH_LONG).show()
        Thread {
            // En Android 7+ se comparte con FileProvider; antes, el instalador lee un archivo publico.
            val dir = if (Build.VERSION.SDK_INT >= 24) act.cacheDir else (act.externalCacheDir ?: act.cacheDir)
            val apk = File(dir, "actualizacion.apk")
            val ok = try {
                bajarArchivo("$BASE/${BuildConfig.APK}", apk)
                true
            } catch (e: Exception) {
                false
            }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                if (!ok) {
                    Toast.makeText(act, "No se pudo descargar la actualización", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                if (!mismaFirma(act, apk)) {
                    AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("No se puede actualizar encima")
                        .setMessage("Esta app se instaló desde una versión vieja con otra firma.\n\n" +
                            "Desinstalala una sola vez e instalá la nueva con Downloader:\n$BASE/${BuildConfig.APK}\n\n" +
                            "Desde esa vez, las actualizaciones se instalan solas desde acá.")
                        .setPositiveButton("Entendido", null).show()
                    return@runOnUiThread
                }
                val uri = if (Build.VERSION.SDK_INT >= 24)
                    FileProvider.getUriForFile(act, "${act.packageName}.archivos", apk)
                else Uri.fromFile(apk)
                val instalar = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!abrirSiExiste(act, instalar))
                    Toast.makeText(act, "Este equipo no deja instalar desde la app: bajala con Downloader", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun abrirSiExiste(act: Activity, i: Intent): Boolean = try {
        act.startActivity(i); true
    } catch (e: Exception) {
        false
    }

    /** Android solo deja actualizar si la version nueva esta firmada con la misma clave que la instalada. */
    @Suppress("DEPRECATION")
    private fun mismaFirma(act: Activity, apk: File): Boolean = try {
        val pm = act.packageManager
        val nueva = pm.getPackageArchiveInfo(apk.path, android.content.pm.PackageManager.GET_SIGNATURES)?.signatures
        val actual = pm.getPackageInfo(act.packageName, android.content.pm.PackageManager.GET_SIGNATURES).signatures
        nueva == null || actual == null || nueva.map { it.toCharsString() }.toSet() == actual.map { it.toCharsString() }.toSet()
    } catch (e: Exception) {
        true  // si no se puede comprobar, se intenta igual
    }

    private fun abrir(url: String): HttpURLConnection {
        var actual = url
        repeat(5) {
            val c = URL(actual).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            val codigo = c.responseCode
            if (codigo in 300..399) {
                actual = c.getHeaderField("Location") ?: throw IllegalStateException("redireccion sin destino")
                c.disconnect()
            } else if (codigo in 200..299) {
                return c
            } else {
                c.disconnect()
                throw IllegalStateException("HTTP $codigo")
            }
        }
        throw IllegalStateException("demasiadas redirecciones")
    }

    private fun bajarTexto(url: String): String {
        val c = abrir(url)
        return try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }

    private fun bajarArchivo(url: String, destino: File) {
        val c = abrir(url)
        try {
            destino.outputStream().use { out -> c.inputStream.use { it.copyTo(out) } }
            destino.setReadable(true, false)
        } finally {
            c.disconnect()
        }
    }
}
