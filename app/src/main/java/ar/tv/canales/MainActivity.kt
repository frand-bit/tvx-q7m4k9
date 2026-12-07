package ar.tv.canales

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.net.URL

/** Un canal de la lista: o se reproduce directo (m3u8) o se abre en YouTube. */
class Item(val nombre: String, val categoria: String, val canal: Canal?, val yt: CanalYoutube?)

class MainActivity : Activity() {

    companion object {
        private const val UA_DEF =
            "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        private const val FAVORITOS = "Favoritos"
        private const val TODOS = "Todos"
        private val CATEGORIAS = listOf(FAVORITOS, TODOS, "YouTube", "Aire", "Noticias", "Provinciales", "Música")

        private val AIRE = Regex("""^(telefe|el trece|am[eé]rica|tv p[uú]blica|televisi[oó]n p[uú]blica|canal siete|el nueve|net tv|canal 26|canal de la ciudad)""", RegexOption.IGNORE_CASE)
        private val NOTICIAS = Regex("""noticias|\ba24\b|c5n|\btn\b|canal 26|cr[oó]nica|ln\+|mercurio|realpolitik""", RegexOption.IGNORE_CASE)
        private val MUSICA = Regex("""radio|\bfm\b|music|mix|la 100|beats|cumbia|cadena|kpop|power|rock|chamame|folclor|m[aá]s fm""", RegexOption.IGNORE_CASE)

        fun categoria(nombre: String) = when {
            AIRE.containsMatchIn(nombre) -> "Aire"
            NOTICIAS.containsMatchIn(nombre) -> "Noticias"
            MUSICA.containsMatchIn(nombre) -> "Música"
            else -> "Provinciales"
        }
    }

    // Vistas
    private lateinit var estado: TextView
    private lateinit var listaCats: RecyclerView
    private lateinit var lista: RecyclerView
    private lateinit var previa: PlayerView
    private lateinit var miniatura: ImageView
    private lateinit var estadoVideo: TextView
    private lateinit var vivo: TextView
    private lateinit var nombre: TextView
    private lateinit var detalle: TextView
    private lateinit var completa: View
    private lateinit var video: PlayerView
    private lateinit var info: TextView

    // Estado
    private var player: ExoPlayer? = null
    private var todos: List<Item> = emptyList()
    private var visibles: List<Item> = emptyList()
    private var categoria = TODOS
    private var actual: Item? = null       // el que se esta reproduciendo / mostrando
    private var fuente = 0
    private var pantallaCompleta = false
    private val favoritos = mutableSetOf<String>()

    private val handler = Handler(Looper.getMainLooper())
    private var previaPendiente: Runnable? = null
    private val ocultarInfo = Runnable { info.visibility = View.GONE }
    private val prefs by lazy { getSharedPreferences("canales", MODE_PRIVATE) }

    private val adaptadorCats = AdaptadorCategorias()
    private val adaptador = AdaptadorCanales()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        estado = findViewById(R.id.estado)
        listaCats = findViewById(R.id.categorias)
        lista = findViewById(R.id.lista)
        previa = findViewById(R.id.previa)
        miniatura = findViewById(R.id.miniatura)
        estadoVideo = findViewById(R.id.estadoVideo)
        vivo = findViewById(R.id.vivo)
        nombre = findViewById(R.id.nombre)
        detalle = findViewById(R.id.detalle)
        completa = findViewById(R.id.completa)
        video = findViewById(R.id.video)
        info = findViewById(R.id.info)

        favoritos += prefs.getStringSet("favoritos", emptySet()).orEmpty()
        categoria = prefs.getString("categoria", TODOS) ?: TODOS

        listaCats.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        listaCats.adapter = adaptadorCats
        listaCats.itemAnimator = null
        lista.layoutManager = LinearLayoutManager(this)
        lista.adapter = adaptador
        lista.itemAnimator = null
        mostrarEstadoVideo("Cargando canales…")

        Thread {
            val origen = Canales.cargar(applicationContext)
            runOnUiThread { alCargar(origen) }
        }.start()
    }

    private fun alCargar(origen: String) {
        todos = Canales.youtube.map { Item(it.nombre, "YouTube", null, it) } +
            Canales.lista.map { Item(it.nombre, categoria(it.nombre), it, null) }
        estado.text = "${todos.size} canales · $origen"
        if (categoria == FAVORITOS && favoritos.isEmpty()) categoria = TODOS
        filtrar(categoria)

        // Volver al ultimo canal visto
        val ultimo = prefs.getString("ultimo", null)
        val pos = visibles.indexOfFirst { it.nombre == ultimo }.coerceAtLeast(0)
        lista.scrollToPosition(pos)
        lista.post { lista.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    // ---------- Lista y categorias ----------

    private fun refrescar(item: Item?) {
        val i = visibles.indexOf(item)
        if (i >= 0) adaptador.notifyItemChanged(i)
    }

    private fun filtrar(cat: String) {
        val antes = CATEGORIAS.indexOf(categoria)
        categoria = cat
        prefs.edit().putString("categoria", cat).apply()
        visibles = when (cat) {
            TODOS -> todos
            FAVORITOS -> todos.filter { it.nombre in favoritos }
            else -> todos.filter { it.categoria == cat }
        }
        // notifyItemChanged (y no DataSetChanged) para no perder el foco de la pestaña
        if (antes >= 0) adaptadorCats.notifyItemChanged(antes)
        adaptadorCats.notifyItemChanged(CATEGORIAS.indexOf(cat))
        adaptador.notifyDataSetChanged()
        lista.scrollToPosition(0)
    }

    private fun alEnfocar(item: Item) {
        nombre.text = item.nombre
        detalle.text = descripcion(item)
        // Espera un instante: si el usuario sigue bajando rapido no arranca cada canal.
        previaPendiente?.let { handler.removeCallbacks(it) }
        if (item === actual) return
        previaPendiente = Runnable { mostrar(item) }.also { handler.postDelayed(it, 450) }
    }

    private fun descripcion(item: Item): String {
        val n = visibles.indexOf(item) + 1
        return when {
            item.yt != null -> "$n · YouTube" + if (item.yt.enVivo) " · en vivo" else " · OK para abrir"
            else -> {
                val f = item.canal!!.fuentes.size
                "$n · ${item.categoria} · " + if (f > 1) "$f señales" else "1 señal"
            }
        }
    }

    private fun alElegir(item: Item) {
        if (item.yt != null) {
            abrirYoutube(item.yt)
            return
        }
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

    // ---------- Reproduccion ----------

    private fun mostrar(item: Item) {
        val anterior = actual
        actual = item
        fuente = 0
        prefs.edit().putString("ultimo", item.nombre).apply()
        refrescar(anterior)
        refrescar(item)

        vivo.visibility = View.GONE
        if (item.yt != null) {
            player?.stop()
            previa.visibility = View.INVISIBLE
            mostrarMiniatura(item.yt)
            mostrarEstadoVideo("▶ YouTube\nApretá OK para abrir")
        } else {
            miniatura.visibility = View.GONE
            previa.visibility = View.VISIBLE
            reproducir()
        }
    }

    private fun asegurarPlayer(): ExoPlayer = player ?: ExoPlayer.Builder(this).build().also { p ->
        player = p
        (if (pantallaCompleta) video else previa).player = p
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = probarSiguienteFuente()
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        estadoVideo.visibility = View.GONE
                        vivo.visibility = View.VISIBLE
                        if (pantallaCompleta) mostrarInfo(textoCanal(), 3000)
                    }
                    Player.STATE_BUFFERING -> if (!p.isPlaying) mostrarEstadoVideo("Cargando…")
                    else -> {}
                }
            }
        })
    }

    private fun reproducir() {
        val canal = actual?.canal ?: return
        val p = asegurarPlayer()
        val f = canal.fuentes[fuente]
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(f.userAgent ?: UA_DEF)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
        f.referer?.let { http.setDefaultRequestProperties(mapOf("Referer" to it)) }

        val item = MediaItem.Builder().setUri(Uri.parse(f.url))
        if (f.url.contains(".m3u8", ignoreCase = true)) item.setMimeType(MimeTypes.APPLICATION_M3U8)

        p.setMediaSource(DefaultMediaSourceFactory(http).createMediaSource(item.build()))
        p.prepare()
        p.playWhenReady = true
        vivo.visibility = View.GONE
        mostrarEstadoVideo(if (canal.fuentes.size > 1) "Conectando… (señal ${fuente + 1}/${canal.fuentes.size})" else "Conectando…")
        if (pantallaCompleta) mostrarInfo("${textoCanal()}\nConectando…", 0)
    }

    /** Si una señal falla, prueba la siguiente del mismo canal. */
    private fun probarSiguienteFuente() {
        val canal = actual?.canal ?: return
        if (fuente + 1 < canal.fuentes.size) {
            fuente++
            reproducir()
        } else {
            vivo.visibility = View.GONE
            mostrarEstadoVideo("Canal no disponible ahora")
            if (pantallaCompleta) mostrarInfo("${canal.nombre}\nNo disponible ahora. Probá con ▲▼ otro canal.", 0)
        }
    }

    private fun otraSenal() {
        val canal = actual?.canal ?: return
        if (canal.fuentes.size < 2) return
        fuente = (fuente + 1) % canal.fuentes.size
        reproducir()
    }

    private fun textoCanal(): String {
        val item = actual ?: return ""
        val n = visibles.indexOf(item) + 1
        val f = item.canal?.fuentes?.size ?: 1
        return "$n. ${item.nombre}" + if (f > 1) "  ·  señal ${fuente + 1}/$f" else ""
    }

    private fun mostrarEstadoVideo(texto: String) {
        estadoVideo.text = texto
        estadoVideo.visibility = View.VISIBLE
    }

    private fun mostrarMiniatura(c: CanalYoutube) {
        miniatura.setImageDrawable(null)
        miniatura.visibility = View.VISIBLE
        val id = c.video ?: return
        val url = "https://i.ytimg.com/vi/$id/" + if (c.enVivo) "hqdefault_live.jpg" else "hqdefault.jpg"
        Thread {
            val bmp = try {
                URL(url).openStream().use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                null
            }
            runOnUiThread { if (actual?.yt === c && bmp != null) miniatura.setImageBitmap(bmp) }
        }.start()
    }

    private fun abrirYoutube(c: CanalYoutube) {
        Toast.makeText(this, "Abriendo ${c.nombre} en YouTube…", Toast.LENGTH_SHORT).show()
        Thread {
            val id = Canales.videoEnVivo(c)
            runOnUiThread {
                val uris = if (id != null) {
                    listOf("https://www.youtube.com/watch?v=$id", "vnd.youtube:$id")
                } else {
                    listOf("https://www.youtube.com/@${c.handle}/live")
                }
                for (u in uris) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                        return@runOnUiThread
                    } catch (_: ActivityNotFoundException) {
                    }
                }
                Toast.makeText(this, "Instalá la app de YouTube para ver ${c.nombre}", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    // ---------- Pantalla completa ----------

    private fun entrarPantallaCompleta() {
        if (pantallaCompleta || actual?.canal == null) return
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
        // Devolver el foco al canal que se estaba viendo
        val pos = visibles.indexOf(actual)
        if (pos >= 0) {
            lista.scrollToPosition(pos)
            lista.post { lista.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    /** Zapping en pantalla completa: salta los canales de YouTube. */
    private fun cambiarCanal(delta: Int) {
        val reproducibles = visibles.filter { it.canal != null }
        if (reproducibles.isEmpty()) return
        val i = reproducibles.indexOf(actual)
        mostrar(reproducibles[(i + delta).mod(reproducibles.size)])
    }

    private fun mostrarInfo(texto: String, ms: Long) {
        handler.removeCallbacks(ocultarInfo)
        info.text = texto
        info.visibility = View.VISIBLE
        if (ms > 0) handler.postDelayed(ocultarInfo, ms)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val abajo = event.action == KeyEvent.ACTION_DOWN
        if (pantallaCompleta) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> { if (abajo) salirPantallaCompleta(); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { if (abajo) cambiarCanal(+1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { if (abajo) cambiarCanal(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (abajo) otraSenal(); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO,
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (abajo) mostrarInfo(textoCanal(), 3000); return true }
            }
            return super.dispatchKeyEvent(event)
        }
        // En la lista, ► cambia la señal del canal que se ve en la vista previa.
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
        player?.release()
        player = null
    }

    override fun onStart() {
        super.onStart()
        // Al volver (por ejemplo de YouTube) retoma el canal que estaba en la vista previa.
        if (actual?.canal != null) reproducir()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------- Adaptadores ----------

    private inner class AdaptadorCategorias : RecyclerView.Adapter<AdaptadorCategorias.VH>() {
        inner class VH(val t: TextView) : RecyclerView.ViewHolder(t)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_categoria, parent, false) as TextView)

        override fun getItemCount() = CATEGORIAS.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val cat = CATEGORIAS[pos]
            h.t.text = if (cat == FAVORITOS) "★ $cat" else cat
            h.t.isSelected = cat == categoria
            // Como pestañas: al pasar por encima ya se filtra la lista.
            h.t.setOnFocusChangeListener { _, foco -> if (foco && cat != categoria) filtrar(cat) }
            h.t.setOnClickListener {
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
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_canal, parent, false))

        override fun getItemCount() = visibles.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = visibles[pos]
            h.numero.text = (pos + 1).toString()
            h.nombre.text = item.nombre
            h.detalle.text = when {
                item.yt != null -> if (item.yt.enVivo) "▶ YouTube · en vivo" else "▶ YouTube"
                item === actual -> "● Reproduciendo"
                else -> item.categoria
            }
            h.detalle.setTextColor(
                when {
                    item.yt != null -> 0xFFFF6B6B.toInt()
                    item === actual -> 0xFF74ACDF.toInt()
                    else -> 0xFF9AA8B8.toInt()
                }
            )
            h.estrella.visibility = if (item.nombre in favoritos) View.VISIBLE else View.GONE
            h.itemView.isActivated = item === actual

            fun itemActual() = h.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION }?.let { visibles[it] }
            h.itemView.setOnFocusChangeListener { _, foco -> if (foco) itemActual()?.let { alEnfocar(it) } }
            h.itemView.setOnClickListener { itemActual()?.let { alElegir(it) } }
            h.itemView.setOnLongClickListener { itemActual()?.let { alternarFavorito(it) }; true }
        }
    }
}
