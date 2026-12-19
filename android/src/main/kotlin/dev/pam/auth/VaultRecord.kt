package dev.pam.auth

/**
 * How an AuthVault secret is stored on Android: which Keystore key encrypts
 * it and which `CredentialAccessibility` the app asked for.
 *
 * `AfterFirstUnlock` uses [AFTER_FIRST_UNLOCK_KEY], the key every secret used
 * before this format existed. `WhenUnlocked` and `DeviceOnly` (the default)
 * use [UNLOCKED_KEY], generated with `setUnlockedDeviceRequired(true)`, which
 * the Keystore refuses while the device is locked, as the iOS Keychain does
 * for `kSecAttrAccessibleWhenUnlocked*`. Below API 28 that flag does not
 * exist and every secret uses [AFTER_FIRST_UNLOCK_KEY].
 *
 * Stored value: `v2:<accessibility>:<key>:<base64(iv + ciphertext)>`. A value
 * without the prefix is a secret stored before it (base64 only, so it never
 * contains `:`), encrypted with [AFTER_FIRST_UNLOCK_KEY], accessibility
 * unknown.
 */
internal data class VaultRecord(val accessibility: Int?, val key: Int, val payload: String) {
    fun encode(): String = "$PREFIX${requireNotNull(accessibility)}:$key:$payload"

    /**
     * The accessibility this record should be stored again with, on a read
     * while the device is unlocked, or null when its key already fits.
     * Secrets from before the format move to the default (`DeviceOnly`):
     * their accessibility was never recorded, and `DeviceOnly` is what
     * `AuthVault::store()` sends unless the app picks another one.
     */
    fun migration(sdk: Int): Int? {
        val wanted = accessibility ?: return DEVICE_ONLY.takeIf { keyFor(DEVICE_ONLY, sdk) != key }
        return wanted.takeIf { keyFor(it, sdk) != key }
    }

    companion object {
        const val AFTER_FIRST_UNLOCK = 1
        const val WHEN_UNLOCKED = 2
        const val DEVICE_ONLY = 3

        const val AFTER_FIRST_UNLOCK_KEY = 1
        const val UNLOCKED_KEY = 2

        /** `KeyGenParameterSpec.Builder.setUnlockedDeviceRequired` (Android 9). */
        const val UNLOCKED_DEVICE_REQUIRED_SDK = 28

        private const val PREFIX = "v2:"
        private val FORMAT = Regex("^v2:([1-3]):([12]):([A-Za-z0-9+/=]+)$")

        fun keyFor(accessibility: Int, sdk: Int): Int {
            require(accessibility in AFTER_FIRST_UNLOCK..DEVICE_ONLY) { "accessibility must be 1, 2 or 3" }
            return if (accessibility != AFTER_FIRST_UNLOCK && sdk >= UNLOCKED_DEVICE_REQUIRED_SDK) UNLOCKED_KEY else AFTER_FIRST_UNLOCK_KEY
        }

        fun of(accessibility: Int, sdk: Int, payload: String) = VaultRecord(accessibility, keyFor(accessibility, sdk), payload)

        fun decode(stored: String): VaultRecord {
            if (!stored.startsWith(PREFIX)) return VaultRecord(null, AFTER_FIRST_UNLOCK_KEY, stored)
            val match = requireNotNull(FORMAT.matchEntire(stored)) { "Credential payload is invalid" }
            val (accessibility, key, payload) = match.destructured
            return VaultRecord(accessibility.toInt(), key.toInt(), payload)
        }
    }
}
