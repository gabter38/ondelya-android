/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * L'interface d'Ondelya : une page web (ui/index.html) affichée plein écran. Elle est chargée depuis
 * GitHub Pages, donc elle se met à jour sans nouvel APK, avec la copie embarquée en secours. Les
 * données et la lecture passent par cette passerelle, qui réutilise le dépôt YouTube, les paroles
 * et le lecteur de l'application.
 */

package com.metrolist.android.ui.web

import com.metrolist.shared.auth.AuthManager
import com.metrolist.android.BuildConfig
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.repository.LyricsRepository
import com.metrolist.shared.state.GlobalYouTubeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.koin.mp.KoinPlatform

/** Où l'interface est publiée. La copie embarquée sert quand la page ne se charge pas. */
private const val UI_URL = "https://gabter38.github.io/ondelya-android/index.html"
private const val UI_ASSET = "file:///android_asset/ui/index.html"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OndelyaWebUi(
    player: PlayerConnection?,
    onLogin: () -> Unit,
    loginTick: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }

    BackHandler {
        val view = web
        if (view == null) {
            (context as? Activity)?.moveTaskToBack(true)
        } else {
            view.evaluateJavascript("(window.__back&&window.__back())===true") { handled ->
                if (handled != "true") (context as? Activity)?.moveTaskToBack(true)
            }
        }
    }

    LaunchedEffect(web, player) {
        val view = web ?: return@LaunchedEffect
        var last = ""
        while (true) {
            val song = player?.currentSong?.value
            val state =
                JSONObject()
                    .put("id", song?.id ?: JSONObject.NULL)
                    .put("title", song?.title ?: "")
                    .put("artist", song?.artists?.joinToString(", ") { it.name } ?: "")
                    .put("img", song?.thumbnail ?: "")
                    .put("playing", player?.isPlaying?.value ?: false)
                    .put("pos", player?.currentPosition?.value ?: 0L)
                    .put("dur", player?.duration?.value ?: 0L)
                    .put("shuffle", player?.shuffleModeEnabled?.value ?: false)
                    .put("repeat", player?.repeatMode?.value ?: 0)
                    .toString()
            if (state != last) {
                last = state
                view.post { view.evaluateJavascript("window.__state&&window.__state($state)", null) }
            }
            delay(300)
        }
    }

    LaunchedEffect(loginTick) {
        if (loginTick > 0) web?.evaluateJavascript("window.__login&&window.__login(true)", null)
    }

    DisposableEffect(Unit) { onDispose { web?.destroy() } }

    AndroidView(
        modifier = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars),
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(Color.parseColor("#070707"))
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = true
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                settings.mediaPlaybackRequiresUserGesture = false
                overScrollMode = WebView.OVER_SCROLL_NEVER
                var fellBack = false
                webViewClient =
                    object : WebViewClient() {
                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            if (request.isForMainFrame && !fellBack) {
                                fellBack = true
                                view.loadUrl(UI_ASSET)
                            }
                        }
                    }
                addJavascriptInterface(
                    OndelyaBridge(this, scope, player, onLogin),
                    "Android",
                )
                loadUrl("$UI_URL?h=${System.currentTimeMillis() / 600_000}")
                web = this
            }
        },
    )
}

private class OndelyaBridge(
    private val view: WebView,
    private val scope: CoroutineScope,
    private val player: PlayerConnection?,
    private val onLogin: () -> Unit,
) {
    @JavascriptInterface
    fun ready() = Unit

    @JavascriptInterface
    fun call(
        id: Int,
        name: String,
        args: String,
    ) {
        scope.launch(Dispatchers.IO) {
            val answer =
                try {
                    handle(name, JSONObject(args))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    JSONObject().put("error", e.message ?: e::class.simpleName.orEmpty())
                }
            val quoted = JSONObject.quote(answer.toString())
            view.post { view.evaluateJavascript("window.__resolve($id,$quoted)", null) }
        }
    }

    private suspend fun handle(
        name: String,
        args: JSONObject,
    ): JSONObject {
        val repo = GlobalYouTubeRepository.instance
        return when (name) {
            "home" -> {
                val sections = JSONArray()
                repo.getHomePageData().sections.forEach { section ->
                    val items = section.items.map { it.toJson() }.filter { it.optString("t") != "other" }
                    if (items.isNotEmpty()) {
                        sections.put(JSONObject().put("title", section.title).put("items", JSONArray(items)))
                    }
                }
                JSONObject().put("sections", sections)
            }

            "search" -> JSONObject().put("items", JSONArray(repo.search(args.getString("q")).map { it.toJson() }))

            "library" -> {
                val items =
                    repo
                        .getBrowsePageData("FEmusic_liked_playlists")
                        .sections
                        .flatMap { it.items }
                        .filterIsInstance<PlaylistItem>()
                        .map { it.toJson() }
                JSONObject().put("items", JSONArray(items))
            }

            "open" -> {
                val id = args.getString("id")
                val songs: List<SongItem> =
                    if (args.optString("t") == "album") {
                        repo.getAlbum(id)?.songs.orEmpty()
                    } else {
                        repo.getPlaylist(id).values.flatten().filterIsInstance<SongItem>()
                    }
                JSONObject()
                    .put("title", args.optString("title"))
                    .put("items", JSONArray(songs.map { it.toJson() }))
            }

            "play" -> {
                val list = args.getJSONArray("songs")
                val songs =
                    (0 until list.length()).map { k ->
                        val o = list.getJSONObject(k)
                        SongItem(
                            id = o.getString("id"),
                            title = o.optString("title"),
                            thumbnail = o.optString("img").ifBlank { null },
                            artists = listOf(ArtistTiny(null, o.optString("artist"))),
                            album = null,
                            duration = if (o.has("dur") && o.optLong("dur") > 0) o.optLong("dur") else null,
                        )
                    }
                val start = args.optInt("index", 0).coerceIn(0, (songs.size - 1).coerceAtLeast(0))
                val shuffle = if (args.optBoolean("shuffle", false)) true else null
                view.post {
                    player?.playQueue(songs, start, args.optString("title").ifBlank { null }, finite = false, shuffleModeEnabled = shuffle)
                }
                JSONObject()
            }

            "act" -> {
                view.post {
                    when (args.optString("a")) {
                        "toggle" -> player?.togglePlayPause()
                        "next" -> player?.skipToNext()
                        "prev" -> player?.skipToPrevious()
                        "shuffle" -> player?.toggleShuffle()
                        "seek" -> player?.seekTo(args.optLong("ms"))
                    }
                }
                JSONObject()
            }

            "lyrics" -> {
                val result =
                    KoinPlatform.getKoin().get<LyricsRepository>().getLyrics(
                        videoId = args.getString("id"),
                        title = args.optString("title"),
                        artist = args.optString("artist"),
                        duration = args.optLong("dur").takeIf { it > 0 }?.let { it / 1000 },
                    )
                JSONObject().put("lrc", result?.lyrics.orEmpty())
            }

            "login" -> {
                view.post { onLogin() }
                JSONObject()
            }

            "logout" -> {
                AuthManager().clearAllCredentials()
                JSONObject()
            }

            "account" -> {
                val auth = AuthManager()
                JSONObject()
                    .put("signedIn", auth.isLoggedIn)
                    .put("name", auth.accountName)
                    .put("email", auth.accountEmail)
                    .put("img", auth.accountThumbnail)
            }

            "about" -> JSONObject().put("version", BuildConfig.VERSION_NAME)

            "browse" ->
                JSONObject().put(
                    "items",
                    JSONArray(
                        repo
                            .getBrowsePageData(args.getString("id"))
                            .sections
                            .flatMap { it.items }
                            .map { it.toJson() }
                            .filter { it.optString("t") != "other" },
                    ),
                )

            "artist" -> {
                val sections = JSONArray()
                repo.getArtist(args.getString("id")).sections.forEach { (title, items) ->
                    val json = items.map { it.toJson() }.filter { it.optString("t") != "other" }
                    if (json.isNotEmpty()) sections.put(JSONObject().put("title", title).put("items", JSONArray(json)))
                }
                JSONObject().put("sections", sections)
            }

            else -> JSONObject().put("error", "inconnu : $name")
        }
    }
}

private fun YTItem.toJson(): JSONObject {
    val item = this
    return JSONObject().apply {
        put("id", item.id)
        put("title", item.title)
        put("img", item.thumbnail.orEmpty())
        when (item) {
            is SongItem -> {
                put("t", "song")
                put("sub", item.artists.joinToString(", ") { it.name })
                put("artist", item.artists.joinToString(", ") { it.name })
                put("dur", item.duration ?: 0L)
            }

            is AlbumItem -> {
                put("t", "album")
                put("sub", item.artists.joinToString(", ") { it.name })
            }

            is PlaylistItem -> {
                put("t", "playlist")
                put("sub", item.author.orEmpty())
            }

            is ArtistItem -> {
                put("t", "artist")
                put("sub", "Artiste")
            }

            else -> put("t", "other")
        }
    }
}
