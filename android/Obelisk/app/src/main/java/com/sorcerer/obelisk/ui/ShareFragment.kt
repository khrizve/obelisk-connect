package com.sorcerer.obelisk.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sorcerer.obelisk.LinkStatus
import com.sorcerer.obelisk.ObeliskState
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.TransferProgress
import com.sorcerer.obelisk.TransferRecord
import com.sorcerer.obelisk.databinding.FragmentShareBinding
import com.sorcerer.obelisk.files.FileManagerHandler
import com.sorcerer.obelisk.net.ObeliskSocket
import com.sorcerer.obelisk.net.Protocol
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ShareFragment : Fragment() {

    companion object {
        private const val COLLAPSED_HISTORY_COUNT = 5
    }

    private var _binding: FragmentShareBinding? = null
    private val binding get() = _binding!!

    private var feedbackJob: Job? = null
    private var showAllHistory: Boolean = false
    private var latestRecords: List<TransferRecord> = emptyList()
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val ctx = context ?: return@registerForActivityResult
        if (uris.isNotEmpty() && ObeliskSocket.isConnected) {
            showFeedback(
                if (uris.size == 1) "Starting file transfer…"
                else "Queued ${uris.size} files…"
            )
            FileManagerHandler.pushUris(ctx, uris)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentShareBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.unboundBannerCard.setOnClickListener {
            (activity as? MainActivity)?.selectTab(R.id.nav_link)
        }

        binding.pickFilesTile.setOnClickListener {
            if (!ObeliskSocket.isConnected) {
                showFeedback("Connect to your PC first on the Link tab.")
                return@setOnClickListener
            }
            pickFilesLauncher.launch(arrayOf("*/*"))
        }

        binding.sendClipboardTile.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            if (!ObeliskSocket.isConnected) {
                showFeedback("Connect to your PC first.")
                return@setOnClickListener
            }
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
            if (text.isEmpty()) {
                showFeedback("Phone clipboard is empty.")
            } else {
                sendClipboardText(text)
            }
        }

        binding.beamTextButton.setOnClickListener {
            if (!ObeliskSocket.isConnected) {
                showFeedback("Connect to your PC first.")
                return@setOnClickListener
            }
            val text = binding.composerInput.text?.toString().orEmpty()
            if (text.isEmpty()) {
                showFeedback("Type or paste some text first.")
                return@setOnClickListener
            }
            sendClipboardText(text)
            binding.composerInput.text?.clear()
        }

        binding.copyLastFromPcBtn.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val text = ObeliskState.lastClipboardFromPc.value ?: return@setOnClickListener
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Obelisk", text))
            showFeedback("Copied to phone clipboard.")
        }

        binding.clearHistoryBtn.setOnClickListener {
            showAllHistory = false
            ObeliskState.clearTransferHistory()
        }

        binding.toggleHistoryBtn.setOnClickListener {
            showAllHistory = !showAllHistory
            renderHistory(latestRecords)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ObeliskState.status.collect { status ->
                        applyConnectionState(status == LinkStatus.CONNECTED)
                    }
                }
                launch {
                    ObeliskState.transferProgress.collect { progress ->
                        renderProgress(progress)
                    }
                }
                launch {
                    ObeliskState.lastClipboardFromPc.collect { text ->
                        val b = _binding ?: return@collect
                        if (text.isNullOrEmpty()) {
                            b.lastFromPcContainer.visibility = View.GONE
                        } else {
                            b.lastFromPcContainer.visibility = View.VISIBLE
                            b.lastFromPcText.text = text
                        }
                    }
                }
                launch {
                    ObeliskState.transferHistory.collect { records ->
                        latestRecords = records
                        renderHistory(records)
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        feedbackJob?.cancel()
        feedbackJob = null
        _binding = null
        super.onDestroyView()
    }

    private fun sendClipboardText(text: String) {
        ObeliskSocket.send(Protocol.clipboard(text))
        ObeliskState.recordTransfer(
            label = "Clipboard to PC",
            detail = text.replace('\n', ' ').take(72),
            isOutgoing = true
        )
        ObeliskState.emitTransferEvent("Clipboard sent to PC", isOutgoing = true)
        showFeedback("Clipboard beamed to PC.")
    }

    private fun applyConnectionState(connected: Boolean) {
        val b = _binding ?: return
        b.unboundBannerCard.visibility = if (connected) View.GONE else View.VISIBLE
        val alpha = if (connected) 1f else 0.45f
        b.pickFilesTile.isEnabled = connected
        b.pickFilesTile.alpha = alpha
        b.sendClipboardTile.isEnabled = connected
        b.sendClipboardTile.alpha = alpha
        b.beamTextButton.isEnabled = connected
        b.beamTextButton.alpha = alpha
    }

    private fun renderProgress(p: TransferProgress?) {
        val b = _binding ?: return
        if (p == null) {
            b.transferProgressCard.visibility = View.GONE
            return
        }
        b.transferProgressCard.visibility = View.VISIBLE
        val verb = if (p.isOutgoing) "Sending" else "Receiving"
        val count = if (p.totalFiles > 1) " ${p.currentIndex}/${p.totalFiles}" else ""
        b.transferTitleText.text = "$verb$count \u00B7 ${p.fileName}"

        val speedStr = FileManagerHandler.formatSpeed(p.speedBytesPerSec)
        val speedPrefix = if (speedStr.isNotEmpty()) "$speedStr \u00B7 " else ""

        if (p.totalBytes > 0L) {
            val pct = ((p.bytesDone * 100L) / p.totalBytes).toInt().coerceIn(0, 100)
            b.transferProgressBar.isIndeterminate = false
            b.transferProgressBar.progress = pct
            b.transferPercentText.text = "$pct%"
            b.transferDetailText.text =
                "$speedPrefix${FileManagerHandler.formatBytes(p.bytesDone)} / ${FileManagerHandler.formatBytes(p.totalBytes)}"
        } else {
            b.transferProgressBar.isIndeterminate = true
            b.transferPercentText.text = "\u2026"
            b.transferDetailText.text = "$speedPrefix${FileManagerHandler.formatBytes(p.bytesDone)}"
        }
    }

    private fun renderHistory(records: List<TransferRecord>) {
        val ctx = context ?: return
        val b = _binding ?: return
        b.recentListContainer.removeAllViews()

        if (records.isEmpty()) {
            b.recentEmptyText.visibility = View.VISIBLE
            b.clearHistoryBtn.visibility = View.GONE
            b.toggleHistoryBtn.visibility = View.GONE
            return
        }

        b.recentEmptyText.visibility = View.GONE
        b.clearHistoryBtn.visibility = View.VISIBLE

        val visibleRecords = if (showAllHistory) records else records.take(COLLAPSED_HISTORY_COUNT)
        if (records.size > COLLAPSED_HISTORY_COUNT) {
            b.toggleHistoryBtn.visibility = View.VISIBLE
            b.toggleHistoryBtn.text = if (showAllHistory) {
                "Show less"
            } else {
                "Show all (${records.size})"
            }
        } else {
            b.toggleHistoryBtn.visibility = View.GONE
        }

        val density = resources.displayMetrics.density
        val padV = (11 * density).toInt()
        val badgeSize = (30 * density).toInt()
        val dividerHeight = (1 * density).toInt().coerceAtLeast(1)

        val colorGold = ContextCompat.getColor(ctx, R.color.rune_gold_bright)
        val colorArcane = ContextCompat.getColor(ctx, R.color.rune_arcane_bright)
        val colorPrimary = ContextCompat.getColor(ctx, R.color.rune_text_primary)
        val colorMuted = ContextCompat.getColor(ctx, R.color.rune_text_muted)
        val colorHairline = 0x333A2F5C

        visibleRecords.forEachIndexed { index, record ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((2 * density).toInt(), padV, (2 * density).toInt(), padV)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val arrowBadge = TextView(ctx).apply {
                text = if (record.isOutgoing) "\u2191" else "\u2193"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(if (record.isOutgoing) colorGold else colorArcane)
                setBackgroundResource(
                    if (record.isOutgoing) R.drawable.bg_tile_icon_gold
                    else R.drawable.bg_tile_icon_arcane
                )
                layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                    marginEnd = (12 * density).toInt()
                }
            }

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val titleTv = TextView(ctx).apply {
                text = record.label
                textSize = 13f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(colorPrimary)
            }

            val detailTv = TextView(ctx).apply {
                text = record.detail
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(colorMuted)
            }

            textCol.addView(titleTv)
            textCol.addView(detailTv)

            val timeTv = TextView(ctx).apply {
                text = timeFormat.format(Date(record.timestampMs))
                textSize = 11f
                setTextColor(colorMuted)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (10 * density).toInt()
                }
            }

            row.addView(arrowBadge)
            row.addView(textCol)
            row.addView(timeTv)
            b.recentListContainer.addView(row)

            if (index < visibleRecords.size - 1) {
                val divider = View(ctx).apply {
                    setBackgroundColor(colorHairline)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dividerHeight
                    ).apply {
                        marginStart = badgeSize + (14 * density).toInt()
                    }
                }
                b.recentListContainer.addView(divider)
            }
        }
    }

    private fun showFeedback(message: String) {
        val b = _binding ?: return
        feedbackJob?.cancel()
        b.shareFeedbackText.text = message
        b.shareFeedbackText.visibility = View.VISIBLE
        feedbackJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(3000L)
            _binding?.shareFeedbackText?.visibility = View.GONE
        }
    }
}
