package com.myaiphone.ui.models

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import com.myaiphone.R
import com.myaiphone.ai.FreeVerification
import com.myaiphone.ai.ModelCatalog
import com.myaiphone.ai.ModelInfo
import com.myaiphone.ai.Provider
import com.myaiphone.core.AppException
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.databinding.ActivityModelPickerBinding
import com.myaiphone.util.UiUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ModelPickerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityModelPickerBinding
    private lateinit var adapter: ModelAdapter
    private var provider: Provider = Provider.OPENROUTER
    private var catalog: ModelCatalog? = null
    private var freeOnly = false
    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityModelPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        provider = Provider.fromId(
            intent.getStringExtra(EXTRA_PROVIDER) ?: Prefs.provider()
        )

        adapter = ModelAdapter { model -> select(model) }
        adapter.selectedId = Prefs.modelId()
        binding.modelsList.layoutManager = LinearLayoutManager(this)
        binding.modelsList.adapter = adapter

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.providerToggle.check(
            if (provider == Provider.GROQ) R.id.toggleGroq else R.id.toggleOpenRouter
        )
        binding.providerToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val next = if (checkedId == R.id.toggleGroq) Provider.GROQ else Provider.OPENROUTER
            if (next != provider) {
                provider = next
                freeOnly = false
                load(forceRefresh = false)
            }
        }

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = applyFilter()
        })

        binding.freeFilterButton.setOnClickListener { toggleFreeOnly() }
        binding.refreshButton.setOnClickListener { load(forceRefresh = true) }
        binding.retryButton.setOnClickListener { load(forceRefresh = true) }
        binding.swipeRefresh.setOnRefreshListener { load(forceRefresh = true) }

        load(forceRefresh = false)
    }

    private fun load(forceRefresh: Boolean) {
        loadJob?.cancel()
        binding.progress.visibility = View.VISIBLE
        binding.emptyState.visibility = View.GONE
        loadJob = lifecycleScope.launch {
            try {
                val fresh = ServiceLocator.models.catalog(provider, forceRefresh)
                catalog = fresh
                binding.progress.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                updateVerificationNote(fresh)
                binding.freeFilterButton.isEnabled =
                    fresh.freeVerification != FreeVerification.UNAVAILABLE
                if (freeOnly && fresh.freeVerification == FreeVerification.UNAVAILABLE) {
                    freeOnly = false
                    snack(getString(R.string.no_free_models))
                }
                applyFilter()
            } catch (e: AppException) {
                binding.progress.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                showError(UiUtils.errorMessage(this@ModelPickerActivity, e.error))
            } catch (t: Throwable) {
                binding.progress.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                showError(t.message ?: getString(R.string.error_generic))
            }
        }
    }

    private fun updateVerificationNote(catalog: ModelCatalog) {
        val note = when (catalog.freeVerification) {
            FreeVerification.PRICING_METADATA ->
                catalog.note ?: getString(R.string.free_models_body)
            FreeVerification.OPERATOR_ALLOWLIST ->
                catalog.note ?: getString(R.string.free_models_body)
            FreeVerification.UNAVAILABLE ->
                catalog.note ?: getString(R.string.provider_api_key_missing)
        }
        binding.verificationNote.text = note
        binding.verificationNote.visibility = if (note.isBlank()) View.GONE else View.VISIBLE
    }

    private fun toggleFreeOnly() {
        val current = catalog ?: return
        if (current.freeVerification == FreeVerification.UNAVAILABLE) {
            snack(getString(R.string.no_free_models))
            return
        }
        freeOnly = !freeOnly
        binding.freeFilterButton.setBackgroundResource(
            if (freeOnly) R.drawable.bg_chip_free else R.drawable.bg_chip
        )
        applyFilter()
        if (freeOnly) snack(getString(R.string.free_models_body))
    }

    private fun applyFilter() {
        val current = catalog ?: return
        val query = binding.searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val base = if (freeOnly) current.models.filter { it.free } else current.models
        val filtered = base.filter { model ->
            query.isEmpty() ||
                model.id.lowercase().contains(query) ||
                model.displayName.lowercase().contains(query) ||
                (model.description?.lowercase()?.contains(query) == true)
        }.sortedWith(
            compareByDescending<ModelInfo> { it.free }
                .thenByDescending { it.supportsTools }
                .thenBy { it.displayName.lowercase() }
        )
        adapter.submit(filtered)
        binding.countText.text = getString(R.string.models_loaded, filtered.size)
        binding.emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.emptyText.text = when {
            freeOnly -> getString(R.string.no_free_models)
            query.isNotEmpty() -> getString(R.string.no_conversations)
            else -> getString(R.string.no_free_models)
        }
        binding.retryButton.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun select(model: ModelInfo) {
        Prefs.setProvider(provider.id)
        Prefs.setModel(model.id, model.displayName)
        ServiceLocator.assistant.selectModel(model)
        snack(getString(R.string.model_selected, model.displayName))
        setResult(RESULT_OK)
        finish()
    }

    private fun showError(message: String) {
        binding.emptyState.visibility = View.VISIBLE
        binding.emptyText.text = getString(R.string.models_error, message)
        binding.retryButton.visibility = View.VISIBLE
    }

    private fun snack(message: String) {
        Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_PROVIDER = "provider"
    }
}
