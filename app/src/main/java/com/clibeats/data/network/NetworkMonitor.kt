package com.clibeats.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.clibeats.util.DiagnosticLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NetworkMonitor internal constructor(
    context: Context,
    private val capabilityCheck: (NetworkCapabilities) -> Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        context = context,
        capabilityCheck = { caps ->
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        },
    )

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val state = ValidatedConnection(initialNetwork())
    val isOnline = state.online
    val connections = state.generation

    init {
        // Follow the default network: "online" means the system has verified that the internet
        // actually works (VALIDATED), so captive portals and Wi-Fi without internet count as offline.
        connectivityManager.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    val usable = capabilityCheck(capabilities)
                    if (state.changed(network, usable)) {
                        DiagnosticLogger.logNetworkTransition(
                            generation = state.generation.value,
                            online = state.online.value,
                            reason = if (usable) "validated" else "unvalidated",
                        )
                    }
                }

                override fun onLost(network: Network) {
                    if (state.lost(network)) {
                        DiagnosticLogger.logNetworkTransition(
                            generation = state.generation.value,
                            online = state.online.value,
                            reason = "lost",
                        )
                    }
                }
            },
        )
    }

    /** Reconciles against the system's current active default network (e.g. after returning from Doze/background). */
    fun refreshActiveNetwork() {
        val current = initialNetwork()
        val transitioned =
            if (current != null) {
                state.changed(current, usable = true)
            } else {
                state.clearIfActive()
            }
        if (transitioned) {
            DiagnosticLogger.logNetworkTransition(
                generation = state.generation.value,
                online = state.online.value,
                reason = "refresh",
            )
        }
    }

    /** Stable identifier for the active default network, used by [YouTubeAddressFamily] per-network pinning. */
    fun activeNetworkKey(): String =
        runCatching {
            val network = connectivityManager.activeNetwork ?: return@runCatching OFFLINE_KEY
            val caps = connectivityManager.getNetworkCapabilities(network) ?: return@runCatching OFFLINE_KEY
            val transport =
                when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                    else -> "other"
                }
            "$transport:$network"
        }.getOrDefault(YouTubeAddressFamily.UNKNOWN_NETWORK)

    private fun initialNetwork(): Network? {
        val activeNetwork = connectivityManager.activeNetwork
        val capabilities = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
        return activeNetwork.takeIf { capabilities?.let(capabilityCheck) == true }
    }

    private companion object {
        const val OFFLINE_KEY = "offline"
    }
}

/**
 * Tracks the currently validated default network and increments [generation] on every real
 * transition to a validated network (including Mobile -> Wi-Fi or Wi-Fi A -> Wi-Fi B handoffs).
 * Trailing non-usable capability updates from a previously replaced network are ignored so they
 * never falsely mark a newly validated replacement network offline.
 */
internal class ValidatedConnection<T : Any>(initial: T?) {
    private val lock = Any()
    private var validated: T? = initial
    private val available = MutableStateFlow(initial != null)
    private val count = MutableStateFlow(0L)
    val online: StateFlow<Boolean> = available.asStateFlow()
    val generation: StateFlow<Long> = count.asStateFlow()

    fun changed(
        network: T,
        usable: Boolean,
    ): Boolean =
        synchronized(lock) {
            if (!usable) {
                if (validated == null || network == validated) {
                    val wasOnline = available.value
                    validated = null
                    available.value = false
                    wasOnline
                } else {
                    false
                }
            } else if (network != validated) {
                validated = network
                available.value = true
                count.value += 1
                true
            } else {
                false
            }
        }

    fun lost(network: T): Boolean =
        synchronized(lock) {
            if (network == validated) {
                validated = null
                available.value = false
                true
            } else {
                false
            }
        }

    fun clearIfActive(): Boolean =
        synchronized(lock) {
            if (validated != null || available.value) {
                validated = null
                available.value = false
                true
            } else {
                false
            }
        }
}
