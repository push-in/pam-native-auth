package dev.pam.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.modules.NativeModule
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Non-exportable ECDSA P-256 device keys in the Android Keystore (StrongBox when the device has one).
 * No method returns private key material: PHP only receives the SPKI public key and signatures.
 */
class DeviceKeyModule(context: Context) : NativeModule, AutoCloseable {
    private val context = context.applicationContext
    private val keyStore by lazy { KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) } }

    // Key generation and StrongBox signing can take hundreds of milliseconds: never on the caller's thread.
    private val worker: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "pam-device-key").apply { isDaemon = true } }
    }

    override fun invoke(method: String, payload: ByteArray, completion: ModuleCompletion) {
        val values = runCatching { WireMap.decode(payload) }.getOrElse {
            completion.failure(it)
            return
        }
        worker.execute {
            runCatching {
                when (method) {
                    "exists" -> mapOf("state" to state(keyStore.containsAlias(alias(values))))
                    "publicKey" -> publicKey(alias(values))
                    "sign" -> sign(alias(values), values.text("message"))
                    "delete" -> delete(alias(values))
                    "deviceIdHash" -> deviceIdHash()
                    else -> error("Unknown method: $method")
                }
            }.onSuccess { completion.success(it) }
                .onFailure { completion.failure(it) }
        }
    }

    override fun close() {
        worker.shutdown()
    }

    private fun publicKey(alias: String): Map<String, WireValue> {
        val created = !keyStore.containsAlias(alias)
        val privateKey = if (created) generate(alias) else privateKey(alias)
        val certificate = keyStore.getCertificate(alias) ?: error("Device key has no public key")
        return mapOf(
            "publicKey" to WireValue.Text(encode(certificate.publicKey.encoded)),
            "protection" to WireValue.Integer(protection(privateKey).toLong()),
            "created" to WireValue.Flag(created),
        )
    }

    private fun sign(alias: String, message: String): Map<String, WireValue> {
        require(message.isNotEmpty() && message.length <= MAX_MESSAGE_CHARS) { "message must contain 1-65536 characters" }
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey(alias))
            update(message.toByteArray(Charsets.UTF_8))
            sign()
        }
        return mapOf("signature" to WireValue.Text(encode(signature)))
    }

    private fun delete(alias: String): Map<String, WireValue> {
        if (!keyStore.containsAlias(alias)) return mapOf("state" to state(false))
        keyStore.deleteEntry(alias)
        return mapOf("state" to state(true))
    }

    /** ANDROID_ID survives reinstalls (scoped to the signing key and user since Android 8). Only its hash leaves. */
    @SuppressLint("HardwareIds")
    private fun deviceIdHash(): Map<String, WireValue> {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return mapOf("state" to state(false))
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return mapOf("state" to state(true), "hash" to WireValue.Text(digest.joinToString("") { "%02x".format(it) }))
    }

    private fun generate(alias: String): PrivateKey {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        ) {
            try {
                return generate(alias, strongBox = true)
            } catch (_: ProviderException) {
                // StrongBoxUnavailableException or a StrongBox that rejects the spec: use the TEE instead.
                runCatching { keyStore.deleteEntry(alias) }
            }
        }
        return generate(alias, strongBox = false)
    }

    private fun generate(alias: String, strongBox: Boolean): PrivateKey {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setIsStrongBoxBacked(true)
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE).run {
            initialize(builder.build())
            generateKeyPair().private
        }
    }

    private fun privateKey(alias: String): PrivateKey =
        keyStore.getKey(alias, null) as? PrivateKey ?: error("Device key not found")

    /** 1 software, 2 trusted execution environment, 3 secure element (StrongBox). */
    @Suppress("DEPRECATION")
    private fun protection(key: PrivateKey): Int = runCatching {
        val info = KeyFactory.getInstance(key.algorithm, ANDROID_KEY_STORE).getKeySpec(key, KeyInfo::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> 3
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> 2
                else -> 1
            }
        } else if (info.isInsideSecureHardware) {
            2
        } else {
            1
        }
    }.getOrDefault(1)

    private fun alias(values: Map<String, WireValue>): String {
        val alias = values.text("alias")
        require(ALIAS.matches(alias)) { "alias must be 1-128 safe ASCII characters" }
        return ALIAS_PREFIX + alias
    }

    private fun state(present: Boolean) = WireValue.Integer(if (present) 1 else 2)
    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
    private fun Map<String, WireValue>.text(key: String) = (get(key) as? WireValue.Text)?.value ?: error("$key is required")
    private fun ModuleCompletion.success(values: Map<String, WireValue>) = complete(ModuleResultStatus.SUCCESS, WireMap.encode(values))
    private fun ModuleCompletion.failure(error: Throwable) =
        complete(ModuleResultStatus.FAILURE, (error.message ?: "Device key failure").toByteArray())

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val ALIAS_PREFIX = "dev.pam.auth.devicekey."
        const val MAX_MESSAGE_CHARS = 65_536
        val ALIAS = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
    }
}
