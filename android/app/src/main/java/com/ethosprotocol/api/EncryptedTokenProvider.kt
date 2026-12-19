package com.ethosprotocol.api

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.ethosprotocol.models.AuthToken
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstracted so PasskeyServiceTest can supply an in-memory fake without a real
 * Android Context / EncryptedSharedPreferences. [pushToken], [setSession], and
 * [isNearExpiry] get harmless defaults so a minimal fake only needs to implement
 * [token] and [clear] — see [EncryptedTokenProvider] for the real, persisted behavior.
 */
interface TokenProvider {
    var token: String?
    var pushToken: String?
        get() = null
        set(_) {}
    // #234: a push token seen (via onNewToken) but not yet confirmed registered
    // with the server — set when registration fails after retrying, cleared
    // once it succeeds. See PushService's retry-on-foreground.
    var pendingPushToken: String?
        get() = null
        set(_) {}
    fun setSession(authToken: AuthToken) { token = authToken.token }
    fun isNearExpiry(threshold: Duration = Duration.ofSeconds(60)): Boolean = false
    fun clear()

    // #956 / #226: Per-vault device trust token storage. Default implementations are
    // no-ops so existing fakes (tests) that only implement [token] and [clear] continue
    // to compile without change.
    fun saveTrustToken(vaultId: String, token: String, expiresAtIso: String?) {}
    fun loadTrustToken(vaultId: String): String? = null
    fun deleteTrustToken(vaultId: String) {}
    fun clearAllTrustTokens() {}
}

@Singleton
class EncryptedTokenProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : TokenProvider {
    // ---------------------------------------------------------------------------
    // Android token-storage accessibility review (task #122) — mirrors the
    // documented rationale in iOS KeychainService.swift (saveToken).
    //
    // Which components need token access and under what conditions?
    //
    //   1. ApiClient (foreground)       — always running while the UI is visible;
    //                                     device is unlocked. Any protection level works.
    //   2. PendingActionSyncWorker (background) — WorkManager task that can run while the
    //                                     device screen is off but the device is NOT
    //                                     locked (WorkManager constraints use CONNECTED
    //                                     only). The device must be unlocked for
    //                                     EncryptedSharedPreferences backed by
    //                                     AES256_GCM (hardware-backed key) to succeed.
    //   3. VaultStatusWidget (AppWidget) — AppWidget update callbacks run on the main
    //                                     process, always while the device is unlocked
    //                                     (AppWidgets are not invoked on a locked screen
    //                                     on Android). The token is only needed here for
    //                                     optional authenticated refresh calls.
    //
    // Conclusion: unlike iOS (where BackgroundRefreshService and TTLWidget can run
    // while the device is still locked, requiring AfterFirstUnlock), no Android
    // component in this app needs token access while the device is locked.
    // EncryptedSharedPreferences with AES256_GCM uses a hardware-backed key that
    // is only available after the user has unlocked the device (equivalent to
    // kSecAttrAccessibleWhenUnlockedThisDeviceOnly on iOS). This IS the least-
    // privileged option that still satisfies all access requirements above — no
    // relaxation (analogous to AfterFirstUnlock) is needed on Android.
    //
    // If a future component (e.g. a background sync that must run while locked)
    // is added, revisit this decision and document the new requirement here.
    // ---------------------------------------------------------------------------
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        "ttl_auth_secure",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    override var token: String?
        get() = prefs.getString("token", null)
        set(value) = prefs.edit().apply {
            if (value != null) putString("token", value) else remove("token")
        }.apply()

    // The last FCM token this device registered with the backend, so it can be
    // unregistered on sign-out even if Firebase doesn't hand out a fresh token then.
    override var pushToken: String?
        get() = prefs.getString("push_token", null)
        set(value) = prefs.edit().apply {
            if (value != null) putString("push_token", value) else remove("push_token")
        }.apply()

    override var pendingPushToken: String?
        get() = prefs.getString("pending_push_token", null)
        set(value) = prefs.edit().apply {
            if (value != null) putString("pending_push_token", value) else remove("pending_push_token")
        }.apply()

    private var expiresAtEpochMillis: Long?
        get() = prefs.getLong(KEY_EXPIRES_AT, -1L).takeIf { it >= 0 }
        set(value) = prefs.edit().apply {
            if (value != null) putLong(KEY_EXPIRES_AT, value) else remove(KEY_EXPIRES_AT)
        }.apply()

    // Stores both the bearer token and its expiry from an auth response, so ApiClient can
    // proactively refresh before the backend would reject the token with a 401 — previously
    // AuthToken.expiresAt was parsed off the wire and then never read anywhere.
    override fun setSession(authToken: AuthToken) {
        token = authToken.token
        expiresAtEpochMillis = runCatching { Instant.parse(authToken.expiresAt).toEpochMilli() }.getOrNull()
    }

    override fun isNearExpiry(threshold: Duration): Boolean {
        val expiry = expiresAtEpochMillis ?: return false
        return Instant.now().plus(threshold).toEpochMilli() >= expiry
    }

    override fun clear() {
        token = null
        expiresAtEpochMillis = null
    }

    // #956 / #226: Per-vault device trust token storage.
    // Keys: "trust_token_$vaultId" for the token value, "trust_token_expiry_$vaultId"
    // for the ISO8601 expiry string — both stored in the same EncryptedSharedPreferences
    // as the auth token.

    override fun saveTrustToken(vaultId: String, token: String, expiresAtIso: String?) {
        prefs.edit().apply {
            putString("trust_token_$vaultId", token)
            if (expiresAtIso != null) putString("trust_token_expiry_$vaultId", expiresAtIso)
            else remove("trust_token_expiry_$vaultId")
        }.apply()
    }

    override fun loadTrustToken(vaultId: String): String? {
        val token = prefs.getString("trust_token_$vaultId", null) ?: return null
        val expiryIso = prefs.getString("trust_token_expiry_$vaultId", null)
        if (expiryIso != null) {
            val expiry = runCatching { java.time.Instant.parse(expiryIso) }.getOrNull()
            if (expiry != null && java.time.Instant.now() >= expiry) {
                // Token is expired — delete and return null.
                deleteTrustToken(vaultId)
                return null
            }
        }
        return token
    }

    override fun deleteTrustToken(vaultId: String) {
        prefs.edit().apply {
            remove("trust_token_$vaultId")
            remove("trust_token_expiry_$vaultId")
        }.apply()
    }

    override fun clearAllTrustTokens() {
        val keysToDelete = prefs.all.keys
            .filter { it.startsWith("trust_token_") && !it.startsWith("trust_token_expiry_") }
        if (keysToDelete.isEmpty()) return
        prefs.edit().apply {
            for (key in keysToDelete) {
                val vaultId = key.removePrefix("trust_token_")
                remove(key)
                remove("trust_token_expiry_$vaultId")
            }
        }.apply()
    }

    private companion object {
        const val KEY_EXPIRES_AT = "expires_at_epoch_millis"
    }
}
