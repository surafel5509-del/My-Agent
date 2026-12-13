package com.myaiphone.ui.conversations

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.myaiphone.data.local.ConversationEntity
import com.myaiphone.databinding.ItemConversationBinding
import com.myaiphone.util.UiUtils

class ConversationAdapter(
    private val onOpen: (ConversationEntity) -> Unit,
    private val onMore: (ConversationEntity) -> Unit
) : RecyclerView.Adapter<ConversationAdapter.Holder>() {

    private var items: List<ConversationEntity> = emptyList()
    var selectedId: String? = null
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    fun submit(newItems: List<ConversationEntity>) {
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
        Holder(ItemConversationBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    inner class Holder(private val binding: ItemConversationBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: ConversationEntity) {
            binding.titleText.text = item.title
            binding.subtitleText.text = "${item.provider} · ${UiUtils.dayLabel(item.updatedAt)}"
            binding.root.alpha = if (item.id == selectedId) 1f else 0.86f
            binding.root.setOnClickListener { onOpen(item) }
            binding.moreButton.setOnClickListener { onMore(item) }
            binding.root.setOnLongClickListener {
                onMore(item)
                true
            }
        }
    }
}
