package com.myaiphone.ui.agent

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.myaiphone.R
import com.myaiphone.agent.plan.PlanStep
import com.myaiphone.agent.plan.StepStatus
import com.myaiphone.databinding.ItemAgentStepBinding

/** Renders the persisted plan: every step, its status and its verified output. */
class AgentStepAdapter : RecyclerView.Adapter<AgentStepAdapter.Holder>() {

    private var steps: List<PlanStep> = emptyList()

    fun submit(newSteps: List<PlanStep>) {
        val old = steps
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = newSteps.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) = old[oldPos].index == newSteps[newPos].index
            override fun areContentsTheSame(oldPos: Int, newPos: Int) = old[oldPos] == newSteps[newPos]
        })
        steps = newSteps
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = steps.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemAgentStepBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(steps[position])

    class Holder(private val binding: ItemAgentStepBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(step: PlanStep) {
            val context = binding.root.context
            binding.stepIndex.text = (step.index + 1).toString()
            binding.stepTitle.text = step.title
            binding.stepStatus.text = when (step.status) {
                StepStatus.PENDING -> context.getString(R.string.agent_step_pending)
                StepStatus.RUNNING -> context.getString(R.string.agent_step_running)
                StepStatus.COMPLETED -> context.getString(R.string.agent_step_done)
                StepStatus.FAILED -> context.getString(R.string.agent_step_failed)
                StepStatus.SKIPPED -> context.getString(R.string.agent_step_skipped)
                StepStatus.WAITING_APPROVAL -> context.getString(R.string.agent_step_approval)
            }
            binding.stepStatus.setTextColor(
                when (step.status) {
                    StepStatus.COMPLETED -> context.getColor(R.color.brand_mint)
                    StepStatus.FAILED -> context.getColor(R.color.brand_red)
                    StepStatus.RUNNING -> context.getColor(R.color.brand_indigo)
                    else -> context.getColor(R.color.dark_text_muted)
                }
            )
            val detail = step.error ?: step.detail.ifBlank { step.toolHint.orEmpty() }
            if (detail.isBlank()) {
                binding.stepDetail.visibility = View.GONE
            } else {
                binding.stepDetail.visibility = View.VISIBLE
                binding.stepDetail.text = detail
            }
        }
    }
}
