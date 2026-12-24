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
 *
 * The lifecycle (start/restart/stop, fresh-listener-per-start, error
 * routing) lives in [NsdDiscoveryController] (issue #19 AC5); this class is
 * only the platform port. The controller hands the port an opaque token; the
 * port wraps each token in a NEW [NsdManager.DiscoveryListener] before
 * registering it, so a restart never re-registers the instance whose async
 * stop is still in flight — the "listener already in use" crash Retry hit
 * on-device. Resolve calls take the same care: a fresh resolve listener per
 * call, failures routed to onError / the queue instead of crashing.
 */
class NsdDeviceDiscovery(context: Context) {
    private val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    private var onFound: ((DiscoveredPc) -> Unit)? = null
    private var onLost: ((String) -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    /** Token -> the platform listener registered for that start. */
    private val liveListeners = HashMap<Any, NsdManager.DiscoveryListener>()

    private val port = AndroidNsdPort()

    private val controller = NsdDiscoveryController(
        port = port,
        onFound = { pc -> onFound?.invoke(pc) },
        onLost = { instanceId -> onLost?.invoke(instanceId) },
        onError = { message -> onError?.invoke(message) },
    )

    private inner class AndroidNsdPort : NsdDiscoveryPort {
        override fun discoverServices(listener: Any) {
            // Fresh platform listener per start: the token differs every
            // time (controller rule), and so does this instance, so the
            // async-stop collision cannot occur.
            val platformListener = newDiscoveryListener()
            liveListeners[listener] = platformListener
            @Suppress("DEPRECATION") // The API 35+ overload needs API 35; minSdk is 26.
            manager.discoverServices(
                DiscoveryProtocol.SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                platformListener,
            )
        }

        override fun stopServiceDiscovery(listener: Any) {
            val platformListener = liveListeners.remove(listener) ?: return
            @Suppress("DEPRECATION")
            manager.stopServiceDiscovery(platformListener)
        }

        override fun resolveService(listener: Any) {
            val request = listener as ResolveRequest
            @Suppress("DEPRECATION") // The API 34+ overload needs API 34; minSdk is 26.
            manager.resolveService(request.service, request.resolveListener)
        }
    }

    /** One resolve call: the service plus its own fresh resolve listener. */
    private inner class ResolveRequest(val service: NsdServiceInfo) {
        val resolveListener = object : NsdManager.ResolveListener {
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
    }

    fun start(
        onFound: (DiscoveredPc) -> Unit,
        onLost: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        this.onFound = onFound
        this.onLost = onLost
        this.onError = onError
        controller.start()
    }

    /**
     * Issue #19: the A2 Retry action — restart browsing so a PC that started
     * after this screen opened appears without relaunching the app. The
     * controller stops the old browse and the port registers a fresh
     * listener instance, so the async-stop collision cannot occur, and a
     * discover failure routes to [onError] instead of crashing.
     */
    fun restart() {
        controller.restart()
    }

    fun stop() {
        controller.stop()
        pending.clear()
        liveListeners.clear()
        onFound = null
        onLost = null
        onError = null
    }

    private fun newDiscoveryListener(): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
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
                controller.onStartDiscoveryFailed(errorCode)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                onError?.invoke("Could not stop discovery (error $errorCode)")
            }
        }

    /** Android resolves only one service at a time, so queue the rest. */
    private fun resolveNext() {
        if (resolving || !controller.isStarted) return
        val next = pending.removeFirstOrNull() ?: return
        resolving = true
        try {
            // Fresh resolve listener per call (see ResolveRequest): reusing
            // one instance after its resolve finished is the same class of
            // bug as the discovery-listener collision above.
            port.resolveService(ResolveRequest(next))
        } catch (_: Exception) {
            resolving = false
        }
    }

    private fun resolveFinished() {
        resolving = false
        resolveNext()
    }
}
