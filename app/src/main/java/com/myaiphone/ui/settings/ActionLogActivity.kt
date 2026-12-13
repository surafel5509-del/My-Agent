package com.myaiphone.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.myaiphone.R
import com.myaiphone.core.ServiceLocator
import com.myaiphone.data.local.ActionLogEntity
import com.myaiphone.databinding.ActivityActionLogBinding
import com.myaiphone.databinding.ItemActionLogBinding
import com.myaiphone.util.UiUtils
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ActionLogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityActionLogBinding
    private val adapter = ActionLogAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityActionLogBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.actionList.layoutManager = LinearLayoutManager(this)
        binding.actionList.adapter = adapter

        lifecycleScope.launch {
            ServiceLocator.database.actionLogs().observeRecent().collectLatest { rows ->
                adapter.submit(rows)
                binding.emptyText.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private class ActionLogAdapter : RecyclerView.Adapter<ActionLogAdapter.Holder>() {
        private var items: List<ActionLogEntity> = emptyList()

        fun submit(newItems: List<ActionLogEntity>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemActionLogBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

        class Holder(private val binding: ItemActionLogBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind(item: ActionLogEntity) {
                binding.toolName.text = item.toolName
                binding.resultText.text = item.resultSummary
                binding.argsText.text = item.argumentsJson
                binding.timeText.text = UiUtils.dayLabel(item.createdAt)
                binding.statusIcon.setImageResource(if (item.success) R.drawable.ic_check else R.drawable.ic_warning)
            }
        }
    }
}
