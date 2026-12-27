package com.fahad.offlineagent.agent

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Live phone connectivity, checked per request (not just at chat start) and
 * sent to the model in its system prompt as `NETWORK: ONLINE` / `NETWORK: OFFLINE`.
 * A local model cannot know whether the phone has internet on its own.
 *
 * `VALIDATED` means Android actually reached the internet through this network,
 * so captive portals / connected-without-internet Wi-Fi are treated as offline.
 */
internal object NetworkStatus {

    fun isOnline(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun line(online: Boolean): String = "NETWORK: ${if (online) "ONLINE" else "OFFLINE"}"

    /** Appends the current connectivity status to the base system prompt. */
    fun withStatus(basePrompt: String, context: Context): String =
        withStatus(basePrompt, isOnline(context))

    fun withStatus(basePrompt: String, online: Boolean): String =
        basePrompt.trimEnd() + "\n\n" + line(online)
}
