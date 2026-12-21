package id.kemon.ui.devices

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import id.kemon.connection.ManualPc
import id.kemon.discovery.DeviceListState
import id.kemon.discovery.NsdDeviceDiscovery
import id.kemon.pairing.SharedPreferencesPairedDeviceStore
import id.kemon.session.BatteryOptimizations
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Owns discovery for the lifetime of the device-list screen. */
class DeviceListViewModel(application: Application) : AndroidViewModel(application) {
    private val discovery = NsdDeviceDiscovery(application)
    private val pairedStore = SharedPreferencesPairedDeviceStore(application)
    private val _state = MutableStateFlow(DeviceListState())
    val state: StateFlow<DeviceListState> = _state.asStateFlow()

    init {
        discovery.start(
            onFound = { pc -> _state.update { it.upsert(pc) } },
            onLost = { instanceId -> _state.update { it.markLost(instanceId) } },
            onError = { message -> _state.update { it.withError(message) } },
        )
        refreshPairedDevices()
    }

    /** FR-02: a PC typed as IP:port joins the list when mDNS is blocked. */
    fun upsertManual(pc: ManualPc) {
        _state.update { it.upsertManual(pc.host, pc.port) }
    }

    /**
     * FR-04: refresh paired marks and last-use stamps from the store; called
     * when the list (re)appears so returning from pairing is reflected.
     */
    fun refreshPairedDevices() {
        _state.update { it.applyPaired(pairedStore.all()) }
    }

    /** True while a Paired Device exists but the OS would throttle reconnects. */
    fun batteryOptimizationNeeded(): Boolean =
        pairedStore.all().isNotEmpty() && !BatteryOptimizations.isExcluded(getApplication())

    override fun onCleared() {
        discovery.stop()
        super.onCleared()
    }
}
