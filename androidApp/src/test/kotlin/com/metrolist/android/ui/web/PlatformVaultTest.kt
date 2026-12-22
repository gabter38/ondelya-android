package com.metrolist.android.ui.web

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.KeyStoreException
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class PlatformVaultTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val store = preferences("vault")
    private val plain = preferences("plain")

    private fun preferences(name: String): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun secretsAreEncryptedOnDiskAndReadBackAfterARestart() {
        PlatformVault(store) { key }.put("subsonic.token" to "mot de passe")
        assertFalse(store.all.values.any { it.toString().contains("mot de passe") })
        assertEquals("mot de passe", PlatformVault(store) { key }.get("subsonic.token"))
    }

    @Test
    fun aValueMovedUnderAnotherNameIsRefused() {
        PlatformVault(store) { key }.put("spotify.token" to "jeton")
        store.edit().putString("tidal.token", store.getString("spotify.token", null)).commit()
        assertNull(PlatformVault(store) { key }.get("tidal.token"))
    }

    @Test
    fun plainSecretsOfOlderVersionsAreMovedAndErased() {
        plain
            .edit()
            .putString("deezer.token", "arl")
            .putString("deezer.who", "Moi")
            .commit()
        val vault = PlatformVault(store) { key }
        vault.adopt(plain, listOf("deezer.token", "tidal.token"))
        assertEquals("arl", vault.get("deezer.token"))
        assertFalse(plain.contains("deezer.token"))
        assertEquals("Moi", plain.getString("deezer.who", null))
    }

    @Test
    fun withoutAKeyNothingIsWrittenAndNothingIsLost() {
        plain.edit().putString("deezer.token", "arl").commit()
        val vault = PlatformVault(store) { throw KeyStoreException("indisponible") }
        vault.adopt(plain, listOf("deezer.token"))
        assertEquals("arl", vault.get("deezer.token"))
        assertTrue(store.all.isEmpty())
        assertEquals("arl", plain.getString("deezer.token", null))
    }

    @Test
    fun disconnectingErasesOnlyThatPlatform() {
        val vault = PlatformVault(store) { key }
        vault.put("spotify.token" to "a", "spotify.refresh" to "b", "tidal.token" to "c")
        vault.removeAll("spotify.")
        assertFalse("spotify.token" in vault)
        assertFalse("spotify.refresh" in PlatformVault(store) { key })
        assertTrue("tidal.token" in vault)
    }
}
