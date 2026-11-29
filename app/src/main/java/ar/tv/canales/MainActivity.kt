package ar.tv.canales

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var estado: TextView
    private lateinit var lista: RecyclerView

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
        val canales = Canales.lista
        estado.text = "${canales.size} canales · $origen · ▲▼ en el reproductor para hacer zapping"
        lista.adapter = Adaptador(canales) { pos ->
            startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_POS, pos))
        }
        lista.post { lista.getChildAt(0)?.requestFocus() }
    }

    private class Adaptador(
        val canales: List<Canal>,
        val alElegir: (Int) -> Unit,
    ) : RecyclerView.Adapter<Adaptador.VH>() {

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val nombre: TextView = v.findViewById(R.id.nombre)
            val detalle: TextView = v.findViewById(R.id.detalle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_canal, parent, false))

        override fun getItemCount() = canales.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val c = canales[pos]
            h.nombre.text = c.nombre
            h.detalle.text = if (c.fuentes.size > 1) "${c.fuentes.size} señales" else "1 señal"
            h.itemView.setOnClickListener { alElegir(h.bindingAdapterPosition) }
            h.itemView.setOnFocusChangeListener { v, foco ->
                val s = if (foco) 1.06f else 1f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
            }
        }
    }
}
