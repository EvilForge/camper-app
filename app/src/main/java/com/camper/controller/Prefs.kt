package com.camper.controller

import android.content.Context

/** Small app-private settings store (backup is disabled in the manifest, so the key is not copied off the phone). */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("camper", Context.MODE_PRIVATE)

    fun address(c: Context): String? = sp(c).getString("address", null)
    fun setAddress(c: Context, address: String?) {
        sp(c).edit().putString("address", address).apply()
    }

    fun keyHex(c: Context): String? = sp(c).getString("key", null)
    fun setKeyHex(c: Context, hex: String?) {
        sp(c).edit().putString("key", hex).apply()
    }

    /** The 16-byte write key, or null if none is saved or it is malformed. */
    fun key(c: Context): ByteArray? =
        keyHex(c)?.let { Protocol.hexToBytes(it) }?.takeIf { it.size == 16 }

    fun serviceEnabled(c: Context): Boolean = sp(c).getBoolean("enabled", false)
    fun setServiceEnabled(c: Context, on: Boolean) {
        sp(c).edit().putBoolean("enabled", on).apply()
    }
}
