/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * La connexion d'Ondelya, comme sur Windows : une fenêtre de navigateur ouvre la page de connexion
 * de Google, puis les cookies de YouTube Music sont repris dès que la connexion aboutit.
 */

package com.metrolist.android.ui.web

import android.annotation.SuppressLint
import android.graphics.Color
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.auth.hasSupportedYouTubeAuthCookie
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import androidx.compose.ui.graphics.Color as ComposeColor

private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F"
private const val CHROME_UA =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OndelyaLogin(onDone: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val auth = remember { AuthManager() }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Connecte-toi avec ton compte Google.") }

    BackHandler { onDone(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFF070707))
            .windowInsetsPadding(WindowInsets.systemBars),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(message, color = ComposeColor(0xFFFAFAFA), modifier = Modifier.padding(start = 8.dp))
            TextButton(onClick = { onDone(false) }) { Text("Annuler", color = ComposeColor(0xFFFAFAFA)) }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(Color.parseColor("#070707"))
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.userAgentString = CHROME_UA
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient =
                        object : WebViewClient() {
                            override fun onPageFinished(
                                view: WebView,
                                url: String?,
                            ) {
                                if (busy || url == null || !url.startsWith("https://music.youtube.com")) return
                                val cookie = CookieManager.getInstance().getCookie("https://music.youtube.com").orEmpty()
                                if (!hasSupportedYouTubeAuthCookie(cookie)) return
                                busy = true
                                message = "Connexion en cours…"
                                view.evaluateJavascript(
                                    "(function(){var c=window.yt&&window.yt.config_;return c?JSON.stringify({v:c.VISITOR_DATA||'',d:c.DATASYNC_ID||'',u:c.SESSION_INDEX||'0'}):''})()",
                                ) { raw ->
                                    scope.launch {
                                        val ok =
                                            try {
                                                val json = JSONObject(JSONObject("{\"x\":$raw}").getString("x"))
                                                auth.validateAndSaveCredentials(
                                                    cookie = cookie,
                                                    visitorData = json.optString("v"),
                                                    dataSyncId = json.optString("d"),
                                                    authUser = json.optString("u", "0"),
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                false
                                            }
                                        if (ok) {
                                            onDone(true)
                                        } else {
                                            busy = false
                                            message = "La connexion a échoué, réessaie."
                                        }
                                    }
                                }
                            }
                        }
                    loadUrl(LOGIN_URL)
                }
            },
        )
    }
}
