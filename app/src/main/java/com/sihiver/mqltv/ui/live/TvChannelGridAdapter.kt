package com.sihiver.mqltv.ui.live

import android.content.Context
import android.graphics.Color
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sihiver.mqltv.R
import com.sihiver.mqltv.model.Channel

class TvChannelGridAdapter(
    private val context: Context,
    private val onClick: (Channel) -> Unit,
    private val onNavigateUpFromFirstRow: (() -> Unit)? = null,
    private val onFocused: ((Channel) -> Unit)? = null,
    private val columns: Int = 6
) : RecyclerView.Adapter<TvChannelGridAdapter.ChannelViewHolder>() {

    private var channels: List<Channel> = emptyList()

    fun submitList(newChannels: List<Channel>) {
        if (this.channels === newChannels) return
        channels = newChannels
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_tv_grid_channel, parent, false)
        return ChannelViewHolder(view)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        holder.bind(channels[position], position)
    }

    override fun getItemCount(): Int = channels.size

    inner class ChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val logoView: ImageView = itemView.findViewById(R.id.channel_logo)
        private val fallbackText: TextView = itemView.findViewById(R.id.channel_text_fallback)
        private val nameView: TextView = itemView.findViewById(R.id.channel_name)
        private val numberView: TextView = itemView.findViewById(R.id.channel_number)

        init {
            // Listeners set ONCE in constructor - prevents focus event loops when bind() is called on rebind
            itemView.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_ID.toInt() && pos >= 0 && pos < channels.size) {
                        onFocused?.invoke(channels[pos])
                    }
                }
            }

            itemView.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val position = bindingAdapterPosition
                    if (position == RecyclerView.NO_ID.toInt() || position < 0) return@setOnKeyListener false
                    val isFirstRow = position < columns
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (isFirstRow) {
                                if (onNavigateUpFromFirstRow != null) {
                                    onNavigateUpFromFirstRow.invoke()
                                    return@setOnKeyListener true
                                }
                            } else {
                                val rv = itemView.parent as? RecyclerView
                                val targetPos = position - columns
                                if (rv != null && targetPos >= 0) {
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
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            val rv = itemView.parent as? RecyclerView
                            val targetPos = position + columns
                            if (rv != null && targetPos < itemCount) {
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
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val rv = itemView.parent as? RecyclerView
                            val isRightMost = (position % columns) == (columns - 1)
                            if (isRightMost || position == itemCount - 1) {
                                if (position < itemCount - 1 && rv != null) {
                                    val targetPos = position + 1
                                    val targetView = rv.layoutManager?.findViewByPosition(targetPos)
                                    if (targetView != null) {
                                        targetView.requestFocus()
                                    } else {
                                        rv.scrollToPosition(targetPos)
                                        rv.post { rv.layoutManager?.findViewByPosition(targetPos)?.requestFocus() }
                                    }
                                }
                                return@setOnKeyListener true
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            val pos = bindingAdapterPosition
                            if (pos >= 0 && pos < channels.size) {
                                onClick(channels[pos])
                            }
                            return@setOnKeyListener true
                        }
                    }
                }
                false
            }

            itemView.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos >= 0 && pos < channels.size) {
                    onClick(channels[pos])
                }
            }
        }

        fun bind(channel: Channel, position: Int) {
            nameView.text = channel.name
            numberView.text = "CH ${position + 1}"

            if (channel.logo.isNotBlank()) {
                fallbackText.visibility = View.GONE
                logoView.visibility = View.VISIBLE
                logoView.load(channel.logo) {
                    crossfade(true)
                }
            } else {
                logoView.visibility = View.GONE
                fallbackText.visibility = View.VISIBLE
                fallbackText.text = channel.name.take(5).uppercase()
            }
        }
    }
}
