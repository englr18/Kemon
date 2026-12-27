package id.kemon.session

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import id.kemon.discovery.DiscoveredPc
import id.kemon.discovery.NsdDeviceDiscovery
import id.kemon.discovery.PcDisplay
import id.kemon.input.InputTransport
import id.kemon.input.MOVEMENT_PORT_OFFSET
import id.kemon.input.SessionInputTransport
import id.kemon.input.UdpMovementSender
import id.kemon.pairing.DeviceIdentity
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.pairing.idHexString
import id.kemon.pairing.TlsControlChannel
import id.kemon.pairing.phoneDisplayName
import id.kemon.settings.SharedPreferencesSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * UX-SPEC section 2 (Q3): exactly three visible states on the Phone.
 * Reconnecting is a single yellow state with indefinite background
 * auto-retry and no terminal timeout; Disconnected appears only after an
 * explicit Disconnect/Stop (see [SessionSuppression]), preemption, or when
 * no Paired Device exists.
 */
enum class SessionStatus { Connected, Reconnecting, Disconnected }

/**
 * FR-04: a foreground service that owns the reconnect loop for the
 * last-used Paired Device, so a Wi-Fi drop or screen-off is survived while
 * the app is open. Started from the UI when paired devices exist; the
 * notification makes the Session visible (SPEC section 8).
 *
 * Reconnect targets the cached last-known address first and re-resolves the
 * PC through mDNS on failure ([Reconnector]); neither path opens a Pairing
 * Attempt. The service retries with a backoff until the PC answers or the
 * user stops it, and guides the user to exclude Kemon from battery
 * optimization (see the banner in the device list).
 */
class SessionService : Service() {
    private var scope: CoroutineScope? = null
    private var loopLaunched = false

    /** Explicit Connect target from a Paired-row tap / A3 (issue #19 review fix). */
    @Volatile private var explicitTargetIdHex: String? = null
    private lateinit var store: SharedPreferencesPairedDeviceStore
    private lateinit var identity: DeviceIdentity
    private lateinit var settings: SharedPreferencesSettingsStore
    private lateinit var suppression: SharedPreferencesSessionSuppression

    override fun onCreate() {
        super.onCreate()
        store = SharedPreferencesPairedDeviceStore(this)
        identity = DeviceIdentity.loadOrCreate(this, phoneDisplayName())
        settings = SharedPreferencesSettingsStore(this)
        suppression = SharedPreferencesSessionSuppression(this)
        SessionNotifications.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_INTERNAL) {
            stopSession(suppressed = false)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            // UX-SPEC section 2 (Q4): the notification Stop has identical
            // semantics to the in-app Disconnect — it sticks (suppression)
            // until an explicit Connect.
            stopSession(suppressed = true)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START) {
            // Issue #19 review fix: a Paired-row tap / A3 manual connect names
            // its PC; the loop then targets that device, not the last-used
            // one. Absent (launch, header overflow), the loop keeps FR-04.
            explicitTargetIdHex = intent.getStringExtra(EXTRA_TARGET_ID_HEX)
            // Issue #24: seed the in-memory reason from the persisted
            // suppression (cold relaunch never starts this service, so
            // Devices reads the persisted reason at composition instead).
            _disconnectedReason.value = suppression.disconnectedReason
            // Every start path funnels here (launch, explicit Connect, the
            // header overflow / Paired-row tickets). A start must never run
            // while suppressed unless it is itself the explicit Connect that
            // clears the suppression — [connect] does that before starting.
            // The start arrived via startForegroundService, so the service
            // must call startForeground before stopping itself (C3).
            if (suppression.isExplicitlyDisconnected) {
                startForegroundWith(
                    SessionNotifications.build(
                        this,
                        SessionStatus.Disconnected,
                        connectedPcName = null,
                    ),
                )
                setStatus(SessionStatus.Disconnected)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        startForegroundWith(
            SessionNotifications.build(this, SessionStatus.Reconnecting, connectedPcName = null),
        )
        // SPEC section 8: one live Session at a time, so exactly one loop —
        // a rotated/recreated Activity re-delivering the start intent must
        // not spawn a second, competing reconnect loop.
        if (!loopLaunched) {
            loopLaunched = true
            val active = scope
                ?: CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scope = it }
            active.launch {
                status.collect { status ->
                    SessionNotifications.update(
                        this@SessionService,
                        status,
                        PcDisplay.pairedTitle(_connectedDevice.value),
                    )
                }
            }
            active.launch { runLoop() }
        }
        return START_STICKY
    }

    /** The reconnect loop: one Session at a time, retried with a backoff. */
    private suspend fun runLoop() {
        while (scope?.isActive == true) {
            // FR-04 reconnects the last-used Paired Device on app open;
            // an explicit Connect (Paired-row tap, A3) targets its own PC.
            val device = SessionDevicePicker.pick(store.all(), explicitTargetIdHex) ?: run {
                // No Paired Device: the Disconnected entry condition
                // (UX-SPEC section 2). Nothing to reconnect to — stop the
                // foreground service instead of posting a terminal state
                // forever (C4).
                setStatus(SessionStatus.Disconnected)
                stopSelf()
                return
            }
            setStatus(SessionStatus.Reconnecting)
            // Publish the target at pick time so the headers/card can name
            // the PC throughout Reconnecting, not only once Connected;
            // cleared when the Session ends Disconnected (setStatus below).
            _connectedDevice.value = device

            val open: suspend (String, Int, Long) -> OpenOutcome = { host, port, budgetMs ->
                withContext(Dispatchers.IO) {
                    val channel = TlsControlChannel(
                        identity.sslContext(),
                        connectTimeoutMs = budgetMs.coerceAtLeast(1).toInt(),
                        // FR-04: the budget bounds the TLS handshake and the
                        // resume read too, so one dead address cannot eat it.
                        readTimeoutMs = minOf(
                            budgetMs,
                            HEARTBEAT_READ_TIMEOUT_MS.toLong(),
                        ).coerceAtLeast(MIN_READ_TIMEOUT_MS.toLong()).toInt(),
                    )
                    try {
                        channel.connect(host, port)
                    } catch (_: Exception) {
                        return@withContext OpenOutcome.Unreachable
                    }
                    SessionClient(device.pcFp).resume(channel)
                }
            }

            val reconnector = Reconnector(resolve = { resolvePcs() }, open = open)
            try {
                when (val result = reconnector.reconnect(device)) {
                    is ReconnectResult.Connected -> {
                        // Cache the winning address and the last use back into
                        // the Paired Device for the next app open.
                        store.save(
                            device.copy(
                                host = result.sessionHost ?: device.host,
                                port = result.sessionPort ?: device.port,
                                lastUsedAtMs = System.currentTimeMillis(),
                            ),
                        )
                        // FR-11: publish which Paired Device owns the live
                        // Session, so Settings can revoke it (and only it).
                        // Before the Connected status, so collectors never
                        // observe Connected with no device to name.
                        _connectedDevice.value = device
                        _status.value = SessionStatus.Connected

                        // FR-05: publish the live Session's input transport —
                        // movement datagrams batched per frame on the
                        // encrypted UDP channel, clicks over the control
                        // channel. A tick flushes the batch; the heartbeat
                        // below is what proves the Session alive.
                        val sessionHost = result.sessionHost ?: device.host
                        val sessionPort = result.sessionPort ?: device.port
                        var sender: UdpMovementSender? = null
                        var transport: SessionInputTransport? = null
                        if (sessionHost != null && sessionPort != null) {
                            sender = runCatching {
                                UdpMovementSender(
                                    host = sessionHost,
                                    port = sessionPort + MOVEMENT_PORT_OFFSET,
                                    key = device.movementKey,
                                    epoch = result.session.movementEpoch,
                                )
                            }.getOrNull()
                            if (sender != null) {
                                // FR-05/FR-07: click and text sends run off the UI thread
                                // (Android forbids network I/O there) and a
                                // failed send is logged, never swallowed.
                                transport = SessionInputTransport(
                                    sender = sender,
                                    control = result.session,
                                    settings = settings,
                                    onSendFailure = { error ->
                                        Log.w(LOG_TAG, "input send failed on the control channel", error)
                                    },
                                )
                                _input.value = transport
                            }
                        }
                        val ticker = CoroutineScope(kotlin.coroutines.coroutineContext + SupervisorJob())
                        val flush = ticker.launch(Dispatchers.IO) {
                            while (isActive) {
                                runCatching { sender?.flushOnce() }
                                delay(MOVEMENT_TICK_MS)
                            }
                        }

                        // Liveness: a heartbeat that stops answering ends the
                        // Session. Issue #24: the outcome names how it
                        // ended — preemption suppresses (never steals
                        // back), revocation removes the entry; an ordinary
                        // drop loops back to Reconnecting above.
                        var endOutcome: HeartbeatOutcome = HeartbeatOutcome.Dead
                        try {
                            var alive = true
                            while (scope?.isActive == true && alive) {
                                when (val outcome = result.session.heartbeat()) {
                                    HeartbeatOutcome.Alive -> delay(HEARTBEAT_PERIOD_MS)
                                    else -> {
                                        endOutcome = outcome
                                        alive = false
                                    }
                                }
                            }
                        } finally {
                            flush.cancel()
                            ticker.cancel()
                            transport?.close()
                            _input.value = null
                            // _connectedDevice stays published: the loop
                            // re-publishes its pick next iteration (or the
                            // Disconnected paths below clear it), so the
                            // PC's name does not flicker between Sessions.
                            result.session.close()
                        }
                        val decision = SessionEndPlanner.plan(endOutcome)
                        if (decision.plan != SessionEndPlan.Retry) {
                            handleSessionEnded(device, decision)
                            return
                        }
                        // Ordinary drop: loop back to Reconnecting.
                    }
                    ReconnectResult.Revoked -> {
                        // Issue #24 (Q21): the expected PC itself refused —
                        // remove the entry, stop auto-reconnect for it, and
                        // surface Pairing removed (connected/offline alike).
                        handleRevokedRefusal(device)
                        return
                    }
                    is ReconnectResult.Failed -> {
                        // Stay Reconnecting and retry indefinitely (UX-SPEC
                        // section 2): a failed round is backoff, not a state.
                        setStatus(SessionStatus.Reconnecting)
                        delay(RETRY_BACKOFF_MS)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                setStatus(SessionStatus.Reconnecting)
                delay(RETRY_BACKOFF_MS)
            }
        }
    }

    /** A short mDNS window to re-resolve candidate PCs for the fallback path. */
    private suspend fun resolvePcs(): List<DiscoveredPc> {
        val found = CopyOnWriteArrayList<DiscoveredPc>()
        val discovery = NsdDeviceDiscovery(applicationContext)
        val done = AtomicBoolean(false)
        val finished = CompletableDeferred<Unit>()
        fun complete() {
            if (done.compareAndSet(false, true)) {
                discovery.stop()
                finished.complete(Unit)
            }
        }

        withContext(Dispatchers.Main) {
            discovery.start(
                onFound = { pc -> found.add(pc) },
                onLost = {},
                onError = { complete() },
            )
            delay(RESOLVE_WINDOW_MS)
            complete()
        }
        finished.await()
        return found.toList()
    }

    private fun setStatus(next: SessionStatus) {
        _status.value = next
        if (next == SessionStatus.Disconnected) {
            _connectedDevice.value = null
        }
    }

    /**
     * Issue #24: a live Session ended by preemption or revocation. The
     * decision comes from [SessionEndPlanner] (shared with the offline
     * refusal path): preemption suppresses auto-reconnect/auto-open until
     * an explicit Connect (entry untouched); revocation removes the entry
     * exactly like the offline refusal and stops the loop when nothing
     * remains. Either way the loop exits — a preempted/revoked Phone never
     * auto-reconnects (review fix 1).
     */
    private fun handleSessionEnded(device: id.kemon.pairing.PairedDevice, decision: SessionEndDecision) {
        when (decision.plan) {
            SessionEndPlan.Suppressed -> {
                suppression.disconnectedReason = DisconnectedReason.Preempted
                suppression.isExplicitlyDisconnected = true
                _disconnectedReason.value = DisconnectedReason.Preempted
                setStatus(SessionStatus.Disconnected)
                stopSelf()
            }
            SessionEndPlan.Removed -> handleRevokedRefusal(device)
            SessionEndPlan.Retry -> Unit
        }
    }

    /**
     * Issue #24 (Q21, review fix 2): the expected PC refused this Phone or
     * its live Session was revoked — remove the entry, publish the
     * transient Pair-again route, and stop the loop (another entry, if any,
     * reconnects on the next explicit Connect). Never suppresses: a revoked
     * pairing is not a preemption, and the entry is already gone.
     */
    private fun handleRevokedRefusal(device: id.kemon.pairing.PairedDevice) {
        store.revoke(device.deviceId)
        _revokedPairingRoute.value = RevokedPairingRoute.forDevice(device)
        _disconnectedReason.value = DisconnectedReason.Revoked
        suppression.disconnectedReason = null
        setStatus(SessionStatus.Disconnected)
        stopSelf()
    }

    /**
     * Stops the Session. [suppressed] persists the explicit-Disconnect flag
     * so no auto-reconnect and no launch auto-open happens until an explicit
     * Connect; revocation of the last device stops without suppression (there
     * is nothing left to open).
     */
    private fun stopSession(suppressed: Boolean) {
        if (suppressed) {
            suppression.disconnectedReason = null
            suppression.isExplicitlyDisconnected = true
        }
        scope?.cancel()
        scope = null
        loopLaunched = false
        _input.value = null
        _connectedDevice.value = null
        setStatus(SessionStatus.Disconnected)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    private fun startForegroundWith(notification: android.app.Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "id.kemon.session.STOP"
        const val ACTION_START = "id.kemon.session.START"
        /** Internal stop without suppression (removed PC's Session). */
        const val ACTION_STOP_INTERNAL = "id.kemon.session.STOP_INTERNAL"

        /** Explicit-Connect device identity hex extra (issue #19 review fix). */
        const val EXTRA_TARGET_ID_HEX = "id.kemon.session.TARGET_ID_HEX"
        private const val LOG_TAG = "KemonSession"

        const val HEARTBEAT_PERIOD_MS = 2_000L
        const val HEARTBEAT_READ_TIMEOUT_MS = 3_000
        const val MIN_READ_TIMEOUT_MS = 500
        const val RESOLVE_WINDOW_MS = 1_500L
        const val RETRY_BACKOFF_MS = 5_000L

        /** FR-05: 100 flushes per second keeps the 60–120 updates/s band. */
        const val MOVEMENT_TICK_MS = 10L

        private val _status = MutableStateFlow(SessionStatus.Disconnected)
        private val _disconnectedReason = MutableStateFlow<DisconnectedReason?>(null)
        private val _revokedPairingRoute = MutableStateFlow<RevokedPairingRoute?>(null)
        private val _input = MutableStateFlow<InputTransport?>(null)

        /** FR-11: the Paired Device owning the live Session, when connected. */
        private val _connectedDevice = MutableStateFlow<id.kemon.pairing.PairedDevice?>(null)

        /** The Session state for the UI; driven by this service. */
        val status: StateFlow<SessionStatus> = _status.asStateFlow()

        /**
         * Issue #24: why the Phone is Disconnected (preempted / revoked),
         * null otherwise. The badge stays the short "Disconnected" label;
         * this detail lives outside it (UX-SPEC section 2).
         */
        val disconnectedReason: StateFlow<DisconnectedReason?> = _disconnectedReason.asStateFlow()

        /**
         * Issue #24: the transient Pair-again route kept after a revocation
         * removed the entry (host/port/name for Pairing, or via-discovery).
         * Cleared when consumed; never keeps a Paired entry.
         */
        val revokedPairingRoute: StateFlow<RevokedPairingRoute?> = _revokedPairingRoute.asStateFlow()

        /**
         * FR-05: the live Session's input transport, published while the
         * Session lives and `null` while reconnecting or disconnected. The touchpad
         * UI writes through it; a new Session starts with a fresh one.
         */
        val input: StateFlow<InputTransport?> = _input.asStateFlow()

        /**
         * FR-11: the Paired Device owning the live Session, for Settings
         * revoke — published when the loop picks its target (so it is also
         * set while Reconnecting, naming the PC on screen), cleared when
         * the Session ends Disconnected.
         */
        val connectedDevice: StateFlow<id.kemon.pairing.PairedDevice?> =
            _connectedDevice.asStateFlow()

        /**
         * Re-read the published Paired Device from the store by id and
         * re-publish it (and refresh the notification), so a rename made
         * in A9 is reflected on every surface naming the connected PC
         * without waiting for the next reconnect. No-op when nothing is
         * published or the entry has left the store.
         */
        fun refreshConnectedDevice(context: Context) {
            val current = _connectedDevice.value ?: return
            val fresh = SharedPreferencesPairedDeviceStore(context)
                .findByDeviceId(current.deviceId) ?: return
            _connectedDevice.value = fresh
            SessionNotifications.update(
                context,
                _status.value,
                PcDisplay.pairedTitle(fresh),
            )
        }

        /**
         * FR-11: after a Paired Device is removed locally (A9), its Session
         * must end even when other Paired Devices remain — the notify-PC is
         * best-effort and an offline remove leaves the loop targeting a PC
         * this Phone no longer trusts. Stops without suppression so the next
         * explicit Connect (or launch) starts cleanly for what remains.
         */
        fun stopAfterRemoval(context: Context) {
            resetDisconnectedState()
            context.startService(
                Intent(context, SessionService::class.java).setAction(ACTION_STOP_INTERNAL),
            )
        }

        /** Issue #24: the Pair-again route was consumed (Pairing entered). */
        fun consumeRevokedPairingRoute() {
            _revokedPairingRoute.value = null
        }

        /**
         * Issue #24: every start/stop path funnels here so clearing the
         * in-memory disconnected detail can never drift (reason + route).
         */
        private fun resetDisconnectedState() {
            _disconnectedReason.value = null
            _revokedPairingRoute.value = null
        }

        /** Start the reconnect loop for the last-used Paired Device (launch auto-open path). */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, SessionService::class.java).setAction(ACTION_START),
            )
        }

        /**
         * Start the reconnect loop aimed at one specific Paired Device
         * (issue #19 review fix): a Paired-row tap or an A3 manual connect to
         * an already-paired PC. Clears suppression like [connect].
         */
        fun startForDevice(context: Context, device: id.kemon.pairing.PairedDevice) {
            SharedPreferencesSessionSuppression(context).isExplicitlyDisconnected = false
            resetDisconnectedState()
            ContextCompat.startForegroundService(
                context,
                Intent(context, SessionService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_TARGET_ID_HEX, device.deviceId.idHexString()),
            )
        }

        /**
         * Explicit Disconnect (UX-SPEC section 2, Q4/Q23 as corrected): stops
         * the Session, releases held state, and suppresses auto-reconnect and
         * launch auto-open until an explicit [connect]. Identical semantics
         * to the notification Stop.
         */
        fun disconnect(context: Context) {
            resetDisconnectedState()
            context.startService(
                Intent(context, SessionService::class.java).setAction(ACTION_STOP),
            )
        }

        /**
         * Explicit Connect (UX-SPEC section 2): clears the suppression flag
         * and starts the Session. Used by the header-overflow Connect
         * (Touchpad ticket) and the Paired-row tap (Devices ticket), and by
         * the preempted Phone to take the Session back.
         */
        fun connect(context: Context) {
            SharedPreferencesSessionSuppression(context).isExplicitlyDisconnected = false
            resetDisconnectedState()
            start(context)
        }

        /** Suppression state readable at launch/UI (UX-SPEC section 2, Q1). */
        fun isExplicitlyDisconnected(context: Context): Boolean =
            SharedPreferencesSessionSuppression(context).isExplicitlyDisconnected
    }
}
