package com.tony.lightvw.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class VwRepository(private val store: SecureStore) {
    private val api = VwApi()

    var session: VwSession? = null
        private set

    private var demoSnapshot: VehicleSnapshot? = null

    suspend fun restore(): RestoreResult = withContext(Dispatchers.IO) {
        val credentials = store.credentials()
        val saved = store.session()
        if (saved != null && saved.demo) {
            session = saved
            demoSnapshot = demoVehicleSnapshot()
            return@withContext RestoreResult.Ready(saved)
        }
        if (saved == null || credentials == null) {
            return@withContext RestoreResult.SignedOut
        }
        api.setSpin(credentials.spin)
        session = saved
        RestoreResult.Ready(saved)
    }

    suspend fun signIn(email: String, password: String, spin: String): VwSession = withContext(Dispatchers.IO) {
        api.setSpin(spin)
        val result = api.signIn(VwCredentials(email.trim(), password, spin.trim()))
        val session = VwSession(
            tokens = result.tokens,
            userId = result.userId,
            vwId = result.vwId,
            email = email.trim(),
            vehicles = result.vehicles,
            activeVehicleId = result.vehicles.firstOrNull()?.vehicleId.orEmpty(),
        )
        store.saveCredentials(VwCredentials(email.trim(), password, spin.trim()))
        store.saveSession(session)
        this@VwRepository.session = session
        session
    }

    suspend fun useDemo(): VwSession = withContext(Dispatchers.IO) {
        val session = VwSession(
            email = "demo@lightphone.local",
            vehicles = listOf(
                GarageVehicle(
                    vehicleId = "demo-id4",
                    vin = "WVGDMPE2XN0000001",
                    modelName = "ID.4",
                    modelYear = "2023",
                    modelCode = "E213MN",
                    electric = true,
                ),
            ),
            activeVehicleId = "demo-id4",
            demo = true,
        )
        this@VwRepository.session = session
        demoSnapshot = demoVehicleSnapshot()
        store.saveSession(session)
        session
    }

    suspend fun selectVehicle(vehicleId: String) = withContext(Dispatchers.IO) {
        val current = session ?: return@withContext
        session = current.copy(
            activeVehicleId = vehicleId,
            vehicleToken = "",
            vehicleTokenVehicleId = "",
        )
        store.saveSession(session!!)
    }

    suspend fun load(forceRefresh: Boolean = false): VehicleSnapshot = withContext(Dispatchers.IO) {
        val current = session ?: throw IllegalStateException("Not signed in")
        if (current.demo) {
            delay(450)
            return@withContext demoSnapshot ?: demoVehicleSnapshot().also { demoSnapshot = it }
        }
        val vehicle = current.activeVehicle ?: throw IllegalStateException("No vehicle in this account")
        refreshIfNeeded(current)
        val result = api.loadSnapshot(session!!, vehicle, forceRefresh)
        result.updatedVehicleToken?.let { (token, expiresAt) ->
            session = session!!.copy(
                vehicleToken = token,
                vehicleTokenExpiresAt = expiresAt,
                vehicleTokenVehicleId = vehicle.vehicleId,
            )
            store.saveSession(session!!)
        }
        result.snapshot
    }

    suspend fun execute(command: VwCommand): VehicleSnapshot = withContext(Dispatchers.IO) {
        val current = session ?: throw IllegalStateException("Not signed in")
        val vehicle = current.activeVehicle ?: throw IllegalStateException("No vehicle in this account")
        if (current.demo) {
            delay(700)
            val updated = applyDemoCommand(command, demoSnapshot ?: demoVehicleSnapshot())
            demoSnapshot = updated
            return@withContext updated
        }
        refreshIfNeeded(current)
        api.execute(session!!, vehicle, command)
        store.saveSession(session!!)
        delay(900)
        val result = api.loadSnapshot(session!!, vehicle, forceRefresh = false)
        result.updatedVehicleToken?.let { (token, expiresAt) ->
            session = session!!.copy(
                vehicleToken = token,
                vehicleTokenExpiresAt = expiresAt,
                vehicleTokenVehicleId = vehicle.vehicleId,
            )
            store.saveSession(session!!)
        }
        result.snapshot
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        store.clearAll()
        session = null
        demoSnapshot = null
    }

    fun close() {
        api.close()
    }

    private suspend fun refreshIfNeeded(current: VwSession) {
        val tokens = current.tokens
        if (tokens.accessValid()) return
        val refreshed = api.refresh(tokens, current.userId)
        if (refreshed == null) {
            throw VwApi.VwApiException(
                VwApi.Kind.AuthFailed,
                "VW session expired. Sign in again.",
            )
        }
        val updated = current.copy(tokens = refreshed)
        session = updated
        store.saveSession(updated)
    }

    private fun applyDemoCommand(command: VwCommand, snapshot: VehicleSnapshot): VehicleSnapshot = when (command) {
        VwCommand.Lock -> snapshot.copy(lockState = LockState.Locked)
        VwCommand.Unlock -> snapshot.copy(lockState = LockState.Unlocked)
        VwCommand.FlashLights, VwCommand.Honk -> snapshot
        VwCommand.StartCharging -> snapshot.copy(charging = true, pluggedIn = true)
        VwCommand.StopCharging -> snapshot.copy(charging = false)
        VwCommand.StartClimate -> snapshot.copy(climateOn = true)
        VwCommand.StopClimate -> snapshot.copy(climateOn = false)
    }

    private fun demoVehicleSnapshot() = VehicleSnapshot(
        vehicleId = "demo-id4",
        name = "2023 ID.4",
        lockState = LockState.Locked,
        batteryPercent = 68,
        range = 182,
        rangeUnit = "MI",
        charging = true,
        pluggedIn = true,
        chargeTargetPercent = 80,
        climateOn = false,
        climateTarget = "72°F",
        odometer = 12_482,
        odometerUnit = "MI",
        latitude = 37.7749,
        longitude = -122.4194,
        capturedAtMs = System.currentTimeMillis() - 4 * 60 * 1000,
        locationAtMs = System.currentTimeMillis() - 4 * 60 * 1000,
        electric = true,
    )

    sealed interface RestoreResult {
        data object SignedOut : RestoreResult
        data class Ready(val session: VwSession) : RestoreResult
    }
}
