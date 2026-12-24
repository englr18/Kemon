package id.kemon.discovery

/**
 * Android adapter boundary for FR-01 discovery (issue #19 AC5 crash fix).
 *
 * [listener] is an opaque token the controller allocates fresh per start;
 * the Android implementation casts it back to the real
 * `NsdManager.DiscoveryListener`. A fresh instance per start matters: NSD
 * stop is asynchronous, so re-registering the same listener immediately
 * throws "listener already in use" (the crash Retry hit on-device).
 */
interface NsdDiscoveryPort {
    fun discoverServices(listener: Any)
    fun stopServiceDiscovery(listener: Any)
    fun resolveService(listener: Any)
}

/**
 * Pure lifecycle controller for discovery, JVM-testable behind
 * [NsdDiscoveryPort].
 *
 * The rule that fixes the crash: every start allocates a NEW listener
 * token. A restart stopped the previous browse and registered a different
 * instance, so the platform's still-registered old listener never collides
 * with the new registration. A throwing `discoverServices` is caught and
 * routed to [onError] — Retry must never crash the app. A start failure
 * (thrown, or reported via [onStartDiscoveryFailed]) leaves the controller
 * stopped but restartable, which is exactly the AC5 sequence.
 */
class NsdDiscoveryController(
    private val port: NsdDiscoveryPort,
    private val onFound: (DiscoveredPc) -> Unit,
    private val onLost: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    var isStarted: Boolean = false
        private set

    private var currentListener: Any? = null
    private var everStarted = false

    fun start() {
        if (isStarted) return
        everStarted = true
        val listener = Any()
        currentListener = listener
        try {
            port.discoverServices(listener)
            isStarted = true
        } catch (error: Exception) {
            isStarted = false
            onError("Could not start discovery (${error.message ?: "error"})")
        }
    }

    /**
     * The A2 Retry action: stop the current browse (if any) and start a
     * fresh one with a new listener token. Works after a successful start
     * AND after a start failure; a no-op only before the first [start].
     */
    fun restart() {
        if (!everStarted) return
        currentListener?.let { listener ->
            runCatching { port.stopServiceDiscovery(listener) }
        }
        currentListener = null
        isStarted = false
        start()
    }

    /** Terminal stop for the screen's lifetime; blocks further restarts. */
    fun stop() {
        currentListener?.let { listener ->
            runCatching { port.stopServiceDiscovery(listener) }
        }
        currentListener = null
        isStarted = false
        everStarted = false
    }

    /** Platform-reported start failure: stopped but restartable. */
    fun onStartDiscoveryFailed(errorCode: Int) {
        isStarted = false
        onError("Could not start discovery (error $errorCode)")
    }
}
