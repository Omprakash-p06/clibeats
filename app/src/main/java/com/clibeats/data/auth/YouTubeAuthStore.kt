@file:Suppress("ForbiddenImport", "TooGenericExceptionCaught", "MagicNumber")

package com.clibeats.data.auth

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Signed-in YouTube Music web session captured from the in-app Google sign-in WebView.
 * Stored encrypted on-device only and used exclusively to sign `music.youtube.com` requests.
 */
@Serializable
data class YouTubeAccountSession(
    val cookie: String,
    val dataSyncId: String? = null,
    val pageId: String? = null,
    val authUser: String = "0",
    val visitorData: String? = null,
    val clientVersion: String? = null,
    val accountName: String? = null,
    val accountHandle: String? = null,
    val avatarUrl: String? = null,
)

/** Pure SAPISIDHASH / cookie helpers shared by the header interceptor, WebView sign-in, and tests. */
object SapisidAuth {
    private const val DEFAULT_ORIGIN = "https://music.youtube.com"
    private val SAPISID_NAMES = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")

    fun sapisidFrom(cookieHeader: String): String? {
        val jar =
            cookieHeader.split(';')
                .mapNotNull { entry ->
                    val name = entry.substringBefore('=').trim()
                    val value = entry.substringAfter('=', "").trim()
                    if (name.isEmpty() || value.isEmpty()) null else name to value
                }
                .toMap()
        return SAPISID_NAMES.firstNotNullOfOrNull { jar[it] }
    }

    fun sapisidHash(
        sapisid: String,
        origin: String = DEFAULT_ORIGIN,
        timestampSec: Long = System.currentTimeMillis() / 1_000L,
    ): String {
        val digest =
            MessageDigest.getInstance("SHA-1")
                .digest("$timestampSec $sapisid $origin".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        return "SAPISIDHASH ${timestampSec}_$digest"
    }

    /** Normalizes `DATASYNC_ID` from `ytcfg` (`"123||"` -> `"123"`, blank -> null). */
    fun normalizeDataSyncId(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = trimmed.split("||")
        return when {
            parts.size == 1 -> trimmed
            parts[1].isBlank() -> parts[0].takeIf { it.isNotBlank() }
            else -> trimmed
        }
    }
}

/**
 * Encrypts and persists the optional YouTube Music session in [SharedPreferences] backed by
 * an Android Keystore AES-256-GCM key.
 */
@Singleton
class YouTubeAuthStore internal constructor(
    private val prefs: SharedPreferences?,
    private val useKeystore: Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        useKeystore = true,
    )

    internal constructor() : this(prefs = null, useKeystore = false)

    private val json = Json { ignoreUnknownKeys = true }
    private val _session = MutableStateFlow(loadPersisted())
    val session: StateFlow<YouTubeAccountSession?> = _session.asStateFlow()

    val isSignedIn: Boolean get() = _session.value != null

    fun currentSession(): YouTubeAccountSession? = _session.value

    fun save(account: YouTubeAccountSession): Boolean {
        if (SapisidAuth.sapisidFrom(account.cookie) == null) return false
        val cleaned =
            account.copy(
                dataSyncId = SapisidAuth.normalizeDataSyncId(account.dataSyncId),
                pageId = account.pageId?.trim()?.takeIf { it.isNotEmpty() },
                authUser = account.authUser.trim().ifEmpty { "0" },
                visitorData = account.visitorData?.trim()?.takeIf { it.isNotEmpty() },
                clientVersion = account.clientVersion?.trim()?.takeIf { it.isNotEmpty() },
            )
        _session.value = cleaned
        persist(cleaned)
        return true
    }

    fun updateProfile(
        name: String?,
        handle: String?,
        avatarUrl: String?,
    ) {
        val current = _session.value ?: return
        val updated =
            current.copy(
                accountName = name?.takeIf { it.isNotBlank() } ?: current.accountName,
                accountHandle = handle?.takeIf { it.isNotBlank() } ?: current.accountHandle,
                avatarUrl = avatarUrl?.takeIf { it.isNotBlank() } ?: current.avatarUrl,
            )
        if (updated != current) {
            _session.value = updated
            persist(updated)
        }
    }

    fun clear() {
        _session.value = null
        runCatching { prefs?.edit()?.remove(KEY_SESSION_BLOB)?.apply() }
    }

    private fun loadPersisted(): YouTubeAccountSession? {
        val blob = prefs?.getString(KEY_SESSION_BLOB, null) ?: return null
        val decrypted = if (useKeystore) decrypt(blob) else blob
        val parsed =
            decrypted?.let {
                runCatching { json.decodeFromString(YouTubeAccountSession.serializer(), it) }.getOrNull()
            }
        return parsed?.takeIf { SapisidAuth.sapisidFrom(it.cookie) != null }
    }

    private fun persist(account: YouTubeAccountSession) {
        val target = prefs ?: return
        runCatching {
            val encoded = json.encodeToString(YouTubeAccountSession.serializer(), account)
            val stored = if (useKeystore) encrypt(encoded) else encoded
            if (stored != null) {
                target.edit().putString(KEY_SESSION_BLOB, stored).apply()
            }
        }
    }

    private fun getOrCreateKey(): SecretKey? =
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
                val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                gen.init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(KEY_BITS)
                        .build(),
                )
                gen.generateKey()
            }
        }.getOrNull()

    private fun encrypt(plainText: String): String? =
        runCatching {
            val key = getOrCreateKey() ?: return@runCatching null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ciphertext.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrNull()

    private fun decrypt(encoded: String): String? =
        runCatching {
            val key = getOrCreateKey() ?: return@runCatching null
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_BYTES) return@runCatching null
            val iv = combined.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()

    companion object {
        private const val PREFS_NAME = "clibeats_yt_auth"
        private const val KEY_SESSION_BLOB = "session_blob_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "clibeats_yt_auth_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
