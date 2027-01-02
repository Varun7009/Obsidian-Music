package com.varun.obsidian.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.varun.obsidian.core.utils.ObsidianLog
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Stable, privacy-preserving key identifying the active network route
 * (hashed transport + carrier MCC/MNC or gateway/DNS/domains) so DNS caches
 * and YouTube client/cooldown state follow the real network instead of only
 * ephemeral [Network.networkHandle] values.
 */
object AndroidNetworkKey {

    private const val TAG = "AndroidNetworkKey"
    const val UNKNOWN = "unknown"

    @Volatile
    private var installed = false

    @Volatile
    private var currentKey: String = UNKNOWN

    @Volatile
    private var lastKnownKey: String = UNKNOWN

    @Volatile
    private var onKeyChangedListener: ((previous: String, next: String) -> Unit)? = null

    private val routeChangeListeners = CopyOnWriteArraySet<() -> Unit>()

    fun addRouteChangeListener(listener: () -> Unit) {
        routeChangeListeners.add(listener)
    }

    fun removeRouteChangeListener(listener: () -> Unit) {
        routeChangeListeners.remove(listener)
    }

    /**
     * Runs the single centralized network-route reset handler installed by the app
     * plus any lifecycle-bound secondary listeners (e.g. playback retry state).
     * Returns true if the centralized app handler was installed and invoked.
     */
    fun dispatchRouteChanged(
        previous: String = lastKnownKey,
        next: String = currentKey,
    ): Boolean {
        val primary = onKeyChangedListener
        primary?.invoke(previous, next)
        for (listener in routeChangeListeners) {
            runCatching { listener() }
        }
        return primary != null
    }

    fun current(): String = currentKey

    fun install(
        context: Context,
        onNetworkChanged: ((previous: String, next: String) -> Unit)? = null,
    ) {
        onKeyChangedListener = onNetworkChanged
        if (installed) return
        synchronized(this) {
            if (installed) return
            val app = context.applicationContext
            val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val telephony = app.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var caps: NetworkCapabilities? = null
                private var link: LinkProperties? = null

                override fun onAvailable(network: Network) = synchronized(this) {
                    caps = null
                    link = null
                    updateKey(UNKNOWN)
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                    synchronized(this) {
                        caps = capabilities
                        publish()
                    }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                    synchronized(this) {
                        link = linkProperties
                        publish()
                    }

                override fun onLost(network: Network) = synchronized(this) {
                    caps = null
                    link = null
                    updateKey(UNKNOWN)
                }

                private fun publish() {
                    val c = caps ?: return
                    val l = link ?: return
                    val next = runCatching { computeKey(c, l, telephony) }.getOrDefault(UNKNOWN)
                    updateKey(next)
                }
            }
            if (runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess) {
                installed = true
                ObsidianLog.d(TAG, "Installed default network key callback")
            }
        }
    }

    internal fun updateKey(next: String) {
        val prev = currentKey
        if (prev == next) return
        currentKey = next
        if (next != UNKNOWN) {
            val previousRoute = lastKnownKey
            lastKnownKey = next
            if (previousRoute != UNKNOWN && previousRoute != next) {
                dispatchRouteChanged(previousRoute, next)
            }
        }
    }

    internal fun hashIdentity(
        transport: String,
        carrierOperator: String?,
        gateways: List<String>,
        dnsServers: List<String>,
        domains: String?,
    ): String {
        val detail = if (transport == "cell" && !carrierOperator.isNullOrBlank()) {
            carrierOperator.trim()
        } else {
            val gw = gateways.filter { it.isNotBlank() }.sorted().joinToString(",")
            val dns = dnsServers.filter { it.isNotBlank() }.sorted().joinToString(",")
            "gw=$gw;dns=$dns;domains=${domains.orEmpty().trim()}"
        }
        val raw = "$transport|$detail"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun computeKey(
        caps: NetworkCapabilities,
        link: LinkProperties,
        telephony: TelephonyManager?,
    ): String {
        val transport = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
            else -> "other"
        }
        val operator = if (transport == "cell") carrierOperator(telephony) else null
        val gateways = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway?.hostAddress }
        val dns = link.dnsServers.mapNotNull { it.hostAddress }
        return hashIdentity(transport, operator, gateways, dns, link.domains)
    }

    private fun carrierOperator(telephony: TelephonyManager?): String? {
        telephony ?: return null
        val forData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val dataSim = SubscriptionManager.getDefaultDataSubscriptionId()
            if (dataSim != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                runCatching { telephony.createForSubscriptionId(dataSim) }.getOrNull()
            } else null
        } else null
        return (forData ?: telephony).networkOperator?.takeIf { it.isNotBlank() }
    }

    internal fun setListenerForTest(listener: ((previous: String, next: String) -> Unit)?) {
        onKeyChangedListener = listener
    }

    internal fun resetForTest() {
        currentKey = UNKNOWN
        lastKnownKey = UNKNOWN
        onKeyChangedListener = null
        routeChangeListeners.clear()
    }
}
