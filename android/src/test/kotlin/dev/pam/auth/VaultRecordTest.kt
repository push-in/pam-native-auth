package dev.pam.auth

import dev.pam.auth.VaultRecord.Companion.AFTER_FIRST_UNLOCK
import dev.pam.auth.VaultRecord.Companion.AFTER_FIRST_UNLOCK_KEY
import dev.pam.auth.VaultRecord.Companion.DEVICE_ONLY
import dev.pam.auth.VaultRecord.Companion.UNLOCKED_KEY
import dev.pam.auth.VaultRecord.Companion.WHEN_UNLOCKED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class VaultRecordTest {
    @Test
    fun whenUnlockedAndDeviceOnlyUseTheUnlockedKeyFromApi28() {
        assertEquals(AFTER_FIRST_UNLOCK_KEY, VaultRecord.keyFor(AFTER_FIRST_UNLOCK, 36))
        assertEquals(UNLOCKED_KEY, VaultRecord.keyFor(WHEN_UNLOCKED, 36))
        assertEquals(UNLOCKED_KEY, VaultRecord.keyFor(DEVICE_ONLY, 28))
        // No setUnlockedDeviceRequired below Android 9: same key as before.
        assertEquals(AFTER_FIRST_UNLOCK_KEY, VaultRecord.keyFor(DEVICE_ONLY, 27))
        assertEquals(AFTER_FIRST_UNLOCK_KEY, VaultRecord.keyFor(WHEN_UNLOCKED, 24))
        assertThrows(IllegalArgumentException::class.java) { VaultRecord.keyFor(0, 36) }
        assertThrows(IllegalArgumentException::class.java) { VaultRecord.keyFor(4, 36) }
    }

    @Test
    fun recordsKeepTheAccessibilityAndKeyNextToTheCiphertext() {
        val record = VaultRecord.of(WHEN_UNLOCKED, 34, "AAEC/w==")
        assertEquals("v2:2:2:AAEC/w==", record.encode())
        assertEquals(record, VaultRecord.decode(record.encode()))
        assertEquals(VaultRecord(AFTER_FIRST_UNLOCK, AFTER_FIRST_UNLOCK_KEY, "AAEC"), VaultRecord.decode("v2:1:1:AAEC"))
    }

    @Test
    fun valuesWithoutThePrefixAreSecretsFromBeforeTheFormat() {
        val legacy = VaultRecord.decode("q83vEjRWeJA=")
        assertEquals(VaultRecord(null, AFTER_FIRST_UNLOCK_KEY, "q83vEjRWeJA="), legacy)
    }

    @Test
    fun malformedPrefixedValuesAreRefused() {
        for (value in listOf("v2:", "v2:4:2:AAEC", "v2:2:3:AAEC", "v2:2:2:", "v2:2:2:AA EC", "v2:2:2:AAEC\n")) {
            assertThrows(value, IllegalArgumentException::class.java) { VaultRecord.decode(value) }
        }
    }

    @Test
    fun oldSecretsMoveToTheDefaultAccessibilityOnApi28AndLater() {
        val legacy = VaultRecord.decode("q83vEjRWeJA=")
        assertEquals(DEVICE_ONLY, legacy.migration(28))
        assertEquals(DEVICE_ONLY, legacy.migration(36))
        assertNull(legacy.migration(27))
    }

    @Test
    fun recordsMoveOnlyWhenTheirKeyNoLongerFits() {
        assertNull(VaultRecord.of(DEVICE_ONLY, 36, "AA==").migration(36))
        assertNull(VaultRecord.of(AFTER_FIRST_UNLOCK, 36, "AA==").migration(36))
        // Stored on Android 8, read after the update to Android 9 or later.
        assertEquals(WHEN_UNLOCKED, VaultRecord.of(WHEN_UNLOCKED, 26, "AA==").migration(28))
        assertNull(VaultRecord.of(AFTER_FIRST_UNLOCK, 26, "AA==").migration(28))
        assertNull(VaultRecord.of(WHEN_UNLOCKED, 26, "AA==").migration(27))
    }
}
