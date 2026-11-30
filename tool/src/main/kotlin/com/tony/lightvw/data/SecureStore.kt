package com.tony.lightvw.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Credentials and tokens live in the tool's DataStore, encrypted with a non-exportable
 * AES-GCM key held by the Android Keystore. Nothing is sent anywhere except Volkswagen.
 */
class SecureStore(
    private val dataStore: DataStore<Preferences>,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun credentials(): VwCredentials? =
        read(CREDENTIALS_KEY)?.let { runCatching { json.decodeFromString<VwCredentials>(it) }.getOrNull() }

    suspend fun saveCredentials(credentials: VwCredentials) {
        write(CREDENTIALS_KEY, json.encodeToString(credentials))
    }

    suspend fun clearCredentials() {
        dataStore.edit { it.remove(CREDENTIALS_KEY) }
    }

    suspend fun session(): VwSession? =
        read(SESSION_KEY)?.let { runCatching { json.decodeFromString<VwSession>(it) }.getOrNull() }

    suspend fun saveSession(session: VwSession) {
        write(SESSION_KEY, json.encodeToString(session))
    }

    suspend fun clearSession() {
        dataStore.edit { it.remove(SESSION_KEY) }
    }

    suspend fun clearAll() {
        dataStore.edit { prefs ->
            prefs.remove(CREDENTIALS_KEY)
            prefs.remove(SESSION_KEY)
        }
    }

    private suspend fun read(key: Preferences.Key<String>): String? {
        val encoded = dataStore.data.first()[key] ?: return null
        return runCatching { decrypt(encoded) }.getOrNull()
    }

    private suspend fun write(key: Preferences.Key<String>, value: String) {
        val encrypted = encrypt(value)
        dataStore.edit { it[key] = encrypted }
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > IV_LENGTH) { "Stored session is corrupt" }
        val iv = packed.copyOfRange(0, IV_LENGTH)
        val cipherText = packed.copyOfRange(IV_LENGTH, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "lightvw-session-v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        val CREDENTIALS_KEY = stringPreferencesKey("credentials_v1")
        val SESSION_KEY = stringPreferencesKey("session_v1")
    }
}
