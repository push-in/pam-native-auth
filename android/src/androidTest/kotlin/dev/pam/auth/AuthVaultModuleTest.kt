package dev.pam.auth

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AuthVaultModuleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val key = "test.session." + System.nanoTime()
    private val preferences get() = context.getSharedPreferences("dev.pam.auth.vault", Context.MODE_PRIVATE)
    private fun storageKey(name: String = key) = Base64.encodeToString(name.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)

    private fun invoke(
        module: AuthVaultModule,
        method: String,
        secret: String? = null,
        accessibility: Long = 3,
        key: String = this.key,
    ): Pair<ModuleResultStatus, ByteArray> {
        val values = mutableMapOf<String, WireValue>("key" to WireValue.Text(key), "accessibility" to WireValue.Integer(accessibility))
        secret?.let { values["secret"] = WireValue.Text(it) }
        var result: Pair<ModuleResultStatus, ByteArray>? = null
        module.invoke(method, WireMap.encode(values)) { status, payload -> result = status to payload }
        return requireNotNull(result)
    }

    @Test
    fun persistsEncryptedAcrossModuleInstancesAndDeletes() {
        val secret = "test-only-session-" + System.nanoTime()
        val first = AuthVaultModule(context)
        val missing = invoke(first, "exists")
        assertEquals(String(missing.second), ModuleResultStatus.SUCCESS, missing.first)
        assertEquals(WireValue.Integer(2), WireMap.decode(missing.second)["state"])
        assertEquals(ModuleResultStatus.SUCCESS, invoke(first, "store", secret).first)
        assertEquals(WireValue.Integer(1), WireMap.decode(invoke(first, "exists").second)["state"])
        assertFalse(preferences.all.values.any { it.toString().contains(secret) })
        val second = AuthVaultModule(context)
        val recovered = invoke(second, "retrieve")
        assertEquals(ModuleResultStatus.SUCCESS, recovered.first)
        assertEquals(WireValue.Text(secret), WireMap.decode(recovered.second)["secret"])
        assertEquals(ModuleResultStatus.SUCCESS, invoke(second, "delete").first)
        assertEquals(WireValue.Integer(2), WireMap.decode(invoke(second, "exists").second)["state"])
        assertEquals(WireValue.Integer(2), WireMap.decode(invoke(first, "retrieve").second)["state"])
    }

    @Test
    fun refusesCorruptCiphertextAndCanReplaceIt() {
        val module = AuthVaultModule(context)
        assertEquals(ModuleResultStatus.SUCCESS, invoke(module, "store", "first").first)
        val stored = preferences.getString(storageKey(), null)!!
        val prefix = stored.substringBeforeLast(':') + ":"
        val bytes = Base64.decode(stored.removePrefix(prefix), Base64.NO_WRAP)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        preferences.edit().putString(storageKey(), prefix + Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
        assertEquals(ModuleResultStatus.FAILURE, invoke(module, "retrieve").first)
        assertEquals(ModuleResultStatus.SUCCESS, invoke(module, "store", "replacement").first)
        assertEquals(WireValue.Text("replacement"), WireMap.decode(invoke(module, "retrieve").second)["secret"])
        invoke(module, "delete")
    }

    @Test
    fun whenUnlockedSecretsAreRefusedByTheKeystoreWhileTheDeviceIsLocked() {
        assumeTrue("setUnlockedDeviceRequired needs API 28", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val module = AuthVaultModule(context)
        val anytime = key + ".after-first-unlock"
        shell("locksettings set-pin $PIN")
        try {
            assertEquals(ModuleResultStatus.SUCCESS, invoke(module, "store", "while-unlocked", accessibility = 2).first)
            assertEquals(ModuleResultStatus.SUCCESS, invoke(module, "store", "after-first-unlock", accessibility = 1, key = anytime).first)
            shell("input keyevent KEYCODE_SLEEP")
            assertTrue("the device did not lock", waitFor { keyguard.isDeviceLocked })

            val refused = invoke(module, "retrieve")
            assertEquals(ModuleResultStatus.FAILURE, refused.first)
            assertEquals("Credential is unavailable while the device is locked", String(refused.second))
            // The Keystore itself refuses the key, not only the module's check.
            val stored = preferences.getString(storageKey(), null)!!
            assertTrue(stored, stored.startsWith("v2:2:2:"))
            val bytes = Base64.decode(stored.substringAfterLast(':'), Base64.NO_WRAP)
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val failure = runCatching {
                val unlockedKey = keyStore.getKey("dev.pam.auth.vault.key.unlocked.v1", null) as SecretKey
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, unlockedKey, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                }.doFinal(bytes.copyOfRange(12, bytes.size))
            }.exceptionOrNull()
            assertNotNull("the unlocked-device key decrypted while the device was locked", failure)
            assertEquals(ModuleResultStatus.FAILURE, invoke(module, "store", "locked", accessibility = 3).first)
            // AfterFirstUnlock stays readable while locked, as on iOS.
            val anytimeResult = invoke(module, "retrieve", key = anytime)
            assertEquals(ModuleResultStatus.SUCCESS, anytimeResult.first)
            assertEquals(WireValue.Text("after-first-unlock"), WireMap.decode(anytimeResult.second)["secret"])

            unlock()
            assertTrue("the device did not unlock", waitFor { !keyguard.isDeviceLocked })
            val recovered = invoke(module, "retrieve")
            assertEquals(String(recovered.second), ModuleResultStatus.SUCCESS, recovered.first)
            assertEquals(WireValue.Text("while-unlocked"), WireMap.decode(recovered.second)["secret"])
        } finally {
            if (keyguard.isDeviceLocked) unlock()
            shell("locksettings clear --old $PIN")
            invoke(module, "delete")
            invoke(module, "delete", key = anytime)
        }
    }

    @Test
    fun secretsStoredBeforeTheAccessibilityWasHonouredStayReadableAndMove() {
        val module = AuthVaultModule(context)
        // An AfterFirstUnlock record is encrypted with the key every secret
        // used before; without its prefix it is exactly the old format.
        assertEquals(ModuleResultStatus.SUCCESS, invoke(module, "store", "old-secret", accessibility = 1).first)
        val stored = preferences.getString(storageKey(), null)!!
        assertTrue(stored, stored.startsWith("v2:1:1:"))
        preferences.edit().putString(storageKey(), stored.removePrefix("v2:1:1:")).commit()

        val read = invoke(AuthVaultModule(context), "retrieve")
        assertEquals(String(read.second), ModuleResultStatus.SUCCESS, read.first)
        assertEquals(WireValue.Text("old-secret"), WireMap.decode(read.second)["secret"])
        val migrated = preferences.getString(storageKey(), null)!!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            assertTrue(migrated, migrated.startsWith("v2:3:2:"))
        } else {
            assertFalse(migrated, migrated.startsWith("v2:"))
        }
        assertEquals(WireValue.Text("old-secret"), WireMap.decode(invoke(AuthVaultModule(context), "retrieve").second)["secret"])
        invoke(module, "delete")
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun unlock() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        SystemClock.sleep(500)
        shell("input text $PIN")
        shell("input keyevent KEYCODE_ENTER")
    }

    private fun waitFor(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    private companion object {
        const val PIN = "1357"
    }
}
