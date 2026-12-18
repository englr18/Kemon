package id.kemon.pairing

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import id.kemon.R

enum class PairingPhase { Idle, Connecting, Verifying, Success, Error }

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

    fun pairedDevices(): List<PairedDevice> = store.all()

    /** Numeric-code fallback. */
    fun pairWithCode(host: String, port: Int, value: String) {
        runPairing(host, port, value, null, null)
    }

    /** QR is primary: the scanned payload supplies host, port, value and both SAS inputs. */
    fun pairWithQr(payload: QrPayload) {
        runPairing(
            payload.host,
            payload.port,
            payload.value,
            payload.nonce,
            payload.pcFp,
        )
    }

    fun revoke(deviceId: ByteArray) {
        store.revoke(deviceId)
    }

    private fun runPairing(
        host: String,
        port: Int,
        value: String,
        nonce: ByteArray?,
        pcFp: ByteArray?,
    ) {
        _state.value = PairingUiState(PairingPhase.Connecting)
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val channel = TlsControlChannel(identity.sslContext())
                    PairingController(channel, identity, store).pair(host, port, value, nonce, pcFp)
                }.getOrElse { error ->
                    PairingResult.Failure(error.message ?: "connection-failed")
                }
            }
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

    private fun messageFor(reason: String): String = when (reason) {
        "verification-value-mismatch" -> app.getString(R.string.pairing_mismatch)
        "wrong-value", "too-many-attempts" -> app.getString(R.string.pairing_wrong_code)
        "attempt-expired", "no-open-attempt" -> app.getString(R.string.pairing_expired)
        "qr-nonce-mismatch", "qr-certificate-mismatch" -> app.getString(R.string.pairing_qr_mismatch)
        else -> app.getString(R.string.pairing_error, reason)
    }

    private fun phoneDisplayName(): String =
        android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Phone"
}
