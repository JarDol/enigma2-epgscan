package pl.jardol.e2stream

import android.app.Application
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SleepCredentialsTest {
    @Test fun encryptedCredentialsSurviveNewStoreWithoutEnteringBackup() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("sleep_credentials", Context.MODE_PRIVATE).edit().clear().commit()
        val key = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")
        val store = SleepCredentials(context) { key }
        val android = AndroidRemoteCredentials(byteArrayOf(1, 2), byteArrayOf(3, 4), byteArrayOf(5, 6))
        val philips = PhilipsCredentials("device", "secret-password", ByteArray(32) { it.toByte() })
        store.saveAndroid(android)
        store.savePhilips(philips)
        val raw = context.getSharedPreferences("sleep_credentials", Context.MODE_PRIVATE).all.toString()
        assertFalse(raw.contains("secret-password"))
        assertFalse(SettingsBackup.values(Prefs(context)).values.contains("secret-password"))
        val reopened = SleepCredentials(context) { key }
        assertArrayEquals(android.privateKey, reopened.android()!!.privateKey)
        assertArrayEquals(android.certificate, reopened.android()!!.certificate)
        assertArrayEquals(android.peerCertificate, reopened.android()!!.peerCertificate)
        assertEquals(philips.pairingKey, reopened.philips()!!.pairingKey)
        assertArrayEquals(philips.fingerprint, reopened.philips()!!.fingerprint)
        assertNotNull(reopened.philips())
    }

    @Test fun credentialsCannotBeDecryptedWithDifferentKey() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("sleep_credentials", Context.MODE_PRIVATE).edit().clear().commit()
        SleepCredentials(context) { SecretKeySpec(ByteArray(16), "AES") }
            .savePhilips(PhilipsCredentials("device", "password", ByteArray(32)))
        try {
            SleepCredentials(context) { SecretKeySpec(ByteArray(16) { 1 }, "AES") }.philips()
            fail("Wrong key must not decrypt credentials")
        } catch (_: java.security.GeneralSecurityException) { }
    }
}
