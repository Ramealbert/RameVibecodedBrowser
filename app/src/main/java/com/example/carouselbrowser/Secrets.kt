package com.example.carouselbrowser

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/*
 * Secrets: keeps small secrets (the DeepL API key) encrypted in the saved state.
 * The AES key lives in the Android Keystore and never leaves it, so the saved file alone is useless to anyone who copies it.
 * Text written by older versions (plain text) is still read, and is encrypted the next time the state is saved.
 */
object Secrets {
    private const val ALIAS = "browser_secrets"
    private const val PREFIX = "enc:"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /** Encrypts [plain]; an empty text stays empty. If the Keystore is unavailable the text is returned as it is. */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val iv = Base64.encodeToString(c.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
            "$PREFIX$iv:$ct"
        }.getOrDefault(plain)
    }

    /** Reverses [encrypt]. Plain text from older versions is returned as it is; an unreadable value gives an empty text. */
    fun decrypt(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        return runCatching {
            val (iv, ct) = stored.removePrefix(PREFIX).split(":", limit = 2)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)))
        }.getOrDefault("")
    }
}
