/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Les identifiants des plateformes (jetons Spotify et Tidal, cookie Deezer, mot de passe Subsonic,
 * jeton Jellyfin), chiffrés avec une clé qui ne sort pas du coffre d'Android.
 */

package com.metrolist.android.ui.web

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class PlatformVault(
    private val store: SharedPreferences,
    private val loadKey: () -> SecretKey = ::keystoreKey,
) {
    /** Les valeurs déjà lues. Si le coffre refuse de chiffrer, elles restent ici et ne sont jamais écrites en clair. */
    private val memory = ConcurrentHashMap<String, String>()

    fun get(name: String): String? =
        memory[name] ?: store.getString(name, null)?.let { saved ->
            runCatching { decrypt(name, saved) }.getOrNull()?.also { memory[name] = it }
        }

    operator fun contains(name: String): Boolean = get(name) != null

    @Synchronized
    fun put(vararg entries: Pair<String, String>) {
        val editor = store.edit()
        for ((name, value) in entries) {
            memory[name] = value
            val sealed = runCatching { encrypt(name, value) }.getOrNull()
            if (sealed == null) editor.remove(name) else editor.putString(name, sealed)
        }
        editor.apply()
    }

    @Synchronized
    fun remove(vararg names: String) {
        val editor = store.edit()
        for (name in names) {
            memory.remove(name)
            editor.remove(name)
        }
        editor.apply()
    }

    fun removeAll(prefix: String) = remove(*(store.all.keys + memory.keys).filter { it.startsWith(prefix) }.toTypedArray())

    /** Reprend les identifiants que les versions précédentes gardaient en clair, puis efface l'original. */
    @Synchronized
    fun adopt(
        plain: SharedPreferences,
        names: Collection<String>,
    ) {
        val found = names.mapNotNull { name -> plain.getString(name, null)?.let { name to it } }
        if (found.isEmpty()) return
        put(*found.filter { (name, _) -> !store.contains(name) }.toTypedArray())
        // Un identifiant que le coffre n'a pas pu chiffrer reste où il était, pour réessayer au prochain lancement.
        plain.edit().apply { found.forEach { (name, _) -> if (store.contains(name)) remove(name) } }.apply()
    }

    private fun encrypt(
        name: String,
        value: String,
    ): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, loadKey())
        cipher.updateAAD(name.toByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(
        name: String,
        value: String,
    ): String {
        val payload = Base64.decode(value, Base64.NO_WRAP)
        require(payload.size > NONCE_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, loadKey(), GCMParameterSpec(TAG_BITS, payload, 0, NONCE_BYTES))
        cipher.updateAAD(name.toByteArray())
        return String(cipher.doFinal(payload, NONCE_BYTES, payload.size - NONCE_BYTES))
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
    }
}

private const val KEYSTORE = "AndroidKeyStore"
private const val KEY_ALIAS = "ondelya.platforms.v1"

private fun keystoreKey(): SecretKey {
    val keys = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (keys.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    return KeyGenerator
        .getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        .apply {
            init(
                KeyGenParameterSpec
                    .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
}
