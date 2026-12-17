package com.altomedia.adon

import android.content.Context
import androidx.core.content.edit
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    var port: Int
        get() = sp.getInt("port", 8080)
        set(v) = sp.edit { putInt("port", v) }

    var enabled: Boolean
        get() = sp.getBoolean("enabled", true)
        set(v) = sp.edit { putBoolean("enabled", v) }

    val pin: String
        get() = sp.getString("pin", null) ?: newPin()

    /** Stable random token so media links work without exposing the PIN. */
    val mediaToken: String
        get() = sp.getString("media_token", null) ?: buildString {
            repeat(32) { append("0123456789abcdef"[Random.nextInt(16)]) }
        }.also { sp.edit { putString("media_token", it) } }

    fun newPin(): String {
        val p = Random.nextInt(100000, 1000000).toString()
        sp.edit { putString("pin", p) }
        return p
    }

    companion object {
        /** LAN IPv4 addresses (Wi-Fi, hotspot, USB tethering...) */
        fun localIps(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress ?: "" }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) { emptyList() }
    }
}
