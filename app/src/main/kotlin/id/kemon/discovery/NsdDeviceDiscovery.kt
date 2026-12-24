package id.kemon.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/**
 * Android adapter for the DNS-SD side of FR-01. It browses `_kemon._tcp` and
 * resolves each instance to read the non-sensitive TXT payload.
 *
 * Discovery never opens a Pairing Attempt and grants no input rights; it only
 * feeds the device list.
 */
class NsdDeviceDiscovery(context: Context) {
    private val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var started = false

    private var onFound: ((DiscoveredPc) -> Unit)? = null
    private var onLost: ((String) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    fun start(
        onFound: (DiscoveredPc) -> Unit,
        onLost: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (started) return
        this.onFound = onFound
        this.onLost = onLost
        this.onError = onError
        startListeners()
    }

    /**
     * Issue #19: the A2 Retry action — restart browsing so a PC that started
     * after this screen opened appears without relaunching the app. Keeps the
     * current listeners. Works from the start-failure state too
     * ([onStartDiscoveryFailed] clears [started]): Retry is exactly for when
     * the first start failed. A no-op only before the first [start]/[stop]
     * cycle has installed listeners.
     */
    fun restart() {
        if (onFound == null) return
        try {
            @Suppress("DEPRECATION")
            manager.stopServiceDiscovery(discoveryListener)
        } catch (_: IllegalArgumentException) {
            // Discovery had not actually started; restart it below regardless.
        }
        pending.clear()
        started = false
        startListeners()
    }

    private fun startListeners() {
        @Suppress("DEPRECATION") // The API 35+ overload needs API 35; minSdk is 26.
        manager.discoverServices(
            DiscoveryProtocol.SERVICE_TYPE,
            NsdManager.PROTOCOL_DNS_SD,
            discoveryListener,
        )
        started = true
    }

    fun stop() {
        if (!started) return
        started = false
        pending.clear()
        try {
            @Suppress("DEPRECATION")
            manager.stopServiceDiscovery(discoveryListener)
        } catch (_: IllegalArgumentException) {
            // Discovery had not actually started (e.g. start failed).
        }
        onFound = null
        onLost = null
        onError = null
    }

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) = Unit

        override fun onServiceFound(service: NsdServiceInfo) {
            pending.addLast(service)
            resolveNext()
        }

        override fun onServiceLost(service: NsdServiceInfo) {
            pending.removeIf { it.serviceName == service.serviceName }
            onLost?.invoke(service.serviceName)
        }

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            started = false
            onError?.invoke("Could not start discovery (error $errorCode)")
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            onError?.invoke("Could not stop discovery (error $errorCode)")
        }
    }

    private val resolveListener = object : NsdManager.ResolveListener {
        override fun onResolveFailed(service: NsdServiceInfo, errorCode: Int) {
            onError?.invoke("Could not resolve ${service.serviceName} (error $errorCode)")
            resolveFinished()
        }

        override fun onServiceResolved(service: NsdServiceInfo) {
            @Suppress("DEPRECATION") // hostAddresses is API 34+; minSdk is 26.
            val host = service.host?.hostAddress
            if (host != null) {
                @Suppress("DEPRECATION") // attributes still works on API 36; txtRecords is 34+.
                val pc = DiscoveredPcParser.parse(service.serviceName, host, service.attributes)
                if (pc != null) {
                    onFound?.invoke(pc)
                } else {
                    onError?.invoke("Ignored ${service.serviceName}: incompatible advertisement")
                }
            }
            resolveFinished()
        }
    }

    /** Android resolves only one service at a time, so queue the rest. */
    private fun resolveNext() {
        if (resolving || !started) return
        val next = pending.removeFirstOrNull() ?: return
        resolving = true
        try {
            @Suppress("DEPRECATION")
            manager.resolveService(next, resolveListener)
        } catch (_: IllegalArgumentException) {
            resolving = false
        }
    }

    private fun resolveFinished() {
        resolving = false
        resolveNext()
    }
}
