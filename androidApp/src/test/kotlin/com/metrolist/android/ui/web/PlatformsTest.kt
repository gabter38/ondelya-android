package com.metrolist.android.ui.web

import android.content.Context
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class PlatformsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun answer(query: String) = Platforms.spotifyReturn(context, Uri.parse("${Platforms.SPOTIFY_REDIRECT}?$query"))

    private fun askSpotify(): String = Uri.parse(Platforms.spotifyUrl(context)).getQueryParameter("state").orEmpty()

    @Test
    fun onlyTheAnswerToTheLastSpotifyRequestIsAccepted() {
        val old = askSpotify()
        val state = askSpotify()
        assertNotEquals(old, state)
        assertEquals("abc", (answer("code=abc&state=$state") as Platforms.SpotifyReturn.Accepted).code)
        assertEquals(Platforms.SpotifyReturn.Foreign, answer("code=abc"))
        assertEquals(Platforms.SpotifyReturn.Foreign, answer("code=abc&state=$old"))
        assertEquals(Platforms.SpotifyReturn.Refused, answer("error=access_denied&state=$state"))
    }

    @Test
    fun serversAreReachedOverHttpsOnly() {
        assertEquals("https://music.exemple.fr", Platforms.serverAddress(" music.exemple.fr/ "))
        assertEquals("https://music.exemple.fr:4533", Platforms.serverAddress("https://music.exemple.fr:4533"))
        assertEquals("https://httpbin.exemple.fr", Platforms.serverAddress("httpbin.exemple.fr"))
        val refusal = assertThrows(IllegalStateException::class.java) { Platforms.serverAddress("http://192.168.1.2:4533") }
        assertTrue(refusal.message.orEmpty().contains("HTTPS"))
    }
}
