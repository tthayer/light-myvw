package com.tony.lightvw.data

import com.tony.lightvw.ui.lockLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VwModelsTest {
    @Test
    fun tokenFreshnessUsesSixtySecondSkew() {
        val now = 1_000_000L
        val tokens = VwTokens(accessToken = "a", accessExpiresAt = now + 61)
        assertTrue(tokens.accessValid(now))

        val expiring = VwTokens(accessToken = "a", accessExpiresAt = now + 59)
        assertFalse(expiring.accessValid(now))
    }

    @Test
    fun garageNameFallsBackFromNicknameToModel() {
        assertEquals("The Bus", GarageVehicle(vehicleId = "1", nickname = "The Bus").displayName)
        assertEquals(
            "2024 ID. Buzz",
            GarageVehicle(vehicleId = "1", modelYear = "2024", modelName = "ID. Buzz").displayName,
        )
        assertEquals("Volkswagen", GarageVehicle(vehicleId = "1").displayName)
    }

    @Test
    fun shortVinIsLastSixCharacters() {
        assertEquals(
            "123456",
            GarageVehicle(vehicleId = "1", vin = "WVWZZZ123456").shortVin,
        )
        assertEquals("", GarageVehicle(vehicleId = "1").shortVin)
    }

    @Test
    fun lockLabelsAreHumanReadable() {
        assertEquals("LOCKED", lockLabel(LockState.Locked))
        assertEquals("UNLOCKED", lockLabel(LockState.Unlocked))
        assertEquals("PARTLY LOCKED", lockLabel(LockState.Partial))
        assertEquals("LOCK UNKNOWN", lockLabel(LockState.Unknown))
    }
}
