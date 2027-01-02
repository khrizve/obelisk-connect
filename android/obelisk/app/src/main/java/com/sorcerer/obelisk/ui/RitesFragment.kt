package com.sorcerer.obelisk.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.databinding.FragmentRitesBinding

class RitesFragment : Fragment() {

    private var _binding: FragmentRitesBinding? = null
    private val binding get() = _binding!!

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshPermissionStatuses() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentRitesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.permRow.setOnClickListener {
            runtimePermLauncher.launch(PermissionChecks.requiredCorePermissions())
        }

        binding.notifRow.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        binding.fileRow.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val ctx = requireContext()
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:${ctx.packageName}")
                startActivity(intent)
            }
        }

        binding.controlRow.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.vesselDeviceValue.text = Build.MODEL
        val versionName = runCatching {
            val ctx = requireContext()
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "0.1.0"
        binding.vesselVersionValue.text = "v$versionName"

        refreshPermissionStatuses()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatuses()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            refreshPermissionStatuses()
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun refreshPermissionStatuses() {
        val ctx = context ?: return
        val binding = _binding ?: return
        setRowStatus(binding.permStatusIcon, PermissionChecks.allCorePermissionsGranted(ctx))
        setRowStatus(binding.notifStatusIcon, PermissionChecks.isNotificationAccessGranted(ctx))
        setRowStatus(binding.fileStatusIcon, PermissionChecks.isAllFilesAccessGranted(ctx))
        setRowStatus(binding.controlStatusIcon, PermissionChecks.isRemoteControlGranted(ctx))
        (activity as? MainActivity)?.refreshNavBadges()
    }

    private fun setRowStatus(statusIcon: ImageView, granted: Boolean) {
        statusIcon.setImageResource(
            if (granted) R.drawable.ic_status_granted else R.drawable.ic_status_not_granted
        )
    }
}
