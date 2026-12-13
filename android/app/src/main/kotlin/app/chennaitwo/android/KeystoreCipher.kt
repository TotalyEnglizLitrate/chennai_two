package app.chennaitwo.android

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM with a non-exportable Android Keystore key: the session token never sits on disk in the clear.
 *
 * AES keys in the Keystore need API 23. On API 21-22 there is no hardware-backed option that doesn't
 * need a lock screen, so values are stored as-is (tagged [PLAIN]) in the app's private storage, which
 * other apps can't read; that is the same protection the platform gave SharedPreferences then.
 */
class KeystoreCipher(private val alias: String = "chennai_two_session") {
    private val keystoreAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        if (!keystoreAvailable) return PLAIN + Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)
        return encryptWithKeystore(plain)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun encryptWithKeystore(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** Null when the blob can't be read (key lost after a restore or reinstall): treat as logged out. */
    fun decrypt(blob: String): String? = runCatching {
        if (blob.startsWith(PLAIN)) return@runCatching String(Base64.decode(blob.removePrefix(PLAIN), Base64.NO_WRAP))
        if (!keystoreAvailable) return@runCatching null
        decryptWithKeystore(blob)
    }.getOrNull()

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun decryptWithKeystore(blob: String): String {
        val bytes = Base64.decode(blob, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, IV_BYTES)))
        return String(c.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val PLAIN = "plain:"
    }
}
