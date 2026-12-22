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

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.auth.hasSupportedYouTubeAuthCookie
import com.metrolist.shared.state.GlobalInnerTube
import com.metrolist.shared.state.SongLikeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"
private const val MUSIC_HOST = "music.youtube.com"
private const val READ_CONFIG =
    "(function(){var c=window.yt&&window.yt.config_;return c?JSON.stringify({v:c.VISITOR_DATA||'',d:c.DATASYNC_ID||'',u:String(c.SESSION_INDEX||'0')}):''})()"

/** Google et Facebook refusent la connexion dans la fenêtre d'une appli : leur page d'erreur ne mène nulle part. */
private val BROWSER_ONLY_HOSTS = setOf("accounts.google.com", "www.facebook.com", "m.facebook.com")

/**
 * Vrai si la page montre quelque chose. Le texte seul ne suffit pas : une page mal mise en page
 * contient tout son texte sans rien dessiner. On cherche donc un élément réellement présent à l'écran.
 */
internal const val PAGE_IS_VISIBLE =
    "(function(){return Array.prototype.some.call(document.querySelectorAll('input,button,a,h1,h2,p,span,img'),function(e){" +
        "var r=e.getBoundingClientRect(),x=r.left+r.width/2,y=r.top+r.height/2;" +
        "if(r.width<2||r.height<2||x<0||y<0||x>innerWidth||y>innerHeight)return false;" +
        "var t=document.elementFromPoint(x,y);return !!t&&(t===e||e.contains(t))})})()"

private suspend fun WebView.run(script: String): String? =
    suspendCancellableCoroutine { continuation ->
        post { evaluateJavascript(script) { continuation.resume(it) } }
    }

/** Le résultat d'evaluateJavascript est un littéral JSON : on en tire la chaîne qu'il contient. */
private fun unquote(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return (JSONTokener(raw).nextValue() as? String)?.takeIf { it.isNotBlank() }
}

private fun Context.openInBrowser(url: String): Boolean =
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

@Composable
fun OndelyaLogin(
    mode: String = "ytm",
    onDone: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val auth = remember { AuthManager() }
    var busy by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<WebView?>(null) }
    var message by remember {
        mutableStateOf(
            when (mode) {
                "spotify" -> "Connecte-toi à Spotify"
                "deezer" -> "Connecte-toi à Deezer"
                else -> "Connecte-toi avec ton compte Google"
            },
        )
    }
    val context = LocalContext.current
    val appContext = context.applicationContext
    var progress by remember { mutableIntStateOf(0) }
    var blank by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf(false) }

    // Le bouton retour revient d'abord à l'étape précédente de la connexion.
    BackHandler {
        val web = view
        if (web != null && !browser && web.canGoBack()) web.goBack() else onDone(false)
    }

    // Le mode navigateur s'arrête avec cet écran.
    DisposableEffect(Unit) { onDispose { if (mode == "spotify") Platforms.spotifyBrowserStop() } }

    // Spotify, secours : si la page reste vide (WebView trop ancienne, page bloquée) ou si la personne
    // passe par Google ou Facebook, la connexion se fait dans le navigateur du téléphone.
    fun openBrowser() {
        if (browser || busy) return
        browser = true
        blank = false
        message = "Connecte-toi dans le navigateur, puis reviens ici"
        scope.launch {
            val server = withContext(Dispatchers.IO) { runCatching { Platforms.spotifyBrowserListen() }.getOrNull() }
            if (server == null || !context.openInBrowser(Platforms.spotifyUrl(appContext))) {
                Platforms.spotifyBrowserStop()
                browser = false
                message = if (server == null) "Une autre appli bloque la connexion par le navigateur" else "Aucun navigateur trouvé sur ce téléphone"
                return@launch
            }
            val result = withContext(Dispatchers.IO) { runCatching { Platforms.spotifyBrowserWait(appContext, server) }.getOrDefault(false) }
            when (result) {
                null -> {
                    browser = false
                    message = "Connecte-toi à Spotify"
                    // La page affichée ici répondait à une demande que le navigateur a remplacée.
                    view?.loadUrl(Platforms.spotifyUrl(appContext))
                }

                true -> onDone(true)

                false -> {
                    browser = false
                    message = "Spotify n'a pas accepté la connexion, réessaie"
                    view?.loadUrl(Platforms.spotifyUrl(appContext))
                }
            }
        }
    }

    // Le retour de Spotify est intercepté avant d'être chargé, comme sur Windows.
    fun finishSpotify(uri: Uri) {
        if (busy) return
        when (val answer = Platforms.spotifyReturn(appContext, uri)) {
            Platforms.SpotifyReturn.Foreign -> Unit

            Platforms.SpotifyReturn.Refused -> onDone(false)

            is Platforms.SpotifyReturn.Accepted -> {
                busy = true
                message = "Connexion en cours…"
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { Platforms.spotifyFinish(appContext, answer.code) }.getOrDefault(false) }
                    if (ok) {
                        onDone(true)
                    } else {
                        busy = false
                        message = "Spotify n'a pas accepté la connexion, réessaie"
                        view?.loadUrl(Platforms.spotifyUrl(appContext))
                    }
                }
            }
        }
    }

    // Vérifie que la page Spotify affiche bien quelque chose ; sinon, propose le navigateur. Une page
    // seulement lente finit par s'afficher : l'avertissement disparaît alors tout seul.
    if (mode == "spotify") {
        LaunchedEffect(view) {
            val web = view ?: return@LaunchedEffect
            delay(12_000)
            while (true) {
                val shown = web.run(PAGE_IS_VISIBLE) == "true"
                if (!browser && !busy && blank == shown) {
                    blank = !shown
                    message = if (shown) "Connecte-toi à Spotify" else "La page Spotify ne s'affiche pas"
                }
                delay(3_000)
            }
        }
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
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { Platforms.deezerConnect(appContext, arl) }.getOrDefault(false)
            withContext(Dispatchers.Main) {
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
            .background(Color(0xFF070707))
            // Le clavier aussi : sinon il cache le mot de passe et le bouton de connexion.
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // Le message prend la place qui reste : un texte long passait sur les boutons et cachait « Annuler ».
            Text(message, color = Color(0xFFFAFAFA), modifier = Modifier.weight(1f).padding(start = 8.dp))
            Row {
                if (mode == "spotify" && !browser) TextButton(onClick = { openBrowser() }, enabled = !busy) { Text("Navigateur", color = Color(0xFFFAFAFA)) }
                if (mode != "spotify") TextButton(onClick = { if (mode == "deezer") finishDeezer(true) else view?.let(::finish) }, enabled = !busy) { Text("Terminé", color = Color(0xFFFAFAFA)) }
                TextButton(onClick = { onDone(false) }) { Text("Annuler", color = Color(0xFFFAFAFA)) }
            }
        }
        if (progress in 0..99 && !browser) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFF1DB954),
            )
        }
        if (blank || browser) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (browser) "La page de Spotify est ouverte dans ton navigateur. Connecte-toi, puis reviens dans Ondelya : la connexion se termine toute seule."
                    else "Ton téléphone n'arrive pas à afficher la page de Spotify ici. Connecte-toi plutôt dans ton navigateur.",
                    color = Color(0xFFB3A79E),
                )
                if (browser) {
                    TextButton(onClick = { Platforms.spotifyBrowserStop() }) { Text("Se connecter ici à la place", color = Color(0xFF1DB954)) }
                } else {
                    TextButton(onClick = { openBrowser() }) { Text("Ouvrir dans le navigateur", color = Color(0xFF1DB954)) }
                }
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                pageWebView(ctx).apply {
                    settings.userAgentString = WebSettings.getDefaultUserAgent(ctx)
                    webChromeClient =
                        object : WebChromeClient() {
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
                            override fun shouldOverrideUrlLoading(
                                web: WebView,
                                request: WebResourceRequest,
                            ): Boolean {
                                if (!request.isForMainFrame) return false
                                val uri = request.url
                                if (mode == "spotify" && uri.toString().startsWith(Platforms.SPOTIFY_REDIRECT)) {
                                    finishSpotify(uri)
                                    return true
                                }
                                if (mode != "ytm" && uri.host in BROWSER_ONLY_HOSTS) {
                                    if (mode == "spotify") {
                                        openBrowser()
                                    } else {
                                        message = "Google et Facebook refusent ici : utilise ton e-mail et ton mot de passe"
                                    }
                                    return true
                                }
                                // Les autres schémas (intent:, market:…) ouvriraient une autre appli à la place de la connexion.
                                return uri.scheme != "https"
                            }

                            override fun onReceivedError(
                                web: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                if (mode == "spotify" && request.isForMainFrame && !browser) {
                                    blank = true
                                    message = "La page Spotify n'a pas pu s'ouvrir"
                                }
                            }

                            override fun onPageFinished(
                                web: WebView,
                                url: String?,
                            ) {
                                val host = url?.let { Uri.parse(it).host }.orEmpty()
                                if (mode == "deezer") {
                                    if (host == "deezer.com" || host.endsWith(".deezer.com")) finishDeezer(false)
                                } else if (mode != "spotify" && host == MUSIC_HOST) {
                                    finish(web)
                                }
                            }
                        }
                    view = this
                    loadUrl(
                        when (mode) {
                            "spotify" -> Platforms.spotifyUrl(appContext)
                            "deezer" -> "https://www.deezer.com/login"
                            else -> LOGIN_URL
                        },
                    )
                }
            },
            // Pendant la connexion dans le navigateur, la page d'ici répond à une demande périmée : on la cache.
            update = { it.visibility = if (browser) View.INVISIBLE else View.VISIBLE },
            // Sans cela, la page de connexion continuait de tourner en mémoire après la fermeture.
            onRelease = { web ->
                view = null
                web.stopLoading()
                web.destroy()
            },
        )
    }
}
