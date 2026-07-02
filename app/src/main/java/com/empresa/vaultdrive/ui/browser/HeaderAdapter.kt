package com.empresa.vaultdrive.ui.browser

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.empresa.vaultdrive.databinding.HeaderPinnedBinding

/**
 * Adapter de una sola fila que actúa como cabecera del RecyclerView principal.
 * Contiene la sección de Favoritos y el título "MIS CARPETAS Y ARCHIVOS".
 * Al estar dentro del mismo RecyclerView (vía ConcatAdapter), se desliza
 * junto con el resto de la lista — sin él los favoritos quedaban cortados
 * si había muchas carpetas fijadas.
 */
class HeaderAdapter(
    private val onBindHeader: (HeaderPinnedBinding) -> Unit
) : RecyclerView.Adapter<HeaderAdapter.HeaderVH>() {

    private var binding: HeaderPinnedBinding? = null

    inner class HeaderVH(val b: HeaderPinnedBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderVH {
        val b = HeaderPinnedBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        binding = b
        return HeaderVH(b)
    }

    override fun onBindViewHolder(holder: HeaderVH, position: Int) {
        onBindHeader(holder.b)
    }

    override fun getItemCount() = 1

    /** Acceso directo al binding actual de la cabecera, si ya fue creada. */
    fun currentBinding(): HeaderPinnedBinding? = binding
}
