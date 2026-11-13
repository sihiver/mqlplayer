package com.sihiver.mqltv

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class LiveTvCategoryAdapter(private val listener: Listener?) :
    RecyclerView.Adapter<LiveTvCategoryAdapter.VH>() {

    fun interface Listener {
        fun onCategorySelected(position: Int)
    }

    private val labels = ArrayList<String>()
    var selected = 0
        private set

    private val debounce = Handler(Looper.getMainLooper())
    private var pendingSelect: Runnable? = null

    fun flushPendingSelection() {
        pendingSelect?.let {
            debounce.removeCallbacks(it)
            it.run()
            pendingSelect = null
        }
    }

    fun cancelPendingSelection() {
        pendingSelect?.let {
            debounce.removeCallbacks(it)
            pendingSelect = null
        }
    }

    fun submit(categoryLabels: List<String>?) {
        labels.clear()
        if (categoryLabels != null) labels.addAll(categoryLabels)
        if (selected >= labels.size) selected = 0
        notifyDataSetChanged()
    }

    fun setSelected(position: Int) {
        if (position < 0 || position >= labels.size) return
        if (selected == position) return
        val old = selected
        selected = position
        notifyItemChanged(old)
        notifyItemChanged(selected)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_live_tv_category, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val label = labels[position]
        holder.text.text = label
        holder.text.isActivated = position == selected

        holder.text.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                listener?.onCategorySelected(pos)
            }
        }

        holder.text.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.04f else 1.0f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()

            if (hasFocus) {
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnFocusChangeListener

                val old = selected
                selected = pos
                v.isActivated = true
                v.isSelected = true

                if (old != pos) {
                    debounce.post { notifyItemChanged(old) }
                }

                pendingSelect?.let { debounce.removeCallbacks(it) }
                val runnable = Runnable { listener?.onCategorySelected(pos) }
                pendingSelect = runnable
                debounce.postDelayed(runnable, 150)
            } else {
                holder.text.isSelected = false
                holder.text.isActivated = selected == holder.bindingAdapterPosition
            }
        }
    }

    override fun getItemCount(): Int = labels.size

    class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val text: TextView = itemView as TextView
    }
}

