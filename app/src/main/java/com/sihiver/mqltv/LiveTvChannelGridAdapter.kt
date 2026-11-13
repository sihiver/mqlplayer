package com.sihiver.mqltv

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sihiver.mqltv.model.Channel
import com.sihiver.mqltv.repository.ChannelRepository
import java.util.Locale

class LiveTvChannelGridAdapter : RecyclerView.Adapter<LiveTvChannelGridAdapter.VH>() {

    private val items = ArrayList<Channel>()
    var onChannelFocusChanged: ((position: Int, channel: Channel?) -> Unit)? = null

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        if (position in items.indices) {
            return items[position].id.toLong()
        }
        return RecyclerView.NO_ID
    }

    fun submit(channels: List<Channel>?) {
        items.clear()
        if (channels != null) items.addAll(channels)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_live_tv_channel, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]

        holder.number.text = String.format(Locale.US, "%03d", position + 1)
        holder.name.text = c.name.ifBlank { String.format(Locale.US, "CH %03d", position + 1) }

        if (c.logo.isNotBlank()) {
            holder.logo.visibility = View.VISIBLE
            holder.logo.load(c.logo) {
                crossfade(true)
            }
        } else {
            holder.logo.setImageDrawable(null)
            holder.logo.visibility = View.INVISIBLE
        }

        holder.itemView.setOnClickListener { v ->
            ChannelRepository.addToRecentlyWatched(v.context, c.id)
            PlayerIntents.launchPlayer(v.context, c)
        }

        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.05f else 1.0f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
            v.isActivated = hasFocus
            v.isSelected = hasFocus
            v.elevation = if (hasFocus) 8f else 0f
            if (hasFocus) {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onChannelFocusChanged?.invoke(pos, items.getOrNull(pos))
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val logo: ImageView = itemView.findViewById(R.id.live_tv_channel_logo)
        val number: TextView = itemView.findViewById(R.id.live_tv_channel_number)
        val name: TextView = itemView.findViewById(R.id.live_tv_channel_name)
    }
}

