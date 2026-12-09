package com.sidpatchy.sparrow.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64

internal class AndroidStorage(context: Context) : MobileStorage() {
    private val secrets = context.getSharedPreferences("credentials", Context.MODE_PRIVATE)
    private val alias = "sparrow-player.credentials"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    override suspend fun saveCredential(connection: SavedConnection, secret: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(connection.credentialId.encodeToByteArray())
        val encrypted = cipher.iv + cipher.doFinal(secret.encodeToByteArray())
        secrets.edit().putString(connection.credentialId, Base64.encode(encrypted)).apply()
    }

    override suspend fun readCredential(connection: SavedConnection): String? {
        val encoded = secrets.getString(connection.credentialId, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(encoded)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(connection.credentialId.encodeToByteArray())
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }
            .getOrNull()
    }

    override suspend fun clearCredential(connection: SavedConnection) {
        secrets.edit().remove(connection.credentialId).apply()
    }
}
