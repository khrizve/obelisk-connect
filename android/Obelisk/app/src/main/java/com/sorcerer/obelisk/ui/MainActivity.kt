package com.sorcerer.obelisk.ui

import android.os.Bundle
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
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

        binding.bottomNav.setOnItemSelectedListener { item ->
            showFragmentForTab(item.itemId)
            true
        }

        if (binding.bottomNav.selectedItemId != activeTabId) {
            binding.bottomNav.selectedItemId = activeTabId
        } else {
            showFragmentForTab(activeTabId)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ObeliskState.status.collect { status ->
                    updateLinkBadge(status == LinkStatus.CONNECTED)
                }
            }
        }

        refreshNavBadges()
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
        if (binding.bottomNav.selectedItemId != itemId) {
            binding.bottomNav.selectedItemId = itemId
        } else {
            showFragmentForTab(itemId)
        }
    }

    fun refreshNavBadges() {
        val missing = PermissionChecks.missingRitesCount(this)
        val badge = if (missing > 0) {
            binding.bottomNav.getOrCreateBadge(R.id.nav_rites).apply {
                backgroundColor = ContextCompat.getColor(this@MainActivity, R.color.rune_blood)
                clearNumber()
                isVisible = true
            }
        } else {
            binding.bottomNav.getBadge(R.id.nav_rites)?.let { it.isVisible = false }
            null
        }
        badge?.verticalOffset = (4 * resources.displayMetrics.density).toInt()
    }

    private fun updateLinkBadge(connected: Boolean) {
        if (connected) {
            binding.bottomNav.getOrCreateBadge(R.id.nav_link).apply {
                backgroundColor = ContextCompat.getColor(this@MainActivity, R.color.rune_success)
                clearNumber()
                verticalOffset = (4 * resources.displayMetrics.density).toInt()
                isVisible = true
            }
        } else {
            binding.bottomNav.getBadge(R.id.nav_link)?.isVisible = false
        }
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
        val whispers = WhispersFragment()
        val rites = RitesFragment()

        fm.beginTransaction()
            .add(R.id.fragmentContainer, link, TAG_LINK)
            .add(R.id.fragmentContainer, whispers, TAG_WHISPERS)
            .add(R.id.fragmentContainer, rites, TAG_RITES)
            .hide(whispers)
            .hide(rites)
            .commitNow()
    }

    private fun showFragmentForTab(itemId: Int) {
        val fm = supportFragmentManager
        val link = fm.findFragmentByTag(TAG_LINK) ?: return
        val whispers = fm.findFragmentByTag(TAG_WHISPERS) ?: return
        val rites = fm.findFragmentByTag(TAG_RITES) ?: return

        val target: Fragment = when (itemId) {
            R.id.nav_whispers -> whispers
            R.id.nav_rites -> rites
            else -> link
        }
        activeTabId = when (itemId) {
            R.id.nav_whispers -> R.id.nav_whispers
            R.id.nav_rites -> R.id.nav_rites
            else -> R.id.nav_link
        }

        fm.beginTransaction().apply {
            listOf(link, whispers, rites).forEach { fragment ->
                if (fragment === target) show(fragment) else hide(fragment)
            }
        }.commit()
    }
}
