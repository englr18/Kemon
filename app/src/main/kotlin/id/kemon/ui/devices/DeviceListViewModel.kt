package id.kemon.ui.devices

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import id.kemon.discovery.DeviceListState
import id.kemon.discovery.NsdDeviceDiscovery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Owns discovery for the lifetime of the device-list screen. */
class DeviceListViewModel(application: Application) : AndroidViewModel(application) {
    private val discovery = NsdDeviceDiscovery(application)
    private val _state = MutableStateFlow(DeviceListState())
    val state: StateFlow<DeviceListState> = _state.asStateFlow()

    init {
        discovery.start(
            onFound = { pc -> _state.update { it.upsert(pc) } },
            onLost = { instanceId -> _state.update { it.markLost(instanceId) } },
            onError = { message -> _state.update { it.withError(message) } },
        )
    }

    override fun onCleared() {
        discovery.stop()
        super.onCleared()
    }
}
