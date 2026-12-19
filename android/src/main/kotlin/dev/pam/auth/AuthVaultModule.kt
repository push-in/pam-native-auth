package dev.pam.auth

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.modules.NativeModule
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// UseKtx: SharedPreferences.edit {} drops commit()'s result, which says
// whether the secret reached the disk.
@SuppressLint("UseKtx")
class AuthVaultModule(context: Context) : NativeModule {
    private val preferences = context.applicationContext.getSharedPreferences("dev.pam.auth.vault", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val keyguard = context.applicationContext.getSystemService(KeyguardManager::class.java)

    override fun invoke(method: String, payload: ByteArray, completion: ModuleCompletion) {
        runCatching {
            val values = WireMap.decode(payload)
            when (method) {
                "store" -> store(values.text("key"), values.text("secret"), values.accessibility())
                "exists" -> exists(values.text("key"))
                "retrieve" -> retrieve(values.text("key"))
                "delete" -> delete(values.text("key"))
                else -> error("Unknown method: $method")
            }
        }.onSuccess { completion.success(it) }
            .onFailure { completion.failure(it) }
    }

    private fun store(key: String, secret: String, accessibility: Int): Map<String, WireValue> {
        write(key, secret, accessibility)
        return mapOf("state" to WireValue.Integer(1))
    }

    private fun write(key: String, secret: String, accessibility: Int) {
        val keyId = VaultRecord.keyFor(accessibility, Build.VERSION.SDK_INT)
        check(keyId != VaultRecord.UNLOCKED_KEY || !deviceLocked()) { "Credential cannot be stored while the device is locked" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(keyId))
        val ciphertext = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        val record = VaultRecord(accessibility, keyId, Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP))
        check(preferences.edit().putString(storageKey(key), record.encode()).commit()) { "Credential could not be persisted" }
    }

    private fun retrieve(key: String): Map<String, WireValue> {
        val stored = preferences.getString(storageKey(key), null)
            ?: return mapOf("state" to WireValue.Integer(2))
        val record = VaultRecord.decode(stored)
        check(record.key != VaultRecord.UNLOCKED_KEY || !deviceLocked()) { "Credential is unavailable while the device is locked" }
        val bytes = Base64.decode(record.payload, Base64.NO_WRAP)
        require(bytes.size > 12) { "Credential payload is invalid" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(record.key), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val secret = cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
        // Secrets stored before the accessibility was honoured (or before an
        // OS update to API 28) move to the key their accessibility asks for.
        // The read already succeeded: a failed migration leaves the old
        // record in place and is tried again on the next read.
        record.migration(Build.VERSION.SDK_INT)?.let { accessibility ->
            if (!deviceLocked()) runCatching { write(key, secret, accessibility) }
        }
        return mapOf("state" to WireValue.Integer(1), "secret" to WireValue.Text(secret))
    }

    private fun exists(key: String): Map<String, WireValue> = mapOf(
        "state" to WireValue.Integer(if (preferences.contains(storageKey(key))) 1 else 2),
    )

    private fun delete(key: String): Map<String, WireValue> {
        val storageKey = storageKey(key)
        if (!preferences.contains(storageKey)) return mapOf("state" to WireValue.Integer(2))
        check(preferences.edit().remove(storageKey).commit()) { "Credential could not be deleted" }
        return mapOf("state" to WireValue.Integer(1))
    }

    private fun deviceLocked(): Boolean = keyguard?.isDeviceLocked == true

    private fun encryptionKey(keyId: Int): SecretKey {
        val alias = if (keyId == VaultRecord.UNLOCKED_KEY) UNLOCKED_KEY_ALIAS else KEY_ALIAS
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
            if (keyId == VaultRecord.UNLOCKED_KEY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                spec.setUnlockedDeviceRequired(true)
            }
            init(spec.build())
            generateKey()
        }
    }

    private fun storageKey(key: String) = Base64.encodeToString(key.toByteArray(Charsets.UTF_8), Base64.NO_WRAP or Base64.URL_SAFE)
    private fun Map<String, WireValue>.text(key: String) = (get(key) as? WireValue.Text)?.value ?: error("$key is required")
    private fun Map<String, WireValue>.accessibility(): Int = when (val value = get("accessibility")) {
        null -> VaultRecord.DEVICE_ONLY
        is WireValue.Integer -> {
            require(value.value in VaultRecord.AFTER_FIRST_UNLOCK..VaultRecord.DEVICE_ONLY) { "accessibility must be 1, 2 or 3" }
            value.value.toInt()
        }
        else -> error("accessibility must be an integer")
    }
    private fun ModuleCompletion.success(values: Map<String, WireValue>) = complete(ModuleResultStatus.SUCCESS, WireMap.encode(values))
    private fun ModuleCompletion.failure(error: Throwable) = complete(ModuleResultStatus.FAILURE, (error.message ?: "Auth vault failure").toByteArray())

    private companion object {
        /** `AfterFirstUnlock`, and every secret stored before accessibility was honoured. */
        const val KEY_ALIAS = "dev.pam.auth.vault.key.v1"
        /** `WhenUnlocked` and `DeviceOnly`: refused by the Keystore while the device is locked (API 28+). */
        const val UNLOCKED_KEY_ALIAS = "dev.pam.auth.vault.key.unlocked.v1"
    }
}
