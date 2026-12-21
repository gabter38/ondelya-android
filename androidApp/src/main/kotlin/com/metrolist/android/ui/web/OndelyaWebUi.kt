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

import com.metrolist.android.update.AppUpdateState
import com.metrolist.android.update.AppUpdateManager
import androidx.core.net.toUri
import android.content.Intent
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import java.net.URL
import java.net.HttpURLConnection
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.discord.DiscordErrorInfo
import com.metrolist.shared.discord.DiscordRpcManager
import com.metrolist.shared.discord.DiscordTokenStore
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.android.BuildConfig
import com.metrolist.android.ui.screens.settings.DiscordLoginFlow
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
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
import com.metrolist.android.playback.DownloadQueueState
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.playback.SongDownloadManager
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.KIND_DOWNLOAD
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.repository.LyricsRepository
import com.metrolist.shared.state.GlobalYouTubeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.koin.mp.KoinPlatform

/** Où l'interface est publiée. La copie embarquée sert quand la page ne se charge pas. */
private const val UI_URL = "https://sdqnqsldhjoqsndjbqsijdbnqsjhdb.github.io/dandelya-android/index.html"
private const val UI_ASSET = "file:///android_asset/ui/index.html"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OndelyaWebUi(
    player: PlayerConnection?,
    onLogin: (String) -> Unit,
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
                    .put("artistId", song?.artists?.firstOrNull()?.id ?: "")
                    .put("artistImg", song?.artists?.firstOrNull()?.thumbnail ?: "")
                    .put("albumId", song?.album?.id ?: "")
                    .put("album", song?.album?.name ?: "")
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

    // La mise à jour : téléchargée dès qu'elle est trouvée, puis proposée à l'installation.
    LaunchedEffect(web) {
        val view = web ?: return@LaunchedEffect
        var offered: String? = null
        AppUpdateManager.state.collect { state ->
            view.post { view.evaluateJavascript("window.__update&&window.__update(${updateJson(state)})", null) }
            when (state) {
                is AppUpdateState.Available -> AppUpdateManager.download(context, state.release)
                is AppUpdateState.Downloaded ->
                    if (!state.installing && offered != state.release.version && AppUpdateManager.canInstallPackages(context)) {
                        offered = state.release.version
                        AppUpdateManager.install(context, state)
                    }

                else -> Unit
            }
        }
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

                        // Une page en erreur HTTP (404, 500…) n'appelle pas onReceivedError : on bascule aussi sur la copie intégrée.
                        override fun onReceivedHttpError(
                            view: WebView,
                            request: WebResourceRequest,
                            errorResponse: WebResourceResponse,
                        ) {
                            if (request.isForMainFrame && errorResponse.statusCode >= 400 && !fellBack) {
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
    private val onLogin: (String) -> Unit,
) {
    private val userAdded = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var sleepJob: kotlinx.coroutines.Job? = null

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
                    player?.playQueue(songs, start, args.optString("title").ifBlank { null }, finite = songs.size > 1, shuffleModeEnabled = shuffle)
                }
                JSONObject()
            }

            "download" -> {
                val list = args.optJSONArray("songs") ?: JSONArray()
                val songs =
                    (0 until list.length())
                        .map { k -> songFrom(list.getJSONObject(k)) }
                        .filter { it.id.isNotBlank() }
                        .distinctBy { it.id }
                val koin = KoinPlatform.getKoin()
                val manager = koin.get<SongDownloadManager>()
                val db = koin.get<MusicDatabase>()
                val downloaded = db.dao().cachedAudioIdsByKind(KIND_DOWNLOAD).first().toSet()
                val missing = songs.filter { it.id !in downloaded }
                val already = songs.size - missing.size
                if (missing.isEmpty()) {
                    JSONObject().put("queued", 0).put("total", songs.size).put("already", already).put("pending", 0)
                } else {
                    val queued = manager.downloadAll(missing)
                    val pendingIds =
                        manager.requests.value
                            .filter {
                                it.state == DownloadQueueState.QUEUED ||
                                    it.state == DownloadQueueState.RUNNING ||
                                    it.state == DownloadQueueState.PAUSED
                            }
                            .map { it.song.id }
                            .toSet()
                    val pending = missing.count { it.id in pendingIds }
                    if (queued == 0 && pending == 0) {
                        JSONObject().put("error", "Le téléchargement n'a pas pu démarrer")
                    } else {
                        JSONObject()
                            .put("queued", queued)
                            .put("total", songs.size)
                            .put("already", already)
                            .put("pending", pending)
                    }
                }
            }

            "downloaded" -> {
                val koin = KoinPlatform.getKoin()
                val db = koin.get<MusicDatabase>()
                val manager = koin.get<SongDownloadManager>()
                val items = JSONArray()
                db.dao().cachedAudioByKind(KIND_DOWNLOAD).first().forEach { entry ->
                    items.put(entry.toSongItem(db.dao().getSongById(entry.songId)).toJson().put("dl", true))
                }
                val queue = JSONArray()
                manager.requests.value
                    .filter {
                        it.state == DownloadQueueState.QUEUED ||
                            it.state == DownloadQueueState.RUNNING ||
                            it.state == DownloadQueueState.PAUSED ||
                            it.state == DownloadQueueState.FAILED
                    }
                    .forEach { request ->
                        queue.put(
                            JSONObject()
                                .put("id", request.song.id)
                                .put("title", request.song.title)
                                .put("state", request.state.name)
                                .put("done", request.downloadedBytes)
                                .put("total", request.totalBytes ?: 0L),
                        )
                    }
                JSONObject().put("items", items).put("queue", queue)
            }

            "dlremove" -> {
                val id = args.optString("id")
                if (id.isNotBlank()) {
                    val manager = KoinPlatform.getKoin().get<SongDownloadManager>()
                    manager.removeDownload(SongItem(id = id, title = "", thumbnail = null, artists = emptyList(), album = null))
                }
                JSONObject().put("ok", true)
            }

            "dlact" -> {
                val manager = KoinPlatform.getKoin().get<SongDownloadManager>()
                when (args.optString("a")) {
                    "pause" -> manager.pauseAll()
                    "resume" -> manager.resumeAll()
                    "cancel" -> manager.cancelAll()
                    "retry" -> manager.retryFailed()
                }
                JSONObject().put("ok", true)
            }

            "act" -> {
                view.post {
                    when (args.optString("a")) {
                        "toggle" -> player?.togglePlayPause()
                        "next" -> player?.skipToNext()
                        "prev" -> player?.skipToPrevious()
                        "shuffle" -> player?.toggleShuffle()
                        "repeat" -> player?.cycleRepeatMode()
                        "seek" -> player?.seekTo(args.optLong("ms"))
                    }
                }
                JSONObject()
            }

            "queue" -> {
                val state = player?.queueState?.value
                val entries = state?.entries.orEmpty()
                val current = state?.currentIndex ?: -1
                userAdded.retainAll(entries.drop(current + 1).map { it.song.id }.toSet())
                JSONObject()
                    .put("current", current)
                    .put(
                        "items",
                        JSONArray(
                            entries.mapIndexed { index, entry ->
                                entry.song.toJson().put("key", entry.key).put("added", index > current && entry.song.id in userAdded)
                            },
                        ),
                    )
            }

            "qmove" -> {
                val from = args.getInt("from")
                val to = args.getInt("to")
                view.post { player?.moveQueueItem(from, to) }
                JSONObject()
            }

            "qremove" -> {
                val key = args.getLong("key")
                view.post { player?.removeQueueEntry(key) }
                JSONObject()
            }

            "qjump" -> {
                val index = args.getInt("index")
                view.post { player?.skipToQueueItem(index) }
                JSONObject()
            }

            "qadd" -> {
                val list = args.getJSONArray("songs")
                val songs = (0 until list.length()).map { songFrom(list.getJSONObject(it)) }
                val state = player?.queueState?.value
                val upcoming = state?.entries.orEmpty().drop((state?.currentIndex ?: -1) + 1).map { it.song.id }
                userAdded.retainAll(upcoming.toSet())
                val room = QUEUE_LIMIT - userAdded.size
                if (room <= 0) {
                    JSONObject().put("error", "File d'attente pleine : $QUEUE_LIMIT titres ajoutés au maximum")
                } else {
                    val take = songs.take(room)
                    val next = args.optBoolean("next")
                    view.post { player?.addToQueue(take, next) }
                    take.forEach { userAdded.add(it.id) }
                    JSONObject().put("added", take.size).put("skipped", songs.size - take.size)
                }
            }

            "share" -> {
                val context = view.context.applicationContext
                val text = "${args.optString("title")} – ${args.optString("artist")}\nhttps://music.youtube.com/watch?v=${args.optString("id")}"
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                JSONObject()
            }

            "sleep" -> {
                sleepJob?.cancel()
                val minutes = args.optInt("min")
                if (minutes > 0) {
                    sleepJob =
                        scope.launch {
                            delay(minutes * 60_000L)
                            view.post { if (player?.isPlaying?.value == true) player.togglePlayPause() }
                        }
                }
                JSONObject().put("min", minutes)
            }

            "discord" -> {
                val token = DiscordTokenStore.retrieve()
                val shared = Settings.shared
                val user = DiscordRpcManager.currentUser.value
                JSONObject()
                    .put("on", shared.enableDiscordIntegration)
                    .put("connected", !token.isNullOrBlank())
                    .put("user", (user?.name?.ifBlank { user.username } ?: shared.discordName.ifBlank { shared.discordUsername }))
                    .put("error", discordErrorMessage(DiscordRpcManager.lastError.value))
            }

            "discordlogin" -> {
                // La connexion s'ouvre dans l'écran intégré (WebView) ; on attend qu'il se ferme.
                DiscordTokenStore.init(view.context.applicationContext)
                DiscordRpcManager.init(GlobalYouTube.client)
                DiscordRpcManager.clearLastError()
                val pending = CompletableDeferred<Boolean>()
                Platforms.discordPending?.complete(false)
                Platforms.discordPending = pending
                view.post { onLogin("discord") }
                val ok = withTimeoutOrNull(10 * 60_000L) { pending.await() } ?: false
                if (Platforms.discordPending === pending) Platforms.discordPending = null
                DiscordLoginFlow.clear()
                val error = discordErrorMessage(DiscordRpcManager.lastError.value)
                DiscordRpcManager.clearLastError()
                if (ok) {
                    JSONObject().put("ok", true)
                } else {
                    JSONObject().put("error", error.ifBlank { "Connexion à Discord annulée" })
                }
            }

            "discordtoggle" -> {
                Settings.shared.enableDiscordIntegration = args.optBoolean("on")
                DiscordRpcManager.notifySettingsChanged()
                JSONObject().put("ok", true)
            }

            "discordout" -> {
                DiscordRpcManager.logout()
                Settings.shared.enableDiscordIntegration = false
                JSONObject().put("ok", true)
            }

            "lyrics" -> {
                val title = args.optString("title")
                val artist = args.optString("artist")
                val seconds = args.optLong("dur").takeIf { it > 0 }?.let { it / 1000 }
                var lrc = ""
                var plain = ""
                var problem = ""
                var lines: JSONArray? = null
                try {
                    val text =
                        KoinPlatform.getKoin().get<LyricsRepository>().getLyrics(
                            videoId = args.getString("id"),
                            title = title,
                            artist = artist,
                            duration = seconds,
                        )?.lyrics.orEmpty()
                    // Le dépôt rend du LRC, du TTML ou du JSON : on lit tout avec le même lecteur que Metrolist.
                    val entries = com.metrolist.shared.api.lyrics.LyricsUtils.parseLyrics(text)
                    if (entries.map { it.time }.distinct().size > 1) {
                        lines =
                            JSONArray(
                                entries
                                    .filter { it.text.isNotBlank() }
                                    .map { JSONObject().put("t", it.time).put("text", it.text) },
                            )
                    } else if (Regex("""\[\d+:\d+""").containsMatchIn(text)) {
                        lrc = text
                    } else {
                        val clean = com.metrolist.shared.api.lyrics.LyricsUtils.toPlainText(entries)
                        plain =
                            clean.ifBlank {
                                text.takeUnless { it.trimStart().startsWith("{") || it.trimStart().startsWith("<") }.orEmpty()
                            }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = e.message ?: e::class.simpleName.orEmpty()
                }
                if (lrc.isBlank() && lines == null) {
                    val (synced, simple) = Platforms.lyricsLookup(title, artist, seconds)
                    if (synced.isNotBlank()) lrc = synced
                    if (plain.isBlank()) plain = simple
                }
                JSONObject()
                    .put("lrc", lrc)
                    .put("plain", plain)
                    .put("lines", lines ?: JSONArray())
                    .put("error", if (lrc.isBlank() && lines == null && plain.isBlank()) problem else "")
            }

            "songinfo" -> {
                val artistId = args.optString("artistId").ifBlank { null }
                val albumId = args.optString("albumId").ifBlank { null }
                val name = args.optString("artist").substringBefore(",").trim()
                coroutineScope {
                    val artistJob = async { runCatching { if (artistId != null) repo.getArtist(artistId) else null }.getOrNull() }
                    val albumJob = async { runCatching { if (albumId != null) repo.getAlbum(albumId) else null }.getOrNull() }
                    val wikiJob = async { runCatching { Platforms.wiki(name) }.getOrNull() }
                    val page = artistJob.await()
                    val album = albumJob.await()
                    val wiki = wikiJob.await()
                    val top = JSONArray()
                    val albums = JSONArray()
                    page?.sections?.forEach { (_, items) ->
                        if (top.length() == 0 && items.isNotEmpty() && items.all { it is SongItem }) {
                            items.take(6).forEach { top.put(it.toJson()) }
                        } else if (items.isNotEmpty() && items.all { it is AlbumItem }) {
                            items.forEach { if (albums.length() < 12) albums.put(it.toJson()) }
                        }
                    }
                    JSONObject()
                        .put(
                            "artist",
                            JSONObject()
                                .put("name", name)
                                .put("id", artistId.orEmpty())
                                .put("img", args.optString("artistImg").ifBlank { wiki?.optString("img").orEmpty() })
                                .put("bio", wiki?.optString("bio").orEmpty()),
                        ).put("top", top)
                        .put("albums", albums)
                        .put(
                            "album",
                            JSONObject()
                                .put("title", album?.album?.title.orEmpty())
                                .put("year", album?.album?.year.orEmpty())
                                .put("img", album?.album?.thumbnail.orEmpty())
                                .put("items", JSONArray(album?.songs.orEmpty().map { it.toJson() })),
                        )
                }
            }

            "update" -> {
                val context = view.context
                var extra: JSONObject? = null
                when (args.optString("a")) {
                    "state" -> extra = JSONObject(updateJson(AppUpdateManager.state.value))

                    "check" -> {
                        AppUpdateManager.check(context)
                        extra = JSONObject(updateJson(AppUpdateManager.state.value))
                    }

                    "install" -> {
                        val state = AppUpdateManager.state.value
                        if (state is AppUpdateState.Downloaded) {
                            if (AppUpdateManager.canInstallPackages(context)) {
                                AppUpdateManager.install(context, state)
                            } else {
                                val intent =
                                    Intent(
                                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        "package:${context.packageName}".toUri(),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            }
                        }
                    }

                    "retry" -> {
                        val state = AppUpdateManager.state.value
                        val release = (state as? AppUpdateState.Error)?.release ?: (state as? AppUpdateState.Available)?.release
                        if (release != null) AppUpdateManager.download(context, release)
                    }
                }
                extra ?: JSONObject()
            }

            "whatsnew" -> {
                var release = AppUpdateManager.pendingReleaseForInstalledVersion() ?: AppUpdateManager.releaseForInstalledVersion()
                var tries = 0
                while (release == null && tries < 10) {
                    delay(800)
                    release = AppUpdateManager.releaseForInstalledVersion()
                    tries += 1
                }
                AppUpdateManager.clearPendingRelease()
                JSONObject().put("version", release?.version.orEmpty()).put("notes", release?.body.orEmpty())
            }

            "import" -> importLink(args.getString("url"))

            "login" -> {
                if (args.optString("p") == "spotify") {
                    // La page de Spotify s'ouvre dans l'appli ; on attend qu'elle se ferme.
                    val pending = kotlinx.coroutines.CompletableDeferred<Boolean>()
                    Platforms.spotifyPending?.complete(false)
                    Platforms.spotifyPending = pending
                    view.post { onLogin("spotify") }
                    val ok = kotlinx.coroutines.withTimeoutOrNull(10 * 60_000L) { pending.await() } ?: false
                    if (Platforms.spotifyPending === pending) Platforms.spotifyPending = null
                    JSONObject().put("ok", ok)
                } else {
                    view.post { onLogin(args.optString("p", "ytm")) }
                    JSONObject()
                }
            }

            "plat" -> Platforms.status(view.context.applicationContext)

            "platconnect" -> {
                val context = view.context.applicationContext
                val platform = args.getString("p")
                if (platform == "tidal") {
                    val start = Platforms.tidalStart()
                    val open = Intent(Intent.ACTION_VIEW, start.getString("url").toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(open)
                    start
                } else {
                    Platforms.connectForm(context, platform, args.optString("server"), args.optString("user"), args.optString("pass"))
                    JSONObject().put("ok", true)
                }
            }

            "platpoll" -> JSONObject().put("ok", Platforms.tidalPoll(view.context.applicationContext, args.getString("device")))

            "platout" -> {
                Platforms.disconnect(view.context.applicationContext, args.getString("p"))
                JSONObject()
            }

            "platlist" -> JSONObject().put("items", Platforms.playlists(view.context.applicationContext, args.getString("p")))

            "platopen" -> {
                val wanted = Platforms.tracks(view.context.applicationContext, args.getString("p"), args.getString("id"))
                if (wanted.tracks.isEmpty() && args.getString("p") == "spotify" && args.getString("id") !in listOf("liked", "top")) {
                    importLink("https://open.spotify.com/playlist/${args.getString("id")}")
                } else {
                    resolveWanted(wanted.name, wanted.cover, wanted.tracks)
                }
            }

            "logout" -> {
                AuthManager().clearAllCredentials()
                JSONObject()
            }

            "account" -> {
                val auth = AuthManager()
                // La photo du compte YouTube Music, récupérée à nouveau si elle manque ; sinon celle
                // d'un autre compte connecté, pour que l'icône en haut à droite soit toujours la bonne.
                if (auth.isLoggedIn && auth.accountThumbnail.isBlank()) {
                    runCatching { auth.fetchAndSaveAccountInfo() }
                }
                val other = if (auth.accountThumbnail.isBlank()) runCatching { Platforms.avatar(view.context.applicationContext) }.getOrNull() else null
                JSONObject()
                    .put("signedIn", auth.isLoggedIn)
                    .put("name", auth.accountName.ifBlank { other?.second.orEmpty() })
                    .put("email", auth.accountEmail)
                    .put("img", fullUrl(auth.accountThumbnail.ifBlank { other?.first.orEmpty() }))
            }

            "about" -> JSONObject().put("version", BuildConfig.VERSION_NAME)

            "recents" -> {
                if (!AuthManager().isLoggedIn) {
                    JSONObject().put("items", JSONArray()).put("error", "Connecte-toi à YouTube Music pour voir ton historique")
                } else {
                    JSONObject().put("items", JSONArray(repo.getHistory().map { it.song.toJson() }))
                }
            }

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

/** Une adresse d'image utilisable dans la page : Google en donne parfois sans « https: ». */
private fun fullUrl(url: String): String = if (url.startsWith("//")) "https:$url" else url

private fun httpGet(url: String): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.setRequestProperty("User-Agent", "Mozilla/5.0")
    connection.setRequestProperty("Accept-Language", "fr")
    connection.connectTimeout = 15_000
    connection.readTimeout = 25_000
    return connection.inputStream.bufferedReader().use { it.readText() }
}

private val SPOTIFY_LINK = Regex("""open\.spotify\.com/(?:intl-[a-z]+/)?(playlist|album|track)/([A-Za-z0-9]+)""")
private val DEEZER_LINK = Regex("""deezer\.com/(?:[a-z]{2}/)?(playlist|album|track)/(\d+)""")
private const val NEXT_DATA = "<script id=\"__NEXT_DATA__\" type=\"application/json\">"

/** Lit une playlist, un album ou un titre Spotify ou Deezer, puis retrouve chaque titre sur YouTube Music. */
private suspend fun importLink(url: String): JSONObject {
    val wanted = mutableListOf<Pair<String, String>>()
    var name = ""
    var cover: String? = null
    if (DEEZER_LINK.containsMatchIn(url)) {
        return JSONObject().put("error", "Connecte ton compte Deezer dans Paramètres > Comptes : plus besoin de coller un lien")
    }
    val spotify = SPOTIFY_LINK.find(url)
    val deezer = DEEZER_LINK.find(url)
    when {
        spotify != null -> {
            val (kind, id) = spotify.destructured
            val page = httpGet("https://open.spotify.com/embed/$kind/$id")
            val json = page.substringAfter(NEXT_DATA, "").substringBefore("</script>")
            if (json.isBlank()) return JSONObject().put("error", "Spotify n'a pas donné cette page")
            val entity =
                JSONObject(json)
                    .getJSONObject("props")
                    .getJSONObject("pageProps")
                    .getJSONObject("state")
                    .getJSONObject("data")
                    .getJSONObject("entity")
            name = entity.optString("name", entity.optString("title"))
            cover = entity.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
            val list = entity.optJSONArray("trackList")
            if (list != null) {
                for (k in 0 until list.length()) {
                    val song = list.getJSONObject(k)
                    val artist = song.optString("subtitle").replace('\u00a0', ' ').substringBefore(",").trim()
                    wanted += song.optString("title") to artist
                }
            } else {
                val artist = entity.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty()
                wanted += entity.optString("title") to artist
            }
        }

        deezer != null -> {
            val (kind, id) = deezer.destructured
            val about = JSONObject(httpGet("https://api.deezer.com/$kind/$id"))
            name = about.optString("title")
            cover = about.optString("picture_big").ifBlank { about.optString("cover_big") }.ifBlank { null }
            when (kind) {
                "track" -> wanted += about.optString("title") to about.optJSONObject("artist")?.optString("name").orEmpty()
                else -> {
                    val data =
                        if (kind == "playlist") {
                            JSONObject(httpGet("https://api.deezer.com/playlist/$id/tracks?limit=1000")).optJSONArray("data")
                        } else {
                            about.optJSONObject("tracks")?.optJSONArray("data")
                        }
                    val owner = about.optJSONObject("artist")?.optString("name").orEmpty()
                    if (data != null) {
                        for (k in 0 until data.length()) {
                            val song = data.getJSONObject(k)
                            wanted += song.optString("title") to (song.optJSONObject("artist")?.optString("name") ?: owner)
                        }
                    }
                }
            }
        }

        else -> return JSONObject().put("error", "Lien non reconnu : colle un lien Spotify ou Deezer")
    }
    return resolveWanted(name, cover, wanted)
}

private suspend fun resolveWanted(
    name: String,
    cover: String?,
    wanted: List<Pair<String, String>>,
): JSONObject {
    if (wanted.isEmpty()) return JSONObject().put("error", "Aucun titre dans cette liste")
    val repo = GlobalYouTubeRepository.instance
    val found =
        coroutineScope {
            wanted.chunked(6).flatMap { chunk ->
                chunk.map { (title, artist) -> async { findSong(repo, title, artist) } }.awaitAll()
            }
        }
    val missedList = JSONArray(wanted.zip(found).filter { it.second == null }.map { (w, _) -> if (w.second.isBlank()) w.first else "${w.first} — ${w.second}" })
    val songs = found.filterNotNull().distinctBy { it.id }
    return JSONObject()
        .put("title", name)
        .put("img", cover.orEmpty())
        .put("missed", wanted.size - found.count { it != null })
        .put("missedList", missedList)
        .put("items", JSONArray(songs.map { it.toJson() }))
}

/** Retrouve un titre sur YouTube Music : plusieurs recherches, chacune limitée à 12 secondes. */
private suspend fun findSong(
    repo: com.metrolist.shared.api.YouTubeRepository,
    title: String,
    artist: String,
): SongItem? {
    val clean = title.replace(Regex("""\(.*?\)|\[.*?]"""), " ").substringBefore(" - ").replace(Regex("""\s+"""), " ").trim()
    val core = clean.lowercase()
    for (query in listOf("$title $artist", "$clean $artist", clean).distinct()) {
        val songs =
            kotlinx.coroutines.withTimeoutOrNull(12_000) { runCatching { repo.search(query).filterIsInstance<SongItem>() }.getOrNull() }
                ?: continue
        songs.firstOrNull { it.title.lowercase().contains(core) }?.let { return it }
        if (songs.isNotEmpty() && query == "$title $artist") return songs.first()
    }
    return null
}

private const val QUEUE_LIMIT = 10

private fun songFrom(o: JSONObject) =
    SongItem(
        id = o.getString("id"),
        title = o.optString("title"),
        thumbnail = o.optString("img").ifBlank { null },
        artists = listOf(ArtistTiny(null, o.optString("artist"))),
        album = null,
        duration = if (o.has("dur") && o.optLong("dur") > 0) o.optLong("dur") else null,
    )

private fun discordErrorMessage(error: DiscordErrorInfo?): String =
    when {
        error == null -> ""
        error.type == "discord_error_denied" -> "Autorisation refusée dans Discord"
        error.type == "discord_error_timeout" -> "Discord n'a pas confirmé la connexion à temps, réessaie"
        error.type == "discord_error_no_browser" -> "Aucun navigateur trouvé pour ouvrir Discord"
        error.type == "discord_error_invalid_scope" ->
            "Discord refuse l'autorisation : active Discord Social SDK dans le portail développeur Discord"
        error.type == "discord_error_token_exchange_failed" ->
            when {
                error.message.contains("invalid_client", ignoreCase = true) ->
                    "Discord refuse le client secret : vérifie DISCORD_CLIENT_SECRET dans les secrets GitHub, relance Publication puis installe la nouvelle version"
                error.message.contains("invalid_grant", ignoreCase = true) || error.message.contains("grant", ignoreCase = true) ->
                    "Le code de connexion Discord a expiré ou a déjà servi, réessaie"
                error.message.contains("invalid_scope", ignoreCase = true) ->
                    "Discord refuse l'autorisation : active Discord Social SDK dans le portail développeur Discord"
                error.message.contains("state_mismatch", ignoreCase = true) ->
                    "La connexion à Discord a été remplacée par une autre tentative, réessaie"
                error.message.contains("redirect", ignoreCase = true) ->
                    "Discord refuse l'adresse de retour : ajoute metrolist-auth://discord/callback dans OAuth2 > Redirects"
                error.message.contains("resolve host", ignoreCase = true) ||
                    error.message.contains("timeout", ignoreCase = true) ||
                    error.message.contains("failed to connect", ignoreCase = true) ->
                    "Impossible de joindre Discord : vérifie la connexion Internet"
                else -> "Discord a refusé la connexion, réessaie"
            }
        else -> "Discord : ${error.type}"
    }

private fun updateJson(state: AppUpdateState): String =
    JSONObject()
        .apply {
            when (state) {
                is AppUpdateState.Available -> put("kind", "available").put("version", state.release.version).put("notes", state.release.body.orEmpty())
                is AppUpdateState.Downloading ->
                    put("kind", "downloading").put("version", state.release.version).put("progress", state.progress).put("notes", state.release.body.orEmpty())

                is AppUpdateState.Downloaded ->
                    put("kind", "ready").put("version", state.release.version).put("installing", state.installing).put("notes", state.release.body.orEmpty())

                is AppUpdateState.Error ->
                    if (state.release != null) {
                        put("kind", "error").put("version", state.release.version).put("notes", state.release.body.orEmpty())
                    } else {
                        put("kind", "none")
                    }

                else -> put("kind", "none")
            }
        }.toString()
