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
import javax.crypto.spec.GCMParameterSpec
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

/**
 * Device-bound encrypted store for the privacy center.
 *
 * The vault, timeline, leases and locally registered paths are stored as
 * AES-256-GCM ciphertext in private SharedPreferences. A random data key is
 * wrapped by an Android Keystore AES key with no user-authentication
 * requirement, so the page opens without a PIN or system credential prompt.
 *
 * Removing the password gate means anyone who can open this app and reach the
 * page can read these records. Access control is delegated to the operating
 * system's lock screen and app-level access, not to a separate PIN.
 */
class PrivacyStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var realKey: ByteArray? = null

    fun isConfigured(): Boolean = prefs.getBoolean(KEY_CONFIGURED, false)

    fun isUnlocked(): Boolean = realKey != null

    /**
     * Opens the existing device-bound vault, or creates a new empty one on
     * first use. Legacy PIN data with a device wrap is migrated automatically;
     * data that has no device wrap is left untouched and reported as an error.
     */
    fun openOrCreate(): PrivacyState {
        if (!isConfigured()) return initialize()
        if (!hasDeviceWrap()) {
            throw IllegalStateException("旧版 PIN 加密数据缺少设备密钥包装，无法自动打开。可在隐私中心重置后重新初始化")
        }
        val key = unwrapWithDeviceKey()
        val state = decryptRealState(key) ?: run {
            key.fill(0)
            throw IllegalStateException("无法解密本机隐私数据，数据可能已损坏")
        }
        clearKeys()
        realKey = key
        // The PIN/decoy fields are no longer used. Drop them only after a
        // successful unlock so we never destroy recoverable data on failure.
        stripLegacyPinData()
        return state
    }

    /** Persists the current privacy state using the open device-bound key. */
    fun saveState(state: PrivacyState) {
        val key = realKey ?: throw IllegalStateException("本地保险箱尚未打开")
        val payload = encrypt(encodeState(state), key)
        prefs.edit()
            .putString(KEY_STATE_IV, payload.iv.toB64())
            .putString(KEY_STATE_CT, payload.ct.toB64())
            .apply()
    }

    /** Drops the in-memory data key. Data stays encrypted at rest. */
    fun lock() {
        clearKeys()
    }

    /** Deletes the encrypted data, legacy PIN fields and the Keystore key. */
    fun reset() {
        clearKeys()
        prefs.edit().clear().commit()
        runCatching {
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(DEVICE_KEY_ALIAS)) keyStore.deleteEntry(DEVICE_KEY_ALIAS)
        }
    }

    private fun initialize(): PrivacyState {
        val newKey = randomBytes(32)
        val deviceWrap = wrapWithDeviceKey(newKey)
        val empty = encrypt(encodeState(PrivacyState()), newKey)
        prefs.edit()
            .clear()
            .putBoolean(KEY_CONFIGURED, true)
            .putString(KEY_DEVICE_IV, deviceWrap.copyOfRange(0, GCM_IV_BYTES).toB64())
            .putString(KEY_DEVICE_CT, deviceWrap.copyOfRange(GCM_IV_BYTES, deviceWrap.size).toB64())
            .putString(KEY_STATE_IV, empty.iv.toB64())
            .putString(KEY_STATE_CT, empty.ct.toB64())
            .commit()
        clearKeys()
        realKey = newKey
        return PrivacyState()
    }

    private fun hasDeviceWrap(): Boolean =
        prefs.contains(KEY_DEVICE_IV) && prefs.contains(KEY_DEVICE_CT)

    private fun stripLegacyPinData() {
        val legacyKeys = listOf(
            "privacy_real_salt",
            "privacy_decoy_salt",
            "privacy_real_wrap_iv",
            "privacy_real_wrap_ct",
            "privacy_decoy_wrap_iv",
            "privacy_decoy_wrap_ct",
            "privacy_decoy_state_iv",
            "privacy_decoy_state_ct",
        )
        val editor = prefs.edit()
        var changed = false
        legacyKeys.forEach { key ->
            if (prefs.contains(key)) {
                editor.remove(key)
                changed = true
            }
        }
        if (changed) editor.commit()
    }

    private fun decryptRealState(key: ByteArray): PrivacyState? {
        val iv = prefs.getString(KEY_STATE_IV, null)?.fromB64() ?: return null
        val ct = prefs.getString(KEY_STATE_CT, null)?.fromB64() ?: return null
        return runCatching { decodeState(decrypt(iv, ct, key)) }.getOrNull()
    }

    private fun clearKeys() {
        realKey?.fill(0)
        realKey = null
    }

    private fun wrapWithDeviceKey(key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateDeviceKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(key)
        return iv + ct
    }

    private fun unwrapWithDeviceKey(): ByteArray {
        val iv = prefs.getString(KEY_DEVICE_IV, null)?.fromB64()
            ?: throw IllegalStateException("无设备密钥包装数据")
        val ct = prefs.getString(KEY_DEVICE_CT, null)?.fromB64()
            ?: throw IllegalStateException("无设备密钥包装数据")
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

    private data class Wrapped(val iv: ByteArray, val ct: ByteArray)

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

        private const val KEY_CONFIGURED = "privacy_configured"
        private const val KEY_STATE_IV = "privacy_real_state_iv"
        private const val KEY_STATE_CT = "privacy_real_state_ct"
        private const val KEY_DEVICE_IV = "privacy_device_iv"
        private const val KEY_DEVICE_CT = "privacy_device_ct"
    }
}
