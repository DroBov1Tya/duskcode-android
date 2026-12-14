package dev.duskcode.app.credentials

import dev.duskcode.app.R
import dev.duskcode.app.uiString

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

/** One opt-in credential. The endpoint is authenticated as associated data. */
class ProviderVault(private val context: Context, private val alias: String = "duskcode.provider.v1") {
    private val file = AtomicFile(context.noBackupFilesDir.resolve(alias))

    private fun secret(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { context.uiString(R.string.missing_device_key) }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    suspend fun save(endpoint: String, key: String) = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret(true))
        cipher.updateAAD(endpoint.toByteArray())
        check(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(key.toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    suspend fun restore(endpoint: String): String = withContext(Dispatchers.IO) {
        val encrypted = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret(false), GCMParameterSpec(128, encrypted, 0, 12))
        cipher.updateAAD(endpoint.toByteArray())
        cipher.doFinal(encrypted, 12, encrypted.size - 12).decodeToString()
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        file.delete()
    }
}
