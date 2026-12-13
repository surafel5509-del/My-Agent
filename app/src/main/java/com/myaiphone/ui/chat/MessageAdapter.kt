package com.myaiphone.ui.chat

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.myaiphone.R
import com.myaiphone.agent.UiMessage
import com.myaiphone.databinding.ItemMessageAssistantBinding
import com.myaiphone.databinding.ItemMessageUserBinding
import com.myaiphone.databinding.ItemStreamingBinding
import com.myaiphone.util.UiUtils
import io.noties.markwon.Markwon

class MessageAdapter(
    private val markwon: Markwon,
    private val onCopy: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var messages: List<UiMessage> = emptyList()
    private var streamingText: String? = null

    companion object {
        private const val TYPE_USER = 0
        private const val TYPE_ASSISTANT = 1
        private const val TYPE_STREAMING = 2
    }

    fun submit(newMessages: List<UiMessage>) {
        val old = messages
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newMessages.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) = old[oldPos].id == newMessages[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int) = old[oldPos] == newMessages[newPos]
        })
        messages = newMessages
        diff.dispatchUpdatesTo(this)
    }

    fun submitStreaming(text: String?) {
        val previous = streamingText
        streamingText = text
        when {
            previous == null && text != null -> notifyItemInserted(messages.size)
            previous != null && text == null -> notifyItemRemoved(messages.size)
            previous != null && text != null -> {
                if (text.length - previous.length > 24) notifyItemChanged(messages.size)
            }
        }
    }

    fun streamingSnapshot(): String? = streamingText

    override fun getItemCount(): Int = messages.size + if (streamingText != null) 1 else 0

    override fun getItemViewType(position: Int): Int = when {
        position >= messages.size -> TYPE_STREAMING
        messages[position].role == "USER" -> TYPE_USER
        else -> TYPE_ASSISTANT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_USER -> UserHolder(ItemMessageUserBinding.inflate(inflater, parent, false))
            TYPE_STREAMING -> StreamingHolder(ItemStreamingBinding.inflate(inflater, parent, false))
            else -> AssistantHolder(ItemMessageAssistantBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is UserHolder -> holder.bind(messages[position])
            is AssistantHolder -> holder.bind(messages[position])
            is StreamingHolder -> holder.bind(streamingText.orEmpty())
        }
    }

    inner class UserHolder(private val binding: ItemMessageUserBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(message: UiMessage) {
            binding.bubbleText.text = message.text
            binding.timeText.text = UiUtils.timeLabel(message.createdAt)
        }
    }

    inner class AssistantHolder(private val binding: ItemMessageAssistantBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(message: UiMessage) {
            markwon.setMarkdown(binding.bubbleText, message.text)
            binding.timeText.text = UiUtils.timeLabel(message.createdAt)
            val summary = message.actionSummary
            if (summary.isNullOrBlank()) {
                binding.actionSummary.visibility = View.GONE
            } else {
                binding.actionSummary.visibility = View.VISIBLE
                binding.actionSummary.text = summary
            }
            binding.copyButton.setOnClickListener { onCopy(message.text) }
            binding.bubbleText.setOnLongClickListener {
                onCopy(message.text)
                true
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is StreamingHolder) holder.stopAnimation()
        super.onViewRecycled(holder)
    }

    inner class StreamingHolder(private val binding: ItemStreamingBinding) :
        RecyclerView.ViewHolder(binding.root) {
        fun bind(text: String) {
            val hasText = text.isNotBlank()
            // Dots while we wait for the first token, then real (streamed) markdown.
            binding.typingDots.visibility = if (hasText) View.GONE else View.VISIBLE
            if (hasText) binding.typingDots.stop() else binding.typingDots.start()
            binding.streamingText.visibility = if (hasText) View.VISIBLE else View.GONE
            if (hasText) {
                markwon.setMarkdown(binding.streamingText, text)
            } else {
                binding.streamingText.text = ""
            }
        }

        fun stopAnimation() = binding.typingDots.stop()
    }
}
