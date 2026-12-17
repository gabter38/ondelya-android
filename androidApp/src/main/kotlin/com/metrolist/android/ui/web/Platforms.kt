/*
 * Dandelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Les comptes des autres plateformes (Spotify, Tidal, Subsonic, Jellyfin) : on se connecte, on lit
 * les playlists et les favoris, puis Dandelya retrouve chaque titre sur YouTube Music pour le jouer.
 * Rien n'est renvoyé vers la plateforme d'origine.
 */

package com.metrolist.android.ui.web

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/** Ce qu'une playlist d'une plateforme donne : un nom, une pochette, et les couples (titre, artiste). */
class Wanted(
    val name: String,
    val cover: String?,
    val tracks: List<Pair<String, String>>,
)

object Platforms {
    const val SPOTIFY_CLIENT = "65b708073fc0480ea92a077233ca87bd"
    const val SPOTIFY_REDIRECT = "http://127.0.0.1:8989/login"
    private const val SPOTIFY_SCOPE = "playlist-read-private playlist-read-collaborative user-library-read user-top-read user-follow-read user-read-private"
    private const val TIDAL_ID = "fX2JxdmntZWK0ixT"
    private const val TIDAL_SECRET = "1Nn9AfDAjxrgJFJbKNWLeAyKGVGmINuXPPLHVXAvxAg="
    private const val TIDAL_SCOPE = "r_usr w_usr w_sub"
    private const val CAP = 150
    private const val PLAYLIST_CACHE_MS = 10 * 60_000L
    private const val TRACKS_CACHE_MS = 30 * 60_000L

    private fun prefs(context: Context) = context.getSharedPreferences("dandelya_platforms", Context.MODE_PRIVATE)

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun form(vararg pairs: Pair<String, String>) = pairs.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

    /** Une requête HTTP. Renvoie le code et le corps, sans jamais lever d'erreur sur un code HTTP. */
    private fun http(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = 25_000
        connection.setRequestProperty("User-Agent", "Dandelya")
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code >= 400) connection.errorStream else connection.inputStream
        return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
    }

    private fun getJson(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): JSONObject {
        val (code, text) = http(url, headers = headers)
        if (code >= 400) {
            val message =
                runCatching {
                    val json = JSONObject(text)
                    json.optJSONObject("error")?.optString("message")
                        ?: json.optString("error_description").ifBlank { json.optString("error") }
                }.getOrNull().orEmpty()
            error("HTTP $code" + if (message.isNotBlank()) " · $message" else "")
        }
        return JSONObject(text)
    }

    /** Dernière réponse gardée pour cette clé, si elle date de moins de [maxAgeMs]. */
    private fun cacheRead(
        context: Context,
        key: String,
        maxAgeMs: Long,
    ): String? {
        val p = prefs(context)
        val at = p.getLong("cache.$key.at", 0L)
        if (at == 0L || System.currentTimeMillis() - at > maxAgeMs) return null
        return p.getString("cache.$key.data", null)
    }

    /** Dernière réponse gardée pour cette clé, même ancienne : sert quand la plateforme limite les demandes. */
    private fun cacheReadAny(
        context: Context,
        key: String,
    ): String? = prefs(context).getString("cache.$key.data", null)

    private fun cacheWrite(
        context: Context,
        key: String,
        data: String,
    ) {
        prefs(context).edit().putString("cache.$key.data", data).putLong("cache.$key.at", System.currentTimeMillis()).apply()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

    private fun b64url(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    // ---------- état ----------

    fun status(context: Context): JSONObject {
        val p = prefs(context)
        val out = JSONObject()
        for (id in listOf("spotify", "tidal", "deezer", "subsonic", "jellyfin")) {
            out.put(
                id,
                JSONObject()
                    .put("on", p.contains("$id.token"))
                    .put("who", p.getString("$id.who", "") ?: "")
                    .put("img", p.getString("$id.img", "") ?: ""),
            )
        }
        return out
    }

    /**
     * La photo de profil d'un compte connecté, pour l'icône en haut à droite quand YouTube Music
     * n'en donne pas. Un compte connecté avant que la photo soit gardée la récupère ici, une fois.
     */
    fun avatar(context: Context): Pair<String, String>? {
        val p = prefs(context)
        if (p.contains("spotify.token") && !p.contains("spotify.img")) {
            val me = runCatching { getJson("https://api.spotify.com/v1/me", bearer(spotifyToken(context))) }.getOrNull()
            if (me != null) p.edit().putString("spotify.img", spotifyPicture(me)).apply()
        }
        if (p.contains("deezer.token") && !p.contains("deezer.img")) {
            runCatching { dz(p.getString("deezer.token", "") ?: "", fresh = true) }.getOrNull()?.let {
                p.edit().putString("deezer.img", it.picture).apply()
            }
        }
        for (id in listOf("spotify", "deezer", "tidal", "jellyfin")) {
            if (!p.contains("$id.token")) continue
            val img = p.getString("$id.img", "").orEmpty()
            if (img.isNotBlank()) return img to p.getString("$id.who", "").orEmpty()
        }
        return null
    }

    /** La plus grande photo du profil Spotify, ou rien. */
    private fun spotifyPicture(me: JSONObject): String {
        val images = me.optJSONArray("images") ?: return ""
        return (0 until images.length())
            .mapNotNull { images.optJSONObject(it) }
            .maxByOrNull { it.optInt("width", 0) }
            ?.optString("url")
            .orEmpty()
    }

    fun disconnect(
        context: Context,
        platform: String,
    ) {
        val p = prefs(context)
        val editor = p.edit()
        p.all.keys.filter { it.startsWith("$platform.") || (it.startsWith("cache.") && it.contains(".$platform.")) }.forEach { editor.remove(it) }
        editor.apply()
    }

    // ---------- Spotify (OAuth PKCE, comme sur Windows) ----------

    fun spotifyUrl(context: Context): String {
        val verifier = b64url(random(48))
        prefs(context).edit().putString("spotify.verifier", verifier).apply()
        val challenge = b64url(sha256(verifier.toByteArray()))
        return "https://accounts.spotify.com/authorize?" +
            form(
                "client_id" to SPOTIFY_CLIENT,
                "response_type" to "code",
                "redirect_uri" to SPOTIFY_REDIRECT,
                "scope" to SPOTIFY_SCOPE,
                "code_challenge_method" to "S256",
                "code_challenge" to challenge,
            )
    }

    /**
     * La connexion Spotify en cours : la page de connexion de Spotify s'ouvre dans l'appli
     * (DandelyaLogin). Le retour sur [SPOTIFY_REDIRECT] est intercepté par la WebView ou reçu par
     * le serveur local, puis la connexion se termine et complète ce résultat.
     */
    @Volatile
    var spotifyPending: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    /** La connexion Discord en cours : l'écran de connexion intégré complète ce résultat à la fin. */
    @Volatile
    var discordPending: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    /** Le serveur de retour de la connexion Spotify (WebView et navigateur), sur le port 8989. */
    @Volatile
    private var spotifyServer: ServerSocket? = null

    /**
     * Écoute le retour de la connexion sur [SPOTIFY_REDIRECT]. Le serveur démarre dès l'ouverture
     * de l'écran de connexion : la WebView comme le navigateur aboutissent dessus sans erreur de
     * connexion. Il reste actif quand l'appli passe en arrière-plan ou que l'écran est recréé, et
     * s'arrête quand la connexion aboutit, est annulée ou après dix minutes. [onResult] est appelé
     * sur le fil principal. Renvoie false si le port ne peut pas être ouvert.
     */
    fun startSpotifyListener(
        context: Context,
        onResult: (Boolean) -> Unit,
    ): Boolean {
        stopSpotifyListener()
        val app = context.applicationContext
        val server =
            try {
                ServerSocket().apply {
                    reuseAddress = true
                    soTimeout = 10 * 60_000
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 8989), 4)
                }
            } catch (_: Exception) {
                return false
            }
        spotifyServer = server
        val handler = Handler(Looper.getMainLooper())
        Thread(
            {
                var result: Boolean? = null
                try {
                    while (true) {
                        val client = try { server.accept() } catch (_: IOException) { null } ?: break
                        client.use { socket ->
                            socket.soTimeout = 10_000
                            val line = runCatching { socket.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                            val target = line.substringAfter(" ").substringBefore(" ")
                            val code = android.net.Uri.parse("http://127.0.0.1$target").getQueryParameter("code")
                            val text = if (code != null) "Connexion réussie. Tu peux revenir à Dandelya." else "Connexion annulée."
                            val page = "<html><head><meta charset=utf-8><meta name=viewport content='width=device-width'></head><body style='background:#070707;color:#fafafa;font-family:sans-serif;text-align:center;padding:60px 20px'><h2>Dandelya</h2><p>$text</p></body></html>"
                            val bytes = page.toByteArray()
                            runCatching {
                                socket.getOutputStream().apply {
                                    write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    write(bytes)
                                    flush()
                                }
                            }
                            if (target.startsWith("/login")) {
                                result = code != null && runCatching { spotifyFinish(app, code) }.getOrDefault(false)
                            }
                        }
                        if (result != null) break
                    }
                } finally {
                    runCatching { server.close() }
                    if (spotifyServer === server) spotifyServer = null
                    val finalResult = result
                    if (finalResult != null) handler.post { onResult(finalResult) }
                }
            },
            "dandelya-spotify-callback",
        ).apply {
            isDaemon = true
            start()
        }
        return true
    }

    /** Arrête d'attendre le retour de la connexion Spotify. */
    fun stopSpotifyListener() {
        val previous = spotifyServer
        spotifyServer = null
        previous?.let { runCatching { it.close() } }
    }

    fun spotifyFinish(
        context: Context,
        code: String,
    ): Boolean {
        val p = prefs(context)
        val verifier = p.getString("spotify.verifier", null) ?: return false
        val (status, text) =
            http(
                "https://accounts.spotify.com/api/token",
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                form(
                    "grant_type" to "authorization_code",
                    "code" to code,
                    "redirect_uri" to SPOTIFY_REDIRECT,
                    "client_id" to SPOTIFY_CLIENT,
                    "code_verifier" to verifier,
                ),
            )
        if (status >= 400) return false
        val json = JSONObject(text)
        saveSpotify(context, json)
        val me = runCatching { getJson("https://api.spotify.com/v1/me", bearer(spotifyToken(context))) }.getOrNull()
        val editor = p.edit().putString("spotify.who", me?.optString("display_name").orEmpty().ifBlank { "Compte Spotify" })
        if (me != null) editor.putString("spotify.img", spotifyPicture(me))
        editor.apply()
        return true
    }

    private fun saveSpotify(
        context: Context,
        json: JSONObject,
    ) {
        val editor = prefs(context).edit()
        editor.putString("spotify.token", json.getString("access_token"))
        if (json.has("refresh_token")) editor.putString("spotify.refresh", json.getString("refresh_token"))
        editor.putLong("spotify.expires", System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000 - 30_000)
        editor.apply()
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    private fun spotifyToken(context: Context): String {
        val p = prefs(context)
        if (System.currentTimeMillis() < p.getLong("spotify.expires", 0)) return p.getString("spotify.token", "") ?: ""
        val refresh = p.getString("spotify.refresh", null) ?: error("Reconnecte Spotify")
        val (status, text) =
            http(
                "https://accounts.spotify.com/api/token",
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                form("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to SPOTIFY_CLIENT),
            )
        if (status >= 400) error("Reconnecte Spotify")
        saveSpotify(context, JSONObject(text))
        return p.getString("spotify.token", "") ?: ""
    }

    /** Requête Spotify : attend le délai demandé après une limite de débit (429), puis réessaie une fois. */
    private fun spotifyJson(
        context: Context,
        url: String,
    ): JSONObject {
        var tried = 0
        while (true) {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 25_000
            connection.setRequestProperty("User-Agent", "Dandelya")
            connection.setRequestProperty("Authorization", "Bearer ${spotifyToken(context)}")
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 429) {
                val wait = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 2L
                if (tried == 0) {
                    tried = 1
                    Thread.sleep(wait.coerceIn(1L, 10L) * 1000L)
                    continue
                }
                error("Spotify limite temporairement les demandes. Réessaie dans quelques minutes.")
            }
            if (code == 401 || code == 403) error("Reconnecte-toi à Spotify depuis Paramètres > Comptes")
            if (code >= 400) {
                val message = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                error("HTTP $code" + if (message.isNotBlank()) " · $message" else "")
            }
            return JSONObject(text)
        }
    }

    private fun spotifyPages(
        context: Context,
        first: String,
        limit: Int,
    ): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var next: String? = first
        while (next != null && out.size < limit) {
            val page = spotifyJson(context, next)
            val items = page.optJSONArray("items") ?: break
            for (k in 0 until items.length()) items.optJSONObject(k)?.let { out += it }
            next = page.optString("next").takeIf { it.isNotBlank() && it != "null" }
        }
        return out
    }

    private fun wantedToJson(wanted: Wanted): JSONObject =
        JSONObject()
            .put("name", wanted.name)
            .put("cover", wanted.cover.orEmpty())
            .put(
                "tracks",
                JSONArray().also { arr ->
                    wanted.tracks.forEach { arr.put(JSONArray().put(it.first).put(it.second)) }
                },
            )

    private fun wantedFromCache(text: String): Wanted {
        val json = JSONObject(text)
        val arr = json.optJSONArray("tracks") ?: JSONArray()
        val tracks =
            (0 until arr.length()).mapNotNull { k ->
                arr.optJSONArray(k)?.let { it.optString(0) to it.optString(1) }
            }
        return Wanted(json.optString("name").ifBlank { "Playlist" }, json.optString("cover").ifBlank { null }, tracks)
    }

    private fun spotifyWanted(
        context: Context,
        id: String,
    ): Wanted {
        var name = ""
        var cover: String? = null
        val list = mutableListOf<Pair<String, String>>()
        when (id) {
            "liked" -> {
                name = "Titres likés"
                list += spotifyTracks(spotifyPages(context, "https://api.spotify.com/v1/me/tracks?limit=50", CAP))
            }

            "top" -> {
                name = "Tes titres les plus écoutés"
                val page = spotifyJson(context, "https://api.spotify.com/v1/me/top/tracks?limit=50&time_range=medium_term")
                val items = page.optJSONArray("items") ?: JSONArray()
                list += spotifyTracks((0 until items.length()).mapNotNull { items.optJSONObject(it) })
            }

            else -> {
                val about = runCatching { spotifyJson(context, "https://api.spotify.com/v1/playlists/$id?fields=name,images") }.getOrNull()
                name = about?.optString("name").orEmpty()
                cover = about?.optJSONArray("images")?.optJSONObject(0)?.optString("url")
                list += spotifyTracks(spotifyPages(context, "https://api.spotify.com/v1/playlists/$id/tracks?limit=100", CAP))
            }
        }
        return Wanted(name.ifBlank { "Playlist" }, cover, list.filter { it.first.isNotBlank() })
    }

    private fun spotifyTracks(items: List<JSONObject>): List<Pair<String, String>> =
        items.mapNotNull {
            val track = it.optJSONObject("track") ?: it
            val title = track.optString("name")
            if (title.isBlank()) {
                null
            } else {
                title to (track.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty())
            }
        }

    /** Cherche des paroles sur lrclib.net : (synchronisées, simples). Le titre est nettoyé et plusieurs requêtes sont essayées. */
    fun lyricsLookup(
        title: String,
        artist: String,
        seconds: Long?,
    ): Pair<String, String> {
        val clean = title.replace(Regex("""\(.*?\)|\[.*?]"""), " ").substringBefore(" - ").replace(Regex("""\s+"""), " ").trim().ifBlank { title }
        val main = artist.substringBefore(",").substringBefore("&").trim()
        val base = "https://lrclib.net/api"
        var plain = ""

        fun pick(json: JSONObject): String? {
            if (plain.isBlank()) plain = json.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            return json.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
        }
        for (name in listOf(title, clean).distinct()) {
            val found =
                runCatching {
                    getJson("$base/get?track_name=${enc(name)}&artist_name=${enc(main)}" + (seconds?.let { "&duration=$it" } ?: ""))
                }.getOrNull()
            val synced = found?.let(::pick)
            if (synced != null) return synced to plain
        }
        for (query in listOf("$clean $main", clean, "$title $artist").distinct()) {
            val list =
                runCatching {
                    val (code, text) = http("$base/search?q=${enc(query)}")
                    if (code >= 400) JSONArray() else JSONArray(text)
                }.getOrDefault(JSONArray())
            var items = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            if (main.isNotBlank()) items = items.filter { it.optString("artistName").contains(main, ignoreCase = true) }
            if (seconds != null) items = items.sortedBy { kotlin.math.abs(it.optDouble("duration", 0.0) - seconds) }
            for (item in items) {
                val synced = pick(item)
                if (synced != null) return synced to plain
            }
        }
        val other = netease("$clean $main", seconds)
        return other to plain
    }

    /** NetEase, la deuxième source de paroles de Windows : on garde les trois résultats dont la durée est la plus proche. */
    private fun netease(
        query: String,
        seconds: Long?,
    ): String {
        val headers = mapOf("Referer" to "https://music.163.com", "User-Agent" to "Mozilla/5.0")
        val songs =
            runCatching {
                getJson("https://music.163.com/api/search/get?s=${enc(query)}&type=1&limit=10&offset=0", headers)
                    .optJSONObject("result")
                    ?.optJSONArray("songs")
            }.getOrNull() ?: return ""
        var list = (0 until songs.length()).mapNotNull { songs.optJSONObject(it) }
        if (seconds != null) list = list.sortedBy { kotlin.math.abs(it.optLong("duration") / 1000 - seconds) }
        for (song in list.take(3)) {
            if (seconds != null && kotlin.math.abs(song.optLong("duration") / 1000 - seconds) > 8) continue
            val lyric =
                runCatching {
                    getJson("https://music.163.com/api/song/lyric?id=${song.optLong("id")}&lv=1&kv=1&tv=-1", headers)
                        .optJSONObject("lrc")
                        ?.optString("lyric")
                }.getOrNull().orEmpty()
            if (Regex("""\[\d+:\d+""").containsMatchIn(lyric)) return lyric
        }
        return ""
    }

    /** Un résumé de l'artiste sur Wikipédia (français puis anglais), seulement s'il parle bien d'un musicien. */
    fun wiki(name: String): JSONObject? {
        if (name.isBlank()) return null
        for (lang in listOf("fr", "en")) {
            val (code, text) = http("https://$lang.wikipedia.org/api/rest_v1/page/summary/${enc(name.replace(' ', '_'))}?redirect=true")
            if (code >= 400) continue
            val json = JSONObject(text)
            val extract = json.optString("extract")
            if (json.optString("type") != "standard" || extract.isBlank()) continue
            val low = extract.lowercase()
            val words = listOf("chant", "musici", "rappeu", "groupe", "band", "singer", "rapper", "musical", "compositeur", "producteur", "dj", "songwriter")
            if (words.none { low.contains(it) }) continue
            return JSONObject()
                .put("bio", extract)
                .put("img", json.optJSONObject("thumbnail")?.optString("source").orEmpty())
                .put("url", json.optJSONObject("content_urls")?.optJSONObject("mobile")?.optString("page").orEmpty())
        }
        return null
    }

    // ---------- Tidal (connexion par code, comme sur Windows) ----------

    fun tidalStart(): JSONObject {
        val (status, text) =
            http(
                "https://auth.tidal.com/v1/oauth2/device_authorization",
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                form("client_id" to TIDAL_ID, "scope" to TIDAL_SCOPE),
            )
        if (status >= 400) error("Tidal ne répond pas")
        val json = JSONObject(text)
        val link = json.optString("verificationUriComplete").ifBlank { json.optString("verificationUri") }
        return JSONObject()
            .put("code", json.optString("userCode"))
            .put("device", json.optString("deviceCode"))
            .put("url", if (link.startsWith("http")) link else "https://$link")
            .put("every", json.optInt("interval", 5))
    }

    /** Renvoie vrai quand la personne a validé le code sur Tidal. */
    fun tidalPoll(
        context: Context,
        device: String,
    ): Boolean {
        val basic = Base64.encodeToString("$TIDAL_ID:$TIDAL_SECRET".toByteArray(), Base64.NO_WRAP)
        val (status, text) =
            http(
                "https://auth.tidal.com/v1/oauth2/token",
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded", "Authorization" to "Basic $basic"),
                form(
                    "client_id" to TIDAL_ID,
                    "device_code" to device,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "scope" to TIDAL_SCOPE,
                ),
            )
        if (status >= 400) return false
        val json = JSONObject(text)
        val token = json.getString("access_token")
        val session = getJson("https://api.tidal.com/v1/sessions", bearer(token))
        val userId = session.optString("userId", json.optJSONObject("user")?.optString("userId").orEmpty())
        val picture =
            runCatching {
                getJson("https://api.tidal.com/v1/users/$userId?countryCode=${session.optString("countryCode", "US")}", bearer(token))
                    .optString("picture")
                    .takeIf { it.isNotBlank() && it != "null" }
                    ?.let { "https://resources.tidal.com/images/${it.replace('-', '/')}/210x210.jpg" }
            }.getOrNull().orEmpty()
        prefs(context)
            .edit()
            .putString("tidal.token", token)
            .putString("tidal.img", picture)
            .putString("tidal.user", userId)
            .putString("tidal.country", session.optString("countryCode", "US"))
            .putString("tidal.who", json.optJSONObject("user")?.optString("username").orEmpty().ifBlank { "Compte Tidal" })
            .apply()
        return true
    }

    // ---------- Deezer : le cookie arl du compte, puis la passerelle du lecteur web ----------

    private const val DZ_GATEWAY = "https://www.deezer.com/ajax/gw-light.php"
    private const val DZ_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    private class Dz(
        val sid: String,
        val check: String,
        val user: String,
        val name: String,
        val until: Long,
        val picture: String,
    )

    private val dzCache = java.util.concurrent.ConcurrentHashMap<String, Dz>()

    private fun dzGateway(
        method: String,
        token: String,
        cookies: String,
        body: String?,
    ): JSONObject {
        val url = "$DZ_GATEWAY?method=${enc(method)}&input=3&api_version=1.0&api_token=${enc(token)}&cid=${System.nanoTime() % 1_000_000_000L}"
        val headers = mapOf("Cookie" to cookies, "User-Agent" to DZ_AGENT, "Content-Type" to "text/plain;charset=UTF-8")
        val (code, text) = if (body == null) http(url, headers = headers) else http(url, "POST", headers, body)
        if (code >= 400) error("Deezer a répondu $code")
        val json = JSONObject(text)
        val problem = json.opt("error")
        if ((problem is JSONObject && problem.length() > 0) || (problem is JSONArray && problem.length() > 0)) error("Deezer a refusé : $problem")
        return json.optJSONObject("results") ?: JSONObject()
    }

    private fun dz(
        arl: String,
        fresh: Boolean = false,
    ): Dz {
        val cached = dzCache[arl]
        if (!fresh && cached != null && cached.until > System.currentTimeMillis()) return cached
        val sid = dzGateway("deezer.ping", "", "arl=$arl", null).optString("SESSION")
        val data = dzGateway("deezer.getUserData", "", "arl=$arl; sid=$sid", "{}")
        val user = data.optJSONObject("USER")
        val id = user?.opt("USER_ID")?.toString().orEmpty()
        if (id.isBlank() || id == "0") error("Session Deezer invalide : reconnecte-toi")
        val md5 = user?.optString("USER_PICTURE").orEmpty()
        val picture = if (md5.isNotBlank()) "https://cdn-images.dzcdn.net/images/user/$md5/250x250-000000-80-0-0.jpg" else ""
        val made = Dz(sid, data.optString("checkForm"), id, user?.optString("BLOG_NAME").orEmpty(), System.currentTimeMillis() + 20 * 60_000L, picture)
        dzCache[arl] = made
        return made
    }

    private fun dzCall(
        context: Context,
        method: String,
        body: JSONObject,
    ): JSONObject {
        val arl = prefs(context).getString("deezer.token", "") ?: ""
        fun once(session: Dz) = dzGateway(method, session.check, "arl=$arl; sid=${session.sid}", body.toString())
        return try {
            once(dz(arl))
        } catch (e: Exception) {
            once(dz(arl, fresh = true))
        }
    }

    /** Enregistre la session Deezer reprise dans la fenêtre de connexion (cookie arl). */
    fun deezerConnect(
        context: Context,
        arl: String,
    ): Boolean {
        val me = dz(arl, fresh = true)
        prefs(context)
            .edit()
            .putString("deezer.token", arl)
            .putString("deezer.user", me.user)
            .putString("deezer.who", me.name.ifBlank { "Compte Deezer" })
            .putString("deezer.img", me.picture)
            .apply()
        return true
    }

    // ---------- Subsonic (Navidrome, Airsonic, Gonic…) ----------

    private fun subsonicUrl(
        context: Context,
        path: String,
        extra: String = "",
    ): String {
        val p = prefs(context)
        val salt = b64url(random(6))
        return "${p.getString("subsonic.server", "")}/rest/$path.view?u=${enc(p.getString("subsonic.user", "") ?: "")}" +
            "&t=${md5((p.getString("subsonic.token", "") ?: "") + salt)}&s=$salt&v=1.16.1&c=dandelya&f=json$extra"
    }

    private fun subsonicCall(
        context: Context,
        path: String,
        extra: String = "",
    ): JSONObject {
        val answer = getJson(subsonicUrl(context, path, extra)).getJSONObject("subsonic-response")
        if (answer.optString("status") != "ok") error(answer.optJSONObject("error")?.optString("message") ?: "Le serveur a refusé")
        return answer
    }

    // ---------- Jellyfin ----------

    private const val JELLY_AUTH = "MediaBrowser Client=\"Dandelya\", Device=\"Android\", DeviceId=\"dandelya-android\", Version=\"2\""

    private fun jelly(
        context: Context,
        path: String,
    ): JSONObject {
        val p = prefs(context)
        return getJson(
            "${p.getString("jellyfin.server", "")}$path",
            mapOf("X-Emby-Authorization" to "$JELLY_AUTH, Token=\"${p.getString("jellyfin.token", "")}\""),
        )
    }

    // ---------- connexion par formulaire ----------

    fun connectForm(
        context: Context,
        platform: String,
        server: String,
        user: String,
        pass: String,
    ) {
        var base = server.trim().trimEnd('/')
        if (!base.startsWith("http")) base = "https://$base"
        val p = prefs(context)
        when (platform) {
            "subsonic" -> {
                p.edit()
                    .putString("subsonic.server", base)
                    .putString("subsonic.user", user)
                    .putString("subsonic.token", pass)
                    .putString("subsonic.who", "$user · ${base.substringAfter("//")}")
                    .apply()
                try {
                    subsonicCall(context, "ping")
                    p.edit().putString("subsonic.token", pass).apply()
                } catch (e: Exception) {
                    disconnect(context, "subsonic")
                    throw e
                }
                // « token » garde le mot de passe pour recalculer la signature à chaque appel.
                p.edit().putString("subsonic.token", pass).apply()
            }

            "jellyfin" -> {
                val (status, text) =
                    http(
                        "$base/Users/AuthenticateByName",
                        "POST",
                        mapOf("Content-Type" to "application/json", "X-Emby-Authorization" to JELLY_AUTH),
                        JSONObject().put("Username", user).put("Pw", pass).toString(),
                    )
                if (status >= 400) error(if (status == 401) "Identifiants refusés" else "Serveur injoignable ($status)")
                val json = JSONObject(text)
                val who = json.getJSONObject("User")
                val picture = if (who.optString("PrimaryImageTag").isNotBlank()) "$base/Users/${who.getString("Id")}/Images/Primary?maxWidth=200" else ""
                p.edit()
                    .putString("jellyfin.img", picture)
                    .putString("jellyfin.server", base)
                    .putString("jellyfin.token", json.getString("AccessToken"))
                    .putString("jellyfin.user", json.getJSONObject("User").getString("Id"))
                    .putString("jellyfin.who", "$user · ${base.substringAfter("//")}")
                    .apply()
            }

            else -> error("Plateforme inconnue")
        }
    }

    // ---------- lecture des playlists ----------

    fun playlists(
        context: Context,
        platform: String,
    ): JSONArray {
        val out = JSONArray()

        fun add(
            id: String,
            name: String,
            count: Int,
            img: String? = null,
        ) {
            out.put(JSONObject().put("id", id).put("name", name).put("count", count).put("img", img.orEmpty()))
        }

        val p = prefs(context)
        when (platform) {
            "spotify" -> {
                add("liked", "Titres likés", -1)
                add("top", "Tes titres les plus écoutés", -1)
                val key = "playlists.spotify.${p.getString("spotify.who", "")}"
                cacheRead(context, key, PLAYLIST_CACHE_MS)?.let { cached ->
                    val list = JSONArray(cached)
                    for (k in 0 until list.length()) out.put(list.get(k))
                    return out
                }
                try {
                    spotifyPages(context, "https://api.spotify.com/v1/me/playlists?limit=50", 300).forEach {
                        add(
                            it.optString("id"),
                            it.optString("name"),
                            it.optJSONObject("tracks")?.optInt("total", -1) ?: -1,
                            it.optJSONArray("images")?.optJSONObject(0)?.optString("url"),
                        )
                    }
                    val fresh = JSONArray()
                    for (k in 2 until out.length()) fresh.put(out.get(k))
                    cacheWrite(context, key, fresh.toString())
                } catch (e: Exception) {
                    val cached = cacheReadAny(context, key) ?: throw e
                    val list = JSONArray(cached)
                    for (k in 0 until list.length()) out.put(list.get(k))
                }
            }

            "tidal" -> {
                add("liked", "Titres likés", -1)
                val json =
                    getJson(
                        "https://api.tidal.com/v1/users/${p.getString("tidal.user", "")}/playlists?countryCode=${p.getString("tidal.country", "US")}&limit=50",
                        bearer(p.getString("tidal.token", "") ?: ""),
                    )
                val items = json.optJSONArray("items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val x = items.getJSONObject(k)
                    val image = x.optString("squareImage").ifBlank { x.optString("image") }
                    add(
                        x.optString("uuid"),
                        x.optString("title"),
                        x.optInt("numberOfTracks", -1),
                        image.takeIf { it.isNotBlank() }?.let { "https://resources.tidal.com/images/${it.replace('-', '/')}/320x320.jpg" },
                    )
                }
            }

            "subsonic" -> {
                add("liked", "Titres favoris", -1)
                val list = subsonicCall(context, "getPlaylists").optJSONObject("playlists")?.optJSONArray("playlist") ?: JSONArray()
                for (k in 0 until list.length()) {
                    val x = list.getJSONObject(k)
                    add(x.optString("id"), x.optString("name"), x.optInt("songCount", -1))
                }
            }

            "deezer" -> {
                add("liked", "Titres favoris", -1)
                val me = dz(p.getString("deezer.token", "") ?: "")
                val result = dzCall(context, "deezer.pageProfile", JSONObject().put("user_id", me.user).put("tab", "playlists").put("nb", 100))
                val list = result.optJSONObject("TAB")?.optJSONObject("playlists")?.optJSONArray("data") ?: JSONArray()
                for (k in 0 until list.length()) {
                    val x = list.optJSONObject(k) ?: continue
                    val md5 = x.optString("PLAYLIST_PICTURE")
                    val kind = x.optString("PICTURE_TYPE").ifBlank { "playlist" }
                    add(
                        x.opt("PLAYLIST_ID")?.toString().orEmpty(),
                        x.optString("TITLE"),
                        x.optInt("NB_SONG", -1),
                        if (md5.isNotBlank()) "https://cdn-images.dzcdn.net/images/$kind/$md5/300x300-000000-80-0-0.jpg" else null,
                    )
                }
            }

            "jellyfin" -> {
                add("liked", "Titres favoris", -1)
                val uid = p.getString("jellyfin.user", "")
                val items = jelly(context, "/Users/$uid/Items?IncludeItemTypes=Playlist&Recursive=true").optJSONArray("Items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val x = items.getJSONObject(k)
                    add(x.optString("Id"), x.optString("Name"), x.optInt("ChildCount", -1))
                }
            }

            else -> error("Plateforme inconnue")
        }
        return out
    }

    /** Les titres d'une playlist (ou des favoris), limités à [CAP] pour que l'import reste rapide. */
    fun tracks(
        context: Context,
        platform: String,
        id: String,
    ): Wanted {
        val p = prefs(context)
        val list = mutableListOf<Pair<String, String>>()
        var name = ""
        var cover: String? = null
        if (platform == "spotify") {
            val key = "tracks.spotify.${p.getString("spotify.who", "")}.$id"
            cacheRead(context, key, TRACKS_CACHE_MS)?.let { return wantedFromCache(it) }
            return try {
                val wanted = spotifyWanted(context, id)
                cacheWrite(context, key, wantedToJson(wanted).toString())
                wanted
            } catch (e: Exception) {
                cacheReadAny(context, key)?.let { return wantedFromCache(it) }
                throw e
            }
        }
        when (platform) {
            "tidal" -> {
                val country = p.getString("tidal.country", "US")
                val auth = bearer(p.getString("tidal.token", "") ?: "")
                val url =
                    if (id == "liked") {
                        name = "Titres likés"
                        "https://api.tidal.com/v1/users/${p.getString("tidal.user", "")}/favorites/tracks?countryCode=$country&limit=$CAP"
                    } else {
                        name = runCatching { getJson("https://api.tidal.com/v1/playlists/$id?countryCode=$country", auth).optString("title") }.getOrDefault("")
                        "https://api.tidal.com/v1/playlists/$id/items?countryCode=$country&limit=$CAP"
                    }
                val items = getJson(url, auth).optJSONArray("items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val track = items.getJSONObject(k).let { it.optJSONObject("item") ?: it }
                    val title = track.optString("title")
                    if (title.isNotBlank()) list += title to track.optJSONObject("artist")?.optString("name").orEmpty()
                }
            }

            "subsonic" -> {
                val found: JSONArray?
                if (id == "liked") {
                    name = "Titres favoris"
                    found = subsonicCall(context, "getStarred2").optJSONObject("starred2")?.optJSONArray("song")
                } else {
                    val playlist = subsonicCall(context, "getPlaylist", "&id=${enc(id)}").optJSONObject("playlist")
                    name = playlist?.optString("name").orEmpty()
                    found = playlist?.optJSONArray("entry")
                }
                val songs = found ?: JSONArray()
                for (k in 0 until minOf(songs.length(), CAP)) {
                    val x = songs.getJSONObject(k)
                    list += x.optString("title") to x.optString("artist")
                }
            }

            "deezer" -> {
                val songs: JSONArray?
                if (id == "liked") {
                    name = "Titres favoris"
                    val me = dz(p.getString("deezer.token", "") ?: "")
                    songs = dzCall(context, "favorite_song.getList", JSONObject().put("user_id", me.user).put("start", 0).put("nb", CAP)).optJSONArray("data")
                } else {
                    val result =
                        dzCall(
                            context,
                            "deezer.pagePlaylist",
                            JSONObject()
                                .put("playlist_id", id)
                                .put("start", 0)
                                .put("nb", CAP)
                                .put("lang", "en")
                                .put("tab", 0)
                                .put("tags", true)
                                .put("header", true),
                        )
                    name = result.optJSONObject("DATA")?.optString("TITLE").orEmpty()
                    songs = result.optJSONObject("SONGS")?.optJSONArray("data")
                }
                for (k in 0 until (songs?.length() ?: 0)) {
                    val x = songs?.optJSONObject(k) ?: continue
                    list += x.optString("SNG_TITLE") to x.optString("ART_NAME")
                }
            }

            "jellyfin" -> {
                val uid = p.getString("jellyfin.user", "")
                val answer: JSONObject
                if (id == "liked") {
                    name = "Titres favoris"
                    answer = jelly(context, "/Users/$uid/Items?Filters=IsFavorite&IncludeItemTypes=Audio&Recursive=true&Limit=$CAP")
                } else {
                    name = runCatching { jelly(context, "/Users/$uid/Items/$id").optString("Name") }.getOrDefault("")
                    answer = jelly(context, "/Playlists/$id/Items?UserId=$uid&Limit=$CAP")
                }
                val items = answer.optJSONArray("Items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val x = items.getJSONObject(k)
                    list += x.optString("Name") to (x.optJSONArray("Artists")?.optString(0).orEmpty())
                }
            }

            else -> error("Plateforme inconnue")
        }
        return Wanted(name.ifBlank { "Playlist" }, cover, list.filter { it.first.isNotBlank() })
    }
}
