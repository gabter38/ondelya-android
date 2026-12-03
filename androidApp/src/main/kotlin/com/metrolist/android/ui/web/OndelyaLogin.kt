/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * La connexion d'Ondelya, comme sur Windows : une fenêtre de navigateur ouvre la connexion Google,
 * puis les cookies de YouTube Music sont repris dès qu'ils existent. Windows lit les cookies de la
 * page ; ici on les lit de la même façon, puis on attend que la page de YouTube Music ait publié sa
 * configuration (visiteur, compte) avant d'enregistrer la session.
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
import com.metrolist.shared.state.GlobalInnerTube
import com.metrolist.shared.state.SongLikeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume
import androidx.compose.ui.graphics.Color as ComposeColor

private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"
private const val MUSIC_HOST = "music.youtube.com"
private const val READ_CONFIG =
    "(function(){var c=window.yt&&window.yt.config_;return c?JSON.stringify({v:c.VISITOR_DATA||'',d:c.DATASYNC_ID||'',u:String(c.SESSION_INDEX||'0')}):''})()"

private suspend fun WebView.run(script: String): String? =
    suspendCancellableCoroutine { continuation ->
        post { evaluateJavascript(script) { continuation.resume(it) } }
    }

/** Le résultat d'evaluateJavascript est un littéral JSON : on en tire la chaîne qu'il contient. */
private fun unquote(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return (JSONTokener(raw).nextValue() as? String)?.takeIf { it.isNotBlank() }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OndelyaLogin(
    mode: String = "ytm",
    onDone: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val auth = remember { AuthManager() }
    var busy by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<WebView?>(null) }
    var message by remember { mutableStateOf(if (mode == "spotify") "Connecte-toi à Spotify" else if (mode == "deezer") "Connecte-toi à Deezer" else "Connecte-toi avec ton compte Google") }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext

    BackHandler { onDone(false) }

    // Cherche la session jusqu'à ce que la page ait publié sa configuration, puis l'enregistre.
    // Deezer : le cookie arl apparaît dès que la connexion est faite.
    fun finishDeezer(manual: Boolean) {
        if (busy) return
        val cookie = CookieManager.getInstance().getCookie("https://www.deezer.com").orEmpty()
        val arl = cookie.split(";").map { it.trim() }.firstOrNull { it.startsWith("arl=") }?.removePrefix("arl=").orEmpty()
        if (arl.length < 32) {
            if (manual) message = "Connecte-toi d'abord à Deezer"
            return
        }
        busy = true
        message = "Connexion en cours…"
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = runCatching { Platforms.deezerConnect(appContext, arl) }.getOrDefault(false)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (ok) {
                    onDone(true)
                } else {
                    busy = false
                    message = "Deezer n'a pas accepté la connexion, réessaie"
                }
            }
        }
    }

    fun finish(web: WebView) {
        if (busy) return
        busy = true
        message = "Connexion en cours…"
        scope.launch {
            var saved = false
            var attempt = 0
            while (!saved && attempt < 24) {
                attempt += 1
                val cookie = CookieManager.getInstance().getCookie("https://$MUSIC_HOST").orEmpty()
                if (hasSupportedYouTubeAuthCookie(cookie)) {
                    val config = unquote(web.run(READ_CONFIG))?.let { runCatching { JSONObject(it) }.getOrNull() }
                    var visitor = config?.optString("v").orEmpty()
                    if (visitor.isBlank() && attempt >= 8) {
                        visitor = runCatching { GlobalInnerTube.instance.fetchFreshVisitorData() }.getOrNull().orEmpty()
                    }
                    if (visitor.isNotBlank()) {
                        saved =
                            try {
                                auth.validateAndSaveCredentials(
                                    cookie = cookie,
                                    visitorData = visitor,
                                    dataSyncId = config?.optString("d").orEmpty().substringBefore("||"),
                                    authUser = config?.optString("u").orEmpty().ifBlank { "0" },
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                    }
                }
                if (!saved) delay(800)
            }
            if (saved) {
                SongLikeState.refreshLikesFromRemoteAsync()
                onDone(true)
            } else {
                busy = false
                message = "Pas encore connecté. Connecte-toi, puis touche Terminé."
            }
        }
    }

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
            Row {
                if (mode != "spotify") TextButton(onClick = { if (mode == "deezer") finishDeezer(true) else view?.let(::finish) }, enabled = !busy) { Text("Terminé", color = ComposeColor(0xFFFAFAFA)) }
                TextButton(onClick = { onDone(false) }) { Text("Annuler", color = ComposeColor(0xFFFAFAFA)) }
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(Color.parseColor("#070707"))
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.allowFileAccess = false
                    settings.setSupportMultipleWindows(false)
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.userAgentString = WebSettings.getDefaultUserAgent(ctx)
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient =
                        object : WebViewClient() {
                            // Spotify : le retour de la connexion est intercepté avant d'être chargé, comme sur Windows.
                            override fun shouldOverrideUrlLoading(
                                web: WebView,
                                request: android.webkit.WebResourceRequest,
                            ): Boolean {
                                if (mode == "spotify" && request.url.toString().startsWith(Platforms.SPOTIFY_REDIRECT)) {
                                    val code = request.url.getQueryParameter("code")
                                    if (code == null) {
                                        onDone(false)
                                    } else {
                                        message = "Connexion en cours…"
                                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                            val ok = runCatching { Platforms.spotifyFinish(appContext, code) }.getOrDefault(false)
                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { onDone(ok) }
                                        }
                                    }
                                    return true
                                }
                                return false
                            }

                            override fun onPageFinished(
                                web: WebView,
                                url: String?,
                            ) {
                                if (mode == "deezer") {
                                    if (url != null && android.net.Uri.parse(url).host?.endsWith("deezer.com") == true) finishDeezer(false)
                                } else if (mode != "spotify" && url != null && android.net.Uri.parse(url).host == MUSIC_HOST) {
                                    finish(web)
                                }
                            }
                        }
                    view = this
                    loadUrl(if (mode == "spotify") Platforms.spotifyUrl(appContext) else if (mode == "deezer") "https://www.deezer.com/login" else LOGIN_URL)
                }
            },
        )
    }
}
