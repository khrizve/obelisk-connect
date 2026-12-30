package com.sorcerer.obelisk.ui

import android.animation.ObjectAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sorcerer.obelisk.LinkStatus
import com.sorcerer.obelisk.ObeliskState
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.databinding.FragmentLinkBinding
import com.sorcerer.obelisk.net.ObeliskService
import com.sorcerer.obelisk.qr.QrScanActivity
import kotlinx.coroutines.launch
import org.json.JSONObject

class LinkFragment : Fragment() {

    private var _binding: FragmentLinkBinding? = null
    private val binding get() = _binding!!

    private var pendingConnectPayload: JSONObject? = null
    private var glowAnimator: ObjectAnimator? = null

    private val qrLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val raw = result.data?.getStringExtra(QrScanActivity.EXTRA_RESULT_JSON)
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json != null) {
                pendingConnectPayload = json
                requestScreenCapturePermission()
            }
        }
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val payload = pendingConnectPayload
        if (result.resultCode == Activity.RESULT_OK && result.data != null && payload != null) {
            startLinkService(payload, result.resultCode, result.data!!)
        } else {
            ObeliskState.setError("Screen sharing permission is required to bind the obelisk.")
        }
        pendingConnectPayload = null
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLinkBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.scanButton.setOnClickListener {
            ObeliskState.setError(null)
            qrLauncher.launch(Intent(requireContext(), QrScanActivity::class.java))
        }

        binding.disconnectButton.setOnClickListener {
            val ctx = requireContext()
            ctx.startService(Intent(ctx, ObeliskService::class.java).apply {
                action = ObeliskService.ACTION_STOP
            })
        }

        binding.ritesBannerCard.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_rites)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ObeliskState.status.collect { status ->
                        binding.statusText.text = when (status) {
                            LinkStatus.DISCONNECTED -> getString(R.string.status_disconnected)
                            LinkStatus.CONNECTING -> getString(R.string.status_connecting)
                            LinkStatus.CONNECTED -> getString(R.string.status_connected)
                        }
                        binding.statusSubtext.text = when (status) {
                            LinkStatus.DISCONNECTED -> getString(R.string.status_sub_disconnected)
                            LinkStatus.CONNECTING -> getString(R.string.status_sub_connecting)
                            LinkStatus.CONNECTED -> getString(R.string.status_sub_connected)
                        }
                        binding.scanButton.isEnabled = status == LinkStatus.DISCONNECTED
                        binding.disconnectButton.isEnabled = status != LinkStatus.DISCONNECTED
                        setConnectedGlow(status == LinkStatus.CONNECTED)
                    }
                }
                launch {
                    ObeliskState.lastError.collect { err ->
                        val text = err ?: ""
                        binding.errorText.text = text
                        binding.errorText.visibility =
                            if (text.isBlank()) View.GONE else View.VISIBLE
                    }
                }
            }
        }

        refreshRitesBanner()
    }

    override fun onResume() {
        super.onResume()
        refreshRitesBanner()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) {
            refreshRitesBanner()
        }
    }

    override fun onDestroyView() {
        glowAnimator?.cancel()
        glowAnimator = null
        _binding = null
        super.onDestroyView()
    }

    private fun refreshRitesBanner() {
        val ctx = context ?: return
        val binding = _binding ?: return
        val missing = PermissionChecks.missingRitesCount(ctx)
        if (missing > 0) {
            binding.ritesBannerCard.visibility = View.VISIBLE
            binding.ritesBannerText.text = if (missing == 1) {
                "1 rite of preparation remaining"
            } else {
                "$missing rites of preparation remaining"
            }
        } else {
            binding.ritesBannerCard.visibility = View.GONE
        }
    }

    /** A soft breathing glow around the status card while bound to the
     * obelisk — a green stroke plus a slowly pulsing elevation/shadow so
     * the connected state actually feels alive rather than just a label
     * change. */
    private fun setConnectedGlow(active: Boolean) {
        val binding = _binding ?: return
        val ctx = context ?: return
        glowAnimator?.cancel()
        glowAnimator = null
        val density = resources.displayMetrics.density
        val card = binding.statusCard
        if (active) {
            val glowColor = ContextCompat.getColor(ctx, R.color.rune_success)
            card.strokeColor = glowColor
            card.strokeWidth = (2 * density).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                card.outlineSpotShadowColor = glowColor
                card.outlineAmbientShadowColor = glowColor
            }
            glowAnimator = ObjectAnimator.ofFloat(card, "cardElevation", 6f, 20f).apply {
                duration = 1300
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
        } else {
            card.strokeColor = ContextCompat.getColor(ctx, R.color.rune_panel_border)
            card.strokeWidth = (1 * density).toInt()
            card.cardElevation = 6f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val defaultShadow = ContextCompat.getColor(ctx, android.R.color.black)
                card.outlineSpotShadowColor = defaultShadow
                card.outlineAmbientShadowColor = defaultShadow
            }
        }
    }

    private fun requestScreenCapturePermission() {
        val mgr = requireContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun startLinkService(payload: JSONObject, resultCode: Int, data: Intent) {
        val ctx = requireContext()
        val ip = payload.optString("ip")
        val port = payload.optInt("port")
        val token = payload.optString("token")
        val wsUrl = "ws://$ip:$port/ws"

        val intent = Intent(ctx, ObeliskService::class.java).apply {
            putExtra(ObeliskService.EXTRA_WS_URL, wsUrl)
            putExtra(ObeliskService.EXTRA_TOKEN, token)
            putExtra(ObeliskService.EXTRA_DEVICE, Build.MODEL)
            putExtra(ObeliskService.EXTRA_PROJECTION_RESULT_CODE, resultCode)
            putExtra(ObeliskService.EXTRA_PROJECTION_DATA, data)
        }
        ContextCompat.startForegroundService(ctx, intent)
    }
}
