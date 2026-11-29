package ar.tv.canales

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var estado: TextView
    private lateinit var lista: RecyclerView

    /** Un elemento de la grilla: un canal de YouTube o un canal m3u8 (por su indice en Canales.lista). */
    private sealed class Item {
        class Youtube(val canal: CanalYoutube) : Item()
        class Hls(val indice: Int, val canal: Canal) : Item()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        estado = findViewById(R.id.estado)
        lista = findViewById(R.id.lista)
        val columnas = if (resources.configuration.screenWidthDp >= 900) 5 else 3
        lista.layoutManager = GridLayoutManager(this, columnas)

        Thread {
            val origen = Canales.cargar(applicationContext)
            runOnUiThread { mostrar(origen) }
        }.start()
    }

    private fun mostrar(origen: String) {
        val items = Canales.youtube.map { Item.Youtube(it) } +
            Canales.lista.mapIndexed { i, c -> Item.Hls(i, c) }
        estado.text = "${Canales.youtube.size} en YouTube + ${Canales.lista.size} canales · $origen · " +
            "▲▼ en el reproductor para hacer zapping"
        lista.adapter = Adaptador(items) { item ->
            when (item) {
                is Item.Hls -> startActivity(
                    Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_POS, item.indice)
                )
                is Item.Youtube -> abrirYoutube(item.canal)
            }
        }
        lista.post { lista.getChildAt(0)?.requestFocus() }
    }

    private fun abrirYoutube(c: CanalYoutube) {
        Toast.makeText(this, "Buscando el vivo de ${c.nombre}…", Toast.LENGTH_SHORT).show()
        Thread {
            val video = Canales.videoEnVivo(c)
            runOnUiThread {
                val uris = if (video != null) {
                    listOf("https://www.youtube.com/watch?v=$video", "vnd.youtube:$video")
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

    private class Adaptador(
        val items: List<Item>,
        val alElegir: (Item) -> Unit,
    ) : RecyclerView.Adapter<Adaptador.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val nombre: TextView = v.findViewById(R.id.nombre)
            val detalle: TextView = v.findViewById(R.id.detalle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_canal, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            when (val item = items[pos]) {
                is Item.Youtube -> {
                    h.nombre.text = item.canal.nombre
                    h.detalle.text = if (item.canal.enVivo) "▶ YouTube · en vivo" else "▶ YouTube"
                    h.detalle.setTextColor(0xFFFF6B6B.toInt())
                }
                is Item.Hls -> {
                    val n = item.canal.fuentes.size
                    h.nombre.text = item.canal.nombre
                    h.detalle.text = if (n > 1) "$n señales" else "1 señal"
                    h.detalle.setTextColor(0xFF9AA8B8.toInt())
                }
            }
            h.itemView.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) alElegir(items[p])
            }
            h.itemView.setOnFocusChangeListener { v, foco ->
                val s = if (foco) 1.06f else 1f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
            }
        }
    }
}
