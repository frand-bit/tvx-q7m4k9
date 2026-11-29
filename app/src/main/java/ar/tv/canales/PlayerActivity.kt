package ar.tv.canales

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_POS = "pos"
        private const val UA_DEF =
            "Mozilla/5.0 (Linux; Android 12; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    }

    private lateinit var vista: PlayerView
    private lateinit var info: TextView
    private var player: ExoPlayer? = null
    private val canales get() = Canales.lista
    private var pos = 0
    private var fuente = 0
    private val handler = Handler(Looper.getMainLooper())
    private val ocultarInfo = Runnable { info.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (canales.isEmpty()) { finish(); return }  // el proceso se reinicio sin lista
        setContentView(R.layout.activity_player)
        vista = findViewById(R.id.video)
        info = findViewById(R.id.info)
        vista.keepScreenOn = true
        pos = (savedInstanceState?.getInt(EXTRA_POS) ?: intent.getIntExtra(EXTRA_POS, 0))
            .coerceIn(0, canales.lastIndex)
    }

    override fun onStart() {
        super.onStart()
        if (canales.isEmpty()) return
        player = ExoPlayer.Builder(this).build().also { p ->
            vista.player = p
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = probarSiguienteFuente()
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) mostrarInfo(textoCanal(), 3000)
                }
            })
        }
        reproducir()
    }

    override fun onStop() {
        super.onStop()
        player?.release()
        player = null
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt(EXTRA_POS, pos)
    }

    private fun textoCanal(): String {
        val c = canales[pos]
        val senal = if (c.fuentes.size > 1) "  ·  señal ${fuente + 1}/${c.fuentes.size}" else ""
        return "${pos + 1}. ${c.nombre}$senal"
    }

    private fun reproducir() {
        val p = player ?: return
        val f = canales[pos].fuentes[fuente]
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
        mostrarInfo("${textoCanal()}\nConectando…", 0)
    }

    /** Si una señal falla, prueba la siguiente del mismo canal. */
    private fun probarSiguienteFuente() {
        val c = canales[pos]
        if (fuente + 1 < c.fuentes.size) {
            fuente++
            reproducir()
        } else {
            mostrarInfo("${c.nombre}\nCanal no disponible ahora. Probá con ▲▼ otro canal.", 0)
        }
    }

    private fun cambiarCanal(delta: Int) {
        pos = (pos + delta).mod(canales.size)
        fuente = 0
        reproducir()
    }

    private fun mostrarInfo(texto: String, ms: Long) {
        handler.removeCallbacks(ocultarInfo)
        info.text = texto
        info.visibility = View.VISIBLE
        if (ms > 0) handler.postDelayed(ocultarInfo, ms)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> cambiarCanal(+1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> cambiarCanal(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> {  // otra señal del mismo canal
                fuente = (fuente + 1) % canales[pos].fuentes.size
                reproducir()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO ->
                mostrarInfo(textoCanal(), 3000)
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
