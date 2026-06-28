package com.sihiver.mqltv.ui.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sihiver.mqltv.R
import com.sihiver.mqltv.model.Channel

class ChannelOverlayAdapter(
    private var channels: List<Channel>,
    private var currentChannelId: Int,
    private val favoriteIds: Set<Int>,
    private val selectedCategory: String,
    private val onItemClicked: (Channel) -> Unit
) : RecyclerView.Adapter<ChannelOverlayAdapter.ChannelViewHolder>() {

    fun updateData(newChannels: List<Channel>, newCategoryId: String) {
        channels = newChannels
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_channel_overlay, parent, false)
        return ChannelViewHolder(view)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        holder.bind(channels[position])
    }

    override fun getItemCount(): Int = channels.size

    inner class ChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivLogo: ImageView = itemView.findViewById(R.id.iv_channel_logo)
        private val tvName: TextView = itemView.findViewById(R.id.tv_channel_name)
        private val tvCategory: TextView = itemView.findViewById(R.id.tv_channel_category)
        private val ivFavorite: ImageView = itemView.findViewById(R.id.iv_favorite)
        private val tvPlayingIndicator: TextView = itemView.findViewById(R.id.tv_playing_indicator)

        init {
            itemView.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onItemClicked(channels[pos])
                }
            }
        }

        fun bind(channel: Channel) {
            tvName.text = channel.name
            
            if (channel.category.isNotEmpty() && selectedCategory == "all") {
                tvCategory.visibility = View.VISIBLE
                tvCategory.text = channel.category
            } else {
                tvCategory.visibility = View.GONE
            }

            if (channel.logo.isNotEmpty()) {
                ivLogo.load(channel.logo) {
                    crossfade(true)
                }
            } else {
                ivLogo.setImageDrawable(null)
            }

            val isFavorite = favoriteIds.contains(channel.id)
            ivFavorite.visibility = if (isFavorite) View.VISIBLE else View.GONE

            val isCurrent = channel.id == currentChannelId
            tvPlayingIndicator.visibility = if (isCurrent) View.VISIBLE else View.GONE
            
            if (isCurrent) {
                tvName.setTextColor(android.graphics.Color.parseColor("#E50914"))
                tvPlayingIndicator.setTextColor(android.graphics.Color.parseColor("#E50914"))
            } else {
                tvName.setTextColor(android.graphics.Color.parseColor("#FFFFFF"))
            }
        }
    }
}
