package vn.asis.core.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import vn.asis.core.common.AsisLog
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

private val Context.secretsDataStore: DataStore<Preferences> by preferencesDataStore(name = "asis_secrets")

class SecretStore(context: Context) {

    private val store = context.applicationContext.secretsDataStore
    private val valueCache = ConcurrentHashMap<String, String>()
    private val keyLock = Any()

    @Volatile
    private var cachedHasPin: Boolean? = null

    @Volatile
    private var cachedSecretKey: SecretKey? = null

    suspend fun put(name: String, value: String) {
        withContext(Dispatchers.IO) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            val encoded = Base64.encodeToString(combined, Base64.NO_WRAP)
            store.edit { it[stringPreferencesKey(name)] = encoded }
            valueCache[name] = value
        }
    }

    suspend fun get(name: String): String? {
        valueCache[name]?.let { cached ->
            return if (cached == NULL_SENTINEL) null else cached
        }
        return withContext(Dispatchers.IO) {
            valueCache[name]?.let { cached ->
                return@withContext if (cached == NULL_SENTINEL) null else cached
            }
            val encoded = store.data.first()[stringPreferencesKey(name)]
            if (encoded == null) {
                valueCache[name] = NULL_SENTINEL
                return@withContext null
            }
            try {
                val combined = Base64.decode(encoded, Base64.NO_WRAP)
                if (combined.size <= IV_SIZE_BYTES) {
                    valueCache[name] = NULL_SENTINEL
                    return@withContext null
                }
                val iv = combined.copyOfRange(0, IV_SIZE_BYTES)
                val ciphertext = combined.copyOfRange(IV_SIZE_BYTES, combined.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
                val decrypted = String(cipher.doFinal(ciphertext), Charsets.UTF_8)
                valueCache[name] = decrypted
                decrypted
            } catch (t: Throwable) {
                AsisLog.e("Failed to decrypt secret '$name'", t)
                null
            }
        }
    }

    suspend fun remove(name: String) {
        store.edit { it.remove(stringPreferencesKey(name)) }
        valueCache[name] = NULL_SENTINEL
    }

    suspend fun hasPin(): Boolean {
        cachedHasPin?.let { return it }
        return withContext(Dispatchers.IO) {
            cachedHasPin?.let { return@withContext it }
            val result = !store.data.first()[KEY_PARENT_PIN_HASH].isNullOrBlank()
            cachedHasPin = result
            result
        }
    }

    suspend fun setPin(pin: String) {
        withContext(Dispatchers.IO) {
            val salt = ByteArray(PIN_SALT_BYTES).apply { SecureRandom().nextBytes(this) }
            val hash = pbkdf2(pin, salt)
            val stored = "${Base64.encodeToString(salt, Base64.NO_WRAP)}:${Base64.encodeToString(hash, Base64.NO_WRAP)}"
            store.edit { it[KEY_PARENT_PIN_HASH] = stored }
            cachedHasPin = true
        }
    }

    suspend fun verifyPin(pin: String): Boolean = withContext(Dispatchers.IO) {
        val stored = store.data.first()[KEY_PARENT_PIN_HASH] ?: return@withContext false
        val parts = stored.split(":")
        if (parts.size != 2) return@withContext false
        return@withContext try {
            val salt = Base64.decode(parts[0], Base64.NO_WRAP)
            val expectedHash = Base64.decode(parts[1], Base64.NO_WRAP)
            val actualHash = pbkdf2(pin, salt)
            MessageDigest.isEqual(expectedHash, actualHash)
        } catch (t: Throwable) {
            AsisLog.w("verifyPin error", t)
            false
        }
    }

    suspend fun clearPin() {
        store.edit { it.remove(KEY_PARENT_PIN_HASH) }
        cachedHasPin = false
    }

    private fun pbkdf2(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PIN_ITERATIONS, PIN_KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(PIN_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun getOrCreateKey(): SecretKey {
        cachedSecretKey?.let { return it }
        synchronized(keyLock) {
            cachedSecretKey?.let { return it }
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
            if (existing != null) {
                cachedSecretKey = existing.secretKey
                return existing.secretKey
            }

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey().also { cachedSecretKey = it }
        }
    }

    companion object {
        const val GEMINI_API_KEY = "gemini_api_key"
        const val FPT_API_KEY = "fpt_api_key"
        const val TELEGRAM_BOT_TOKEN = "telegram_bot_token"
        private const val NULL_SENTINEL = "__ASIS_NULL_SENTINEL__"

        private val KEY_PARENT_PIN_HASH = stringPreferencesKey("parent_pin_hash")
        private const val PIN_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val PIN_ITERATIONS = 10_000
        private const val PIN_KEY_BITS = 256
        private const val PIN_SALT_BYTES = 16

        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "asis_secret_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE_BYTES = 12
        private const val TAG_BITS = 128
    }
}
