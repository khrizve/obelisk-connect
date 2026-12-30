package com.sorcerer.obelisk.notif

import android.content.Context

/**
 * An empty allow-set means "forward everything" (the default, so the
 * feature is opt-in to filter rather than opt-in to see anything at all).
 * Once the user picks at least one app, only those apps' notifications
 * are forwarded.
 */
object NotificationFilterStore {
    private const val PREFS = "obelisk_notif_filter"
    private const val KEY_ALLOWED = "allowed_packages"
    private const val KEY_FILTER_ACTIVE = "filter_active"

    fun isForwardAll(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.contains(KEY_FILTER_ACTIVE)) {
            !prefs.getBoolean(KEY_FILTER_ACTIVE, false)
        } else {
            getAllowed(context).isEmpty()
        }
    }

    fun setForwardAll(context: Context, forwardAll: Boolean) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (forwardAll) {
            editor.putBoolean(KEY_FILTER_ACTIVE, false)
                .putStringSet(KEY_ALLOWED, emptySet())
        } else {
            editor.putBoolean(KEY_FILTER_ACTIVE, true)
        }
        editor.apply()
    }

    fun getAllowed(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_ALLOWED, emptySet())?.toSet() ?: emptySet()
    }

    fun setAllowed(context: Context, packages: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_ALLOWED, packages.toSet())
            .putBoolean(KEY_FILTER_ACTIVE, packages.isNotEmpty())
            .apply()
    }

    fun setCustomAllowed(context: Context, packages: Set<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_ALLOWED, packages.toSet())
            .putBoolean(KEY_FILTER_ACTIVE, true)
            .apply()
    }

    fun isAllowed(context: Context, packageName: String): Boolean {
        if (isForwardAll(context)) return true
        return getAllowed(context).contains(packageName)
    }
}