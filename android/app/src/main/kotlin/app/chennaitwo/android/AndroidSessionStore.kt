package app.chennaitwo.android

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.chennaitwo.data.PendingOtp
import app.chennaitwo.data.Session
import app.chennaitwo.data.SessionStore
import kotlinx.coroutines.flow.first
import java.util.UUID

private val Context.sessionPrefs by preferencesDataStore("session")

/**
 * Everything that guards `/auth` lives here and survives process death. The token and the pending
 * auth id are encrypted with a Keystore key; the rest is not sensitive.
 */
class AndroidSessionStore(context: Context, private val cipher: KeystoreCipher = KeystoreCipher()) : SessionStore {
    private val ds = context.applicationContext.sessionPrefs

    private object K {
        val deviceId = stringPreferencesKey("device_id")
        val token = stringPreferencesKey("token")
        val pendingAuthId = stringPreferencesKey("pending_auth_id")
        val pendingPhone = stringPreferencesKey("pending_phone")
        val pendingSentAt = longPreferencesKey("pending_sent_at")
        val blockedUntil = longPreferencesKey("auth_blocked_until")
    }

    private suspend fun prefs(): Preferences = ds.data.first()

    override suspend fun deviceId(): String {
        prefs()[K.deviceId]?.let { return it }
        // edit is serialised, so two callers can't mint two ids.
        var id = ""
        ds.edit { p -> id = p[K.deviceId] ?: UUID.randomUUID().toString().also { p[K.deviceId] = it } }
        return id
    }

    override suspend fun session(): Session? =
        prefs()[K.token]?.let(cipher::decrypt)?.let(::Session)

    override suspend fun saveSession(session: Session) {
        ds.edit { it[K.token] = cipher.encrypt(session.token) }
    }

    override suspend fun clearSession() {
        ds.edit { it.remove(K.token) }
    }

    override suspend fun pendingOtp(): PendingOtp? {
        val p = prefs()
        val authId = p[K.pendingAuthId]?.let(cipher::decrypt) ?: return null
        return PendingOtp(authId, p[K.pendingPhone] ?: return null, p[K.pendingSentAt] ?: return null)
    }

    override suspend fun savePendingOtp(pending: PendingOtp?) {
        ds.edit {
            if (pending == null) {
                it.remove(K.pendingAuthId); it.remove(K.pendingPhone); it.remove(K.pendingSentAt)
            } else {
                it[K.pendingAuthId] = cipher.encrypt(pending.authId)
                it[K.pendingPhone] = pending.phone
                it[K.pendingSentAt] = pending.sentAtMs
            }
        }
    }

    override suspend fun authBlockedUntilMs(): Long? = prefs()[K.blockedUntil]

    override suspend fun saveAuthBlockedUntilMs(untilMs: Long?) {
        ds.edit { if (untilMs == null) it.remove(K.blockedUntil) else it[K.blockedUntil] = untilMs }
    }
}
