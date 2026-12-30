package com.sorcerer.obelisk.ui

import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.databinding.FragmentWhispersBinding
import com.sorcerer.obelisk.databinding.ItemWhisperAppBinding
import com.sorcerer.obelisk.notif.NotificationFilterStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WhispersFragment : Fragment() {

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val icon: Drawable
    )

    private var _binding: FragmentWhispersBinding? = null
    private val binding get() = _binding!!

    private var allApps: List<AppEntry> = emptyList()
    private var displayedApps: List<AppEntry> = emptyList()
    private var forwardAll: Boolean = true
    private var allowedPackages: Set<String> = emptySet()
    private var isUpdatingSwitch: Boolean = false
    private var currentQuery: String = ""

    private val adapter = WhisperAppAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentWhispersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.appRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.appRecyclerView.adapter = adapter

        binding.notifAccessBanner.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_rites)
        }

        binding.forwardAllSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            if (isChecked) {
                NotificationFilterStore.setForwardAll(ctx, true)
            } else {
                NotificationFilterStore.setCustomAllowed(ctx, emptySet())
            }
            syncUiFromStore()
        }

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString()?.trim().orEmpty()
                binding.clearSearchBtn.visibility =
                    if (currentQuery.isEmpty()) View.GONE else View.VISIBLE
                applyFilter()
            }
        })

        binding.clearSearchBtn.setOnClickListener {
            binding.searchInput.text?.clear()
        }

        refreshAccessBanner()
        loadApps()
    }

    override fun onResume() {
        super.onResume()
        refreshAccessBanner()
        if (allApps.isNotEmpty()) {
            syncUiFromStore()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            refreshAccessBanner()
            if (allApps.isNotEmpty()) {
                syncUiFromStore()
            }
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun refreshAccessBanner() {
        val ctx = context ?: return
        val binding = _binding ?: return
        binding.notifAccessBanner.visibility =
            if (PermissionChecks.isNotificationAccessGranted(ctx)) View.GONE else View.VISIBLE
    }

    private fun loadApps() {
        val ctx = context?.applicationContext ?: return
        binding.loadingIndicator.visibility = View.VISIBLE
        binding.emptyText.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = ctx.packageManager
                pm.getInstalledApplications(0)
                    .filter { app ->
                        pm.getLaunchIntentForPackage(app.packageName) != null ||
                                (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                    }
                    .distinctBy { it.packageName }
                    .map { app ->
                        AppEntry(
                            label = pm.getApplicationLabel(app).toString(),
                            packageName = app.packageName,
                            icon = pm.getApplicationIcon(app)
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            }

            if (_binding == null) return@launch
            allApps = loaded
            binding.loadingIndicator.visibility = View.GONE
            syncUiFromStore()
            applyFilter()
        }
    }

    private fun syncUiFromStore() {
        val ctx = context ?: return
        val binding = _binding ?: return

        forwardAll = NotificationFilterStore.isForwardAll(ctx)
        allowedPackages = NotificationFilterStore.getAllowed(ctx)

        isUpdatingSwitch = true
        binding.forwardAllSwitch.isChecked = forwardAll
        isUpdatingSwitch = false

        binding.whispersSummaryText.text = when {
            forwardAll -> getString(R.string.whispers_summary_all)
            allowedPackages.isEmpty() -> getString(R.string.whispers_summary_none)
            else -> "${allowedPackages.size} of ${allApps.size} apps selected"
        }

        adapter.notifyDataSetChanged()
    }

    private fun applyFilter() {
        val binding = _binding ?: return
        displayedApps = if (currentQuery.isEmpty()) {
            allApps
        } else {
            val q = currentQuery.lowercase()
            allApps.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        adapter.notifyDataSetChanged()
        if (binding.loadingIndicator.visibility != View.VISIBLE) {
            binding.emptyText.visibility =
                if (displayedApps.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun onAppToggled(packageName: String) {
        val ctx = context ?: return
        if (NotificationFilterStore.isForwardAll(ctx)) {
            val next = allApps.map { it.packageName }.toSet() - packageName
            NotificationFilterStore.setCustomAllowed(ctx, next)
        } else {
            val next = NotificationFilterStore.getAllowed(ctx).toMutableSet()
            if (next.contains(packageName)) {
                next.remove(packageName)
            } else {
                next.add(packageName)
            }
            if (allApps.isNotEmpty() && next.size >= allApps.size) {
                NotificationFilterStore.setForwardAll(ctx, true)
            } else {
                NotificationFilterStore.setCustomAllowed(ctx, next)
            }
        }
        syncUiFromStore()
    }

    private inner class WhisperAppAdapter :
        RecyclerView.Adapter<WhisperAppAdapter.AppViewHolder>() {

        inner class AppViewHolder(val itemBinding: ItemWhisperAppBinding) :
            RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return AppViewHolder(ItemWhisperAppBinding.inflate(inflater, parent, false))
        }

        override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
            val entry = displayedApps[position]
            val itemBinding = holder.itemBinding
            itemBinding.appIcon.setImageDrawable(entry.icon)
            itemBinding.appName.text = entry.label
            itemBinding.appPackage.text = entry.packageName
            itemBinding.appSwitch.isChecked = forwardAll || allowedPackages.contains(entry.packageName)
            itemBinding.root.setOnClickListener {
                onAppToggled(entry.packageName)
            }
        }

        override fun getItemCount(): Int = displayedApps.size
    }
}
