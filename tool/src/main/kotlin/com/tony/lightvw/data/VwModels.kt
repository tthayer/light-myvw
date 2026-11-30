package com.tony.lightvw.data

import kotlinx.serialization.Serializable

@Serializable
data class VwCredentials(
    val email: String,
    val password: String,
    val spin: String,
)

@Serializable
data class VwTokens(
    val accessToken: String = "",
    val idToken: String = "",
    val refreshToken: String = "",
    val accessExpiresAt: Long = 0L,
    val idExpiresAt: Long = 0L,
    val refreshExpiresAt: Long = 0L,
    val codeVerifier: String = "",
) {
    fun accessValid(now: Long = nowSeconds()) = accessToken.isNotBlank() && accessExpiresAt > now + 60

    fun refreshValid(now: Long = nowSeconds()) = refreshToken.isNotBlank() && refreshExpiresAt > now + 60
}

@Serializable
data class GarageVehicle(
    val vehicleId: String,
    val vin: String = "",
    val modelName: String = "",
    val modelYear: String = "",
    val modelCode: String = "",
    val tsp: String = "",
    val tspAccountNumber: String = "",
    val nickname: String = "",
    val electric: Boolean = false,
) {
    val displayName: String
        get() = nickname.ifBlank {
            listOf(modelYear, modelName).filter { it.isNotBlank() }.joinToString(" ")
                .ifBlank { "Volkswagen" }
        }

    val shortVin: String
        get() = vin.takeLast(6)
}

@Serializable
data class VwSession(
    val tokens: VwTokens = VwTokens(),
    val userId: String = "",
    val vwId: String = "",
    val email: String = "",
    val vehicles: List<GarageVehicle> = emptyList(),
    val activeVehicleId: String = "",
    var vehicleToken: String = "",
    var vehicleTokenExpiresAt: Long = 0L,
    var vehicleTokenVehicleId: String = "",
    val demo: Boolean = false,
) {
    val activeVehicle: GarageVehicle?
        get() = vehicles.firstOrNull { it.vehicleId == activeVehicleId } ?: vehicles.firstOrNull()
}

enum class LockState { Locked, Unlocked, Partial, Unknown }

data class VehicleSnapshot(
    val vehicleId: String,
    val name: String,
    val lockState: LockState = LockState.Unknown,
    val batteryPercent: Int? = null,
    val fuelPercent: Int? = null,
    val range: Int? = null,
    val rangeUnit: String = "MI",
    val charging: Boolean = false,
    val pluggedIn: Boolean = false,
    val chargeTargetPercent: Int? = null,
    val climateOn: Boolean = false,
    val climateTarget: String? = null,
    val odometer: Int? = null,
    val odometerUnit: String = "MI",
    val openDoors: List<String> = emptyList(),
    val openWindows: List<String> = emptyList(),
    val latitude: Double? = null,
    val longitude: Double? = null,
    val capturedAtMs: Long? = null,
    val locationAtMs: Long? = null,
    val electric: Boolean = false,
) {
    val isMovingDataFresh: Boolean
        get() = capturedAtMs != null
}

data class VehicleAction(val label: String, val confirmedLabel: String)

internal fun nowSeconds(): Long = System.currentTimeMillis() / 1000L
