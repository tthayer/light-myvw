package com.tony.lightvw.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import com.tony.lightvw.data.LockState
import com.tony.lightvw.data.GarageVehicle
import com.tony.lightvw.data.SecureStore
import com.tony.lightvw.data.VehicleSnapshot
import com.tony.lightvw.data.VwApi
import com.tony.lightvw.data.VwCommand
import com.tony.lightvw.data.VwRepository
import com.tony.lightvw.data.VwSession
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen {
    Setup,
    Garage,
    Vehicle,
    Controls,
    Location,
    Settings,
}

data class UiState(
    val screen: Screen = Screen.Setup,
    val session: VwSession? = null,
    val snapshot: VehicleSnapshot? = null,
    val busy: Boolean = false,
    val busyLabel: String = "",
    val error: String? = null,
    val notice: String? = null,
    val email: String = "",
    val password: String = "",
    val spin: String = "",
) {
    val vehicles: List<GarageVehicle>
        get() = session?.vehicles.orEmpty()

    val canSignIn: Boolean
        get() = email.contains("@") && password.length >= 4 && spin.length >= 4
}

class HomeScreenViewModel(
    dataStore: DataStore<Preferences>,
    private val repository: VwRepository = VwRepository(SecureStore(dataStore)),
) : LightViewModel<Unit>() {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var lastLoadedAt = 0L

    init {
        viewModelScope.launch(Dispatchers.IO) {
            when (val restored = repository.restore()) {
                is VwRepository.RestoreResult.Ready -> {
                    _state.update { it.copy(session = restored.session, screen = Screen.Vehicle) }
                    if (restored.session.activeVehicle != null) load(force = false, silent = true)
                }

                VwRepository.RestoreResult.SignedOut -> _state.update {
                    it.copy(screen = Screen.Setup)
                }
            }
        }
    }

    fun setEmail(value: String) = _state.update { it.copy(email = value.trim()) }
    fun setPassword(value: String) = _state.update { it.copy(password = value) }
    fun setSpin(value: String) = _state.update { it.copy(spin = value.filter(Char::isDigit).take(4)) }

    fun signIn() {
        val current = _state.value
        if (!current.canSignIn || current.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(busy = true, busyLabel = "Signing in to VW…", error = null) }
            runCatching { repository.signIn(current.email, current.password, current.spin) }
                .onSuccess { session ->
                    _state.update {
                        it.copy(
                            session = session,
                            screen = if (session.vehicles.size == 1) Screen.Vehicle else Screen.Garage,
                            busy = false,
                            password = "",
                            notice = if (session.vehicles.size == 1) null else "Choose a vehicle.",
                        )
                    }
                    if (session.vehicles.size == 1) load(force = false, silent = true)
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(busy = false, error = friendly(error))
                    }
                }
        }
    }

    fun useDemo() {
        viewModelScope.launch(Dispatchers.IO) {
            val session = repository.useDemo()
            _state.update {
                it.copy(
                    session = session,
                    screen = Screen.Vehicle,
                    busy = false,
                    error = null,
                    notice = "Demo vehicle. No Volkswagen account is used.",
                )
            }
            load(force = false, silent = true)
        }
    }

    fun selectVehicle(vehicleId: String) {
        if (_state.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.selectVehicle(vehicleId)
            _state.update {
                it.copy(session = repository.session, screen = Screen.Vehicle, snapshot = null)
            }
            load(force = false, silent = false)
        }
    }

    fun refresh() = load(force = true, silent = false)

    private fun load(force: Boolean, silent: Boolean) {
        val snapshot = _state.value.snapshot
        if (!force && snapshot != null && System.currentTimeMillis() - lastLoadedAt < 30_000) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(busy = true, busyLabel = if (silent) "" else "Contacting your VW…")
            }
            runCatching { repository.load(forceRefresh = force) }
                .onSuccess { result ->
                    lastLoadedAt = System.currentTimeMillis()
                    _state.update {
                        it.copy(
                            snapshot = result,
                            session = repository.session,
                            busy = false,
                            notice = null,
                            screen = if (it.screen == Screen.Setup || it.screen == Screen.Garage) {
                                Screen.Vehicle
                            } else {
                                it.screen
                            },
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(busy = false, error = friendly(error)) }
                }
        }
    }

    fun run(command: VwCommand) {
        if (_state.value.busy) return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(busy = true, busyLabel = commandLabel(command), error = null, notice = null)
            }
            runCatching { repository.execute(command) }
                .onSuccess { result ->
                    lastLoadedAt = System.currentTimeMillis()
                    _state.update {
                        it.copy(
                            snapshot = result,
                            busy = false,
                            notice = "${commandDoneLabel(command)} sent.",
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(busy = false, error = friendly(error)) }
                }
        }
    }

    fun openControls() = _state.update { it.copy(screen = Screen.Controls, notice = null) }
    fun openLocation() = _state.update { it.copy(screen = Screen.Location, notice = null) }
    fun openSettings() = _state.update { it.copy(screen = Screen.Settings, notice = null) }
    fun openGarage() = _state.update { it.copy(screen = Screen.Garage) }
    fun openVehicle() = _state.update { it.copy(screen = Screen.Vehicle) }

    fun dismissError() = _state.update { it.copy(error = null) }

    fun signOut() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.signOut()
            _state.value = UiState()
        }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        val current = _state.value
        if (current.session != null &&
            current.screen == Screen.Vehicle &&
            !current.busy &&
            System.currentTimeMillis() - lastLoadedAt > 60_000
        ) {
            load(force = true, silent = true)
        }
    }

    override fun onBackPressed(): Boolean = when (_state.value.screen) {
        Screen.Setup, Screen.Vehicle -> false
        Screen.Garage -> {
            val signedIn = _state.value.session != null
            _state.update {
                it.copy(screen = if (signedIn) Screen.Vehicle else Screen.Setup)
            }
            if (signedIn) load(force = false, silent = true)
            true
        }

        Screen.Controls, Screen.Location, Screen.Settings -> {
            _state.update { it.copy(screen = Screen.Vehicle, notice = null) }
            true
        }
    }

    override fun onCleared() {
        repository.close()
        super.onCleared()
    }

    private fun friendly(error: Throwable): String =
        (error as? VwApi.VwApiException)?.message
            ?: error.message
            ?: "Something went wrong talking to Volkswagen."

    private fun commandLabel(command: VwCommand): String = when (command) {
        VwCommand.Lock -> "Locking…"
        VwCommand.Unlock -> "Unlocking…"
        VwCommand.FlashLights -> "Flashing lights…"
        VwCommand.Honk -> "Honking…"
        VwCommand.StartCharging -> "Starting charge…"
        VwCommand.StopCharging -> "Stopping charge…"
        VwCommand.StartClimate -> "Starting climate…"
        VwCommand.StopClimate -> "Stopping climate…"
    }

    private fun commandDoneLabel(command: VwCommand): String = when (command) {
        VwCommand.Lock -> "Lock"
        VwCommand.Unlock -> "Unlock"
        VwCommand.FlashLights -> "Flash"
        VwCommand.Honk -> "Horn"
        VwCommand.StartCharging -> "Start charge"
        VwCommand.StopCharging -> "Stop charge"
        VwCommand.StartClimate -> "Start climate"
        VwCommand.StopClimate -> "Stop climate"
    }
}

fun lockLabel(state: LockState): String = when (state) {
    LockState.Locked -> "LOCKED"
    LockState.Unlocked -> "UNLOCKED"
    LockState.Partial -> "PARTLY LOCKED"
    LockState.Unknown -> "LOCK UNKNOWN"
}
