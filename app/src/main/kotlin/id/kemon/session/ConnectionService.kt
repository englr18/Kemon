package id.kemon.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import id.kemon.MainActivity
import id.kemon.R
import id.kemon.discovery.DiscoveredPc
import id.kemon.discovery.NsdDeviceDiscovery
import id.kemon.pairing.DeviceIdentity
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.pairing.TlsControlChannel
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

/** The reconnect state shown in the notification and the device list. */
enum class ConnectionStatus { Idle, Reconnecting, Connected, Waiting }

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
class ConnectionService : Service() {
    private var scope: CoroutineScope? = null
    private lateinit var store: SharedPreferencesPairedDeviceStore
    private lateinit var identity: DeviceIdentity

    override fun onCreate() {
        super.onCreate()
        store = SharedPreferencesPairedDeviceStore(this)
        identity = DeviceIdentity.loadOrCreate(this, phoneDisplayName())
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.session_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSession()
            return START_NOT_STICKY
        }

        startForegroundWith(buildNotification(ConnectionStatus.Reconnecting, connectedHost = null))
        val active = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scope = it }
        if (active.isActive) {
            active.launch { status.collect { updateNotification(it) } }
            active.launch { runLoop() }
        }
        return START_STICKY
    }

    /** The reconnect loop: one Session at a time, retried with a backoff. */
    private suspend fun runLoop() {
        while (scope?.isActive == true) {
            // FR-04 reconnects the last-used Paired Device on app open.
            val device = store.all().maxByOrNull { it.lastUsedAtMs ?: it.createdAtMs } ?: run {
                setStatus(ConnectionStatus.Idle)
                return
            }
            setStatus(ConnectionStatus.Reconnecting)

            var connectedHost: String? = null
            var connectedPort: Int? = null
            val open: suspend (String, Int, Long) -> OpenOutcome = { host, port, budgetMs ->
                withContext(Dispatchers.IO) {
                    val channel = TlsControlChannel(
                        identity.sslContext(),
                        connectTimeoutMs = budgetMs.coerceAtLeast(1).toInt(),
                        readTimeoutMs = HEARTBEAT_READ_TIMEOUT_MS,
                    )
                    try {
                        channel.connect(host, port)
                    } catch (_: Exception) {
                        return@withContext OpenOutcome.Unreachable
                    }
                    when (val outcome = SessionClient(device.pcFp).resume(channel)) {
                        is ResumeOutcome.Connected -> {
                            connectedHost = host
                            connectedPort = port
                            OpenOutcome.Connected(outcome.session)
                        }
                        ResumeOutcome.WrongPc -> OpenOutcome.WrongPc
                        is ResumeOutcome.Rejected -> OpenOutcome.Rejected(outcome.reason)
                    }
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
                                host = connectedHost ?: device.host,
                                port = connectedPort ?: device.port,
                                lastUsedAtMs = System.currentTimeMillis(),
                            ),
                        )
                        _status.value = ConnectionStatus.Connected
                        _connectedHost.value = connectedHost

                        // Liveness: a heartbeat that stops answering ends the
                        // Session and drops to the reconnect path above.
                        try {
                            while (scope?.isActive == true && result.session.heartbeat()) {
                                delay(HEARTBEAT_PERIOD_MS)
                            }
                        } finally {
                            result.session.close()
                        }
                        // Loop back to Reconnecting on the next iteration.
                    }
                    is ReconnectResult.Failed -> {
                        setStatus(ConnectionStatus.Waiting)
                        delay(RETRY_BACKOFF_MS)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                setStatus(ConnectionStatus.Waiting)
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

    private fun setStatus(next: ConnectionStatus) {
        _status.value = next
        if (next != ConnectionStatus.Connected) _connectedHost.value = null
    }

    private fun stopSession() {
        scope?.cancel()
        scope = null
        setStatus(ConnectionStatus.Idle)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    private fun startForegroundWith(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun buildNotification(status: ConnectionStatus, connectedHost: String?): Notification {
        val text = when (status) {
            ConnectionStatus.Idle -> getString(R.string.session_notification_reconnecting)
            ConnectionStatus.Reconnecting -> getString(R.string.session_notification_reconnecting)
            ConnectionStatus.Connected ->
                getString(R.string.session_notification_connected, connectedHost ?: "")
            ConnectionStatus.Waiting -> getString(R.string.session_notification_waiting)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, ConnectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.session_action_stop), stop)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification(status: ConnectionStatus) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(status, connectedHost.value))
    }

    private fun phoneDisplayName(): String =
        Build.MODEL?.takeIf { it.isNotBlank() } ?: "Phone"

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "kemon_session"
        const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "id.kemon.session.STOP"

        const val HEARTBEAT_PERIOD_MS = 2_000L
        const val HEARTBEAT_READ_TIMEOUT_MS = 3_000
        const val RESOLVE_WINDOW_MS = 1_500L
        const val RETRY_BACKOFF_MS = 5_000L

        private val _status = MutableStateFlow(ConnectionStatus.Idle)
        private val _connectedHost = MutableStateFlow<String?>(null)

        /** The Session state for the UI; driven by the service. */
        val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

        /** The host the current Session runs against, when connected. */
        val connectedHost: StateFlow<String?> = _connectedHost.asStateFlow()

        /** Start the reconnect loop for the last-used Paired Device. */
        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, ConnectionService::class.java),
            )
        }

        /** Stop the loop from the notification action or the UI. */
        fun stop(context: Context) {
            context.startService(
                Intent(context, ConnectionService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}