package dev.pam.auth

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.security.KeyFactory
import java.security.KeyStore
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceKeyModuleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val module = DeviceKeyModule(context)
    private val alias = "test.device." + System.nanoTime()

    @After
    fun cleanUp() {
        invoke("delete", mapOf("alias" to WireValue.Text(alias)))
        module.close()
    }

    private fun invoke(method: String, values: Map<String, WireValue>): Pair<ModuleResultStatus, ByteArray> {
        val done = CountDownLatch(1)
        var result: Pair<ModuleResultStatus, ByteArray>? = null
        module.invoke(method, WireMap.encode(values)) { status, payload ->
            result = status to payload
            done.countDown()
        }
        assertTrue("$method timed out", done.await(20, TimeUnit.SECONDS))
        return requireNotNull(result)
    }

    private fun success(method: String, values: Map<String, WireValue>): Map<String, WireValue> {
        val (status, payload) = invoke(method, values)
        assertEquals(String(payload), ModuleResultStatus.SUCCESS, status)
        return WireMap.decode(payload)
    }

    private fun decode(value: WireValue?) =
        Base64.decode((value as WireValue.Text).value, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    @Test
    fun createsNonExportableP256KeyAndSignsVerifiableMessages() {
        val keyAlias = mapOf("alias" to WireValue.Text(alias))
        assertEquals(WireValue.Integer(2), success("exists", keyAlias)["state"])

        val created = success("publicKey", keyAlias)
        assertEquals(WireValue.Flag(true), created["created"])
        val spki = decode(created["publicKey"])
        assertEquals(91, spki.size)
        assertEquals(
            "3059301306072a8648ce3d020106082a8648ce3d030107034200",
            spki.copyOfRange(0, 26).joinToString("") { "%02x".format(it) },
        )
        val protection = (created["protection"] as WireValue.Integer).value
        assertTrue("protection $protection", protection in 1L..3L)

        val message = "GET|/api/account|1793361600|bm9uY2U|c0ffee00-1234-4abc-9def-0123456789ab|hash"
        val signed = success("sign", keyAlias + ("message" to WireValue.Text(message)))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
        val verifier = Signature.getInstance("SHA256withECDSA").apply {
            initVerify(publicKey)
            update(message.toByteArray(Charsets.UTF_8))
        }
        assertTrue(verifier.verify(decode(signed["signature"])))

        val again = success("publicKey", keyAlias)
        assertEquals(WireValue.Flag(false), again["created"])
        assertEquals(created["publicKey"], again["publicKey"])

        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val entry = store.getKey("dev.pam.auth.devicekey.$alias", null)
        assertNotNull(entry)
        assertNull("private key material must not be exportable", entry.encoded)

        assertEquals(WireValue.Integer(1), success("delete", keyAlias)["state"])
        assertEquals(WireValue.Integer(2), success("exists", keyAlias)["state"])
        assertEquals(ModuleResultStatus.FAILURE, invoke("sign", keyAlias + ("message" to WireValue.Text(message))).first)
    }

    @Test
    fun deviceIdIsAStableSha256() {
        val first = success("deviceIdHash", emptyMap())
        val second = success("deviceIdHash", emptyMap())
        val hash = (first["hash"] as WireValue.Text).value
        assertTrue(hash, Regex("^[0-9a-f]{64}$").matches(hash))
        assertEquals(first, second)
    }

    @Test
    fun rejectsUnsafeAliasesAndUnknownMethods() {
        assertEquals(ModuleResultStatus.FAILURE, invoke("publicKey", mapOf("alias" to WireValue.Text("../x"))).first)
        assertEquals(ModuleResultStatus.FAILURE, invoke("publicKey", emptyMap()).first)
        assertEquals(ModuleResultStatus.FAILURE, invoke("export", mapOf("alias" to WireValue.Text(alias))).first)
    }
}
