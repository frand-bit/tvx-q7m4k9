package ar.tv.canales

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.GridLayout
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import java.net.CookieHandler
import java.net.CookieManager
import java.net.CookiePolicy
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Un canal de la lista con su categoria. */
class Item(val nombre: String, val categoria: String, val canal: Canal)

private object TelefeResolver {
    // /vivo redirige a /telefe-en-vivo. Esa pagina tiene tabs: "Senti el verano" (un embed de streams)
    // y "Mira Telefe en vivo", que trae data-player-url="https://mdstrm.com/live-stream/<id>".
    // De ese id sale la playlist HLS directa (sin token; el acceso es por IP/geo de Argentina):
    //   https://mdstrm.com/live-stream-playlist/<id>.m3u8
    private const val PAGE_URL = "https://www.mitelefe.com/vivo"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private fun httpGet(url: String, referer: String? = null, xhr: Boolean = false): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true          // /vivo -> /telefe-en-vivo
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "es-AR,es;q=0.9")
            if (xhr) setRequestProperty("X-Requested-With", "XMLHttpRequest")
            if (!referer.isNullOrBlank()) {
                setRequestProperty("Referer", referer)
                setRequestProperty("Origin", "https://www.mitelefe.com")
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            stream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // Id del evento en vivo de Telefe (verificado). Se usa como respaldo si no se puede leer la pagina
    // (p. ej. la tele recibe un desafio de Cloudflare o falla la TLS): el id casi nunca cambia.
    private const val ID_FALLBACK = "6a024684fd4ca6a938f3a118"

    private const val REF = "https://www.mitelefe.com/"

    /** URL del embed del player oficial, para abrir en un WebView (resuelve el id, con respaldo). */
    fun embedUrl(): String {
        val id = try { idDelVivo(httpGet(PAGE_URL, REF)) } catch (_: Exception) { null } ?: ID_FALLBACK
        return "https://mdstrm.com/live-stream/$id"
    }

    fun resolverUrl(): String {
        val id = try {
            idDelVivo(httpGet(PAGE_URL, REF))
        } catch (_: Exception) {
            null
        } ?: ID_FALLBACK
        // Flujo del player de mdstrm (de screen_reload.js):
        //  1) cargar el embed: abre la sesion y guarda cookies (MDSTRMSID) en el CookieManager global.
        //  2) pedir acceso a /api/live-stream/<id>/access con el referrer: otorga el permiso a esta sesion.
        //  3) releer el embed: ahora viene allowed:true con src.hls (la URL HLS ya autorizada).
        try { httpGet("https://mdstrm.com/live-stream/$id", REF) } catch (_: Exception) {}
        pedirAcceso(id)
        val autorizada = try {
            hlsDelEmbed(httpGet("https://mdstrm.com/live-stream/$id", REF))
        } catch (_: Exception) {
            null
        }
        // Respaldo: la playlist directa (si el acceso ya quedo atado a la cookie, suele alcanzar).
        return autorizada ?: "https://mdstrm.com/live-stream-playlist/$id.m3u8"
    }

    /** GET de diagnostico: devuelve "HTTP <codigo>: <primeros chars>" sin tirar excepcion por el estado. */
    private fun probar(url: String): String {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000; readTimeout = 8000
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Referer", REF)
                setRequestProperty("Origin", "https://www.mitelefe.com")
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            "HTTP $code: ${body.take(140)}"
        } catch (e: Exception) { "EXCEPCION ${e.message}" }
    }

    /** Pide el acceso del evento para esta sesion (geo + referrer). Queda atado a la cookie MDSTRMSID. */
    private fun pedirAcceso(id: String): String {
        val ms = System.currentTimeMillis() / 60000 * 60000
        val g = java.net.URLEncoder.encode(REF, "UTF-8")
        return try {
            httpGet("https://mdstrm.com/api/live-stream/$id/access?_=$ms&G=$g", REF, xhr = true)
        } catch (e: Exception) {
            "EXCEPCION ${e.message}"
        }
    }

    /** Reporte de diagnostico: id, OPTIONS crudo del embed y URL resuelta. Para copiar y revisar. */
    fun diagnostico(): String {
        val sb = StringBuilder()
        val id = try {
            idDelVivo(httpGet(PAGE_URL, "https://www.mitelefe.com/"))
        } catch (e: Exception) { sb.append("pagina: ERROR ").append(e.message).append("\n"); null } ?: ID_FALLBACK
        sb.append("id: ").append(id).append("\n")
        try { httpGet("https://mdstrm.com/live-stream/$id", REF) } catch (_: Exception) {}
        var hls: String? = null
        for (intento in 1..6) {
            val acc = pedirAcceso(id)
            Thread.sleep(1500)
            val embed = try { httpGet("https://mdstrm.com/live-stream/$id", REF) } catch (e: Exception) { "EXC ${e.message}" }
            val allowed = Regex(""""allowed":(true|false)""").find(embed)?.groupValues?.get(1) ?: "?"
            hls = hlsDelEmbed(embed)
            val accData = Regex(""""playout":(true|false)""").find(acc)?.groupValues?.get(1) ?: acc.take(40)
            sb.append("intento $intento: allowed=$allowed playout=$accData hls=${if (hls != null) "SI" else "no"}\n")
            if (hls != null) break
        }
        sb.append("playlist directa -> ").append(probar("https://mdstrm.com/live-stream-playlist/$id.m3u8")).append("\n")
        if (hls != null) sb.append("src.hls -> ").append(probar(hls)).append("\n")
        return sb.toString()
    }

    /** Saca la URL HLS autorizada de window.MDSTRM.OPTIONS (src.hls + params de sesion sid/uid/pid/av). */
    private fun hlsDelEmbed(html: String): String? {
        val obj = extraerObjeto(html, "MDSTRM.OPTIONS") ?: return null
        val o = try { JSONObject(obj) } catch (_: Exception) { return null }
        val hls = o.optJSONObject("src")?.optString("hls").orEmpty()   // JSONObject ya desescapa \/ -> /
        if (hls.isBlank()) return null
        val params = listOf("sid", "uid", "pid", "av")
            .mapNotNull { k -> o.optString(k).takeIf { it.isNotBlank() }?.let { "$k=$it" } }
        return if (params.isEmpty()) hls else hls + (if (hls.contains("?")) "&" else "?") + params.joinToString("&")
    }

    /** Primer objeto {...} balanceado despues de [marcador] (OPTIONS tiene llaves anidadas en src). */
    private fun extraerObjeto(texto: String, marcador: String): String? {
        val desde = texto.indexOf(marcador)
        if (desde < 0) return null
        val abre = texto.indexOf('{', desde)
        if (abre < 0) return null
        var nivel = 0
        var i = abre
        while (i < texto.length) {
            when (texto[i]) {
                '{' -> nivel++
                '}' -> { nivel--; if (nivel == 0) return texto.substring(abre, i + 1) }
            }
            i++
        }
        return null
    }

    /** Id del live-stream, priorizando el tab cuyo texto dice "en vivo" (no el de "Senti el verano"). */
    private fun idDelVivo(html: String): String? {
        val re = Regex("""data-player-url="https://mdstrm\.com/live-stream/([a-f0-9]+)"""", RegexOption.IGNORE_CASE)
        val matches = re.findAll(html).toList()
        if (matches.isEmpty()) return null
        val envivo = matches.firstOrNull {
            val fin = (it.range.last + 1).coerceAtMost(html.length)
            html.substring(fin, (fin + 300).coerceAtMost(html.length)).contains("en vivo", ignoreCase = true)
        }
        return (envivo ?: matches.first()).groupValues[1]
    }
}
class MainActivity : Activity() {

    companion object {
        private const val UA_DEF =
            "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        private const val FAVORITOS = "Favoritos"
        private const val TODOS = "Todos"
        private const val AIRE = "Aire"
        private const val NOTICIAS = "Noticias"
        private const val MUSICA = "Música"
        private const val DEPORTES = "Deportes"
        private const val RADIOS = "Radios"
        private const val MIS = "Mis canales"
        private const val ADMIN = "⚙ Admin"
        private val GRUPOS_BASE = listOf(AIRE, NOTICIAS, DEPORTES, MUSICA, RADIOS)
        private val ICONOS = listOf("⭐", "🎬", "⚽", "🏀", "📺", "🎵", "👶", "🍳", "🌎", "🔥", "📚", "🎮", "⛪", "🐾", "🚗", "💬")
        private const val CLAVE_ADMIN = "321"
        private var registroActivo = false
        private const val PIN = "1234"
        private const val ESPERA_SENAL_MS = 12_000L
        private val COLORES = intArrayOf(
            0xFF1F6FB2.toInt(), 0xFFD84343.toInt(), 0xFF2E9E6A.toInt(), 0xFFE08A1E.toInt(),
            0xFF7B4FC9.toInt(), 0xFF138C9C.toInt(), 0xFFC2417E.toInt(), 0xFF5A6B7E.toInt(),
        )

        fun iniciales(nombre: String): String {
            val base = nombre.substringBefore(" (").replace("+", "+ ")
            val palabras = base.split(" ").filter { it.isNotBlank() && it.lowercase() !in setOf("tv", "canal", "el", "la") }
            return when {
                base.length <= 3 -> base.uppercase()
                palabras.size >= 2 && palabras[1].all { it.isDigit() } -> palabras[1]
                palabras.size >= 2 -> "${palabras[0].first()}${palabras[1].first()}".uppercase()
                else -> (palabras.firstOrNull() ?: base).take(2).uppercase()
            }
        }
    }

    private lateinit var estado: TextView
    private lateinit var listaCats: RecyclerView
    private lateinit var lista: RecyclerView
    private lateinit var previa: PlayerView
    private lateinit var estadoVideo: TextView
    private lateinit var vivo: TextView
    private lateinit var nombre: TextView
    private lateinit var detalle: TextView
    private lateinit var completa: View
    private lateinit var video: PlayerView
    private lateinit var webTelefe: WebView
    private var enWebTelefe = false
    private lateinit var webAnio: WebView
    private var enWebAnio = false
    private lateinit var info: TextView
    private lateinit var barraInfo: View
    private lateinit var logoInfo: TextView
    private lateinit var logoPrevia: TextView
    private lateinit var espera: View
    private lateinit var cargando: View
    private lateinit var bloqueo: View
    private lateinit var panel: ViewGroup
    private lateinit var avisoBloqueo: View
    private lateinit var botonAdminBloqueo: View
    private lateinit var registro: View
    private lateinit var nombreDispositivo: EditText
    private lateinit var pinTitulo: TextView
    private lateinit var pinPuntos: TextView

    private var player: ExoPlayer? = null
    private var todos: List<Item> = emptyList()
    private var visibles: List<Item> = emptyList()
    private var categoria = TODOS
    private var actual: Item? = null
    private var fuente = 0
    private var pantallaCompleta = false
    private val favoritos = mutableSetOf<String>()

    private val handler = Handler(Looper.getMainLooper())
    private var previaPendiente: Runnable? = null
    private var pin = ""
    private val senalLenta = Runnable {
        // Señal lenta: si no llego a reproducir, se maneja como una falla (reintento acotado / respaldo).
        if (player?.playbackState != Player.STATE_READY) fallar(null)
    }
    private val ocultarInfo = Runnable {
        barraInfo.animate().alpha(0f).translationY(40f).setDuration(250).withEndAction { barraInfo.visibility = View.GONE }.start()
    }
    private val prefs by lazy { getSharedPreferences("canales", MODE_PRIVATE) }
    private val adaptadorCats = AdaptadorCategorias()

    private fun catsPropias(): List<Pair<String, String>> = try {
        val a = JSONArray(prefs.getString("cats", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getString("n") to o.optString("i", "⭐") } }
    } catch (e: Exception) { emptyList() }

    private fun guardarCats(l: List<Pair<String, String>>) {
        val a = JSONArray()
        l.forEach { (n, i) -> a.put(JSONObject().put("n", n).put("i", i)) }
        prefs.edit().putString("cats", a.toString()).apply()
    }

    private fun asignados(): Map<String, String> = try {
        val o = JSONObject(prefs.getString("asignados", "{}"))
        o.keys().asSequence().associateWith { o.getString(it) }
    } catch (e: Exception) { emptyMap() }

    private fun guardarAsignados(m: Map<String, String>) {
        prefs.edit().putString("asignados", JSONObject(m).toString()).apply()
    }

    /**
     * Android viejo no tiene algunas CA raiz nuevas (p. ej. ISRG Root X1): da
     * "Trust anchor for certification path not found" al conectar a mitelefe/mdstrm y otros.
     * Se confia en las CA del sistema MAS un set moderno incluido en la app (sigue validando, no apaga TLS).
     * Afecta a todas las conexiones HTTPS (resolver, ExoPlayer y actualizador) por usar HttpsURLConnection.
     */
    private fun instalarCertificados() {
        try {
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            var i = 0
            // CA del sistema
            try {
                val sys = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
                for (alias in sys.aliases()) {
                    sys.getCertificate(alias)?.let { ks.setCertificateEntry("s" + (i++), it) }
                }
            } catch (_: Exception) {}
            // CA modernas incluidas en la app
            val cf = CertificateFactory.getInstance("X.509")
            resources.openRawResource(R.raw.cacerts).use { input ->
                for (c in cf.generateCertificates(input)) ks.setCertificateEntry("x" + (i++), c)
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(ks)
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, tmf.trustManagers, null)
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.socketFactory)
        } catch (_: Exception) {
            // Si algo falla, se sigue con la confianza por defecto del sistema.
        }
    }

    private fun anotarCierres() {
        if (registroActivo) return
        registroActivo = true
        val previo = Thread.getDefaultUncaughtExceptionHandler()
        val p = getSharedPreferences("canales", MODE_PRIVATE)
        Thread.setDefaultUncaughtExceptionHandler { hilo, e ->
            try {
                val cuando = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date())
                p.edit().putString("cierre", "v${BuildConfig.VERSION_NAME} · $cuando\n" +
                    android.util.Log.getStackTraceString(e).take(1800)).putBoolean("cierre_pend", true).commit()
            } catch (_: Throwable) {}
            previo?.uncaughtException(hilo, e)
        }
    }

    private var modoSeguro = false

    private fun pantallaDeError(t: String) {
        val d = resources.displayMetrics.density
        val texto = TextView(this).apply {
            text = "Error la última vez que se abrió la app\n\n${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n$t"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding((32 * d).toInt(), (24 * d).toInt(), (32 * d).toInt(), (24 * d).toInt())
        }
        val boton = android.widget.Button(this).apply {
            text = "Abrir la app de nuevo"
            setOnClickListener { recreate() }
        }
        val caja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0E1621.toInt())
            addView(boton)
            addView(texto)
        }
        setContentView(android.widget.ScrollView(this).apply { setBackgroundColor(0xFF0E1621.toInt()); addView(caja) })
        boton.requestFocus()
    }

    private fun mostrarCierreAnterior() {
        val t = prefs.getString("cierre", null) ?: return
        if (prefs.getString("cierre_visto", null) == t) return
        prefs.edit().putString("cierre_visto", t).apply()
        handler.postDelayed({
            if (isFinishing) return@postDelayed
            dialogo().setTitle("Error la última vez que se abrió la app")
                .setMessage(t.take(900))
                .setPositiveButton("Entendido", null).show()
        }, 1_500)
    }

    private val grupos: List<String> get() = GRUPOS_BASE + catsPropias().map { it.first }.filter { it !in GRUPOS_BASE && it != MIS } + MIS
    // Admin ya no se muestra como pestaña: se entra con una combinación secreta de teclas (ver claveSecreta).
    private val categorias: List<String> get() = listOf(FAVORITOS, TODOS) + grupos
    private fun categoria(grupo: String?) = grupo?.takeIf { it in grupos } ?: AIRE
    private val adaptador = AdaptadorCanales()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        anotarCierres()
        instalarCertificados()
        // mdstrm (Telefe) entrega cookies de sesion (MDSTRMSID) que hacen falta para los segmentos del HLS.
        // Un CookieManager global las comparte entre el resolver y el reproductor.
        if (CookieHandler.getDefault() == null) {
            CookieHandler.setDefault(CookieManager(null, CookiePolicy.ACCEPT_ALL))
        }
        val cierre = prefs.getString("cierre", null)
        if (prefs.getBoolean("arrancando", false) && cierre != null && prefs.getString("cierre_visto", null) != cierre) {
            prefs.edit().putBoolean("arrancando", false).putString("cierre_visto", cierre).commit()
            modoSeguro = true
            pantallaDeError(cierre)
            return
        }
        prefs.edit().putBoolean("arrancando", true).commit()
        mostrarCierreAnterior()
        setContentView(R.layout.activity_main)
        estado = findViewById(R.id.estado)
        listaCats = findViewById(R.id.categorias)
        lista = findViewById(R.id.lista)
        previa = findViewById(R.id.previa)
        estadoVideo = findViewById(R.id.estadoVideo)
        vivo = findViewById(R.id.vivo)
        nombre = findViewById(R.id.nombre)
        detalle = findViewById(R.id.detalle)
        completa = findViewById(R.id.completa)
        video = findViewById(R.id.video)
        configurarWebTelefe()
        configurarWebAnio()
        info = findViewById(R.id.info)
        barraInfo = findViewById(R.id.barraInfo)
        logoInfo = findViewById(R.id.logoInfo)
        logoPrevia = findViewById(R.id.logoPrevia)
        espera = findViewById(R.id.espera)
        cargando = findViewById(R.id.cargando)
        findViewById<View>(R.id.marco).clipToOutline = true
        bloqueo = findViewById(R.id.bloqueo)
        panel = findViewById(R.id.panel)
        panel.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        pinTitulo = findViewById(R.id.pinTitulo)
        pinPuntos = findViewById(R.id.pinPuntos)
        armarTeclado()
        avisoBloqueo = findViewById(R.id.avisoBloqueo)
        botonAdminBloqueo = findViewById(R.id.botonAdminBloqueo)
        botonAdminBloqueo.setOnClickListener { pedirAdmin() }
        registro = findViewById(R.id.registro)
        nombreDispositivo = findViewById(R.id.nombreDispositivo)
        findViewById<View>(R.id.botonRegistro).setOnClickListener { registrar() }
        nombreDispositivo.setOnEditorActionListener { _, _, _ -> registrar(); true }
        if (prefs.getString("nombre", null) == null) mostrarRegistro()
        if (prefs.getBoolean("sinPin", false)) {
            pinPendiente = false
            bloqueo.visibility = View.GONE
            if (registro.visibility != View.VISIBLE) panel.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            handler.post { Actualizador.buscar(this) }
        }

        favoritos += prefs.getStringSet("favoritos", emptySet()).orEmpty()
        categoria = prefs.getString("categoria", TODOS)?.takeIf { it in categorias } ?: TODOS

        listaCats.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        listaCats.adapter = adaptadorCats
        listaCats.itemAnimator = null
        lista.layoutManager = LinearLayoutManager(this)
        lista.adapter = adaptador
        lista.itemAnimator = null
        mostrarEstadoVideo("Cargando canales…")

        Thread {
            val origen = Canales.cargar(applicationContext)
            val comp = Canales.cargarCompartida(applicationContext, prefs.getString("lista_compartida", null))
            runOnUiThread { alCargar(if (comp.isEmpty()) origen else "$origen · $comp") }
        }.start()
    }

    private var pinPendiente = true
    private val bloqueado get() = pinPendiente

    private fun armarTeclado() {
        val teclado = findViewById<GridLayout>(R.id.teclado)
        val d = resources.displayMetrics.density
        for (t in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓")) {
            val b = TextView(this).apply {
                text = t
                gravity = Gravity.CENTER
                textSize = 24f
                setTextColor(0xFFF2F5F8.toInt())
                setBackgroundResource(R.drawable.tecla)
                isFocusable = true
                isClickable = true
                setOnClickListener { teclaPin(t) }
                setOnFocusChangeListener { v, foco -> zoom(v, foco, 1.12f) }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = (64 * d).toInt(); height = (64 * d).toInt()
                setMargins((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
            }
            teclado.addView(b, lp)
        }
        teclado.getChildAt(0).requestFocus()
    }

    private fun teclaPin(t: String) {
        when (t) {
            "⌫" -> pin = pin.dropLast(1)
            "✓" -> {}
            else -> if (pin.length < PIN.length) pin += t
        }
        pinTitulo.text = "Ingresá el PIN"
        pinTitulo.setTextColor(0xFF9AA8B8.toInt())
        pinPuntos.text = "●".repeat(pin.length) + "○".repeat(PIN.length - pin.length)
        if (pin.length == PIN.length) {
            if (pin == PIN) desbloquear() else {
                pin = ""
                pinPuntos.text = "○".repeat(PIN.length)
                pinTitulo.text = "PIN incorrecto, probá de nuevo"
                pinTitulo.setTextColor(0xFFE57373.toInt())
                temblar(pinPuntos)
            }
        }
    }

    private fun temblar(v: View) {
        val d = resources.displayMetrics.density * 10
        v.animate().translationX(d).setDuration(50).withEndAction {
            v.animate().translationX(-d).setDuration(70).withEndAction {
                v.animate().translationX(d / 2).setDuration(60).withEndAction {
                    v.animate().translationX(0f).setDuration(50).start()
                }.start()
            }.start()
        }.start()
    }

    private fun desbloquear() {
        pinPendiente = false
        bloqueo.animate().alpha(0f).setDuration(300).withEndAction { bloqueo.visibility = View.GONE; bloqueo.alpha = 1f }.start()
        panel.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        sincronizar()
        Actualizador.buscar(this)
        enfocarUltimo()
    }

    private fun enfocarUltimo() {
        val ultimo = prefs.getString("ultimo", null)
        val pos = visibles.indexOfFirst { it.nombre == ultimo }.coerceAtLeast(0)
        lista.scrollToPosition(pos)
        lista.post { lista.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    private var origenLista = ""

    private fun alCargar(origen: String) {
        origenLista = origen
        armarTodos()
        if (categoria == FAVORITOS && favoritos.isEmpty()) categoria = TODOS
        filtrar(categoria)
        if (!bloqueado) enfocarUltimo()
    }

    private fun armarTodos() {
        val borrados = borrados()
        val asig = asignados().filterValues { it in grupos }
        todos = (Canales.lista.filter { it.nombre !in borrados }.map { Item(it.nombre, categoria(it.grupo), it) } +
            propios().map { (n, u, g) -> Item(n, categoria(g), Canal(n, g, listOf(Fuente(u, null, null)))) } +
            Canales.compartidos.filter { it.nombre !in borrados }.map { Item(it.nombre, it.grupo?.takeIf { g -> g in grupos } ?: MIS, it) })
            .map { if (it.nombre in asig) Item(it.nombre, asig.getValue(it.nombre), it.canal) else it }
            .sortedBy { grupos.indexOf(it.categoria) }
        val tele = prefs.getString("nombre", null)?.let { "📺 $it · " }.orEmpty()
        val red = when {
            servidor() == null -> ""
            enLinea -> " · 🟢 conectado"
            else -> " · 🔴 sin conexión"
        }
        estado.text = "$tele${todos.size} canales$red · v${BuildConfig.VERSION_NAME}" + (if (esAdmin) " · modo admin" else "") +
            if (servidor() == null) " · $origenLista" else ""
    }

    private var esAdmin = false
    private val nube = Executors.newSingleThreadExecutor()
    private var dispositivos = JSONObject()
    private var enLinea = false
    private val idDispositivo by lazy {
        prefs.getString("id", null) ?: UUID.randomUUID().toString().replace("-", "").take(12)
            .also { prefs.edit().putString("id", it).apply() }
    }

    private fun servidor(): String? =
        prefs.getString("servidor", null)?.takeIf { it.isNotBlank() } ?: Nube.SERVIDOR_DEF.takeIf { it.isNotBlank() }

    private fun borrados(): Set<String> = prefs.getStringSet("borrados", emptySet()).orEmpty()
    private fun pend(clave: String): Set<String> = prefs.getStringSet(clave, emptySet()).orEmpty()
    private fun ponerPend(clave: String, n: String) = prefs.edit().putStringSet(clave, pend(clave) + n).apply()
    private fun sacarPend(clave: String, n: String) = prefs.edit().putStringSet(clave, pend(clave) - n).apply()

    private fun subir(ruta: String, metodo: String, cuerpo: String? = null) {
        val url = servidor() ?: return
        nube.execute {
            try { Nube.pedir(url, ruta, metodo, cuerpo) } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Sin conexión con el servidor: el cambio quedó solo en esta tele", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private val ciclo = object : Runnable {
        override fun run() {
            sincronizar()
            if (!bloqueado) Actualizador.buscarCadaTanto(this@MainActivity)
            handler.postDelayed(this, 20_000)
        }
    }

    private fun sincronizar() {
        val url = servidor() ?: return
        val nombre = prefs.getString("nombre", null) ?: return
        val viendo = if (bloqueado) "" else actual?.nombre.orEmpty()
        nube.execute {
            try {
                val raiz = Nube.pedir(url, "", "GET").let { if (it.trim() == "null") JSONObject() else JSONObject(it) }
                if (raiz.optJSONObject("quitados")?.has(idDispositivo) == true) {
                    Nube.pedir(url, "quitados/$idDispositivo", "DELETE")
                    runOnUiThread { fueQuitado() }
                    return@execute
                }
                val datos = JSONObject().put("nombre", nombre).put("canal", viendo)
                    .put("visto", JSONObject().put(".sv", "timestamp"))
                val cierre = prefs.getString("cierre", null).takeIf { prefs.getBoolean("cierre_pend", false) }
                if (cierre != null) datos.put("cierre", cierre)
                Nube.pedir(url, "dispositivos/$idDispositivo", "PATCH", datos.toString())
                if (cierre != null) prefs.edit().putBoolean("cierre_pend", false).apply()
                runOnUiThread { try { aplicarNube(raiz) } catch (e: Exception) {} }
            } catch (e: Exception) {
                runOnUiThread { enLinea = false; armarTodos() }
            }
        }
    }

    private fun aplicarNube(raiz: JSONObject) {
        enLinea = true
        dispositivos = raiz.optJSONObject("dispositivos") ?: JSONObject()
        val c = raiz.optJSONObject("canales") ?: JSONObject()
        var nuevos = c.keys().asSequence().mapNotNull { k ->
            c.optJSONObject(k)?.let { Triple(it.optString("n"), it.optString("u"), it.optString("g", MIS)) }
        }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.sortedBy { it.first.lowercase() }.toList()
        val b = raiz.optJSONObject("borrados") ?: JSONObject()
        val enNube = b.keys().asSequence().map { b.optString(it) }.toSet()

        val locales = propios()
        pend("pend_alta").forEach { n ->
            val l = locales.find { it.first == n }
            when {
                l == null -> sacarPend("pend_alta", n)
                nuevos.any { it == l } -> sacarPend("pend_alta", n)
                else -> subir("canales/${Nube.clave(n)}", "PUT", JSONObject().put("n", n).put("u", l.second).put("g", l.third).toString())
            }
        }
        pend("pend_baja").forEach { n ->
            if (nuevos.none { it.first == n }) sacarPend("pend_baja", n) else subir("canales/${Nube.clave(n)}", "DELETE")
        }
        pend("pend_borr").forEach { n ->
            if (n in enNube) sacarPend("pend_borr", n) else subir("borrados/${Nube.clave(n)}", "PUT", JSONObject.quote(n))
        }
        val altas = pend("pend_alta"); val bajas = pend("pend_baja")
        nuevos = (nuevos.filter { it.first !in altas && it.first !in bajas } + locales.filter { it.first in altas })
            .sortedBy { it.first.lowercase() }
        val nuevosBorrados = enNube + pend("pend_borr")
        if (nuevos != propios() || nuevosBorrados != borrados()) {
            guardarPropios(nuevos)
            prefs.edit().putStringSet("borrados", nuevosBorrados).apply()
            if (actual != null && actual!!.nombre in nuevosBorrados) { player?.stop(); actual = null; mostrarEstadoVideo("Canal borrado por el administrador") }
            armarTodos()
            recalcularVisibles()
            cuandoSePueda(lista) { adaptador.notifyDataSetChanged() }
        } else armarTodos()
        val co = raiz.optJSONObject("categorias") ?: JSONObject()
        val catsNube = co.keys().asSequence().mapNotNull { k -> co.optJSONObject(k)?.let { it.optString("n") to it.optString("i", "⭐") } }
            .filter { it.first.isNotEmpty() }.sortedBy { it.first.lowercase() }.toList()
        val ao = raiz.optJSONObject("asignados") ?: JSONObject()
        val asigNube = ao.keys().asSequence().mapNotNull { k -> ao.optJSONObject(k)?.let { it.optString("n") to it.optString("c") } }
            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.toMap()
        if (catsNube.toSet() != catsPropias().toSet() || asigNube != asignados()) {
            val orden = catsPropias().map { it.first }
            guardarCats(catsNube.sortedBy { orden.indexOf(it.first).let { i -> if (i < 0) Int.MAX_VALUE else i } })
            guardarAsignados(asigNube)
            categoriasCambiaron(null)
        }
        bloqueadoPorAdmin(dispositivos.optJSONObject(idDispositivo)?.optBoolean("bloqueado") == true)
        val sinPin = dispositivos.optJSONObject(idDispositivo)?.optBoolean("sinPin") == true
        if (sinPin != prefs.getBoolean("sinPin", false)) prefs.edit().putBoolean("sinPin", sinPin).apply()
        if (sinPin && pinPendiente) {
            if (registro.visibility == View.VISIBLE) { pinPendiente = false; bloqueo.visibility = View.GONE } else desbloquear()
        }
    }

    private fun bloqueadoPorAdmin(si: Boolean) {
        val antes = avisoBloqueo.visibility == View.VISIBLE
        if (si == antes) return
        avisoBloqueo.visibility = if (si) View.VISIBLE else View.GONE
        if (!bloqueado) panel.descendantFocusability = if (si) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (si) {
            player?.stop()
            botonAdminBloqueo.requestFocus()
        } else {
            if (actual != null && !bloqueado) fuenteActual?.let { reproducir(it) }
            if (!bloqueado) enfocarUltimo()
        }
    }

    private fun fueQuitado() {
        player?.stop()
        actual = null
        prefs.edit().remove("nombre").apply()
        Toast.makeText(this, "El administrador quitó este dispositivo", Toast.LENGTH_LONG).show()
        mostrarRegistro()
    }

    private fun mostrarRegistro() {
        registro.visibility = View.VISIBLE
        panel.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        nombreDispositivo.setText("")
        nombreDispositivo.requestFocus()
    }

    private fun registrar() {
        val n = nombreDispositivo.text.toString().trim()
        if (n.isEmpty()) {
            Toast.makeText(this, "Escribí un nombre", Toast.LENGTH_SHORT).show()
            return
        }
        prefs.edit().putString("nombre", n).apply()
        registro.visibility = View.GONE
        if (!bloqueado && avisoBloqueo.visibility != View.VISIBLE) panel.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(nombreDispositivo.windowToken, 0)
        if (bloqueado) findViewById<GridLayout>(R.id.teclado).getChildAt(0).requestFocus() else enfocarUltimo()
        armarTodos()
        sincronizar()
    }

    private fun menuDispositivos() {
        if (servidor() == null) {
            Toast.makeText(this, "Primero conectá las teles (opción 🌐 Conectar teles)", Toast.LENGTH_LONG).show()
            return
        }
        val ids = dispositivos.keys().asSequence().toList()
            .sortedBy { dispositivos.optJSONObject(it)?.optString("nombre")?.lowercase() }
        if (ids.isEmpty()) {
            Toast.makeText(this, "Todavía no hay dispositivos (esperá unos segundos)", Toast.LENGTH_LONG).show()
            sincronizar()
            return
        }
        val ahora = System.currentTimeMillis()
        val textos = ids.map { id ->
            val d = dispositivos.getJSONObject(id)
            val min = (ahora - d.optLong("visto")) / 60_000
            val estado = when {
                min < 2 -> "🟢 en línea"
                min < 60 -> "⚪ hace $min min"
                min < 48 * 60 -> "⚪ hace ${min / 60} h"
                else -> "⚪ hace ${min / 1440} días"
            }
            val viendo = d.optString("canal").takeIf { it.isNotEmpty() && min < 2 }?.let { " · viendo $it" }.orEmpty()
            (if (id == idDispositivo) "📍 " else "📺 ") + d.optString("nombre") + (if (id == idDispositivo) " (esta tele)" else "") +
                "\n      $estado$viendo" + (if (d.optBoolean("bloqueado")) " · 🔒 bloqueado" else "") +
                (if (d.optBoolean("sinPin")) " · 🔑 sin PIN" else "") +
                (if (d.has("cierre")) " · ⚠ se cerró" else "")
        }
        dialogo().setTitle("Dispositivos (${ids.size})").setItems(textos.toTypedArray()) { _, i -> opcionesDispositivo(ids[i]) }.show()
    }

    private fun opcionesDispositivo(id: String) {
        val d = dispositivos.optJSONObject(id) ?: return
        val bloq = d.optBoolean("bloqueado")
        val sinPin = d.optBoolean("sinPin")
        val nombre = d.optString("nombre")
        dialogo().setTitle(nombre)
            .setItems(arrayOf(
                if (bloq) "🔓  Desbloquear" else "🔒  Bloquear (no puede ver canales)",
                if (sinPin) "🔑  Volver a pedir el PIN al entrar" else "🔑  Sacarle el PIN de entrada",
                "✏  Cambiarle el nombre",
                "🚫  Quitar dispositivo (vuelve a pedir el nombre)",
                if (d.has("cierre")) "⚠  Ver por qué se cerró la app" else "✅  La app no se cerró sola",
            )) { _, i ->
                when (i) {
                    0 -> subir("dispositivos/$id", "PATCH", JSONObject().put("bloqueado", !bloq).toString())
                    1 -> {
                        subir("dispositivos/$id", "PATCH", JSONObject().put("sinPin", !sinPin).toString())
                        Toast.makeText(this, if (sinPin) "$nombre va a pedir el PIN la próxima vez que se abra"
                            else "$nombre ya no pide PIN (se aplica en unos segundos)", Toast.LENGTH_LONG).show()
                        sincronizar()
                        return@setItems
                    }
                    2 -> {
                        val campoNombre = campo("Nombre", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
                        campoNombre.setText(nombre)
                        dialogo().setTitle("Nombre del dispositivo").setView(conMargen(campoNombre))
                            .setPositiveButton("Guardar") { _, _ ->
                                val n = campoNombre.text.toString().trim()
                                if (n.isNotEmpty()) {
                                    if (id == idDispositivo) prefs.edit().putString("nombre", n).apply()
                                    subir("dispositivos/$id", "PATCH", JSONObject().put("nombre", n).toString())
                                    sincronizar()
                                }
                            }.setNegativeButton("Cancelar", null).show()
                        return@setItems
                    }
                    4 -> {
                        val t = d.optString("cierre")
                        if (t.isEmpty()) Toast.makeText(this, "No hay cierres anotados en $nombre", Toast.LENGTH_SHORT).show()
                        else dialogo().setTitle("Último cierre de $nombre").setMessage(t)
                            .setPositiveButton("Copiar") { _, _ ->
                                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("cierre", t))
                                Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show()
                            }
                            .setNeutralButton("Borrar aviso") { _, _ -> subir("dispositivos/$id/cierre", "DELETE"); sincronizar() }
                            .setNegativeButton("Cerrar", null).show()
                        return@setItems
                    }
                    3 -> {
                        subir("dispositivos/$id", "DELETE")
                        subir("quitados/$id", "PUT", "true")
                    }
                }
                Toast.makeText(this, "Listo: $nombre", Toast.LENGTH_SHORT).show()
                sincronizar()
            }.show()
    }

    private fun conectarTeles() {
        val url = campo("https://….firebaseio.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        url.setText(servidor().orEmpty())
        dialogo().setTitle("Conectar teles")
            .setMessage("Link de la base de datos (Firebase). Con el mismo link en todas las teles, los canales que agregues o borres y los dispositivos se comparten.")
            .setView(conMargen(url))
            .setPositiveButton("Guardar") { _, _ ->
                val u = url.text.toString().trim()
                if (u.isNotEmpty() && !u.startsWith("https://")) {
                    Toast.makeText(this, "El link tiene que empezar con https://", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                prefs.edit().putString("servidor", u).apply()
                if (u.isEmpty()) { enLinea = false; armarTodos(); return@setPositiveButton }
                val c = JSONObject()
                propios().forEach { (n, l, g) -> c.put(Nube.clave(n), JSONObject().put("n", n).put("u", l).put("g", g)) }
                if (c.length() > 0) subir("canales", "PATCH", c.toString())
                val b = JSONObject()
                borrados().forEach { b.put(Nube.clave(it), it) }
                if (b.length() > 0) subir("borrados", "PATCH", b.toString())
                nube.execute {
                    val ok = try { Nube.pedir(u, "", "GET"); true } catch (e: Exception) { false }
                    runOnUiThread {
                        Toast.makeText(this, if (ok) "✅ Conectado" else "❌ No se pudo conectar: revisá el link y las reglas", Toast.LENGTH_LONG).show()
                    }
                }
                sincronizar()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun propios(): List<Triple<String, String, String>> = try {
        val a = JSONArray(prefs.getString("propios", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Triple(o.getString("n"), o.getString("u"), o.getString("g")) } }
    } catch (e: Exception) { emptyList() }

    private fun guardarPropios(l: List<Triple<String, String, String>>) {
        val a = JSONArray()
        l.forEach { (n, u, g) -> a.put(JSONObject().put("n", n).put("u", u).put("g", g)) }
        prefs.edit().putString("propios", a.toString()).apply()
    }

    private fun dialogo() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun campo(pista: String, tipo: Int) = EditText(this).apply {
        hint = pista
        inputType = tipo
        setSingleLine()
    }

    private fun conMargen(vararg vistas: View): View {
        val d = resources.displayMetrics.density.toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24 * d, 8 * d, 24 * d, 0)
            vistas.forEach { addView(it) }
        }
    }

    private fun pedirAdmin() {
        if (esAdmin) return menuAdmin()
        val clave = campo("Contraseña", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        dialogo().setTitle("Modo administrador").setView(conMargen(clave))
            .setPositiveButton("Entrar") { _, _ ->
                if (clave.text.toString() == CLAVE_ADMIN) {
                    esAdmin = true
                    armarTodos()
                    menuAdmin()
                } else Toast.makeText(this, "Contraseña incorrecta", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    /** Trae el OPTIONS de Telefe desde esta conexion (Argentina) y lo muestra para copiar. */
    private fun diagnosticoTelefe() {
        mostrarEstadoVideo("Diagnosticando Telefe…")
        nube.execute {
            val texto = TelefeResolver.diagnostico()
            runOnUiThread {
                val tv = TextView(this).apply {
                    text = texto
                    setTextIsSelectable(true)
                    setPadding(40, 30, 40, 30)
                    setTextColor(0xFFF2F5F8.toInt())
                    textSize = 12f
                }
                val scroll = android.widget.ScrollView(this).apply { addView(tv) }
                dialogo().setTitle("Diagnóstico Telefe").setView(scroll)
                    .setPositiveButton("Copiar") { _, _ ->
                        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                            .setPrimaryClip(android.content.ClipData.newPlainText("telefe", texto))
                        Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cerrar", null).show()
            }
        }
    }

    private fun menuAdmin() {
        dialogo().setTitle("Administrador")
            .setItems(arrayOf(
                "➕  Agregar canal", "🗑  Borrar canal", "📋  Ver canales con links", "🗂  Categorías", "↺  Restaurar canales borrados",
                "📺  Dispositivos", "🌐  Conectar teles (servidor)", "🔗  Lista compartida (.m3u)",
                "⬆  Buscar actualización (versión ${BuildConfig.VERSION_NAME})", "🔧  Diagnóstico Telefe",
                "🎉  Feliz Año Nuevo", "Salir del modo admin",
            )) { _, i ->
                when (i) {
                    0 -> agregarCanal()
                    1 -> borrarCanal()
                    2 -> verLinks()
                    3 -> menuCategorias()
                    4 -> {
                        prefs.edit().remove("borrados").remove("pend_borr").apply()
                        subir("borrados", "DELETE")
                        actualizarLista("Canales restaurados")
                    }
                    5 -> menuDispositivos()
                    6 -> conectarTeles()
                    7 -> listaCompartida()
                    8 -> Actualizador.buscar(this, avisarSiNoHay = true)
                    9 -> diagnosticoTelefe()
                    10 -> abrirAnioNuevo()
                    11 -> { esAdmin = false; armarTodos() }
                }
            }.show()
    }

    private fun menuCategorias() {
        dialogo().setTitle("Categorías")
            .setItems(arrayOf(
                "➕  Crear categoría nueva",
                "📥  Poner canales en una categoría",
                "↩  Sacar canales de una categoría",
                "🗑  Borrar una categoría que creé",
            )) { _, i ->
                when (i) {
                    0 -> crearCategoria()
                    1 -> elegirCategoria("¿A qué categoría van?") { cat -> ponerEnCategoria(cat) }
                    2 -> elegirCategoria("¿De qué categoría los sacás?") { cat -> sacarDeCategoria(cat) }
                    3 -> borrarCategoria()
                }
            }.setNegativeButton("Volver") { _, _ -> menuAdmin() }.show()
    }

    private fun elegirCategoria(titulo: String, alElegir: (String) -> Unit) {
        val l = grupos
        dialogo().setTitle(titulo).setItems(l.map { textoCategoria(it) }.toTypedArray()) { _, i -> alElegir(l[i]) }
            .setNegativeButton("Volver") { _, _ -> menuCategorias() }.show()
    }

    private fun textoCategoria(cat: String) = when (cat) {
        AIRE -> "📡  $cat"; NOTICIAS -> "📰  $cat"; MUSICA -> "🎵  $cat"; DEPORTES -> "⚽  $cat"
        RADIOS -> "📻  $cat"; MIS -> "✚  $cat"
        else -> catsPropias().find { it.first == cat }?.let { "${it.second}  $cat" } ?: cat
    }

    private fun crearCategoria() {
        val nombre = campo("Nombre (ej. Películas, Infantiles)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        dialogo().setTitle("Nueva categoría").setView(conMargen(nombre))
            .setPositiveButton("Siguiente") { _, _ ->
                val n = nombre.text.toString().trim()
                when {
                    n.isEmpty() -> Toast.makeText(this, "Escribí un nombre", Toast.LENGTH_SHORT).show()
                    grupos.any { it.equals(n, true) } || n.equals(FAVORITOS, true) || n.equals(TODOS, true) ->
                        Toast.makeText(this, "Ya hay una categoría \"$n\"", Toast.LENGTH_LONG).show()
                    else -> dialogo().setTitle("Elegí un ícono para $n").setItems(ICONOS.toTypedArray()) { _, i ->
                        guardarCats(catsPropias() + (n to ICONOS[i]))
                        subir("categorias/${Nube.clave(n)}", "PUT", JSONObject().put("n", n).put("i", ICONOS[i]).toString())
                        categoriasCambiaron("Categoría ${ICONOS[i]} $n creada")
                        dialogo().setTitle("¿Le ponés canales ahora?")
                            .setPositiveButton("Sí, elegir canales") { _, _ -> ponerEnCategoria(n) }
                            .setNegativeButton("Después", null).show()
                    }.show()
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun borrarCategoria() {
        val propias = catsPropias()
        if (propias.isEmpty()) {
            Toast.makeText(this, "Todavía no creaste categorías", Toast.LENGTH_LONG).show(); return
        }
        dialogo().setTitle("¿Qué categoría borrás?").setItems(propias.map { "${it.second}  ${it.first}" }.toTypedArray()) { _, i ->
            val n = propias[i].first
            dialogo().setTitle("¿Borrar $n?").setMessage("Los canales que tenía vuelven a su categoría de siempre.")
                .setPositiveButton("Borrar") { _, _ ->
                    guardarCats(catsPropias().filter { it.first != n })
                    subir("categorias/${Nube.clave(n)}", "DELETE")
                    val sacar = asignados().filterValues { it == n }.keys
                    guardarAsignados(asignados() - sacar)
                    sacar.forEach { subir("asignados/${Nube.clave(it)}", "DELETE") }
                    if (categoria == n) categoria = TODOS
                    categoriasCambiaron("Categoría $n borrada")
                }.setNegativeButton("Cancelar", null).show()
        }.setNegativeButton("Volver") { _, _ -> menuCategorias() }.show()
    }

    private fun ponerEnCategoria(cat: String) {
        val canales = todos.filter { it.categoria != cat }.map { it.nombre to it.categoria }.distinctBy { it.first }
            .sortedBy { it.first.lowercase() }
        if (canales.isEmpty()) { Toast.makeText(this, "No hay canales para agregar", Toast.LENGTH_SHORT).show(); return }
        elegirCanales("Canales para ${textoCategoria(cat)}", canales, "Agregar") { elegidos ->
            guardarAsignados(asignados() + elegidos.associateWith { cat })
            elegidos.forEach { subir("asignados/${Nube.clave(it)}", "PUT", JSONObject().put("n", it).put("c", cat).toString()) }
            categoriasCambiaron("${elegidos.size} canal(es) agregados a $cat")
        }
    }

    private fun sacarDeCategoria(cat: String) {
        val asig = asignados()
        val canales = todos.filter { it.categoria == cat && asig[it.nombre] == cat }.map { it.nombre to cat }.distinctBy { it.first }
        if (canales.isEmpty()) {
            Toast.makeText(this, "En $cat no hay canales que hayas puesto vos", Toast.LENGTH_LONG).show(); return
        }
        elegirCanales("Sacar de $cat", canales, "Sacar") { elegidos ->
            guardarAsignados(asignados() - elegidos)
            elegidos.forEach { subir("asignados/${Nube.clave(it)}", "DELETE") }
            categoriasCambiaron("${elegidos.size} canal(es) volvieron a su categoría de siempre")
        }
    }

    private fun elegirCanales(titulo: String, canales: List<Pair<String, String>>, boton: String, alTerminar: (Set<String>) -> Unit) {
        val elegidos = linkedSetOf<String>()
        val d = resources.displayMetrics.density
        val buscar = campo("🔍  Buscar canal…", InputType.TYPE_CLASS_TEXT)
        val listaV = android.widget.ListView(this).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (300 * d).toInt())
        }
        var filtrados = canales
        fun sinTildes(t: CharSequence) = java.text.Normalizer.normalize(t.toString().lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
        fun pintar() {
            val q = sinTildes(buscar.text).trim()
            filtrados = canales.filter { q.isEmpty() || sinTildes(it.first).contains(q) }
            listaV.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice,
                filtrados.map { "${it.first}   ·  ${it.second}" })
            filtrados.forEachIndexed { i, c -> listaV.setItemChecked(i, c.first in elegidos) }
        }
        listaV.setOnItemClickListener { _, _, i, _ ->
            val n = filtrados[i].first
            if (listaV.isItemChecked(i)) elegidos += n else elegidos -= n
        }
        buscar.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) = pintar()
        })
        pintar()
        dialogo().setTitle(titulo).setView(conMargen(buscar, listaV))
            .setPositiveButton(boton) { _, _ ->
                if (elegidos.isEmpty()) Toast.makeText(this, "No elegiste ningún canal", Toast.LENGTH_SHORT).show()
                else alTerminar(elegidos.toSet())
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun categoriasCambiaron(aviso: String?) {
        aviso?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        if (categoria !in categorias) categoria = TODOS
        armarTodos()
        recalcularVisibles()
        cuandoSePueda(listaCats) { adaptadorCats.notifyDataSetChanged() }
        cuandoSePueda(lista) { adaptador.notifyDataSetChanged() }
    }

    private fun verLinks() {
        val borrados = borrados()
        val canales = (propios().map { (n, u, g) -> Canal(n, g, listOf(Fuente(u, null, null))) } +
            Canales.compartidos.filter { it.nombre !in borrados })
            .filter { it.fuentes.isNotEmpty() }.sortedBy { it.nombre.lowercase() }
        if (canales.isEmpty()) {
            Toast.makeText(this, "Todavía no agregaste canales", Toast.LENGTH_LONG).show(); return
        }
        dialogo().setTitle("Canales agregados (${canales.size})")
            .setItems(canales.map { "${it.nombre}   ·  ${it.grupo ?: MIS}" }.toTypedArray()) { _, i -> mostrarLink(canales[i]) }
            .setNegativeButton("Cerrar", null).show()
    }

    private fun mostrarLink(c: Canal) {
        val links = c.fuentes.map { it.url }
        val texto = TextView(this).apply {
            text = links.joinToString("\n\n")
            setTextIsSelectable(true)
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(48, 24, 48, 8)
        }
        dialogo().setTitle(c.nombre).setView(texto)
            .setPositiveButton("📋 Copiar") { _, _ ->
                val cb = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cb.setPrimaryClip(android.content.ClipData.newPlainText(c.nombre, links.joinToString("\n")))
                Toast.makeText(this, "Link de ${c.nombre} copiado al portapapeles", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Volver") { _, _ -> verLinks() }
            .setNegativeButton("Cerrar", null).show()
    }

    private fun agregarCanal() {
        val nombre = campo("Nombre del canal", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val url = campo("Link (http… .m3u8 o telefe://vivo)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        dialogo().setTitle("Agregar canal").setView(conMargen(nombre, url))
            .setPositiveButton("Siguiente") { _, _ ->
                val n = nombre.text.toString().trim()
                val crudo = url.text.toString().trim()
                val esHttp = crudo.startsWith("http://") || crudo.startsWith("https://")
                // Telefe se escribe telefe://vivo; se acepta cualquier variante y se normaliza.
                val u = if (!esHttp && esFuenteTelefe(crudo)) "telefe://vivo" else crudo
                if (n.isEmpty() || !(esHttp || u == "telefe://vivo")) {
                    Toast.makeText(this, "Falta el nombre o el link no es válido", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                dialogo().setTitle("¿En qué categoría va $n?").setItems(grupos.toTypedArray()) { _, g ->
                    guardarPropios(propios().filter { it.first != n } + Triple(n, u, grupos[g]))
                    sacarPend("pend_baja", n); ponerPend("pend_alta", n)
                    subir("canales/${Nube.clave(n)}", "PUT", JSONObject().put("n", n).put("u", u).put("g", grupos[g]).toString())
                    actualizarLista("$n agregado a ${grupos[g]}")
                }.show()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun borrarCanal() {
        if (todos.isEmpty()) return
        val nombres = todos.map { it.nombre }
        dialogo().setTitle("¿Qué canal borrás?").setItems(nombres.toTypedArray()) { _, i ->
            val n = nombres[i]
            dialogo().setTitle("¿Borrar $n?")
                .setPositiveButton("Borrar") { _, _ ->
                    if (propios().any { it.first == n }) {
                        guardarPropios(propios().filter { it.first != n })
                        sacarPend("pend_alta", n); ponerPend("pend_baja", n)
                        subir("canales/${Nube.clave(n)}", "DELETE")
                    } else {
                        prefs.edit().putStringSet("borrados", borrados() + n).apply()
                        ponerPend("pend_borr", n)
                        subir("borrados/${Nube.clave(n)}", "PUT", JSONObject.quote(n))
                    }
                    if (actual?.nombre == n) { player?.stop(); actual = null; mostrarEstadoVideo("Canal borrado") }
                    actualizarLista("$n borrado")
                }
                .setNegativeButton("Cancelar", null).show()
        }.show()
    }

    private fun listaCompartida() {
        val url = campo("Link a una lista .m3u", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        url.setText(prefs.getString("lista_compartida", ""))
        dialogo().setTitle("Lista compartida")
            .setMessage("Poné el mismo link en todas las teles. Los canales de esa lista aparecen en todas y se actualizan cada vez que se abre la app.")
            .setView(conMargen(url))
            .setPositiveButton("Guardar") { _, _ -> guardarCompartida(url.text.toString().trim()) }
            .setNeutralButton("Quitar") { _, _ -> guardarCompartida("") }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun guardarCompartida(link: String) {
        if (link.isNotEmpty() && !(link.startsWith("http://") || link.startsWith("https://"))) {
            Toast.makeText(this, "El link tiene que empezar con http", Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putString("lista_compartida", link).apply()
        Thread {
            val r = Canales.cargarCompartida(applicationContext, link)
            runOnUiThread { actualizarLista(if (link.isEmpty()) "Lista compartida quitada" else r) }
        }.start()
    }

    private fun actualizarLista(aviso: String) {
        Toast.makeText(this, aviso, Toast.LENGTH_SHORT).show()
        armarTodos()
        filtrar(categoria)
    }

    private fun refrescar(item: Item?) {
        val i = visibles.indexOf(item)
        if (i >= 0) cuandoSePueda(lista) { adaptador.notifyItemChanged(i) }
    }

    private fun cuandoSePueda(rv: RecyclerView, accion: () -> Unit) {
        if (rv.isComputingLayout) rv.post { cuandoSePueda(rv, accion) } else accion()
    }

    private fun recalcularVisibles() {
        visibles = when (categoria) {
            TODOS -> todos
            FAVORITOS -> todos.filter { it.nombre in favoritos }
            else -> todos.filter { it.categoria == categoria }
        }
    }

    private fun filtrar(cat: String) {
        val antes = categorias.indexOf(categoria)
        categoria = cat
        prefs.edit().putString("categoria", cat).apply()
        recalcularVisibles()
        val ahora = categorias.indexOf(cat)
        cuandoSePueda(listaCats) {
            if (antes >= 0) adaptadorCats.notifyItemChanged(antes)
            if (ahora >= 0) adaptadorCats.notifyItemChanged(ahora)
        }
        cuandoSePueda(lista) { adaptador.notifyDataSetChanged() }
        lista.scrollToPosition(0)
    }

    private fun alEnfocar(item: Item) {
        if (bloqueado) return
        nombre.text = item.nombre
        detalle.text = descripcion(item)
        pintarLogo(logoPrevia, item.nombre)
        logoPrevia.visibility = View.VISIBLE
        previaPendiente?.let { handler.removeCallbacks(it) }
        if (item === actual) return
        previaPendiente = Runnable { mostrar(item) }.also { handler.postDelayed(it, 450) }
    }

    private fun descripcion(item: Item): String {
        val n = visibles.indexOf(item) + 1
        val f = item.canal.fuentes.size
        return "$n · ${item.categoria} · " + if (f > 1) "$f señales" else "1 señal"
    }

    private fun alElegir(item: Item) {
        if (item !== actual) mostrar(item)
        entrarPantallaCompleta()
    }

    private fun alternarFavorito(item: Item) {
        if (!favoritos.remove(item.nombre)) favoritos += item.nombre
        prefs.edit().putStringSet("favoritos", favoritos.toSet()).apply()
        Toast.makeText(
            this,
            if (item.nombre in favoritos) "★ ${item.nombre} agregado a favoritos" else "${item.nombre} quitado de favoritos",
            Toast.LENGTH_SHORT,
        ).show()
        if (categoria == FAVORITOS) filtrar(FAVORITOS) else refrescar(item)
    }

    private fun mostrar(item: Item) {
        val anterior = actual
        actual = item
        prefs.edit().putString("ultimo", item.nombre).apply()
        refrescar(anterior)
        refrescar(item)
        limpiarCacheTelefe()
        // Principal = la señal que anduvo bien la ultima vez; el resto quedan de respaldo, en orden.
        val buena = prefs.getString("buena_" + item.nombre, null)
        val fuentes = item.canal.fuentes
        val principal = fuentes.firstOrNull { it.url == buena } ?: fuentes.firstOrNull()
        if (principal == null) { mostrarEstadoVideo("Canal sin señal"); return }
        iniciarCanal(principal, fuentes.filter { it !== principal })
    }

    private fun asegurarPlayer(): ExoPlayer = player ?: ExoPlayer.Builder(this)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(20_000, 50_000, 2_500, 6_000)
            .setTargetBufferBytes(24 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build())
        .setBandwidthMeter(DefaultBandwidthMeter.Builder(this).setInitialBitrateEstimate(8_000_000L).build())
        .build().also { p ->
            player = p
            p.setWakeMode(C.WAKE_MODE_NETWORK)
            (if (pantallaCompleta) video else previa).player = p
            aplicarCalidad(p)
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                        p.seekToDefaultPosition(); p.prepare(); return
                    }
                    val codigo = codigoHttp(error)
                    val motivo = when {
                        codigo == 401 || codigo == 403 -> "acceso denegado ($codigo)"
                        codigo == 404 || codigo == 410 -> "señal no encontrada ($codigo)"
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "se cortó internet un momento"
                        else -> error.errorCodeName
                    }
                    fallar(motivo)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }

                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_ENDED -> fallar("la señal se cortó")  // en vivo nunca "termina"
                        Player.STATE_READY -> {
                            // La fuente anda: recien aca se limpian los contadores de reintento.
                            handler.removeCallbacks(senalLenta)
                            handler.removeCallbacks(trabado)
                            reintentosFuente = 0
                            manejandoError = false
                            motivoCorte = null
                            handler.removeCallbacks(senalBuena)
                            handler.postDelayed(senalBuena, 180_000)
                            if (p.videoFormat == null) {
                                mostrarEstadoVideo("📻  ${actual?.nombre.orEmpty()}\nRadio en vivo")
                            } else {
                                espera.animate().alpha(0f).setDuration(250).withEndAction { espera.visibility = View.GONE }.start()
                            }
                            vivo.visibility = View.VISIBLE
                            if (pantallaCompleta) mostrarInfo(textoCanal(), 3000)
                        }
                        Player.STATE_BUFFERING -> {
                            // No se resetea reintentosFuente aca: solo en STATE_READY.
                            if (!p.isPlaying) mostrarEstadoVideo("Cargando…")
                            handler.removeCallbacks(trabado); handler.postDelayed(trabado, 25_000)
                        }
                        else -> {}
                    }
                }
            })
        }

    // ---------- Estado de reproduccion y failover ----------
    private var fuenteActual: Fuente? = null                 // fuente que se esta reproduciendo
    private var respaldosActuales: List<Fuente> = emptyList() // principal + respaldos, en orden de prueba
    private var indiceRespaldo = 0                            // cual de respaldosActuales se esta usando
    private var reintentosFuente = 0                          // reintentos de la fuente actual
    private val maxReintentosPorFuente = 2
    private var manejandoError = false                       // evita reentrar en el manejo de error
    private var motivoCorte: String? = null

    // Telefe: la URL real (con token) se resuelve una vez y se cachea por fuente.
    private var telefeResueltaPara: String? = null
    private var telefeUrlCache: String? = null
    private var resolviendoTelefe = false

    private val trabado = Runnable {
        if (player?.playbackState == Player.STATE_BUFFERING) fallar("la señal no llegaba")
    }

    /** La fuente anduvo 3 minutos seguidos: se recuerda para la proxima vez que se abra el canal. */
    private val senalBuena = Runnable {
        val item = actual ?: return@Runnable
        fuenteActual?.let { prefs.edit().putString("buena_" + item.nombre, it.url).apply() }
    }

    /** Busca un codigo HTTP (401/403/404/410, etc.) recorriendo la cadena de causas del error. */
    private fun codigoHttp(error: Throwable?): Int? {
        var e: Throwable? = error
        while (e != null) {
            if (e is HttpDataSource.InvalidResponseCodeException) return e.responseCode
            e = e.cause
        }
        return null
    }

    private fun esFuenteTelefe(url: String): Boolean {
        val u = url.trim().lowercase()
        // Si es http(s), solo cuenta como Telefe si apunta a mitelefe.com.
        if (u.startsWith("http://") || u.startsWith("https://")) return u.contains("mitelefe.com")
        // Cualquier otro "esquema" con telefe: telefe://vivo, telefe//:vivo, telefe:vivo, incluso "telefe".
        return u.contains("telefe")
    }

    /** Olvida la URL de Telefe cacheada (p. ej. si el token vencio): la proxima vez se resuelve de nuevo. */
    private fun limpiarCacheTelefe() {
        telefeUrlCache = null
        telefeResueltaPara = null
    }

    /** Cambio de canal a mano: resetea los contadores y arranca por la fuente principal. */
    private fun iniciarCanal(principal: Fuente, respaldos: List<Fuente>) {
        respaldosActuales = listOf(principal) + respaldos
        indiceRespaldo = 0
        reintentosFuente = 0
        manejandoError = false
        motivoCorte = null
        reproducir(principal)
    }

    /**
     * Una fuente fallo (error del player, 401/403/404/410, timeout, corte o demora).
     * Reintenta la MISMA fuente con los mismos headers, con backoff, hasta maxReintentosPorFuente;
     * agotados los reintentos, pasa al siguiente respaldo. No recrea el ExoPlayer ni entra en bucle.
     */
    private fun fallar(motivo: String?) {
        if (manejandoError) return
        manejandoError = true
        motivo?.let { motivoCorte = it }
        handler.removeCallbacks(senalLenta)
        handler.removeCallbacks(trabado)
        handler.removeCallbacks(senalBuena)
        if (reintentosFuente < maxReintentosPorFuente) {
            reintentosFuente++
            // Si la fuente es Telefe, el token pudo vencer: se re-resuelve en el reintento.
            fuenteActual?.let { if (esFuenteTelefe(it.url)) limpiarCacheTelefe() }
            mostrarEstadoVideo("Reconectando…" + (motivoCorte?.let { "\n($it)" } ?: ""))
            val f = fuenteActual
            handler.postDelayed({
                manejandoError = false
                if (f != null && f === fuenteActual) reproducir(f)   // misma fuente, mismos headers
            }, 800L * reintentosFuente)
        } else {
            pasarARespaldo()
        }
    }

    /** Agotados los reintentos de la fuente: pasa al siguiente respaldo; si no quedan, muestra el error. */
    private fun pasarARespaldo() {
        reintentosFuente = 0
        limpiarCacheTelefe()
        // La fuente que fallo deja de considerarse "buena".
        val nom = actual?.nombre
        if (nom != null && prefs.getString("buena_$nom", null) == fuenteActual?.url) prefs.edit().remove("buena_$nom").apply()
        indiceRespaldo++
        val siguiente = respaldosActuales.getOrNull(indiceRespaldo)
        if (siguiente != null) {
            manejandoError = false
            reproducir(siguiente)
        } else {
            manejandoError = false
            player?.stop()
            vivo.visibility = View.GONE
            mostrarEstadoVideo("Canal no disponible ahora" + (motivoCorte?.let { "\n($it)" } ?: ""))
            if (pantallaCompleta) mostrarInfo("${actual?.nombre.orEmpty()}\nNo disponible ahora. Probá con ▲▼ otro canal.", 0)
        }
    }

    private fun reproducir(f: Fuente) {
        val itemActual = actual ?: return
        // Telefe no se puede reproducir con el reproductor nativo (token de sesion del navegador):
        // se abre su player oficial en un WebView al apretar OK (ver entrarPantallaCompleta).
        if (esFuenteTelefe(f.url)) {
            fuenteActual = f
            handler.removeCallbacks(senalLenta); handler.removeCallbacks(trabado)
            player?.playWhenReady = false
            vivo.visibility = View.GONE
            mostrarEstadoVideo("📺  Telefe en vivo\nApretá OK para verlo")
            return
        }
        val p = asegurarPlayer()
        fuenteActual = f
        fuente = itemActual.canal.fuentes.indexOf(f).coerceAtLeast(0)   // indice para la UI (textoCanal/otraSenal)
        handler.removeCallbacks(senalLenta)
        handler.removeCallbacks(trabado)
        handler.removeCallbacks(senalBuena)

        // Telefe: la fuente es telefe://vivo (o mitelefe.com); se resuelve a un HLS real con token y se cachea.
        val urlReal = if (esFuenteTelefe(f.url)) {
            val clave = "${itemActual.nombre}|${f.url}"
            val cache = if (telefeResueltaPara == clave) telefeUrlCache else null
            if (!cache.isNullOrBlank()) {
                cache
            } else {
                if (!resolviendoTelefe) {
                    resolviendoTelefe = true
                    vivo.visibility = View.GONE
                    mostrarEstadoVideo("Resolviendo Telefe…")
                    nube.execute {
                        val resuelta = TelefeResolver.resolverUrl()
                        runOnUiThread {
                            resolviendoTelefe = false
                            if (actual !== itemActual || fuenteActual !== f) return@runOnUiThread   // cambio de canal/fuente
                            if (!resuelta.isNullOrBlank()) {
                                telefeResueltaPara = clave
                                telefeUrlCache = resuelta
                                reproducir(f)   // ahora toma del cache
                            } else {
                                fallar("no se pudo abrir Telefe")
                            }
                        }
                    }
                }
                return
            }
        } else {
            f.url
        }

        // Headers por fuente: User-Agent y, si existen, Referer (+ Origin derivado del Referer).
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(f.userAgent ?: UA_DEF)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(5_000)
            .setReadTimeoutMs(8_000)
        val referer = f.referer ?: if (esFuenteTelefe(f.url)) "https://www.mitelefe.com/" else null
        val headers = HashMap<String, String>()
        referer?.let { r -> headers["Referer"] = r; origenDe(r)?.let { o -> headers["Origin"] = o } }
        if (headers.isNotEmpty()) http.setDefaultRequestProperties(headers)

        val item = MediaItem.Builder().setUri(Uri.parse(urlReal))
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(20_000).build())
        if (urlReal.contains(".m3u8", ignoreCase = true)) item.setMimeType(MimeTypes.APPLICATION_M3U8)

        aplicarCalidad(p)
        p.setMediaSource(DefaultMediaSourceFactory(http).createMediaSource(item.build()))
        p.prepare()
        p.playWhenReady = true
        handler.postDelayed(senalLenta, ESPERA_SENAL_MS)
        vivo.visibility = View.GONE
        val total = respaldosActuales.size
        mostrarEstadoVideo(if (total > 1) "Conectando… (señal ${indiceRespaldo + 1}/$total)" else "Conectando…")
        if (pantallaCompleta) mostrarInfo("${textoCanal()}\nConectando…", 0)
    }

    /** Origin a partir del Referer (scheme://host), para los servidores que lo exigen. */
    private fun origenDe(url: String): String? = try {
        val u = Uri.parse(url)
        if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else null
    } catch (e: Exception) {
        null
    }

    /** ► : pasa a la siguiente señal del canal a mano (ciclico). */
    private fun otraSenal() {
        if (respaldosActuales.size < 2) return
        reintentosFuente = 0
        manejandoError = false
        limpiarCacheTelefe()
        indiceRespaldo = (indiceRespaldo + 1) % respaldosActuales.size
        respaldosActuales.getOrNull(indiceRespaldo)?.let { reproducir(it) }
    }

    private fun textoCanal(): String {
        val item = actual ?: return ""
        val n = visibles.indexOf(item) + 1
        val f = item.canal.fuentes.size
        val alto = player?.videoSize?.height ?: 0
        val res = if (alto > 0) "  ·  ${alto}p" else ""
        return "$n. ${item.nombre}" + (if (f > 1) "  ·  señal ${fuente + 1}/$f" else "") + res +
            "\nCalidad: " + (calidadFija ?: if (calidadMaxima) "máxima" else "automática") + "   (◄ para cambiar)"
    }

    private val COLOR_CANAL = mapOf(
        "tn" to 0xFF1E5FB4.toInt(), "a24" to 0xFFE0532A.toInt(), "cronica" to 0xFFD32F2F.toInt(),
        "canal 26" to 0xFF2952A3.toInt(), "+perfil" to 0xFFC62828.toInt(), "america" to 0xFFB71C1C.toInt(),
        "el trece" to 0xFFEF7D00.toInt(), "telefe" to 0xFF1976D2.toInt(), "tv publica" to 0xFF3E8ED0.toInt(),
        "net tv" to 0xFFF57C00.toInt(), "music top" to 0xFFE91E63.toInt(), "tierramia" to 0xFF43A047.toInt(),
        "radio latina" to 0xFFFF6F00.toInt(), "telemax" to 0xFF6A3FB5.toInt(), "ln+" to 0xFF0D47A1.toInt(),
    )

    private fun colorDe(nombre: String): Int {
        val base = java.text.Normalizer.normalize(nombre.substringBefore(" (").lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").removeSuffix(" tv").trim()
        COLOR_CANAL.entries.firstOrNull { base == it.key || base.startsWith(it.key + " ") }?.let { return it.value }
        return COLORES[base.hashCode().mod(COLORES.size)]
    }

    private fun pintarLogo(v: TextView, nombre: String) {
        val c = colorDe(nombre)
        v.text = iniciales(nombre)
        v.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(aclarar(c), c),
        ).apply { shape = GradientDrawable.RECTANGLE; cornerRadius = resources.displayMetrics.density * 13f }
    }

    private fun aclarar(c: Int): Int {
        fun m(x: Int) = (x + (255 - x) * 0.35).toInt().coerceAtMost(255)
        return (0xFF shl 24) or (m(c shr 16 and 0xFF) shl 16) or (m(c shr 8 and 0xFF) shl 8) or m(c and 0xFF)
    }

    private fun zoom(v: View, foco: Boolean, escala: Float = 1.04f) {
        v.animate().scaleX(if (foco) escala else 1f).scaleY(if (foco) escala else 1f)
            .translationZ(if (foco) 8f else 0f).setDuration(150).start()
    }

    private var calidadMaxima: Boolean
        get() = prefs.getBoolean("calidad_maxima_v2", false)
        set(v) { prefs.edit().putBoolean("calidad_maxima_v2", v).apply() }

    private var calidadFija: String? = null

    private fun aplicarCalidad(p: ExoPlayer) {
        calidadFija = null
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .setForceHighestSupportedBitrate(calidadMaxima)
            .build()
    }

    private fun calidades(p: ExoPlayer): List<Triple<androidx.media3.common.Tracks.Group, Int, Int>> =
        p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { Triple(g, it, g.getTrackFormat(it).height) } }
            .filter { it.third > 0 }
            .distinctBy { it.third }
            .sortedByDescending { it.third }

    private fun cambiarCalidad() {
        val p = player ?: return
        val lista = calidades(p)
        if (lista.size <= 1) {
            val alto = lista.firstOrNull()?.third ?: p.videoSize.height
            val otra = (actual?.canal?.fuentes?.size ?: 0) > 1
            mostrarInfo(textoCanal() + "\nEsta señal viene en una sola calidad" + (if (alto > 0) " (${alto}p)" else "") +
                (if (otra) ". Probá ► para otra señal del canal" else ""), 5000)
            return
        }
        val textos = listOf("Automática (según la conexión)", "Máxima siempre") + lista.map { "${it.third}p" }
        dialogo().setTitle("Calidad de ${actual?.nombre.orEmpty()}")
            .setItems(textos.toTypedArray()) { _, i ->
                when (i) {
                    0 -> { calidadMaxima = false; aplicarCalidad(p) }
                    1 -> { calidadMaxima = true; aplicarCalidad(p) }
                    else -> {
                        val (g, pista, alto) = lista[i - 2]
                        calidadFija = "${alto}p"
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, pista))
                            .build()
                    }
                }
                mostrarInfo(textoCanal(), 4000)
            }.show()
    }

    private fun mostrarEstadoVideo(texto: String) {
        estadoVideo.text = texto
        estadoVideo.visibility = View.VISIBLE
        cargando.visibility = if (texto.endsWith("…") || texto.contains("Conectando")) View.VISIBLE else View.GONE
        if (espera.visibility != View.VISIBLE) {
            espera.alpha = 0f
            espera.visibility = View.VISIBLE
            espera.animate().alpha(1f).setDuration(200).start()
        }
    }

    private fun entrarPantallaCompleta() {
        if (pantallaCompleta || actual == null) return
        if (esFuenteTelefe(fuenteActual?.url ?: "")) { abrirTelefeWeb(); return }
        pantallaCompleta = true
        completa.visibility = View.VISIBLE
        player?.let { PlayerView.switchTargetView(it, previa, video) }
        video.keepScreenOn = true
        mostrarInfo(textoCanal(), 3000)
    }

    private fun salirPantallaCompleta() {
        pantallaCompleta = false
        player?.let { PlayerView.switchTargetView(it, video, previa) }
        completa.visibility = View.GONE
        val pos = visibles.indexOf(actual)
        if (pos >= 0) {
            lista.scrollToPosition(pos)
            lista.post { lista.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun configurarWebTelefe() {
        webTelefe = findViewById(R.id.webTelefe)
        webTelefe.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false   // autoplay
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        webTelefe.webChromeClient = WebChromeClient()
        webTelefe.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null && url.contains("mitelefe.com")) view?.evaluateJavascript(JS_TELEFE, null)
            }
        }
    }

    // Abre la pestaña "Mira Telefe en vivo" y agranda el player del propio sitio a pantalla completa.
    private val JS_TELEFE = """
        (function(){
          try{
            var tabs=document.querySelectorAll('a[data-action*=changeTab]');
            for(var i=0;i<tabs.length;i++){ if(/en vivo/i.test(tabs[i].textContent)) tabs[i].click(); }
            if(!document.getElementById('telefeCss')){
              var st=document.createElement('style'); st.id='telefeCss';
              st.innerHTML='html,body{margin:0!important;background:#000!important;overflow:hidden!important}'+
                'header,nav,footer,ins,[class*=banner],[class*=advert],[id*=google_ads],[data-slot-position]{display:none!important}'+
                '[data-controller=video-player]{position:fixed!important;inset:0!important;margin:0!important;padding:0!important;max-width:none!important;width:100vw!important;height:100vh!important;z-index:99999!important;background:#000!important}'+
                '[data-controller=video-player]>header,[data-controller=video-player] ul.nav{display:none!important}'+
                '[data-video-player-target=video]{position:fixed!important;inset:0!important;width:100vw!important;height:100vh!important}'+
                '[data-video-player-target=video] iframe,[data-controller=video-player] iframe{width:100vw!important;height:100vh!important;border:0!important}';
              document.head.appendChild(st);
            }
          }catch(e){}
        })();
    """.trimIndent()

    /** Abre el player oficial de Telefe a pantalla completa en el WebView (manda el Referer de mitelefe). */
    private fun abrirTelefeWeb() {
        enWebTelefe = true
        player?.playWhenReady = false
        // Se carga la pagina real de Telefe (la que funciona en el navegador); su propio JS genera el token.
        webTelefe.visibility = View.VISIBLE
        webTelefe.loadUrl("https://www.mitelefe.com/vivo")
        webTelefe.requestFocus()
        // Reintenta la inyeccion unas veces por si el player tarda en montarse.
        for (ms in listOf(2500L, 4500L, 7000L)) {
            handler.postDelayed({ if (enWebTelefe) webTelefe.evaluateJavascript(JS_TELEFE, null) }, ms)
        }
    }

    private fun cerrarTelefeWeb() {
        enWebTelefe = false
        webTelefe.loadUrl("about:blank")
        webTelefe.visibility = View.GONE
        val pos = visibles.indexOf(actual)
        if (pos >= 0) {
            lista.scrollToPosition(pos)
            lista.post { lista.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    private fun cambiarCanal(delta: Int) {
        if (visibles.isEmpty()) return
        val i = visibles.indexOf(actual)
        mostrar(visibles[(i + delta).mod(visibles.size)])
    }

    // ---------- Modo "Feliz Año Nuevo" ----------
    // Muestra una animación a pantalla completa (fuegos artificiales + cuenta regresiva al año nuevo;
    // a las 12 en punto arranca el brindis). Corre desde los assets de la app (file:///android_asset/nye.html).
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun configurarWebAnio() {
        webAnio = findViewById(R.id.webAnio)
        webAnio.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
        }
        webAnio.setBackgroundColor(0xFF070B16.toInt())
        webAnio.webChromeClient = WebChromeClient()
    }

    private fun abrirAnioNuevo() {
        enWebAnio = true
        player?.playWhenReady = false
        webAnio.visibility = View.VISIBLE
        webAnio.loadUrl("file:///android_asset/nye.html")
        webAnio.requestFocus()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun cerrarAnioNuevo() {
        enWebAnio = false
        webAnio.loadUrl("about:blank")
        webAnio.visibility = View.GONE
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pos = visibles.indexOf(actual).coerceAtLeast(0)
        lista.scrollToPosition(pos)
        lista.post { lista.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    // ---------- Acceso admin por combinación secreta de teclas ----------
    // Desde la pantalla principal: ARRIBA, ARRIBA, ABAJO, ABAJO, IZQUIERDA, DERECHA (seguidas, en ~4 seg).
    private val claveSecreta = intArrayOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
    )
    private val secuencia = ArrayDeque<Int>()
    private var secuenciaMs = 0L

    private fun registrarSecreto(k: Int) {
        val ahora = System.currentTimeMillis()
        if (ahora - secuenciaMs > 4000) secuencia.clear()
        secuenciaMs = ahora
        secuencia.addLast(k)
        while (secuencia.size > claveSecreta.size) secuencia.removeFirst()
        if (secuencia.size == claveSecreta.size && claveSecreta.indices.all { secuencia.elementAt(it) == claveSecreta[it] }) {
            secuencia.clear()
            entrarAdmin()
        }
    }

    private fun entrarAdmin() {
        if (!esAdmin) { esAdmin = true; armarTodos() }
        menuAdmin()
    }

    private fun mostrarInfo(texto: String, ms: Long) {
        handler.removeCallbacks(ocultarInfo)
        info.text = texto
        actual?.let { pintarLogo(logoInfo, it.nombre) }
        if (barraInfo.visibility != View.VISIBLE) {
            barraInfo.alpha = 0f
            barraInfo.translationY = 40f
            barraInfo.visibility = View.VISIBLE
        }
        barraInfo.animate().alpha(1f).translationY(0f).setDuration(220).start()
        if (ms > 0) handler.postDelayed(ocultarInfo, ms)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (modoSeguro) return super.dispatchKeyEvent(event)
        if (enWebTelefe) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) cerrarTelefeWeb()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (enWebAnio) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) cerrarAnioNuevo()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        val abajo = event.action == KeyEvent.ACTION_DOWN
        if (registro.visibility == View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) { if (abajo) finish(); return true }
            return super.dispatchKeyEvent(event)
        }
        if (avisoBloqueo.visibility == View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) { if (abajo) finish(); return true }
            return super.dispatchKeyEvent(event)
        }
        if (bloqueado) {
            val k = event.keyCode
            when {
                k in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { if (abajo) teclaPin((k - KeyEvent.KEYCODE_0).toString()); return true }
                k == KeyEvent.KEYCODE_DEL -> { if (abajo) teclaPin("⌫"); return true }
                k == KeyEvent.KEYCODE_BACK -> { if (abajo) finish(); return true }
            }
            return super.dispatchKeyEvent(event)
        }
        if (pantallaCompleta) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> { if (abajo) salirPantallaCompleta(); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { if (abajo) cambiarCanal(+1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (abajo) cambiarCanal(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (abajo) otraSenal(); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO ->
                    { if (abajo) mostrarInfo(textoCanal(), 4000); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (abajo) cambiarCalidad(); return true }
            }
            return super.dispatchKeyEvent(event)
        }
        // Registro de la combinación secreta de admin (no consume la tecla: la navegación sigue normal).
        if (abajo && (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            registrarSecreto(event.keyCode)
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_SETTINGS) {
            if (abajo && event.repeatCount == 0) { if (esAdmin) menuAdmin() else pedirAdmin() }
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && lista.hasFocus()) {
            if (abajo) otraSenal()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_CHANNEL_UP || event.keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            if (abajo) cambiarCanal(if (event.keyCode == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        if (modoSeguro) return
        if (enWebTelefe) cerrarTelefeWeb()
        if (enWebAnio) cerrarAnioNuevo()
        handler.removeCallbacks(ciclo)
        handler.removeCallbacks(senalLenta)
        handler.removeCallbacks(trabado)
        handler.removeCallbacks(senalBuena)
        manejandoError = false
        player?.release()
        player = null
    }

    override fun onStart() {
        super.onStart()
        if (modoSeguro) return
        handler.postDelayed({ prefs.edit().putBoolean("arrancando", false).apply() }, 8_000)
        if (actual != null && !bloqueado && avisoBloqueo.visibility != View.VISIBLE) fuenteActual?.let { reproducir(it) }
        handler.post(ciclo)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (!modoSeguro) nube.shutdown()
        super.onDestroy()
    }

    private inner class AdaptadorCategorias : RecyclerView.Adapter<AdaptadorCategorias.VH>() {
        inner class VH(val t: TextView) : RecyclerView.ViewHolder(t)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_categoria, parent, false) as TextView)

        override fun getItemCount() = categorias.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val cat = categorias[pos]
            h.t.text = when (cat) {
                FAVORITOS -> "★  $cat"
                TODOS -> "☰  $cat"
                AIRE -> "📡  $cat"
                NOTICIAS -> "📰  $cat"
                MUSICA -> "🎵  $cat"
                DEPORTES -> "⚽  $cat"
                RADIOS -> "📻  $cat"
                MIS -> "✚  $cat"
                else -> catsPropias().find { it.first == cat }?.let { "${it.second}  $cat" } ?: cat
            }
            h.t.isSelected = cat == categoria
            h.t.setTextColor(if (h.t.isFocused) 0xFF0A111D.toInt() else 0xFFF2F5F8.toInt())
            h.t.setOnFocusChangeListener { v, foco ->
                zoom(v, foco, 1.06f)
                (v as TextView).setTextColor(if (foco) 0xFF0A111D.toInt() else 0xFFF2F5F8.toInt())
                if (foco && cat != categoria && cat != ADMIN) listaCats.post { if (cat != categoria && v.hasFocus()) filtrar(cat) }
            }
            h.t.setOnClickListener {
                if (cat == ADMIN) return@setOnClickListener pedirAdmin()
                if (cat != categoria) filtrar(cat)
                lista.post { lista.getChildAt(0)?.requestFocus() }
            }
        }
    }

    private inner class AdaptadorCanales : RecyclerView.Adapter<AdaptadorCanales.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val numero: TextView = v.findViewById(R.id.numero)
            val nombre: TextView = v.findViewById(R.id.nombre)
            val detalle: TextView = v.findViewById(R.id.detalle)
            val estrella: TextView = v.findViewById(R.id.estrella)
            val logo: TextView = v.findViewById(R.id.logo)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_canal, parent, false))

        override fun getItemCount() = visibles.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = visibles[pos]
            h.numero.text = (pos + 1).toString()
            h.nombre.text = item.nombre
            pintarLogo(h.logo, item.nombre)
            if (!h.itemView.isFocused) { h.itemView.scaleX = 1f; h.itemView.scaleY = 1f; h.itemView.translationZ = 0f }
            h.detalle.text = if (item === actual) "● En vivo ahora" else item.categoria
            h.detalle.setTextColor(if (item === actual) 0xFF6FB2E8.toInt() else 0xFF8294AE.toInt())
            h.estrella.visibility = if (item.nombre in favoritos) View.VISIBLE else View.GONE
            h.itemView.isActivated = item === actual

            fun itemActual() = h.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { visibles[it] }
            h.itemView.setOnFocusChangeListener { v, foco ->
                zoom(v, foco, 1.03f)
                if (foco) itemActual()?.let { alEnfocar(it) }
            }
            h.itemView.setOnClickListener { itemActual()?.let { alElegir(it) } }
            h.itemView.setOnLongClickListener { itemActual()?.let { alternarFavorito(it) }; true }
        }
    }
}
