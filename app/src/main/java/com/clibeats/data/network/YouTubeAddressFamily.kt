@file:Suppress("ForbiddenImport", "TooManyFunctions")

package com.clibeats.data.network

import android.content.Context
import android.os.SystemClock
import com.clibeats.util.DiagnosticLogger
import okhttp3.Dns
import okhttp3.Interceptor
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Aligns YouTube API (`/player`, `/search`, `/browse`) and `googlevideo.com` media fetches onto
 * the same IP address family per network.
 *
 * `googlevideo.com` binds a stream URL to the IP address of the `/player` call that minted it.
 * On dual-stack Wi-Fi / 5G networks, OkHttp may send `/player` over IPv6 and `googlevideo.com`
 * over IPv4 (or vice versa), causing HTTP 403 on every client. Pinning YouTube hosts to IPv4 on
 * networks where a refusal proves a dual-stack split eliminates these 403s while leaving non-YouTube
 * hosts and healthy dual-stack networks untouched.
 */
object YouTubeAddressFamily {
    interface Store {
        fun read(): String?

        fun write(value: String)
    }

    @Volatile
    var networkKey: () -> String = { UNKNOWN_NETWORK }

    @Volatile
    var evictConnections: () -> Unit = {}

    const val UNKNOWN_NETWORK = "unknown"

    @Volatile
    private var store: Store? = null

    private val ipv4Networks = LinkedHashSet<String>()
    private val trials = HashSet<String>()
    private val noHelpAt = ConcurrentHashMap<String, Long>()

    fun install(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        install(
            object : Store {
                override fun read(): String? = prefs.getString(KEY_IPV4_NETWORKS, null)

                override fun write(value: String) {
                    prefs.edit().putString(KEY_IPV4_NETWORKS, value).apply()
                }
            },
        )
    }

    fun install(store: Store) {
        this.store = store
        val saved =
            runCatching { store.read() }.getOrNull().orEmpty()
                .lineSequence()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .toList()
        synchronized(this) { ipv4Networks.addAll(saved) }
    }

    fun ipv4Only(): Boolean {
        val key = networkKey()
        return synchronized(this) { key in ipv4Networks }
    }

    fun isYouTubeHost(host: String): Boolean {
        val normalized = host.lowercase()
        return YOUTUBE_DOMAINS.any { normalized == it || normalized.endsWith(".$it") }
    }

    val dns: Dns =
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                return addressesFor(hostname, Dns.SYSTEM.lookup(hostname))
            }
        }

    internal fun addressesFor(
        host: String,
        all: List<InetAddress>,
    ): List<InetAddress> {
        if (!isYouTubeHost(host) || !ipv4Only()) return all
        return all.filter { it is Inet4Address }.ifEmpty { all }
    }

    val connectGuard =
        Interceptor { chain ->
            try {
                chain.proceed(chain.request())
            } catch (e: ConnectException) {
                onConnectFailed(chain.request().url.host)
                throw e
            } catch (e: NoRouteToHostException) {
                onConnectFailed(chain.request().url.host)
                throw e
            }
        }

    /**
     * Starts an IPv4-only trial on the active network after a googlevideo/InnerTube 403 refusal.
     * Returns the trial network key (to pass to [endTrial]), or null if already pinned / cooled down.
     */
    @Suppress("ReturnCount")
    fun beginTrial(nowMs: Long = elapsedMs()): String? {
        val key = networkKey()
        noHelpAt[key]?.let { if (nowMs - it < TRIAL_COOLDOWN_MS) return null }
        synchronized(this) {
            if (key in ipv4Networks) return null
            ipv4Networks += key
            trials += key
        }
        runCatching { evictConnections() }
        DiagnosticLogger.logRecovery("YOUTUBE_IPV4_TRIAL", "net=${short(key)}")
        return key
    }

    fun endTrial(
        key: String,
        played: Boolean,
        nowMs: Long = elapsedMs(),
    ) {
        if (played) {
            val saved =
                synchronized(this) {
                    if (!trials.remove(key)) return
                    confirmed()
                }
            persist(saved)
            DiagnosticLogger.logRecovery("YOUTUBE_IPV4_CONFIRMED", "net=${short(key)}")
        } else {
            synchronized(this) {
                if (!trials.remove(key)) return
                ipv4Networks -= key
            }
            noHelpAt[key] = nowMs
            runCatching { evictConnections() }
            DiagnosticLogger.logRecovery("YOUTUBE_IPV4_REVERTED", "net=${short(key)}")
        }
    }

    private fun onConnectFailed(host: String) {
        if (!isYouTubeHost(host)) return
        val key = networkKey()
        val saved =
            synchronized(this) {
                if (key !in ipv4Networks) return
                ipv4Networks -= key
                trials -= key
                confirmed()
            }
        persist(saved)
        noHelpAt[key] = elapsedMs()
        DiagnosticLogger.logRecovery("YOUTUBE_IPV4_UNPINNED", "host=$host net=${short(key)}")
    }

    private fun confirmed(): String = (ipv4Networks - trials - UNKNOWN_NETWORK).joinToString("\n")

    private fun persist(joined: String) {
        val kept = joined.lines().filter(String::isNotEmpty).takeLast(MAX_REMEMBERED)
        runCatching { store?.write(kept.joinToString("\n")) }
    }

    private fun short(key: String) = key.hashCode().toUInt().toString(HEX_RADIX)

    private fun elapsedMs(): Long {
        return runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }
    }

    internal fun reset() {
        synchronized(this) {
            ipv4Networks.clear()
            trials.clear()
        }
        noHelpAt.clear()
        networkKey = { UNKNOWN_NETWORK }
        evictConnections = {}
        store = null
    }

    private const val PREFS_NAME = "clibeats_yt_net"
    private const val KEY_IPV4_NETWORKS = "ipv4_networks"
    private const val TRIAL_COOLDOWN_MS = 30 * 60 * 1000L
    private const val MAX_REMEMBERED = 16
    private const val HEX_RADIX = 16

    private val YOUTUBE_DOMAINS =
        listOf(
            "googlevideo.com",
            "youtube.com",
            "youtubei.googleapis.com",
            "youtube-nocookie.com",
        )
}
