package pl.jardol.e2stream

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SleepCredentials(context: Context, private val testKey: ((Boolean) -> SecretKey)? = null) {
    companion object {
        private val keyLock = Any()
    }

    private val prefs = context.applicationContext.getSharedPreferences("sleep_credentials", Context.MODE_PRIVATE)
    private val alias = "e2stream_sleep_credentials"

    private fun key(create: Boolean): SecretKey = synchronized(keyLock) {
        testKey?.let { return@synchronized it(create) }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null)
        if (existing != null) return@synchronized existing as? SecretKey
            ?: throw java.security.GeneralSecurityException("Invalid sleep credential key")
        if (!create) throw IOException("Sleep credential encryption key unavailable")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        generator.generateKey()
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.NO_WRAP)

    @Synchronized private fun save(name: String, data: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(data.toString().toByteArray(Charsets.UTF_8))
        val value = JSONObject().put("iv", encode(cipher.iv)).put("data", encode(encrypted))
        if (!prefs.edit().putString(name, value.toString()).commit()) throw IOException("Cannot save sleep credentials")
    }

    @Synchronized private fun load(name: String): JSONObject? {
        val value = prefs.getString(name, null) ?: return null
        val encrypted = JSONObject(value)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, decode(encrypted.getString("iv"))))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        return JSONObject(String(cipher.doFinal(decode(encrypted.getString("data"))), Charsets.UTF_8))
    }

    fun has(method: String) = prefs.contains(method)

    fun saveAndroid(value: AndroidRemoteCredentials) = save("remote", JSONObject()
        .put("privateKey", encode(value.privateKey)).put("certificate", encode(value.certificate))
        .put("peerCertificate", encode(value.peerCertificate)))

    fun android(): AndroidRemoteCredentials? = load("remote")?.let {
        AndroidRemoteCredentials(decode(it.getString("privateKey")), decode(it.getString("certificate")),
            decode(it.getString("peerCertificate")))
    }

    fun savePhilips(value: PhilipsCredentials) = save("philips", JSONObject()
        .put("deviceId", value.deviceId).put("pairingKey", value.pairingKey).put("fingerprint", encode(value.fingerprint)))

    fun philips(): PhilipsCredentials? = load("philips")?.let {
        PhilipsCredentials(it.getString("deviceId"), it.getString("pairingKey"), decode(it.getString("fingerprint")))
    }

}
