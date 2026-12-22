package com.metrolist.android.ui.web

import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongMatchTest {
    private fun song(
        title: String,
        artist: String,
    ) = SongItem(
        id = "$title|$artist",
        title = title,
        thumbnail = null,
        artists = listOf(ArtistTiny(null, artist)),
        album = null,
        duration = null,
    )

    private fun match(
        songs: List<SongItem>,
        title: String,
        artist: String,
        titleOnly: Boolean = false,
    ) = bestMatch(songs, title, artist, titleOnly)?.id

    @Test
    fun accentsApostrophesAndCaseDoNotMatter() {
        assertEquals("L’été indien|Joe Dassin", match(listOf(song("L’été indien", "Joe Dassin")), "L'Ete Indien", "joe dassin"))
    }

    @Test
    fun theRightArtistWinsOverTheFirstResult() {
        val songs = listOf(song("Hallelujah", "Une reprise"), song("Hallelujah", "Jeff Buckley"))
        assertEquals("Hallelujah|Jeff Buckley", match(songs, "Hallelujah", "Jeff Buckley"))
    }

    @Test
    fun anotherSongOfTheArtistIsNotAMatch() {
        assertNull(match(listOf(song("Redbone", "Childish Gambino")), "Red", "Childish Gambino", titleOnly = true))
    }

    @Test
    fun theTitleAloneIsKeptForTheLastResort() {
        val songs = listOf(song("Clocks", "Quelqu'un d'autre"))
        assertNull(match(songs, "Clocks", "Coldplay"))
        assertEquals("Clocks|Quelqu'un d'autre", match(songs, "Clocks", "Coldplay", titleOnly = true))
    }

    @Test
    fun versionsAndTitlesInBracketsAreHandled() {
        assertEquals("Let It Be|The Beatles", match(listOf(song("Let It Be", "The Beatles")), "Let It Be - Remastered 2009", "The Beatles"))
        assertEquals("(Intro)", coreTitle("(Intro)"))
        assertNull(match(listOf(song("Autre chose", "X")), "(Intro)", "Y", titleOnly = true))
    }

    @Test
    fun otherAlphabetsAreCompared() {
        assertEquals("夜に駆ける|YOASOBI", match(listOf(song("別の曲", "YOASOBI"), song("夜に駆ける", "YOASOBI")), "夜に駆ける", "YOASOBI"))
    }
}
