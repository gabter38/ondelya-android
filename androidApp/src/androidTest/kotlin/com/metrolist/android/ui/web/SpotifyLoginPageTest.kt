package com.metrolist.android.ui.web

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Opens Spotify's sign-in page in a WebView set up like DandelyaLogin's and checks that the form
 * is drawn. Every console message, load error and the page's text are logged under "SpotifyPage".
 */
class SpotifyLoginPageTest {
    private val tag = "SpotifyPage"
    private val probe =
        "(function(){var b=document.body;return JSON.stringify({url:location.href,title:document.title," +
            "text:b?b.innerText.slice(0,400):'',len:b?b.innerText.length:-1," +
            "inputs:document.querySelectorAll('input').length,ua:navigator.userAgent})})()"

    @Test
    fun spotifyLoginFormIsDrawn() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val main = Handler(Looper.getMainLooper())
        val web = AtomicReference<WebView>()
        val created = CountDownLatch(1)
        main.post {
            val view = WebView(context)
            view.settings.javaScriptEnabled = true
            view.settings.domStorageEnabled = true
            view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            view.settings.allowFileAccess = false
            view.settings.setSupportMultipleWindows(false)
            view.settings.userAgentString = WebSettings.getDefaultUserAgent(context)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            view.layout(0, 0, 1080, 2200)
            view.webChromeClient =
                object : WebChromeClient() {
                    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                        Log.i(tag, "console ${message.messageLevel()} ${message.sourceId()}:${message.lineNumber()} ${message.message()}")
                        return true
                    }
                }
            view.webViewClient =
                object : WebViewClient() {
                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: WebResourceError,
                    ) {
                        Log.i(tag, "error ${error.errorCode} ${error.description} ${request.url}")
                    }

                    override fun onPageFinished(
                        view: WebView,
                        url: String?,
                    ) {
                        Log.i(tag, "finished $url")
                    }
                }
            view.loadUrl(Platforms.spotifyUrl(context))
            web.set(view)
            created.countDown()
        }
        created.await(10, TimeUnit.SECONDS)

        var last = ""
        var drawn = false
        repeat(60) {
            Thread.sleep(1000)
            val done = CountDownLatch(1)
            main.post {
                web.get().evaluateJavascript(probe) {
                    last = it.orEmpty()
                    done.countDown()
                }
            }
            done.await(5, TimeUnit.SECONDS)
            Log.i(tag, "probe $last")
            if (Regex(""""inputs\\?":\s*[1-9]""").containsMatchIn(last)) {
                drawn = true
                return@repeat
            }
        }
        Log.i(tag, "webview package ${WebView.getCurrentWebViewPackage()?.versionName}")
        assertTrue("Spotify sign-in form never drew: $last", drawn)
    }
}
