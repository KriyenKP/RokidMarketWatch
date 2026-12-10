package com.rokid.marketwatch.setup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.rokid.marketwatch.exness.Credentials
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps the user's Exness credentials in app-private storage, encrypted with an AES key that
 * lives in the Android Keystore (never leaves the device's key store).
 */
class CredentialStore(context: Context) {

    private val prefs = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)

    fun load(): Credentials? {
        val blob = prefs.getString(KEY_BLOB, null) ?: return null
        return runCatching {
            val (iv, data) = blob.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            val o = JSONObject(String(cipher.doFinal(data), Charsets.UTF_8))
            Credentials(o.getString("apiKey"), o.getString("secret"), o.getString("account"), o.getString("gateway"))
        }.onFailure { Log.w(TAG, "stored credentials unreadable; clearing", it); clear() }.getOrNull()
    }

    fun save(c: Credentials) {
        val json = JSONObject().put("apiKey", c.apiKey).put("secret", c.secretHex)
            .put("account", c.accountId).put("gateway", c.gateway).toString()
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
        prefs.edit().putString(KEY_BLOB, blob).apply()
    }

    fun clear() = prefs.edit().remove(KEY_BLOB).apply()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    private companion object {
        const val TAG = "CredentialStore"
        const val ALIAS = "marketwatch-credentials"
        const val KEY_BLOB = "blob"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
