/*
 * Dandelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * La connexion d'Dandelya, comme sur Windows : une fenêtre de navigateur ouvre la connexion Google,
 * puis les cookies de YouTube Music sont repris dès qu'ils existent. Windows lit les cookies de la
 * page ; ici on les lit de la même façon, puis on attend que la page de YouTube Music ait publié sa
 * configuration (visiteur, compte) avant d'enregistrer la session.
 */

package com.metrolist.android.ui.web

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.android.ui.screens.settings.DiscordLoginFlow
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.auth.hasSupportedYouTubeAuthCookie
import com.metrolist.shared.discord.DiscordRpcManager
import com.metrolist.shared.discord.DiscordTokenStore
import com.metrolist.shared.state.GlobalInnerTube
import com.metrolist.shared.state.GlobalYouTube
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
fun DandelyaLogin(
    mode: String = "ytm",
    onDone: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val auth = remember { AuthManager() }
    var busy by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<WebView?>(null) }
    var message by remember { mutableStateOf(if (mode == "spotify") "Connecte-toi à Spotify" else if (mode == "deezer") "Connecte-toi à Deezer" else if (mode == "discord") "Connecte-toi à Discord" else "Connecte-toi avec ton compte Google") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val appContext = context.applicationContext
    var progress by remember { mutableStateOf(0) }
    var blank by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(mode != "spotify") }
    var discordUrl by remember { mutableStateOf("") }
    var discordBrowser by remember { mutableStateOf(false) }

    BackHandler { onDone(false) }

    // Le serveur local écoute dès l'ouverture de la connexion Spotify : le retour de la WebView
    // (même quand elle charge l'adresse de retour sans l'intercepter) et celui du navigateur y
    // aboutissent sans erreur de connexion.
    androidx.compose.runtime.LaunchedEffect(mode) {
        if (mode != "spotify") return@LaunchedEffect
        val started =
            Platforms.startSpotifyListener(appContext) { ok ->
                SpotifyCallbackService.stop(appContext)
                busy = false
                if (ok) {
                    onDone(true)
                } else {
                    browser = false
                    message = "Spotify n'a pas accepté la connexion, réessaie"
                }
            }
        listening = started
        if (!started) {
            browser = false
            message = "Le serveur de connexion local (port 8989) n'a pas pu démarrer"
        }
    }

    // Discord : la session OAuth est créée avant de charger la page dans la WebView ; le retour
    // metrolist-auth://discord/callback est intercepté dans l'appli, sans passer par le navigateur.
    LaunchedEffect(mode) {
        if (mode != "discord") return@LaunchedEffect
        DiscordTokenStore.init(appContext)
        DiscordRpcManager.init(GlobalYouTube.client)
        DiscordRpcManager.clearLastError()
        val session = DiscordRpcManager.auth.createSession()
        DiscordLoginFlow.start(session)
        discordUrl = session.authorizeUrl
    }

    // Attend la fin de la connexion Discord (WebView ou navigateur) : jeton enregistré ou erreur.
    LaunchedEffect(mode) {
        if (mode != "discord") return@LaunchedEffect
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < 10 * 60_000L) {
            delay(700)
            if (!DiscordTokenStore.retrieve().isNullOrBlank()) {
                busy = false
                message = "Connexion réussie"
                onDone(true)
                return@LaunchedEffect
            }
            if (DiscordRpcManager.lastError.value != null) {
                busy = false
                onDone(false)
                return@LaunchedEffect
            }
        }
        onDone(false)
    }

    // Discord, secours : la page de connexion s'ouvre dans le navigateur du téléphone.
    fun openBrowserDiscord() {
        if (mode != "discord" || discordBrowser || discordUrl.isBlank()) return
        discordBrowser = true
        message = "Connecte-toi dans le navigateur, puis reviens ici"
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(discordUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            discordBrowser = false
            message = "Aucun navigateur trouvé sur ce téléphone"
        }
    }

    // Spotify, secours : si la page reste vide (WebView trop ancienne, page bloquée), la connexion
    // passe par le navigateur du téléphone. Le service au premier plan garde le serveur local actif
    // pendant que le navigateur est ouvert.
    fun openBrowser() {
        if (browser) return
        if (!listening) {
            message = "Le serveur de connexion local (port 8989) n'a pas pu démarrer"
            return
        }
        browser = true
        blank = false
        message = "Connecte-toi dans le navigateur, puis reviens ici"
        val url = Platforms.spotifyUrl(appContext)
        SpotifyCallbackService.start(appContext)
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            SpotifyCallbackService.stop(appContext)
            browser = false
            message = "Aucun navigateur trouvé sur ce téléphone"
        }
    }

    // Vérifie que la page Spotify affiche bien quelque chose ; sinon, propose le navigateur.
    if (mode == "spotify") {
        androidx.compose.runtime.LaunchedEffect(view) {
            val web = view ?: return@LaunchedEffect
            delay(12_000)
            val shown = web.run("(function(){return document.body?document.body.innerText.trim().length:0})()")?.toIntOrNull() ?: 0
            if (shown == 0 && !browser && !busy) {
                blank = true
                message = "La page Spotify ne s'affiche pas"
            }
        }
    }

    LaunchedEffect(view, discordUrl) {
        if (mode == "discord" && discordUrl.isNotBlank()) view?.loadUrl(discordUrl)
    }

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
                if (mode == "spotify") TextButton(onClick = { openBrowser() }, enabled = !busy && !browser) { Text("Navigateur", color = ComposeColor(0xFFFAFAFA)) }
                if (mode == "discord") TextButton(onClick = { openBrowserDiscord() }, enabled = !busy && !discordBrowser) { Text("Navigateur", color = ComposeColor(0xFFFAFAFA)) }
                if (mode != "spotify" && mode != "discord") TextButton(onClick = { if (mode == "deezer") finishDeezer(true) else view?.let(::finish) }, enabled = !busy) { Text("Terminé", color = ComposeColor(0xFFFAFAFA)) }
                TextButton(onClick = { onDone(false) }) { Text("Annuler", color = ComposeColor(0xFFFAFAFA)) }
            }
        }
        if (progress in 0..99 && !browser) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = ComposeColor(0xFF1DB954),
            )
        }
        if (blank || browser || discordBrowser) {
            if (mode == "discord") {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (discordBrowser) "La page Discord est ouverte dans ton navigateur. Connecte-toi, puis reviens dans Dandelya : la connexion se termine toute seule."
                        else "La page Discord ne s'affiche pas ici. Connecte-toi plutôt dans ton navigateur.",
                        color = ComposeColor(0xFFB3A79E),
                    )
                    if (!discordBrowser) TextButton(onClick = { openBrowserDiscord() }) { Text("Ouvrir dans le navigateur", color = ComposeColor(0xFF1DB954)) }
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (browser) "La page de Spotify est ouverte dans ton navigateur. Connecte-toi, puis reviens dans Dandelya : la connexion se termine toute seule."
                        else "Ton téléphone n'arrive pas à afficher la page de Spotify ici. Connecte-toi plutôt dans ton navigateur.",
                        color = ComposeColor(0xFFB3A79E),
                    )
                    if (!browser) TextButton(onClick = { openBrowser() }) { Text("Ouvrir dans le navigateur", color = ComposeColor(0xFF1DB954)) }
                }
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
                    webChromeClient =
                        object : android.webkit.WebChromeClient() {
                            override fun onProgressChanged(
                                web: WebView,
                                newProgress: Int,
                            ) {
                                progress = newProgress
                            }
                        }
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient =
                        object : WebViewClient() {
                            // Spotify : le retour de la connexion est intercepté avant d'être chargé, comme sur Windows.
                            override fun shouldOverrideUrlLoading(
                                web: WebView,
                                request: android.webkit.WebResourceRequest,
                            ): Boolean {
                                if (mode == "discord" && request.url.toString().startsWith("metrolist-auth://discord/callback")) {
                                    message = "Connexion en cours…"
                                    busy = true
                                    DiscordLoginFlow.handleCallback(Intent(Intent.ACTION_VIEW, request.url))
                                    return true
                                }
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

                            override fun onReceivedError(
                                web: WebView,
                                request: android.webkit.WebResourceRequest,
                                error: android.webkit.WebResourceError,
                            ) {
                                if (mode == "spotify" && request.isForMainFrame && !browser) {
                                    blank = true
                                    message = "La page Spotify n'a pas pu s'ouvrir"
                                }
                                if (mode == "discord" && request.isForMainFrame && !discordBrowser) {
                                    blank = true
                                    message = "La page Discord ne s'affiche pas"
                                }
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
                    when (mode) {
                        "spotify" -> loadUrl(Platforms.spotifyUrl(appContext))
                        "deezer" -> loadUrl("https://www.deezer.com/login")
                        "discord" -> Unit
                        else -> loadUrl(LOGIN_URL)
                    }
                }
            },
        )
    }
}
