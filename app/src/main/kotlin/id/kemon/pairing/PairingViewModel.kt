package id.kemon.pairing

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.kemon.R
import kotlinx.coroutines.Dispatchers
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
)

/** Owns one pairing flow and persists Paired Devices across restarts. */
class PairingViewModel(application: Application) : AndroidViewModel(application) {
    private val app: Application get() = getApplication()
    private val identity = DeviceIdentity.loadOrCreate(app, phoneDisplayName())
    private val store = SharedPreferencesPairedDeviceStore(app)
    private val _state = MutableStateFlow(PairingUiState())
    val state: StateFlow<PairingUiState> = _state.asStateFlow()
    private var controller: PairingController? = null

    private fun pairedDevices(): List<PairedDevice> = store.all()

    /**
     * Opens the TLS connection and sends `hello` immediately when the user
     * taps a PC, so the PC can show the dialog before a code is entered.
     */
    fun start(host: String, port: Int, pcName: String? = null) {
        // A flow in flight owns the state; a terminal phase is retryable, so
        // a failed manual entry (FR-02) can be corrected and tried again.
        if (_state.value.phase.isFlowInFlight) return
        controller?.cancel()
        controller = null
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
                    .getOrElse { BeginResult.Failure(it.message ?: "connection-failed") }
                if (begin is BeginResult.Started) controller = active
                begin
            }
            when (result) {
                is BeginResult.Started -> _state.value = PairingUiState(PairingPhase.WaitingForValue)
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
        _state.value = PairingUiState(PairingPhase.Verifying)
        viewModelScope.launch {
            val accepted = withContext(Dispatchers.IO) {
                runCatching { active.submit(value, nonce, pcFp) }
                    .getOrElse { SubmitResult.Failure(it.message ?: "connection-failed") }
            }
            if (accepted is SubmitResult.Failure) {
                controller = null
                _state.value = PairingUiState(
                    phase = PairingPhase.Error,
                    message = messageFor(accepted.reason),
                    attemptsRemaining = accepted.attemptsRemaining,
                )
                return@launch
            }

            _state.value = PairingUiState(PairingPhase.WaitingForPc)
            val result = withContext(Dispatchers.IO) {
                runCatching { active.waitForConfirmation() }
                    .getOrElse { PairingResult.Failure(it.message ?: "connection-failed") }
            }
            controller = null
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

    fun revoke(deviceId: ByteArray) {
        store.revoke(deviceId)
    }

    override fun onCleared() {
        controller?.cancel()
        controller = null
        super.onCleared()
    }

    private fun messageFor(reason: String): String = when (reason) {
        "verification-value-mismatch" -> app.getString(R.string.pairing_mismatch)
        "wrong-value", "too-many-attempts" -> app.getString(R.string.pairing_wrong_code)
        "attempt-expired", "no-open-attempt" -> app.getString(R.string.pairing_expired)
        "qr-nonce-mismatch", "qr-certificate-mismatch" -> app.getString(R.string.pairing_qr_mismatch)
        else -> app.getString(R.string.pairing_error, reason)
    }
}
