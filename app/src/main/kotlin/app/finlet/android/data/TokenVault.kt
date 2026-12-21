package app.finlet.android.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Keychain equivalent: access tokens and small security blobs in
 * EncryptedSharedPreferences (Android Keystore-backed).
 *
 * Two namespaces, mirroring iOS:
 * - tokens, keyed "token|<serverID>|<userID>" — deleted per-user on 401 and
 *   per-server on sign-out.
 * - blobs, keyed "blob|<key>" — parent PIN, gate lockout, PIN-setup-declined
 *   markers. A separate namespace so sign-out never wipes them.
 */
class TokenVault(context: Context) : SecureStore {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "finlet-vault",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    // Tokens

    override fun token(serverId: String, userId: String): String? =
        prefs.getString("token|$serverId|$userId", null)

    override fun setToken(token: String, serverId: String, userId: String) {
        prefs.edit().putString("token|$serverId|$userId", token).apply()
    }

    override fun deleteToken(serverId: String, userId: String) {
        prefs.edit().remove("token|$serverId|$userId").apply()
    }

    override fun deleteTokens(serverId: String) {
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith("token|$serverId|") }
            .forEach(editor::remove)
        editor.apply()
    }

    // Blobs (survive sign-out by design)

    override fun blob(key: String): String? = prefs.getString("blob|$key", null)

    override fun setBlob(key: String, value: String) {
        prefs.edit().putString("blob|$key", value).apply()
    }

    override fun removeBlob(key: String) {
        prefs.edit().remove("blob|$key").apply()
    }
}
