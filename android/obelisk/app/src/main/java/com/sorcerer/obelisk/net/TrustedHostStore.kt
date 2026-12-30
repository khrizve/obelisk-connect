package com.sorcerer.obelisk.net

import android.content.Context

data class TrustedHost(
    val ip: String,
    val port: Int,
    val name: String,
    val pairKey: String
)

object TrustedHostStore {
    private const val PREFS = "obelisk_trusted_host"
    private const val KEY_IP = "ip"
    private const val KEY_PORT = "port"
    private const val KEY_NAME = "name"
    private const val KEY_PAIR_KEY = "pair_key"

    fun get(context: Context): TrustedHost? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ip = prefs.getString(KEY_IP, null)?.takeIf { it.isNotBlank() } ?: return null
        val pairKey = prefs.getString(KEY_PAIR_KEY, null)?.takeIf { it.isNotBlank() } ?: return null
        val port = prefs.getInt(KEY_PORT, 53211)
        val name = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: "Obelisk PC"
        return TrustedHost(ip = ip, port = port, name = name, pairKey = pairKey)
    }

    fun save(context: Context, host: TrustedHost) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IP, host.ip)
            .putInt(KEY_PORT, host.port)
            .putString(KEY_NAME, host.name)
            .putString(KEY_PAIR_KEY, host.pairKey)
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}
