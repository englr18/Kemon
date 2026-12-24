package id.kemon.pairing

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.kemon.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PairingPhase {
    Idle,
    Connecting,
    /** TLS is open and the PC is showing its dialog; waiting for code/QR input. */
    WaitingForValue,
    Verifying,
    /** Value accepted; repeating `confirm` until the PC clicks Confirm. */
    WaitingForPc,
    Success,
    /** Issue #23 (Q15): the entry-phase clock ran out; Request new code is shown. */
    Expired,
    Error;

    /**
     * True while a pairing flow owns the state and a second `start` must be
     * ignored. The remaining phases are terminal, so a failed or finished
     * pairing can be followed by a fresh one — a mistyped manual address
     * (FR-02) must be correctable and retryable.
     */
    val isFlowInFlight: Boolean
        get() = this == Connecting || this == WaitingForValue ||
            this == Verifying || this == WaitingForPc
}

data class PairingUiState(
    val phase: PairingPhase = PairingPhase.Idle,
    val message: String? = null,
    val attemptsRemaining: Int? = null,
    val pairedDevice: PairedDevice? = null,
    /** Issue #23 (Q15, review fix 7): hello-anchored expiry for the countdown. */
    val deadlineMs: Long? = null,
    /** Issue #23 (Q13): the Verification Value shown in the waiting phase. */
    val verificationValue: String? = null,
)

/** Owns one pairing flow and persists Paired Devices across restarts. */
class PairingViewModel(application: Application) : AndroidViewModel(application) {
    private val app: Application get() = getApplication()
    private val identity = DeviceIdentity.loadOrCreate(app, phoneDisplayName())
    private val store = SharedPreferencesPairedDeviceStore(app)
    private val _state = MutableStateFlow(PairingUiState())
    val state: StateFlow<PairingUiState> = _state.asStateFlow()
    private var controller: PairingController? = null
    private var expiryJob: Job? = null
    /** Issue #23 (review fix): a cancel during `begin()` must stop the zombie. */
    private var cancelledDuringBegin = false

    private fun pairedDevices(): List<PairedDevice> = store.all()

    /**
     * Opens the TLS connection and sends `hello` immediately when the user
     * taps a PC, so the PC can show the dialog before a code is entered.
     */
    fun start(host: String, port: Int, pcName: String? = null) {
        // A flow in flight owns the state; a terminal phase is retryable, so
        // a failed manual entry (FR-02) can be corrected and tried again.
        if (_state.value.phase.isFlowInFlight) return
        PairingTeardown.cancel(viewModelScope, controller)
        controller = null
        cancelledDuringBegin = false
        _state.value = PairingUiState(PairingPhase.Connecting)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val active = PairingController(
                    TlsControlChannel(identity.sslContext()),
                    identity,
                    store,
                    pcName = pcName,
                )
                val begin = runCatching { active.begin(host, port) }
                    .getOrElse {
                        Log.w(TAG, "pairing begin threw", it)
                        BeginResult.Failure(PairingFailureCause.fromThrowable(it).wireReason)
                    }
                if (begin is BeginResult.Started) controller = active
                begin
            }
            if (cancelledDuringBegin) {
                // The user already left during Connecting: kill the just-
                // assigned controller instead of resurrecting the flow.
                // Already on IO (withContext above), but route through the
                // same funnel so no path can touch the network inline.
                PairingTeardown.cancel(viewModelScope, controller)
                controller = null
                return@launch
            }
            when (result) {
                is BeginResult.Started -> {
                    // Issue #23 (review fix 7): expose the hello-anchored
                    // deadline + verification value to the UI and run the
                    // countdown to expiry.
                    _state.value = PairingUiState(
                        phase = PairingPhase.WaitingForValue,
                        deadlineMs = result.deadlineMs,
                        verificationValue = result.expectedValue,
                    )
                    scheduleExpiry(result.deadlineMs)
                }
                is BeginResult.Failure -> _state.value = PairingUiState(
                    phase = PairingPhase.Error,
                    message = messageFor(result.reason),
                )
            }
        }
    }

    /** Numeric-code fallback on the already-open connection. */
    fun submitCode(value: String) = submit(value, null, null)

    /** QR is primary: the scanned payload supplies the value and both SAS inputs. */
    fun submitQr(payload: QrPayload) = submit(payload.value, payload.nonce, payload.pcFp)

    private fun submit(value: String, nonce: ByteArray?, pcFp: ByteArray?) {
        val active = controller ?: return
        if (_state.value.phase != PairingPhase.WaitingForValue) return
        val before = _state.value
        _state.value = before.copy(phase = PairingPhase.Verifying)
        viewModelScope.launch {
            val accepted = withContext(Dispatchers.IO) {
                runCatching { active.submit(value, nonce, pcFp) }
                    .getOrElse {
                        Log.w(TAG, "pairing submit threw", it)
                        SubmitResult.Failure(PairingFailureCause.fromThrowable(it).wireReason)
                    }
            }
            if (accepted is SubmitResult.Failure) {
                // Issue #23 (Q11): a local mismatch or PC rejection stays in
                // the entry phase with the controller alive; exhaustion,
                // expiry, and connection loss end in Error (devices+reason).
                val next = PairingViewModelLogic.onSubmitFailure(before, accepted)
                _state.value = next.copy(message = messageFor(accepted.reason))
                if (!PairingViewModelLogic.shouldKeepController(next.phase, accepted)) {
                    controller = null
                    cancelExpiry()
                }
                return@launch
            }

            _state.value = before.copy(phase = PairingPhase.WaitingForPc, message = null)
            val result = withContext(Dispatchers.IO) {
                runCatching { active.waitForConfirmation() }
                    .getOrElse {
                        Log.w(TAG, "pairing confirm wait threw", it)
                        PairingResult.Failure(PairingFailureCause.fromThrowable(it).wireReason)
                    }
            }
            controller = null
            cancelExpiry()
            _state.value = when (result) {
                is PairingResult.Success -> PairingUiState(
                    phase = PairingPhase.Success,
                    message = app.getString(R.string.pairing_success),
                    pairedDevice = result.device,
                )
                is PairingResult.Failure -> PairingUiState(
                    phase = PairingPhase.Error,
                    message = messageFor(result.reason),
                    attemptsRemaining = result.attemptsRemaining,
                )
            }
        }
    }

    /**
     * Issue #23 (Q13): Cancel in the waiting phase cancels the Pairing
     * Attempt on the wire (`cancel` + close) so the code is unusable
     * afterwards, and lands on the terminal Error state the screen maps to
     * Devices with the reason. During Connecting there is no controller
     * yet: remember the cancel so the in-flight begin is killed, not
     * resurrected.
     */
    fun cancel() {
        cancelledDuringBegin = true
        // Channel work first (off-thread via the funnel); the state update
        // below is what the screen observes to return to Devices with the
        // reason — exactly once, after teardown is dispatched.
        val active = controller
        controller = null
        PairingTeardown.cancel(viewModelScope, active)
        cancelExpiry()
        _state.value = PairingViewModelLogic.onCancelled().copy(
            message = app.getString(R.string.pairing_cancelled),
        )
    }

    private fun scheduleExpiry(deadlineMs: Long) {
        expiryJob?.cancel()
        expiryJob = viewModelScope.launch {
            delay((deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L))
            if (_state.value.deadlineMs == deadlineMs) {
                onAttemptExpired()
            }
        }
    }

    private fun onAttemptExpired() {
        // Manual-testing crash (#23 follow-up): this ran on Dispatchers.Main
        // (the expiry delay) and closed the TLS channel inline — a network
        // op StrictMode forbids on main. Teardown goes through the funnel;
        // the state update below still happens exactly once, in order.
        val active = controller
        controller = null
        PairingTeardown.expire(viewModelScope, active)
        cancelExpiry()
        val next = PairingViewModelLogic.onExpiry(_state.value)
        _state.value = if (next.phase == PairingPhase.Error) {
            next.copy(message = app.getString(R.string.pairing_expired))
        } else {
            next
        }
    }

    private fun cancelExpiry() {
        expiryJob?.cancel()
        expiryJob = null
    }

    fun revoke(deviceId: ByteArray) {
        store.revoke(deviceId)
    }

    override fun onCleared() {
        cancelExpiry()
        // No scope left to launch into: cleared() blocks on a worker
        // instead of touching the network on the main thread.
        PairingTeardown.cleared(controller)
        controller = null
        super.onCleared()
    }

    /**
     * Renders human copy from the typed cause only. Raw reason/exception
     * text never reaches the UI (issue #23 addendum): an unmapped cause
     * falls back to the generic pairing-failed line.
     */
    private fun messageFor(reason: String): String = when (PairingFailureCause.classify(reason)) {
        PairingFailureCause.Mismatch -> app.getString(R.string.pairing_mismatch)
        PairingFailureCause.Rejected -> app.getString(R.string.pairing_wrong_code)
        PairingFailureCause.Expired -> app.getString(R.string.pairing_expired)
        PairingFailureCause.QrMismatch -> app.getString(R.string.pairing_qr_mismatch)
        PairingFailureCause.Unreachable -> app.getString(R.string.pairing_unreachable)
        PairingFailureCause.Generic -> app.getString(R.string.pairing_failed)
    }

    private companion object {
        const val TAG = "KemonPairing"
    }
}
