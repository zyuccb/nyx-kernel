package me.weishu.kernelsu.data.privacy

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class VaultEntry(
    val id: String,
    val title: String,
    val secret: String,
    val note: String,
    val createdAt: Long,
)

data class TimelineEntry(
    val id: String,
    val time: Long,
    val action: String,
    val detail: String,
    val result: String,
    val success: Boolean,
)

data class LeaseRecord(
    val id: String,
    val packageName: String,
    val label: String,
    val uid: Int,
    val mode: String,
    val createdAt: Long,
    val expiresAt: Long,
)

data class PrivacyState(
    val vault: List<VaultEntry> = emptyList(),
    val timeline: List<TimelineEntry> = emptyList(),
    val leases: List<LeaseRecord> = emptyList(),
    val registeredPaths: List<String> = emptyList(),
)

enum class VaultMode { REAL, DECOY }

data class UnlockOutcome(
    val mode: VaultMode,
    val state: PrivacyState,
)

/**
 * Local encrypted store for the privacy center.
 *
 * Two independent vault keys (real / decoy) are derived from the two PINs with
 * PBKDF2-HMAC-SHA256 and wrapped with AES-256-GCM. Everything in the real vault
 * (file vault entries, timeline, leases, locally registered paths) and the decoy
 * state is stored only as AES-GCM ciphertext in private SharedPreferences.
 *
 * The real key is additionally wrapped by an Android Keystore AES-GCM key so
 * that "系统锁屏验证" can unlock the real state without re-entering the PIN. The
 * device-credential check itself is performed by the caller with
 * KeyguardManager before this method is invoked.
 */
class PrivacyStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var realKey: ByteArray? = null
    private var decoyKey: ByteArray? = null

    fun isConfigured(): Boolean = prefs.getBoolean(KEY_CONFIGURED, false) &&
        prefs.contains(KEY_REAL_SALT) && prefs.contains(KEY_DECOY_SALT)

    fun hasDeviceWrap(): Boolean =
        prefs.contains(KEY_DEVICE_IV) && prefs.contains(KEY_DEVICE_CT)

    fun isUnlocked(): Boolean = realKey != null || decoyKey != null

    fun setup(realPin: String, decoyPin: String) {
        require(realPin.length >= 4 && realPin.all { it.isDigit() }) {
            "真实 PIN 至少 4 位数字"
        }
        require(decoyPin.length >= 4 && decoyPin.all { it.isDigit() }) {
            "诱饵 PIN 至少 4 位数字"
        }
        require(realPin != decoyPin) { "诱饵 PIN 不能与真实 PIN 相同" }

        val newRealKey = randomBytes(32)
        val newDecoyKey = randomBytes(32)
        val realSalt = randomBytes(16)
        val decoySalt = randomBytes(16)
        val realWrap = wrapWithPin(newRealKey, realPin, realSalt)
        val decoyWrap = wrapWithPin(newDecoyKey, decoyPin, decoySalt)
        val emptyReal = encrypt(encodeState(PrivacyState()), newRealKey)
        val emptyDecoy = encrypt(encodeState(PrivacyState()), newDecoyKey)
        val deviceWrap = runCatching { wrapWithDeviceKey(newRealKey) }.getOrNull()

        val editor = prefs.edit()
            .clear()
            .putBoolean(KEY_CONFIGURED, true)
            .putString(KEY_REAL_SALT, realSalt.toB64())
            .putString(KEY_DECOY_SALT, decoySalt.toB64())
            .putString(KEY_REAL_WRAP_IV, realWrap.iv.toB64())
            .putString(KEY_REAL_WRAP_CT, realWrap.ct.toB64())
            .putString(KEY_DECOY_WRAP_IV, decoyWrap.iv.toB64())
            .putString(KEY_DECOY_WRAP_CT, decoyWrap.ct.toB64())
            .putString(KEY_REAL_STATE_IV, emptyReal.iv.toB64())
            .putString(KEY_REAL_STATE_CT, emptyReal.ct.toB64())
            .putString(KEY_DECOY_STATE_IV, emptyDecoy.iv.toB64())
            .putString(KEY_DECOY_STATE_CT, emptyDecoy.ct.toB64())
        if (deviceWrap != null) {
            editor.putString(KEY_DEVICE_IV, deviceWrap.copyOfRange(0, GCM_IV_BYTES).toB64())
            editor.putString(KEY_DEVICE_CT, deviceWrap.copyOfRange(GCM_IV_BYTES, deviceWrap.size).toB64())
        }
        editor.commit()
        // Enter the real vault unlocked; the caller just proved knowledge of the
        // real PIN while creating it. The decoy key is not retained.
        clearKeys()
        realKey = newRealKey
    }

    /** Returns null when the PIN matches neither the real nor the decoy PIN. */
    fun unlock(pin: String): UnlockOutcome? {
        if (!isConfigured()) return null
        val realSalt = prefs.getString(KEY_REAL_SALT, null)?.fromB64() ?: return null
        val decoySalt = prefs.getString(KEY_DECOY_SALT, null)?.fromB64() ?: return null
        tryRealKey(pin, realSalt)?.let { key ->
            val state = decryptRealState(key) ?: return null
            clearKeys()
            realKey = key
            return UnlockOutcome(VaultMode.REAL, state)
        }
        tryDecoyKey(pin, decoySalt)?.let { key ->
            val state = decryptDecoyState(key) ?: PrivacyState()
            clearKeys()
            decoyKey = key
            return UnlockOutcome(VaultMode.DECOY, state)
        }
        return null
    }

    /** Unlocks the real vault after the caller has verified the device credential. */
    fun unlockWithDevice(): UnlockOutcome? {
        if (!isConfigured() || !hasDeviceWrap()) return null
        val key = runCatching { unwrapWithDeviceKey() }.getOrNull() ?: return null
        // The wrapped key decrypted but the state blob could not be read: this is
        // corruption, not an empty vault, so report failure instead of faking data.
        val state = decryptRealState(key) ?: run {
            key.fill(0)
            return null
        }
        clearKeys()
        realKey = key
        return UnlockOutcome(VaultMode.REAL, state)
    }

    /** Persists the real state using the currently unlocked real key. */
    fun saveRealState(state: PrivacyState) {
        val key = realKey ?: throw IllegalStateException("真实保险箱未解锁")
        val payload = encrypt(encodeState(state), key)
        prefs.edit()
            .putString(KEY_REAL_STATE_IV, payload.iv.toB64())
            .putString(KEY_REAL_STATE_CT, payload.ct.toB64())
            .apply()
    }

    /** Persists the decoy state using the currently unlocked decoy key. */
    fun saveDecoyState(state: PrivacyState) {
        val key = decoyKey ?: throw IllegalStateException("诱饵保险箱未解锁")
        val payload = encrypt(encodeState(state), key)
        prefs.edit()
            .putString(KEY_DECOY_STATE_IV, payload.iv.toB64())
            .putString(KEY_DECOY_STATE_CT, payload.ct.toB64())
            .apply()
    }

    /** Drops the in-memory keys and makes the vault locked again. */
    fun lock() {
        clearKeys()
    }

    /** Deletes all PINs, keys, encrypted data and Keystore wrapping. */
    fun reset() {
        clearKeys()
        prefs.edit().clear().commit()
        runCatching {
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(DEVICE_KEY_ALIAS)) keyStore.deleteEntry(DEVICE_KEY_ALIAS)
        }
    }

    private fun tryRealKey(pin: String, salt: ByteArray): ByteArray? {
        val iv = prefs.getString(KEY_REAL_WRAP_IV, null)?.fromB64() ?: return null
        val ct = prefs.getString(KEY_REAL_WRAP_CT, null)?.fromB64() ?: return null
        return unwrapWithPin(newWrap(pin, salt), iv, ct)
    }

    private fun tryDecoyKey(pin: String, salt: ByteArray): ByteArray? {
        val iv = prefs.getString(KEY_DECOY_WRAP_IV, null)?.fromB64() ?: return null
        val ct = prefs.getString(KEY_DECOY_WRAP_CT, null)?.fromB64() ?: return null
        return unwrapWithPin(newWrap(pin, salt), iv, ct)
    }

    private fun decryptRealState(key: ByteArray): PrivacyState? {
        val iv = prefs.getString(KEY_REAL_STATE_IV, null)?.fromB64() ?: return null
        val ct = prefs.getString(KEY_REAL_STATE_CT, null)?.fromB64() ?: return null
        return runCatching { decodeState(decrypt(iv, ct, key)) }.getOrNull()
    }

    private fun decryptDecoyState(key: ByteArray): PrivacyState? {
        val iv = prefs.getString(KEY_DECOY_STATE_IV, null)?.fromB64() ?: return null
        val ct = prefs.getString(KEY_DECOY_STATE_CT, null)?.fromB64() ?: return null
        return runCatching { decodeState(decrypt(iv, ct, key)) }.getOrNull()
    }

    private fun clearKeys() {
        realKey?.fill(0)
        decoyKey?.fill(0)
        realKey = null
        decoyKey = null
    }

    private fun wrapWithDeviceKey(key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateDeviceKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(key)
        return iv + ct
    }

    private fun unwrapWithDeviceKey(): ByteArray {
        val iv = prefs.getString(KEY_DEVICE_IV, null)?.fromB64() ?: throw IllegalStateException("无系统验证数据")
        val ct = prefs.getString(KEY_DEVICE_CT, null)?.fromB64() ?: throw IllegalStateException("无系统验证数据")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateDeviceKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    private fun getOrCreateDeviceKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getEntry(DEVICE_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = javax.crypto.KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                DEVICE_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    // ---- pin-based wrapping ----

    private data class Wrapped(val iv: ByteArray, val ct: ByteArray)

    private fun newWrap(pin: String, salt: ByteArray): ByteArray {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return factory.generateSecret(spec).encoded
    }

    private fun wrapWithPin(key: ByteArray, pin: String, salt: ByteArray): Wrapped {
        val derived = newWrap(pin, salt)
        return encrypt(key, derived)
    }

    private fun unwrapWithPin(derived: ByteArray, iv: ByteArray, ct: ByteArray): ByteArray? =
        runCatching { decrypt(iv, ct, derived) }.getOrNull()

    private fun encrypt(plain: ByteArray, key: ByteArray): Wrapped {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return Wrapped(cipher.iv, cipher.doFinal(plain))
    }

    private fun decrypt(iv: ByteArray, ct: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    // ---- JSON state coding ----

    private fun encodeState(state: PrivacyState): ByteArray {
        val root = JSONObject()
        root.put("vault", JSONArray().apply {
            state.vault.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("title", e.title)
                    put("secret", e.secret)
                    put("note", e.note)
                    put("createdAt", e.createdAt)
                })
            }
        })
        root.put("timeline", JSONArray().apply {
            state.timeline.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("time", e.time)
                    put("action", e.action)
                    put("detail", e.detail)
                    put("result", e.result)
                    put("success", e.success)
                })
            }
        })
        root.put("leases", JSONArray().apply {
            state.leases.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("packageName", e.packageName)
                    put("label", e.label)
                    put("uid", e.uid)
                    put("mode", e.mode)
                    put("createdAt", e.createdAt)
                    put("expiresAt", e.expiresAt)
                })
            }
        })
        root.put("registeredPaths", JSONArray().apply {
            state.registeredPaths.forEach { put(it) }
        })
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    private fun decodeState(bytes: ByteArray): PrivacyState {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        val vault = root.optJSONArray("vault")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    VaultEntry(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        secret = o.optString("secret"),
                        note = o.optString("note"),
                        createdAt = o.optLong("createdAt"),
                    )
                }
            }
        }.orEmpty()
        val timeline = root.optJSONArray("timeline")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    TimelineEntry(
                        id = o.optString("id"),
                        time = o.optLong("time"),
                        action = o.optString("action"),
                        detail = o.optString("detail"),
                        result = o.optString("result"),
                        success = o.optBoolean("success"),
                    )
                }
            }
        }.orEmpty()
        val leases = root.optJSONArray("leases")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    LeaseRecord(
                        id = o.optString("id"),
                        packageName = o.optString("packageName"),
                        label = o.optString("label"),
                        uid = o.optInt("uid"),
                        mode = o.optString("mode"),
                        createdAt = o.optLong("createdAt"),
                        expiresAt = o.optLong("expiresAt"),
                    )
                }
            }
        }.orEmpty()
        val paths = root.optJSONArray("registeredPaths")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }.orEmpty()
        return PrivacyState(vault, timeline, leases, paths)
    }

    private fun ByteArray.toB64(): String = Base64.encodeToString(this, Base64.NO_WRAP)
    private fun String.fromB64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

    companion object {
        const val PREFS = "nyx_privacy"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val DEVICE_KEY_ALIAS = "nyx_privacy_vault_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val PBKDF2_ITERATIONS = 120_000

        private const val KEY_CONFIGURED = "privacy_configured"
        private const val KEY_REAL_SALT = "privacy_real_salt"
        private const val KEY_DECOY_SALT = "privacy_decoy_salt"
        private const val KEY_REAL_WRAP_IV = "privacy_real_wrap_iv"
        private const val KEY_REAL_WRAP_CT = "privacy_real_wrap_ct"
        private const val KEY_DECOY_WRAP_IV = "privacy_decoy_wrap_iv"
        private const val KEY_DECOY_WRAP_CT = "privacy_decoy_wrap_ct"
        private const val KEY_REAL_STATE_IV = "privacy_real_state_iv"
        private const val KEY_REAL_STATE_CT = "privacy_real_state_ct"
        private const val KEY_DECOY_STATE_IV = "privacy_decoy_state_iv"
        private const val KEY_DECOY_STATE_CT = "privacy_decoy_state_ct"
        private const val KEY_DEVICE_IV = "privacy_device_iv"
        private const val KEY_DEVICE_CT = "privacy_device_ct"
    }
}
