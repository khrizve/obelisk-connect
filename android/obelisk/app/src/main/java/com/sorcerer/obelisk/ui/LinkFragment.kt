package com.sorcerer.obelisk.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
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
import com.sorcerer.obelisk.net.TrustedHostStore
import com.sorcerer.obelisk.qr.QrScanActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

class LinkFragment : Fragment() {

    private var _binding: FragmentLinkBinding? = null
    private val binding get() = _binding!!

    private var currentStatus: LinkStatus = LinkStatus.DISCONNECTED
    private var connectedSinceMs: Long? = null
    private var lastHandledEventId: Long = 0L

    private val qrLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val raw = result.data?.getStringExtra(QrScanActivity.EXTRA_RESULT_JSON)
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json != null) {
                val ip = json.optString("ip")
                val port = json.optInt("port", 53211)
                val token = json.optString("token")
                if (ip.isNotBlank() && token.isNotBlank()) {
                    startLinkService(ip = ip, port = port, token = token, pairKey = null)
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLinkBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        lastHandledEventId = ObeliskState.transferEvent.value?.id ?: 0L

        binding.severHoldFill.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            v.pivotX = 0f
        }

        val launchScanner = {
            ObeliskState.setError(null)
            qrLauncher.launch(Intent(requireContext(), QrScanActivity::class.java))
        }

        val primaryBindAction = {
            ObeliskState.setError(null)
            val trusted = context?.let { TrustedHostStore.get(it) }
            if (trusted != null) {
                startLinkService(ip = trusted.ip, port = trusted.port, token = null, pairKey = trusted.pairKey)
            } else {
                launchScanner()
            }
        }

        val severLink = {
            val ctx = requireContext()
            ctx.startService(Intent(ctx, ObeliskService::class.java).apply {
                action = ObeliskService.ACTION_STOP
            })
        }

        binding.scanButton.setOnClickListener { primaryBindAction() }
        binding.arcaneSeal.onTapToBind = primaryBindAction
        binding.arcaneSeal.onSeverTriggered = { severLink() }
        binding.cancelButton.setOnClickListener { severLink() }
        binding.scanNewButton.setOnClickListener { launchScanner() }
        binding.forgetPcButton.setOnClickListener {
            context?.let { TrustedHostStore.clear(it) }
            ObeliskState.setError(null)
            applyStatusUi(currentStatus)
        }

        binding.arcaneSeal.onSeverProgressChanged = { progress ->
            val b = _binding
            if (b != null) {
                b.severHoldFill.pivotX = 0f
                b.severHoldFill.scaleX = progress
                if (currentStatus == LinkStatus.CONNECTED) {
                    b.statusSubtext.text = if (progress > 0.02f) {
                        getString(R.string.status_hint_severing)
                    } else {
                        getString(R.string.status_hint_bound)
                    }
                }
            }
        }

        binding.severHoldCard.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    binding.arcaneSeal.startExternalSeverHold()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.performClick()
                    binding.arcaneSeal.cancelExternalSeverHold()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    binding.arcaneSeal.cancelExternalSeverHold()
                    true
                }
                else -> false
            }
        }

        binding.ritesBannerCard.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_rites)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ObeliskState.status.collect { status ->
                        currentStatus = status
                        applyStatusUi(status)
                    }
                }
                launch {
                    ObeliskState.connectedHost.collect { host ->
                        val b = _binding ?: return@collect
                        b.hostChipText.text = if (host.isNullOrBlank()) "Local Wi-Fi" else host
                    }
                }
                launch {
                    ObeliskState.connectedSinceMs.collect { since ->
                        connectedSinceMs = since
                        updateUptimeLabel()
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
                launch {
                    ObeliskState.transferEvent.collect { event ->
                        if (event != null && event.id != lastHandledEventId) {
                            lastHandledEventId = event.id
                            _binding?.arcaneSeal?.pulseTransfer(event.isOutgoing)
                        }
                    }
                }
                launch {
                    while (true) {
                        if (currentStatus == LinkStatus.CONNECTED) {
                            updateUptimeLabel()
                        }
                        delay(1000L)
                    }
                }
            }
        }

        binding.arcaneSeal.setHostVisible(!isHidden)
        refreshRitesBanner()
    }

    override fun onResume() {
        super.onResume()
        _binding?.arcaneSeal?.setHostVisible(!isHidden)
        applyStatusUi(currentStatus)
        refreshRitesBanner()
    }

    override fun onPause() {
        _binding?.arcaneSeal?.setHostVisible(false)
        super.onPause()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        _binding?.arcaneSeal?.setHostVisible(!hidden)
        if (!hidden && _binding != null) {
            applyStatusUi(currentStatus)
            refreshRitesBanner()
        }
    }

    override fun onDestroyView() {
        _binding?.arcaneSeal?.setHostVisible(false)
        _binding = null
        super.onDestroyView()
    }

    private fun applyStatusUi(status: LinkStatus) {
        val b = _binding ?: return
        val trusted = context?.let { TrustedHostStore.get(it) }

        b.arcaneSeal.setStatus(status)
        b.statusText.text = when (status) {
            LinkStatus.DISCONNECTED -> getString(R.string.status_disconnected)
            LinkStatus.CONNECTING -> getString(R.string.status_connecting)
            LinkStatus.CONNECTED -> getString(R.string.status_connected)
        }
        b.statusSubtext.text = when (status) {
            LinkStatus.DISCONNECTED -> {
                if (trusted != null) {
                    "Tap the seal to rebind \u00B7 ${trusted.ip}"
                } else {
                    getString(R.string.status_hint_unbound)
                }
            }
            LinkStatus.CONNECTING -> getString(R.string.status_hint_connecting)
            LinkStatus.CONNECTED -> getString(R.string.status_hint_bound)
        }

        val isDisconnected = status == LinkStatus.DISCONNECTED
        val isConnected = status == LinkStatus.CONNECTED
        b.scanButton.visibility = if (isDisconnected) View.VISIBLE else View.GONE
        b.secondaryBindRow.visibility =
            if (isDisconnected && trusted != null) View.VISIBLE else View.GONE

        if (trusted != null) {
            b.scanButton.text = "Rebind to ${trusted.name}"
            b.scanButton.icon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_nav_link)
        } else {
            b.scanButton.text = getString(R.string.scan_sigil)
            b.scanButton.icon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_qr_code)
        }

        b.cancelButton.visibility = if (status == LinkStatus.CONNECTING) View.VISIBLE else View.GONE
        b.severHoldCard.visibility = if (isConnected) View.VISIBLE else View.GONE
        b.telemetryRow.visibility = if (isConnected) View.VISIBLE else View.GONE

        if (!isConnected) {
            b.severHoldFill.scaleX = 0f
        } else {
            updateUptimeLabel()
        }
    }

    private fun updateUptimeLabel() {
        val b = _binding ?: return
        val since = connectedSinceMs ?: run {
            b.uptimeChipText.text = "00:00"
            return
        }
        val elapsedSec = ((System.currentTimeMillis() - since) / 1000L).coerceAtLeast(0L)
        val hours = elapsedSec / 3600L
        val mins = (elapsedSec % 3600L) / 60L
        val secs = elapsedSec % 60L
        b.uptimeChipText.text = if (hours > 0L) {
            String.format("%02d:%02d:%02d", hours, mins, secs)
        } else {
            String.format("%02d:%02d", mins, secs)
        }
    }

    private fun refreshRitesBanner() {
        val ctx = context ?: return
        val b = _binding ?: return
        val missing = PermissionChecks.missingRitesCount(ctx)
        if (missing > 0) {
            b.ritesBannerCard.visibility = View.VISIBLE
            b.ritesBannerText.text = if (missing == 1) {
                "1 rite of preparation remaining"
            } else {
                "$missing rites of preparation remaining"
            }
        } else {
            b.ritesBannerCard.visibility = View.GONE
        }
    }

    private fun startLinkService(ip: String, port: Int, token: String?, pairKey: String?) {
        val ctx = requireContext()
        val intent = Intent(ctx, ObeliskService::class.java).apply {
            putExtra(ObeliskService.EXTRA_IP, ip)
            putExtra(ObeliskService.EXTRA_PORT, port)
            if (token != null) putExtra(ObeliskService.EXTRA_TOKEN, token)
            if (pairKey != null) putExtra(ObeliskService.EXTRA_PAIR_KEY, pairKey)
            putExtra(ObeliskService.EXTRA_DEVICE, Build.MODEL)
        }
        ContextCompat.startForegroundService(ctx, intent)
    }
}
