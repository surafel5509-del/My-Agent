package com.myaiphone.ui.models

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.myaiphone.R
import com.myaiphone.ai.ModelInfo
import com.myaiphone.databinding.ItemModelBinding
import com.myaiphone.util.UiUtils

class ModelAdapter(
    private val onSelect: (ModelInfo) -> Unit
) : RecyclerView.Adapter<ModelAdapter.Holder>() {

    private var items: List<ModelInfo> = emptyList()
    var selectedId: String? = null
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    fun submit(newItems: List<ModelInfo>) {
        val old = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) = old[oldPos].id == newItems[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int) = old[oldPos] == newItems[newPos]
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemModelBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    inner class Holder(private val binding: ItemModelBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(model: ModelInfo) {
            val context = binding.root.context
            binding.nameText.text = model.displayName
            binding.idText.text = model.id
            binding.freeBadge.visibility = if (model.free) View.VISIBLE else View.GONE

            val meta = buildList {
                if (model.free) add(context.getString(R.string.model_free))
                model.contextLength?.let { add("${UiUtils.formatContextTokens(it)} context") }
                if (model.supportsTools) add("tools")
                model.priceLabel()?.let { add(it) }
            }.joinToString(" · ")
            binding.metaText.text = meta

            val description = model.description?.takeIf { it.isNotBlank() }
            if (description != null) {
                binding.descriptionText.visibility = View.VISIBLE
                binding.descriptionText.text = description
            } else {
                binding.descriptionText.visibility = View.GONE
            }

            binding.selectedIcon.visibility = if (model.id == selectedId) View.VISIBLE else View.GONE
            binding.root.strokeWidth = if (model.id == selectedId) 2 else 1
            binding.root.strokeColor = if (model.id == selectedId) {
                context.getColor(R.color.brand_indigo)
            } else {
                context.getColor(if (UiUtils.isNight(context)) R.color.dark_outline else R.color.light_outline)
            }
            binding.root.setOnClickListener { onSelect(model) }
        }
    }
}
