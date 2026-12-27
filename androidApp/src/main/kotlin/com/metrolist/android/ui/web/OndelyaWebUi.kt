/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * L'interface d'Ondelya : une page web (ui/index.html) affichée plein écran. Elle est lue sur le
 * téléphone et se met à jour depuis GitHub Pages, sans nouvel APK. Les données et la lecture passent
 * par cette passerelle, qui réutilise le dépôt YouTube, les paroles et le lecteur de l'application.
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
import com.metrolist.shared.discord.openDiscordUrl
import com.metrolist.android.BuildConfig
import android.app.Activity
import com.metrolist.shared.ui.player.shouldShowMusicVideoSurface
import com.metrolist.android.ui.player.MusicVideoSurface
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.model.LyricsProvider
import com.metrolist.shared.api.lyrics.LyricsFetcher
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import com.metrolist.android.playback.AudioCacheManager
import com.metrolist.android.playback.DownloadQueueState
import com.metrolist.android.playback.SongDownloadManager
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.android.ui.theme.SystemBarAppearance
import com.metrolist.shared.api.YouTubeRepository
import kotlinx.coroutines.CompletableDeferred
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.metrolist.android.LocalStartupPresentation
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.koin.mp.KoinPlatform

@Composable
fun OndelyaWebUi(
    player: PlayerConnection?,
    onLogin: (String) -> Unit,
    loginTick: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val startup = LocalStartupPresentation.current
    val playerNow = rememberUpdatedState(player)
    var clipFull by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var videoRect by remember { mutableStateOf<VideoRect?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Compte les démarrages de la page : chacun reçoit l'état complet du lecteur.
    var pageStarts by remember { mutableIntStateOf(0) }
    // Change quand le moteur de la page a planté, pour en créer une neuve.
    var pageKey by remember { mutableIntStateOf(0) }

    // L'interface est toujours sombre : l'heure et la batterie doivent rester claires, même en thème clair.
    DisposableEffect(Unit) {
        SystemBarAppearance.darkInterface = true
        onDispose { SystemBarAppearance.darkInterface = false }
    }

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

    // L'état du lecteur, seulement quand l'appli est à l'écran : en arrière-plan, la musique continue sans la page.
    LaunchedEffect(web, player, pageStarts) {
        val view = web ?: return@LaunchedEffect
        if (pageStarts == 0 || player == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                var last = ""
                player.stateChanges().conflate().collect {
                    val state = player.stateJson()
                    val text = state.toString()
                    if (text != last) {
                        last = text
                        state.put("pos", player.currentPosition.value)
                        view.evaluateJavascript("window.__state&&window.__state(${forScript(state.toString())})", null)
                    }
                }
            }
            player.currentPosition.collect { position ->
                view.evaluateJavascript("window.__pos&&window.__pos($position)", null)
                delay(POSITION_STEP_MS)
            }
        }
    }

    // La recherche d'une interface plus récente attend que celle-ci soit affichée.
    LaunchedEffect(web, pageStarts) {
        if (pageStarts > 0) (web?.tag as? InterfacePage)?.refresh()
    }

    LaunchedEffect(loginTick) {
        if (loginTick > 0) web?.evaluateJavascript("window.__login&&window.__login(true)", null)
    }

    // La mise à jour : téléchargée dès qu'elle est trouvée, puis proposée à l'installation.
    LaunchedEffect(web, pageStarts) {
        val view = web ?: return@LaunchedEffect
        if (pageStarts == 0) return@LaunchedEffect
        var offered: String? = null
        AppUpdateManager.state.collect { state ->
            view.evaluateJavascript("window.__update&&window.__update(${forScript(updateJson(state))})", null)
            when (state) {
                // À part : attendre ici la fin du téléchargement cacherait sa progression.
                is AppUpdateState.Available -> launch { AppUpdateManager.download(context, state.release) }

                is AppUpdateState.Downloaded ->
                    if (!state.installing && offered != state.release.version && AppUpdateManager.canInstallPackages(context)) {
                        offered = state.release.version
                        AppUpdateManager.install(context, state)
                    }

                else -> Unit
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))) {
        key(pageKey) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    pageWebView(ctx).apply {
                        overScrollMode = WebView.OVER_SCROLL_NEVER
                        val view = this
                        val page =
                            InterfacePage(ctx) {
                                videoRect = null
                                pageStarts = 0
                                pageKey += 1
                            }
                        webViewClient = page
                        tag = page
                        addJavascriptInterface(
                            OndelyaBridge(
                                view = view,
                                scope = scope,
                                playerOf = { playerNow.value },
                                onLogin = onLogin,
                                onVideoRect = { videoRect = it },
                                onReady = {
                                    page.started()
                                    pageStarts += 1
                                    startup?.homeCacheReady = true
                                },
                            ),
                            "Android",
                        )
                        page.open(view)
                        web = view
                    }
                },
                onRelease = { view ->
                    if (web === view) web = null
                    view.destroy()
                },
            )
        }
        val rect = videoRect
        var lastRect by remember { mutableStateOf<VideoRect?>(null) }
        LaunchedEffect(rect) { if (rect != null) lastRect = rect }
        if (player != null) {
            ClipVideo(player, rect = if (clipFull) rect ?: lastRect else rect, full = clipFull, onToggle = { clipFull = !clipFull })
        }
    }
}

/** L'emplacement de la pochette dans la page, en pixels CSS (qui sont des dp). */
private data class VideoRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

/**
 * Le clip : dessiné à la place de la pochette, il grandit jusqu'à tout l'écran (à l'horizontale, sans
 * barres système) puis revient. Une seule surface vidéo, donc aucune coupure pendant le mouvement.
 */
@Composable
private fun ClipVideo(
    player: PlayerConnection,
    rect: VideoRect?,
    full: Boolean,
    onToggle: () -> Unit,
) {
    val context = LocalContext.current
    val resource by player.currentPlaybackResource.collectAsState()
    val active by player.isVideoModeActive.collectAsState()
    val visible by player.isVideoViewerVisible.collectAsState()
    val song by player.currentSong.collectAsState()
    val videoPlayer = player.videoPlayer
    val progress by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (full) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(340, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        label = "clip-full",
    )
    var chrome by remember { mutableStateOf(true) }
    BackHandler(enabled = full, onBack = onToggle)
    DisposableEffect(full) {
        val activity = context as? Activity
        val window = activity?.window
        val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (full) {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (full) {
                activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                bars?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    LaunchedEffect(full) { chrome = true }
    LaunchedEffect(full, chrome) {
        if (full && chrome) {
            kotlinx.coroutines.delay(3000)
            chrome = false
        }
    }
    val shown = if (full) resource?.hasVideo == true else shouldShowMusicVideoSurface(active, visible, resource?.hasVideo == true)
    if (videoPlayer == null || rect == null || !shown) return
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        fun towards(
            from: Float,
            to: Float,
        ) = from + (to - from) * progress
        val x = towards(rect.x, 0f)
        val y = towards(rect.y, 0f)
        val width = towards(rect.width, maxWidth.value)
        val height = towards(rect.height, maxHeight.value)
        if (progress > 0f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = progress))
                    .clickable(
                        enabled = full,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { chrome = !chrome },
            )
        }
        MusicVideoSurface(
            player = videoPlayer,
            artworkUrl = song?.thumbnail,
            modifier = Modifier.offset(x.dp, y.dp).size(width.dp, height.dp),
            cornerRadius = (18f * (1f - progress)).dp,
            fillContainer = true,
            showControls = false,
        )
        Box(Modifier.offset(x.dp, y.dp).size(width.dp, height.dp)) {
            if (!full || chrome) {
                ClipRoundButton(collapse = full, onClick = onToggle, modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp))
            }
        }
    }
}

/** Le bouton rond du clip : deux flèches qui s'écartent pour agrandir, qui se rapprochent pour réduire. */
@Composable
private fun ClipRoundButton(
    collapse: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(44.dp)
            .background(androidx.compose.ui.graphics.Color(0x8C121212), CircleShape)
            .border(1.dp, androidx.compose.ui.graphics.Color(0x38FFFFFF), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
            val unit = size.width / 24f
            val white = androidx.compose.ui.graphics.Color.White

            fun line(
                ax: Float,
                ay: Float,
                bx: Float,
                by: Float,
            ) = drawLine(
                white,
                androidx.compose.ui.geometry.Offset(ax * unit, ay * unit),
                androidx.compose.ui.geometry.Offset(bx * unit, by * unit),
                2f * unit,
                androidx.compose.ui.graphics.StrokeCap.Round,
            )
            if (!collapse) {
                line(15f, 3f, 21f, 3f)
                line(21f, 3f, 21f, 9f)
                line(9f, 21f, 3f, 21f)
                line(3f, 21f, 3f, 15f)
                line(21f, 3f, 14f, 10f)
                line(3f, 21f, 10f, 14f)
            } else {
                line(4f, 14f, 10f, 14f)
                line(10f, 14f, 10f, 20f)
                line(20f, 10f, 14f, 10f)
                line(14f, 10f, 14f, 4f)
                line(14f, 10f, 21f, 3f)
                line(3f, 21f, 10f, 14f)
            }
        }
    }
}

/** Tout ce qui change l'affichage du lecteur, sauf la position. */
private fun PlayerConnection.stateChanges(): Flow<Any?> =
    merge(
        currentSong,
        isPlaying,
        duration,
        shuffleModeEnabled,
        repeatMode,
        isVideoViewerVisible,
        isVideoModeActive,
        isVideoModeResolving,
        currentPlaybackResource,
    )

private fun PlayerConnection.stateJson(): JSONObject {
    val song = currentSong.value
    return JSONObject()
        .put("id", song?.id ?: JSONObject.NULL)
        .put("title", song?.title ?: "")
        .put("artist", song?.artists?.joinToString(", ") { it.name } ?: "")
        .put("artistId", song?.artists?.firstOrNull()?.id ?: "")
        .put("artistImg", song?.artists?.firstOrNull()?.thumbnail ?: "")
        .put("albumId", song?.album?.id ?: "")
        .put("album", song?.album?.name ?: "")
        .put("img", song?.thumbnail ?: "")
        .put("playing", isPlaying.value)
        .put("dur", duration.value)
        .put("shuffle", shuffleModeEnabled.value)
        .put("repeat", repeatMode.value)
        .put("video", isVideoViewerVisible.value && isVideoModeActive.value)
        .put("videoBusy", isVideoModeResolving.value)
        .put("clip", currentPlaybackResource.value?.musicVideoId != null)
}

private class OndelyaBridge(
    private val view: WebView,
    private val scope: CoroutineScope,
    private val playerOf: () -> PlayerConnection?,
    private val onLogin: (String) -> Unit,
    private val onVideoRect: (VideoRect?) -> Unit,
    private val onReady: () -> Unit,
) {
    private val player: PlayerConnection? get() = playerOf()
    private val userAdded = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Appelée par la page quand elle a fini de démarrer. */
    @JavascriptInterface
    fun ready() {
        view.post { onReady() }
    }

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

            "search" -> {
                val items = repo.search(args.getString("q"))
                // Hors connexion, la recherche ne porte que sur les titres téléchargés et ne signale aucune erreur.
                if (items.isEmpty() && !PlaybackNetworkStateStore.current.connected) error("Pas de connexion à internet")
                JSONObject().put("items", JSONArray(items.map { it.toJson() }))
            }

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
                val state = withContext(Dispatchers.Main) { player?.liveQueueState() }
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

            "video" -> {
                val on = args.getBoolean("on")
                view.post { player?.setVideoMode(on) }
                JSONObject()
            }

            "vrect" -> {
                val rect =
                    if (args.optBoolean("show")) {
                        VideoRect(
                            args.getDouble("x").toFloat(),
                            args.getDouble("y").toFloat(),
                            args.getDouble("w").toFloat(),
                            args.getDouble("h").toFloat(),
                        )
                    } else {
                        null
                    }
                view.post { onVideoRect(rect) }
                JSONObject()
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
                val minutes = args.optInt("min")
                // Tenu par le service de lecture : le minuteur continue si Android ferme l'écran de l'appli.
                withContext(Dispatchers.Main) {
                    if (minutes > 0) {
                        player?.startSleepTimer(minutes * 60_000L, fadeOut = false, finishCurrentSong = false)
                    } else {
                        player?.cancelSleepTimer()
                    }
                }
                JSONObject().put("min", minutes)
            }

            "discord" -> {
                val token = com.metrolist.shared.discord.DiscordTokenStore.retrieve()
                val shared = com.metrolist.shared.settings.Settings.shared
                val user = com.metrolist.shared.discord.DiscordRpcManager.currentUser.value
                JSONObject()
                    .put("on", shared.enableDiscordIntegration)
                    .put("connected", !token.isNullOrBlank())
                    .put("user", (user?.name?.ifBlank { user.username } ?: shared.discordName.ifBlank { shared.discordUsername }))
            }

            "discordlogin" -> {
                // Discord is only set up once presence is on, and signing in comes before that.
                com.metrolist.shared.discord.DiscordTokenStore.init(view.context.applicationContext)
                com.metrolist.shared.discord.DiscordRpcManager.init(com.metrolist.shared.state.GlobalYouTube.client)
                val session = com.metrolist.shared.discord.DiscordRpcManager.auth.createSession()
                com.metrolist.android.ui.screens.settings.DiscordLoginFlow.start(session)
                val context = view.context
                view.post { runCatching { context.openDiscordUrl(session.authorizeUrl) } }
                JSONObject().put("ok", true)
            }

            "discordtoggle" -> {
                com.metrolist.shared.settings.Settings.shared.enableDiscordIntegration = args.optBoolean("on")
                com.metrolist.shared.discord.DiscordRpcManager.notifySettingsChanged()
                JSONObject().put("ok", true)
            }

            "discordout" -> {
                com.metrolist.shared.discord.DiscordRpcManager.logout()
                com.metrolist.shared.settings.Settings.shared.enableDiscordIntegration = false
                JSONObject().put("ok", true)
            }

            "lyrics" -> {
                lyrics(
                    id = args.getString("id"),
                    title = args.optString("title"),
                    artist = args.optString("artist"),
                    durationMs = args.optLong("dur").takeIf { it > 0 },
                )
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
                // Lue directement par son étiquette : la liste des mises à jour est souvent vide au lancement
                // et ne contient pas les préversions.
                AppUpdateManager.clearPendingRelease()
                val version = BuildConfig.VERSION_NAME.removePrefix("v")
                val release = JSONObject(httpGet("https://api.github.com/repos/gabter38/ondelya-android/releases/tags/v$version"))
                JSONObject().put("version", version).put("notes", release.optString("body"))
            }

            "download" -> {
                val list = args.getJSONArray("songs")
                val songs = (0 until list.length()).map { songFrom(list.getJSONObject(it)) }
                OfflinePlaylists.save(view.context, args.getString("id"), args.optString("title"), list)
                JSONObject().put("added", KoinPlatform.getKoin().get<SongDownloadManager>().downloadAll(songs))
            }

            "dlstate" -> {
                val list = args.getJSONArray("ids")
                val ids = (0 until list.length()).map { list.getString(it) }
                val finished = KoinPlatform.getKoin().get<AudioCacheManager>().downloadedIds(ids)
                val live = KoinPlatform.getKoin().get<SongDownloadManager>().queuedRequests().associateBy { it.song.id }
                val states = JSONObject()
                for (id in ids) {
                    val request = live[id]
                    states.put(
                        id,
                        when {
                            id in finished -> JSONObject().put("s", "done")
                            request == null -> JSONObject().put("s", "none")
                            else -> {
                                val total = request.totalBytes ?: 0L
                                val fraction = if (total > 0) (request.downloadedBytes.toDouble() / total).coerceIn(0.0, 1.0) else 0.0
                                val step =
                                    when (request.state) {
                                        DownloadQueueState.RUNNING -> "run"
                                        DownloadQueueState.FAILED, DownloadQueueState.CANCELLED -> "fail"
                                        else -> "wait"
                                    }
                                JSONObject().put("s", step).put("p", fraction)
                            }
                        },
                    )
                }
                JSONObject().put("done", finished.size).put("total", ids.size).put("states", states)
            }

            "dllist" -> JSONObject().put("items", OfflinePlaylists.all(view.context))

            "dlremove" -> {
                OfflinePlaylists.remove(view.context, args.getString("id"))
                JSONObject()
            }

            "import" -> importLink(args.getString("url"))

            "login" -> {
                val platform = args.optString("p", "ytm")
                if (platform == "ytm") {
                    view.post { onLogin(platform) }
                    JSONObject()
                } else {
                    // La page de connexion s'ouvre dans l'appli ; on attend qu'elle se ferme.
                    val pending = CompletableDeferred<Boolean>()
                    Platforms.loginPending?.complete(false)
                    Platforms.loginPending = pending
                    view.post { onLogin(platform) }
                    val ok = withTimeoutOrNull(10 * 60_000L) { pending.await() } ?: false
                    if (Platforms.loginPending === pending) Platforms.loginPending = null
                    JSONObject().put("ok", ok)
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
                val platform = args.getString("p")
                val id = args.getString("id")
                // Spotify refuse à certains comptes les playlists qu'il a faites lui-même : leur page publique les donne.
                val published = platform == "spotify" && id !in listOf("liked", "top")
                val wanted =
                    try {
                        Platforms.tracks(view.context.applicationContext, platform, id)
                    } catch (e: IllegalStateException) {
                        if (!published) throw e
                        null
                    }
                if (wanted == null || published && wanted.tracks.isEmpty()) {
                    importLink("https://open.spotify.com/playlist/$id")
                } else {
                    resolveWanted(wanted)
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

/** Ce qu'une source a trouvé : des lignes calées sur la musique, ou seulement le texte. */
private class Found(
    val lines: JSONArray?,
    val plain: String,
)

private fun readLyrics(
    text: String,
    durationMs: Long?,
): Found? {
    if (text.isBlank()) return null
    val entries = LyricsUtils.parseLyrics(text)
    val times = entries.map { it.time }
    // Des repères qui dépassent la fin du titre viennent d'une autre version : on ne les cale pas.
    if (times.distinct().size > 1 && (durationMs == null || times.max() <= durationMs + 5_000)) {
        val lines = entries.filter { it.text.isNotBlank() }.map { JSONObject().put("t", it.time).put("text", it.text) }
        return Found(JSONArray(lines), "")
    }
    val plain =
        LyricsUtils.toPlainText(entries).ifBlank {
            text.takeUnless { it.trimStart().startsWith("{") || it.trimStart().startsWith("<") }.orEmpty()
        }
    return if (plain.isBlank()) null else Found(null, plain)
}

/**
 * Interroge toutes les sources en même temps. Elles sont lues par ordre de confiance : la première
 * qui donne des paroles synchronisées gagne, sinon on garde le premier texte trouvé. Dès qu'une source
 * a des paroles synchronisées, les plus lentes n'ont plus que deux secondes pour répondre.
 */
private suspend fun lyrics(
    id: String,
    title: String,
    artist: String,
    durationMs: Long?,
): JSONObject =
    coroutineScope {
        val synced = CompletableDeferred<Unit>()
        val grace =
            async {
                synced.await()
                delay(LYRICS_GRACE_MS)
                null
            }

        suspend fun safe(block: suspend () -> String?): Found? =
            withTimeoutOrNull(9_000) {
                try {
                    readLyrics(block().orEmpty(), durationMs).also { if (it?.lines != null) synced.complete(Unit) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
        val koin = KoinPlatform.getKoin()
        val sources =
            buildList {
                add(async(Dispatchers.IO) { safe { koin.get<LyricsRepository>().getLyrics(id, title, artist, durationMs)?.lyrics } })
                add(
                    async(Dispatchers.IO) {
                        safe {
                            val (timed, simple) = Platforms.lyricsLookup(title, artist, durationMs?.div(1000))
                            timed.ifBlank { simple }
                        }
                    },
                )
                listOf(
                    LyricsProvider.LRCLIB,
                    LyricsProvider.BETTERLYRICS,
                    LyricsProvider.KUGOU,
                    LyricsProvider.PAXSENIX,
                    LyricsProvider.SIMPMUSIC,
                    LyricsProvider.UNISON,
                ).forEach { source ->
                    add(
                        async(Dispatchers.IO) {
                            safe { koin.get<LyricsFetcher>().getLyrics(title, artist, durationMs, null, id, source)?.lyrics }
                        },
                    )
                }
            }
        var plain = ""
        var lines: JSONArray? = null
        for (source in sources) {
            // select préfère la première réponse prête : une source déjà arrivée est toujours lue.
            val found =
                select<Found?> {
                    source.onAwait { it }
                    grace.onAwait { it }
                } ?: continue
            if (found.lines != null) {
                lines = found.lines
                break
            }
            if (plain.isBlank()) plain = found.plain
        }
        sources.forEach { it.cancel() }
        grace.cancel()
        JSONObject().put("plain", plain).put("lines", lines ?: JSONArray())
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
private val YOUTUBE_LIST = Regex("""(?:youtube\.com|youtu\.be)/.*[?&]list=([A-Za-z0-9_-]+)""")
private const val NEXT_DATA = "<script id=\"__NEXT_DATA__\" type=\"application/json\">"

/** Lit une playlist YouTube, ou une playlist, un album ou un titre Spotify retrouvés sur YouTube Music. */
private suspend fun importLink(url: String): JSONObject {
    YOUTUBE_LIST.find(url)?.let { return importYouTube(it.groupValues[1]) }
    if (url.contains("deezer.com/") || url.contains("deezer.page.link/")) {
        return JSONObject().put("error", "Connecte ton compte Deezer dans Paramètres > Comptes : plus besoin de coller un lien")
    }
    val (kind, id) =
        SPOTIFY_LINK.find(url)?.destructured
            ?: return JSONObject().put("error", "Lien non reconnu : colle un lien Spotify, ou le lien d'une playlist YouTube")
    val page = httpGet("https://open.spotify.com/embed/$kind/$id")
    val json = page.substringAfter(NEXT_DATA, "").substringBefore("</script>")
    if (json.isBlank()) return JSONObject().put("error", "Spotify n'a pas donné cette page")
    val entity =
        JSONObject(json)
            .getJSONObject("props")
            .getJSONObject("pageProps")
            .optJSONObject("state")
            ?.optJSONObject("data")
            ?.optJSONObject("entity")
            ?: return JSONObject().put("error", "Cette page Spotify est privée ou n'existe plus")
    val wanted = mutableListOf<Pair<String, String>>()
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
    val cover = entity.optJSONObject("coverArt")?.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
    return resolveWanted(Wanted(entity.optString("name", entity.optString("title")), cover, wanted))
}

private suspend fun importYouTube(id: String): JSONObject {
    val items = GlobalYouTubeRepository.instance.getPlaylistResult(id).getOrThrow().values.flatten()
    val songs = items.filterIsInstance<SongItem>().distinctBy { it.id }
    if (songs.isEmpty()) return JSONObject().put("error", "Cette playlist YouTube est vide ou privée")
    val about = items.firstNotNullOfOrNull { it as? PlaylistItem }
    return JSONObject()
        .put("title", about?.title ?: "Playlist YouTube")
        .put("img", about?.thumbnail.orEmpty())
        .put("missed", 0)
        .put("total", songs.size)
        .put("items", JSONArray(songs.map { it.toJson() }))
}

private suspend fun resolveWanted(wanted: Wanted): JSONObject {
    val tracks = wanted.tracks
    if (tracks.isEmpty()) return JSONObject().put("error", "Aucun titre dans cette liste")
    val repo = GlobalYouTubeRepository.instance
    // Six recherches à la fois, sans qu'un titre lent fasse attendre les cinq autres.
    val slots = Semaphore(6)
    val found =
        coroutineScope {
            tracks.map { (title, artist) -> async { slots.withPermit { findSong(repo, title, artist) } } }.awaitAll()
        }
    val missed = tracks.zip(found).filter { it.second == null }.map { (w, _) -> if (w.second.isBlank()) w.first else "${w.first} — ${w.second}" }
    return JSONObject()
        .put("title", wanted.name)
        .put("img", wanted.cover.orEmpty())
        .put("missed", missed.size)
        .put("missedList", JSONArray(missed))
        // « read » titres lus sur « total » : l'interface prévient quand la liste a été coupée.
        .put("read", tracks.size)
        .put("total", wanted.total)
        .put("items", JSONArray(found.filterNotNull().distinctBy { it.id }.map { it.toJson() }))
}

/** Retrouve un titre sur YouTube Music : plusieurs recherches, chacune limitée à 12 secondes. */
private suspend fun findSong(
    repo: YouTubeRepository,
    title: String,
    artist: String,
): SongItem? {
    val clean = coreTitle(title)
    val seen = mutableListOf<SongItem>()
    for (query in listOf("$title $artist", "$clean $artist", clean).distinct()) {
        val songs =
            withTimeoutOrNull(12_000) {
                try {
                    repo.search(query).filterIsInstance<SongItem>()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } ?: continue
        bestMatch(songs, title, artist)?.let { return it }
        seen += songs
    }
    return bestMatch(seen, title, artist, titleOnly = true)
}

private const val QUEUE_LIMIT = 10
private const val POSITION_STEP_MS = 300L

/** Le temps laissé à une source plus sûre quand une autre a déjà des paroles synchronisées. */
private const val LYRICS_GRACE_MS = 2_000L

private fun songFrom(o: JSONObject) =
    SongItem(
        id = o.getString("id"),
        title = o.optString("title"),
        thumbnail = o.optString("img").ifBlank { null },
        artists = listOf(ArtistTiny(null, o.optString("artist"))),
        album = null,
        duration = if (o.has("dur") && o.optLong("dur") > 0) o.optLong("dur") else null,
    )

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

/** Un objet JSON prêt à être placé dans un script : ces deux séparateurs y coupent la ligne sur les vieilles WebView. */
private fun forScript(json: String): String = json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
