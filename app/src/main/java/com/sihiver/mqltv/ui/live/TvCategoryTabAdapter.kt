package com.sihiver.mqltv.ui.live

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.sihiver.mqltv.R
import com.sihiver.mqltv.formatLiveCategoryTabLabel

class TvCategoryTabAdapter(
    private var categories: List<String>,
    private var selectedCategory: String,
    private val onCategoryFocused: (String) -> Unit,
    private val onCategoryClicked: (String) -> Unit,
    private val onNavigateUp: (() -> Unit)? = null,
    private val onNavigateDown: (() -> Unit)? = null
) : RecyclerView.Adapter<TvCategoryTabAdapter.TabViewHolder>() {

    fun updateData(newCategories: List<String>, newSelectedCategory: String) {
        this.categories = newCategories
        
        val oldSelected = selectedCategory
        this.selectedCategory = newSelectedCategory
        
        if (oldSelected != newSelectedCategory) {
            val oldIndex = categories.indexOf(oldSelected)
            val newIndex = categories.indexOf(newSelectedCategory)
            if (oldIndex != -1) notifyItemChanged(oldIndex, "selected")
            if (newIndex != -1) notifyItemChanged(newIndex, "selected")
        }
        
        // In a real app we'd use DiffUtil, but tabs are small and static, so notifyDataSetChanged is okay if list sizes change.
        if (this.categories.size != newCategories.size) {
            notifyDataSetChanged()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_tv_category_tab, parent, false)
        return TabViewHolder(view)
    }

    override fun onBindViewHolder(holder: TabViewHolder, position: Int) {
        val category = categories[position]
        holder.bind(category, category == selectedCategory)
    }

    override fun getItemCount(): Int = categories.size

    inner class TabViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tv_category_name)

        init {
            // Set listeners ONCE in constructor - NOT inside bind() to prevent focus event loops
            itemView.setOnFocusChangeListener { v, hasFocus ->
                val category = categories.getOrNull(bindingAdapterPosition) ?: return@setOnFocusChangeListener
                v.isSelected = hasFocus || (category == selectedCategory)
                if (hasFocus) {
                    onCategoryFocused(category)
                }
            }

            itemView.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val category = categories.getOrNull(bindingAdapterPosition) ?: return@setOnKeyListener false
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            onNavigateUp?.invoke()
                            return@setOnKeyListener true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            onNavigateDown?.invoke()
                            return@setOnKeyListener true
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            onCategoryClicked(category)
                            return@setOnKeyListener true
                        }
                    }
                }
                false
            }

            itemView.setOnClickListener {
                val category = categories.getOrNull(bindingAdapterPosition) ?: return@setOnClickListener
                onCategoryClicked(category)
            }
        }

        fun bind(category: String, isSelected: Boolean) {
            tvName.text = formatLiveCategoryTabLabel(category)
            itemView.isSelected = isSelected || itemView.isFocused
        }
    }
}
