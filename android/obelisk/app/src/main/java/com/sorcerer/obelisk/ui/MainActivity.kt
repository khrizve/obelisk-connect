package com.sorcerer.obelisk.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.sorcerer.obelisk.LinkStatus
import com.sorcerer.obelisk.ObeliskState
import com.sorcerer.obelisk.R
import com.sorcerer.obelisk.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG_LINK = "tab_link"
        private const val TAG_SHARE = "tab_share"
        private const val TAG_WHISPERS = "tab_whispers"
        private const val TAG_RITES = "tab_rites"
        private const val KEY_ACTIVE_TAB = "active_tab_id"
    }

    private lateinit var binding: ActivityMainBinding
    private var activeTabId: Int = R.id.nav_link

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()

        activeTabId = savedInstanceState?.getInt(KEY_ACTIVE_TAB, R.id.nav_link) ?: R.id.nav_link
        ensureInitialFragments()

        binding.navLink.setOnClickListener { selectTab(R.id.nav_link) }
        binding.navShare.setOnClickListener { selectTab(R.id.nav_share) }
        binding.navWhispers.setOnClickListener { selectTab(R.id.nav_whispers) }
        binding.navRites.setOnClickListener { selectTab(R.id.nav_rites) }

        showFragmentForTab(activeTabId)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ObeliskState.status.collect { status ->
                        updateLinkBadge(status == LinkStatus.CONNECTED)
                    }
                }
                launch {
                    ObeliskState.transferProgress.collect { progress ->
                        binding.navShareBadge.visibility =
                            if (progress != null) View.VISIBLE else View.GONE
                    }
                }
            }
        }

        refreshNavBadges()
    }

    override fun onStart() {
        super.onStart()
        ObeliskState.isAppInForeground = true
    }

    override fun onStop() {
        ObeliskState.isAppInForeground = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshNavBadges()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(KEY_ACTIVE_TAB, activeTabId)
        super.onSaveInstanceState(outState)
    }

    fun selectTab(itemId: Int) {
        showFragmentForTab(itemId)
    }

    fun refreshNavBadges() {
        val missing = PermissionChecks.missingRitesCount(this)
        binding.navRitesBadge.visibility = if (missing > 0) View.VISIBLE else View.GONE
    }

    private fun updateLinkBadge(connected: Boolean) {
        binding.navLinkBadge.visibility = if (connected) View.VISIBLE else View.GONE
    }

    private fun applySystemBarInsets() {
        val navLp = binding.bottomNavCard.layoutParams as ViewGroup.MarginLayoutParams
        val baseLeft = navLp.leftMargin
        val baseRight = navLp.rightMargin
        val baseBottom = navLp.bottomMargin
        val baseTopPadding = binding.fragmentContainer.paddingTop

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.fragmentContainer.updatePadding(top = baseTopPadding + insets.top)
            binding.bottomNavCard.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = baseLeft + insets.left
                rightMargin = baseRight + insets.right
                bottomMargin = baseBottom + insets.bottom
            }
            windowInsets
        }
    }

    private fun ensureInitialFragments() {
        val fm = supportFragmentManager
        if (fm.findFragmentByTag(TAG_LINK) != null) return

        val link = LinkFragment()
        val share = ShareFragment()
        val whispers = WhispersFragment()
        val rites = RitesFragment()

        fm.beginTransaction()
            .add(R.id.fragmentContainer, link, TAG_LINK)
            .add(R.id.fragmentContainer, share, TAG_SHARE)
            .add(R.id.fragmentContainer, whispers, TAG_WHISPERS)
            .add(R.id.fragmentContainer, rites, TAG_RITES)
            .hide(share)
            .hide(whispers)
            .hide(rites)
            .commitNow()
    }

    private fun showFragmentForTab(itemId: Int) {
        val fm = supportFragmentManager
        val link = fm.findFragmentByTag(TAG_LINK) ?: return
        val share = fm.findFragmentByTag(TAG_SHARE) ?: return
        val whispers = fm.findFragmentByTag(TAG_WHISPERS) ?: return
        val rites = fm.findFragmentByTag(TAG_RITES) ?: return

        val target: Fragment = when (itemId) {
            R.id.nav_share -> share
            R.id.nav_whispers -> whispers
            R.id.nav_rites -> rites
            else -> link
        }
        activeTabId = when (itemId) {
            R.id.nav_share -> R.id.nav_share
            R.id.nav_whispers -> R.id.nav_whispers
            R.id.nav_rites -> R.id.nav_rites
            else -> R.id.nav_link
        }

        fm.beginTransaction().apply {
            listOf(link, share, whispers, rites).forEach { fragment ->
                if (fragment === target) show(fragment) else hide(fragment)
            }
        }.commit()

        updateTabVisuals(activeTabId)
    }

    private fun updateTabVisuals(selectedId: Int) {
        val activeColor = ContextCompat.getColor(this, R.color.rune_gold_bright)
        val inactiveColor = ContextCompat.getColor(this, R.color.rune_text_muted)

        applyTabState(
            binding.navLink,
            binding.navLinkIcon,
            binding.navLinkLabel,
            selectedId == R.id.nav_link,
            activeColor,
            inactiveColor
        )
        applyTabState(
            binding.navShare,
            binding.navShareIcon,
            binding.navShareLabel,
            selectedId == R.id.nav_share,
            activeColor,
            inactiveColor
        )
        applyTabState(
            binding.navWhispers,
            binding.navWhispersIcon,
            binding.navWhispersLabel,
            selectedId == R.id.nav_whispers,
            activeColor,
            inactiveColor
        )
        applyTabState(
            binding.navRites,
            binding.navRitesIcon,
            binding.navRitesLabel,
            selectedId == R.id.nav_rites,
            activeColor,
            inactiveColor
        )
    }

    private fun applyTabState(
        tab: View,
        icon: ImageView,
        label: TextView,
        selected: Boolean,
        activeColor: Int,
        inactiveColor: Int
    ) {
        tab.isSelected = selected
        val color = if (selected) activeColor else inactiveColor
        ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(color))
        label.setTextColor(color)
        label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }
}
