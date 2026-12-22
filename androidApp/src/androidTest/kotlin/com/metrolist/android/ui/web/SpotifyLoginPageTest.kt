package com.metrolist.android.ui.web

import android.app.Activity
import android.content.Intent
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import com.metrolist.android.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shows pages the way the app does, inside AndroidView. The size Compose gives the view is what made
 * Spotify's sign-in black, so a WebView laid out by hand cannot catch it.
 */
class SpotifyLoginPageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var activity: Activity? = null

    @After
    fun close() {
        instrumentation.runOnMainSync { activity?.finish() }
    }

    private fun host(content: @Composable () -> Unit) {
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val host = instrumentation.startActivitySync(intent) as ComponentActivity
        activity = host
        instrumentation.runOnMainSync { host.setContent { content() } }
    }

    private fun show(html: String): WebView {
        host {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context -> pageWebView(context).also { it.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) } },
            )
        }
        return shownWebView()
    }

    private fun shownWebView(): WebView {
        val found = AtomicReference<WebView>()
        repeat(20) {
            instrumentation.runOnMainSync { found.set(activity?.window?.decorView?.let(::webViewIn)) }
            found.get()?.let { return it }
            Thread.sleep(500)
        }
        error("No WebView on screen")
    }

    private fun webViewIn(view: View): WebView? =
        when (view) {
            is WebView -> view
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { webViewIn(view.getChildAt(it)) }
            else -> null
        }

    private fun WebView.eval(script: String): String {
        val answer = AtomicReference("")
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync {
            evaluateJavascript(script) {
                answer.set(it.orEmpty())
                done.countDown()
            }
        }
        done.await(5, TimeUnit.SECONDS)
        return answer.get()
    }

    private fun WebView.waitFor(
        script: String,
        seconds: Int,
    ): Boolean {
        repeat(seconds * 2) {
            if (eval(script) == "true") return true
            Thread.sleep(500)
        }
        return false
    }

    @Test
    fun viewportUnitsMatchTheScreen() {
        val web = show("<body><p id=p style='height:100vh;margin:0'>Bonjour</p></body>")
        assertTrue(web.waitFor("innerHeight>100&&!!document.getElementById('p')", 10))
        assertEquals("true", web.eval("Math.abs(document.getElementById('p').offsetHeight-innerHeight)<=1"))
        assertEquals("true", web.eval(PAGE_IS_VISIBLE))
    }

    @Test
    fun aCollapsedPageIsNotVisible() {
        val web = show("<body><div id=p style='height:0;overflow:hidden'><p>Connexion</p></div></body>")
        assertTrue(web.waitFor("!!document.getElementById('p')", 10))
        assertEquals("false", web.eval(PAGE_IS_VISIBLE))
    }

    @Test
    fun spotifyLoginFormIsDrawn() {
        host { OndelyaLogin("spotify") {} }
        val web = shownWebView()
        val drawn = web.waitFor("!!document.querySelector('input')&&$PAGE_IS_VISIBLE", 60)
        Log.i("SpotifyPage", web.eval("location.href+' '+innerHeight+' '+document.querySelectorAll('input').length"))
        assertTrue("Spotify sign-in form never drew", drawn)
    }
}
