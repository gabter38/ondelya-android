package com.metrolist.android.ui.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InterfacePageTest {
    private val base = "https://gabter38.github.io/ondelya-android/"

    @Test
    fun theInterfaceIsServedFromTheApp() {
        assertEquals("ui/index.html", bundledPath("${base}index.html?h=3"))
        assertEquals("ui/index.html", bundledPath(base))
        assertEquals("ui/fonts/Inter-Bold.ttf", bundledPath("${base}fonts/Inter-Bold.ttf"))
    }

    @Test
    fun nothingElseIs() {
        assertNull(bundledPath("https://gabter38.github.io/autre/index.html"))
        assertNull(bundledPath("https://gabter38.github.io.exemple.fr/ondelya-android/index.html"))
        assertNull(bundledPath("$base../secret.json"))
        assertNull(bundledPath("${base}index.exe"))
    }
}
