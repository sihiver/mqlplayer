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
        holder.bind(channels[position], position)
    }

    override fun getItemCount(): Int = channels.size

    inner class ChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivLogo: ImageView = itemView.findViewById(R.id.iv_channel_logo)
        private val tvNumber: TextView = itemView.findViewById(R.id.tv_channel_number)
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

            itemView.setOnKeyListener { _, keyCode, event ->
                if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                    val position = bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) {
                        when (keyCode) {
                            android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                                val targetPos = position - 1
                                if (targetPos >= 0) {
                                    val rv = itemView.parent as? RecyclerView
                                    if (rv != null) {
                                        val targetView = rv.layoutManager?.findViewByPosition(targetPos)
                                        if (targetView != null) {
                                            targetView.requestFocus()
                                        } else {
                                            rv.scrollToPosition(targetPos)
                                            rv.post { rv.layoutManager?.findViewByPosition(targetPos)?.requestFocus() }
                                        }
                                        return@setOnKeyListener true
                                    }
                                }
                            }
                            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                                val targetPos = position + 1
                                if (targetPos < itemCount) {
                                    val rv = itemView.parent as? RecyclerView
                                    if (rv != null) {
                                        val targetView = rv.layoutManager?.findViewByPosition(targetPos)
                                        if (targetView != null) {
                                            targetView.requestFocus()
                                        } else {
                                            rv.scrollToPosition(targetPos)
                                            rv.post { rv.layoutManager?.findViewByPosition(targetPos)?.requestFocus() }
                                        }
                                        return@setOnKeyListener true
                                    }
                                }
                            }
                        }
                    }
                }
                false
            }
        }

        fun bind(channel: Channel, position: Int) {
            tvNumber.text = "${position + 1}."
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
                tvNumber.setTextColor(android.graphics.Color.parseColor("#E50914"))
                tvPlayingIndicator.setTextColor(android.graphics.Color.parseColor("#E50914"))
            } else {
                tvName.setTextColor(android.graphics.Color.parseColor("#FFFFFF"))
                tvNumber.setTextColor(android.graphics.Color.parseColor("#888888"))
            }
        }
    }
}
