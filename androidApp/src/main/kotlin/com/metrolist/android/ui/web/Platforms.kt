/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Les comptes des autres plateformes (Spotify, Tidal, Subsonic, Jellyfin) : on se connecte, on lit
 * les playlists et les favoris, puis Ondelya retrouve chaque titre sur YouTube Music pour le jouer.
 * Rien n'est renvoyé vers la plateforme d'origine.
 */

package com.metrolist.android.ui.web

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/** Ce qu'une playlist d'une plateforme donne : un nom, une pochette, et les couples (titre, artiste). */
class Wanted(
    val name: String,
    val cover: String?,
    val tracks: List<Pair<String, String>>,
    /** Combien de titres la liste contient chez la plateforme : l'import s'arrête avant sur les très longues. */
    val total: Int = tracks.size,
)

object Platforms {
    const val SPOTIFY_CLIENT = "65b708073fc0480ea92a077233ca87bd"
    const val SPOTIFY_REDIRECT = "http://127.0.0.1:8989/login"
    private const val SPOTIFY_SCOPE = "playlist-read-private playlist-read-collaborative user-library-read user-top-read user-follow-read user-read-private"
    private const val TIDAL_ID = "fX2JxdmntZWK0ixT"
    private const val TIDAL_SECRET = "1Nn9AfDAjxrgJFJbKNWLeAyKGVGmINuXPPLHVXAvxAg="
    private const val TIDAL_SCOPE = "r_usr w_usr w_sub"
    private const val CAP = 150
    private const val MAX_WAIT_SECONDS = 10

    /** Ce qui n'est pas secret : noms, photos, adresses des serveurs. */
    private fun prefs(context: Context) = context.getSharedPreferences("ondelya_platforms", Context.MODE_PRIVATE)

    private val SECRETS =
        listOf("spotify.token", "spotify.refresh", "spotify.verifier", "tidal.token", "tidal.refresh", "deezer.token", "subsonic.token", "jellyfin.token")

    @Volatile
    private var openVault: PlatformVault? = null

    /** Les jetons et mots de passe, chiffrés. */
    private fun vault(context: Context): PlatformVault =
        openVault ?: synchronized(this) {
            openVault ?: PlatformVault(context.applicationContext.getSharedPreferences("ondelya_secrets", Context.MODE_PRIVATE))
                .also {
                    it.adopt(prefs(context.applicationContext), SECRETS)
                    openVault = it
                }
        }

    /** Le texte d'un champ JSON. « optString » rend le mot « null » quand le champ est vide. */
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun form(vararg pairs: Pair<String, String>) = pairs.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

    /** Une requête HTTP. Renvoie le code et le corps, sans jamais lever d'erreur sur un code HTTP. */
    private fun http(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): Pair<Int, String> {
        val (answer, wait) = httpOnce(url, method, headers, body)
        if (answer.first != 429 || wait !in 1..MAX_WAIT_SECONDS) return answer
        Thread.sleep(wait * 1000L)
        return httpOnce(url, method, headers, body).first
    }

    /** La réponse, et le délai demandé par le service (Retry-After), ou 0. */
    private fun httpOnce(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
    ): Pair<Pair<Int, String>, Int> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15_000
        connection.readTimeout = 25_000
        connection.setRequestProperty("User-Agent", "Ondelya")
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code >= 400) connection.errorStream else connection.inputStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        return (code to text) to (connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: 0)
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
                    json.optJSONObject("error")?.text("message")
                        ?: json.text("error_description").ifBlank { json.text("error") }
                }.getOrNull().orEmpty()
            error("HTTP $code" + if (message.isNotBlank()) " · $message" else "")
        }
        return JSONObject(text)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

    private fun b64url(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    // ---------- état ----------

    fun status(context: Context): JSONObject {
        val p = prefs(context)
        val secrets = vault(context)
        val out = JSONObject()
        for (id in listOf("spotify", "tidal", "deezer", "subsonic", "jellyfin")) {
            out.put(
                id,
                JSONObject()
                    .put("on", "$id.token" in secrets)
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
        val secrets = vault(context)
        if ("spotify.token" in secrets && !p.contains("spotify.img")) {
            val me = runCatching { getJson("https://api.spotify.com/v1/me", bearer(spotifyToken(context))) }.getOrNull()
            if (me != null) p.edit().putString("spotify.img", spotifyPicture(me)).apply()
        }
        if ("deezer.token" in secrets && !p.contains("deezer.img")) {
            runCatching { dz(secrets.get("deezer.token").orEmpty(), fresh = true) }.getOrNull()?.let {
                p.edit().putString("deezer.img", it.picture).apply()
            }
        }
        for (id in listOf("spotify", "deezer", "tidal", "jellyfin")) {
            if ("$id.token" !in secrets) continue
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
            ?.text("url")
            .orEmpty()
    }

    fun disconnect(
        context: Context,
        platform: String,
    ) {
        val p = prefs(context)
        val editor = p.edit()
        p.all.keys.filter { it.startsWith("$platform.") }.forEach { editor.remove(it) }
        editor.apply()
        vault(context).removeAll("$platform.")
        if (platform == "deezer") dzCache.clear()
        LOGIN_SITES[platform]?.let(::forgetSite)
    }

    private val LOGIN_SITES =
        mapOf(
            "spotify" to listOf("https://accounts.spotify.com/", "https://www.spotify.com/", "https://open.spotify.com/"),
            "deezer" to listOf("https://www.deezer.com/", "https://account.deezer.com/", "https://connect.deezer.com/"),
        )

    /**
     * Efface la session gardée par la fenêtre de connexion. Sinon « Se déconnecter » laisse le compte
     * ouvert sur le téléphone, et la connexion suivante reprend le même sans rien demander.
     */
    private fun forgetSite(addresses: List<String>) {
        val cookies = android.webkit.CookieManager.getInstance()
        for (address in addresses) {
            val host = android.net.Uri.parse(address).host.orEmpty()
            val names = cookies.getCookie(address).orEmpty().split(";").map { it.substringBefore("=").trim() }.filter { it.isNotEmpty() }
            for (name in names) {
                cookies.setCookie(address, "$name=; Max-Age=0; Path=/; Secure")
                for (domain in setOf(host, host.split(".").takeLast(2).joinToString("."))) {
                    cookies.setCookie(address, "$name=; Max-Age=0; Path=/; Domain=.$domain; Secure")
                }
            }
        }
        cookies.flush()
    }

    // ---------- Spotify (OAuth PKCE, comme sur Windows) ----------

    fun spotifyUrl(context: Context): String {
        val verifier = b64url(random(48))
        val state = b64url(random(16))
        vault(context).put("spotify.verifier" to verifier, "spotify.state" to state)
        val challenge = b64url(sha256(verifier.toByteArray()))
        return "https://accounts.spotify.com/authorize?" +
            form(
                "client_id" to SPOTIFY_CLIENT,
                "response_type" to "code",
                "redirect_uri" to SPOTIFY_REDIRECT,
                "scope" to SPOTIFY_SCOPE,
                "code_challenge_method" to "S256",
                "code_challenge" to challenge,
                "state" to state,
            )
    }

    /** Ce que contient le retour de Spotify. */
    internal sealed interface SpotifyReturn {
        /** Pas une réponse à notre demande : une autre appli ou une page web a pu l'envoyer. */
        data object Foreign : SpotifyReturn

        data object Refused : SpotifyReturn

        class Accepted(
            val code: String,
        ) : SpotifyReturn
    }

    /** Lit le retour sur [SPOTIFY_REDIRECT], accepté seulement s'il répond à la dernière demande faite ici. */
    internal fun spotifyReturn(
        context: Context,
        uri: android.net.Uri,
    ): SpotifyReturn {
        val expected = vault(context).get("spotify.state")
        if (expected == null || uri.getQueryParameter("state") != expected) return SpotifyReturn.Foreign
        val code = uri.getQueryParameter("code")
        return if (code.isNullOrBlank()) SpotifyReturn.Refused else SpotifyReturn.Accepted(code)
    }

    /**
     * La connexion Spotify en cours : la page de connexion de Spotify s'ouvre dans l'appli
     * (OndelyaLogin), qui intercepte le retour sur [SPOTIFY_REDIRECT] et complète ce résultat.
     * Aucun navigateur externe ni serveur local : rien ne se perd quand Android met l'appli en
     * arrière-plan, et YouTube Music n'a pas besoin d'être connecté.
     */
    @Volatile
    var loginPending: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    /** Le serveur de retour du mode navigateur, fermé avant d'en ouvrir un autre. */
    @Volatile
    private var spotifyServer: java.net.ServerSocket? = null

    /**
     * Secours quand la page Spotify ne s'affiche pas dans l'appli : la connexion se fait dans le
     * navigateur, qui revient sur [SPOTIFY_REDIRECT]. Le port est ouvert ici, donc avant le
     * navigateur ; [spotifyBrowserWait] attend ensuite la réponse.
     */
    fun spotifyBrowserListen(): java.net.ServerSocket {
        spotifyBrowserStop()
        val server =
            java.net.ServerSocket().apply {
                reuseAddress = true
                soTimeout = 10 * 60_000
                bind(java.net.InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), 8989), 4)
            }
        spotifyServer = server
        return server
    }

    /**
     * Attend le retour du navigateur. Si Android a gelé l'appli entre-temps, la demande du navigateur
     * attend dans la file du port et se termine dès qu'on revient dans Ondelya. Bloquant : à appeler
     * hors du fil principal. Renvoie null si annulé.
     */
    fun spotifyBrowserWait(
        context: Context,
        server: java.net.ServerSocket,
    ): Boolean? {
        try {
            while (true) {
                val client = try { server.accept() } catch (_: java.io.IOException) { return null }
                val answer =
                    client.use { socket ->
                        socket.soTimeout = 10_000
                        val line = runCatching { socket.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                        val target = line.substringAfter(" ").substringBefore(" ")
                        val answer =
                            if (target.startsWith("/login?")) {
                                spotifyReturn(context, android.net.Uri.parse("http://127.0.0.1$target"))
                            } else {
                                SpotifyReturn.Foreign
                            }
                        val (status, text) =
                            when (answer) {
                                is SpotifyReturn.Accepted -> "200 OK" to "Compte Spotify reçu. Tu peux revenir à Ondelya."
                                SpotifyReturn.Refused -> "200 OK" to "Connexion annulée. Tu peux revenir à Ondelya."
                                SpotifyReturn.Foreign -> "404 Not Found" to "Rien ici."
                            }
                        val page =
                            "<html><head><meta charset=utf-8><meta name=viewport content='width=device-width'></head>" +
                                "<body style='background:#070707;color:#fafafa;font-family:sans-serif;text-align:center;padding:60px 20px'>" +
                                "<h2>Ondelya</h2><p>$text</p></body></html>"
                        val bytes = page.toByteArray()
                        runCatching {
                            socket.getOutputStream().apply {
                                write(
                                    (
                                        "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                    ).toByteArray(),
                                )
                                write(bytes)
                                flush()
                            }
                        }
                        answer
                    }
                when (answer) {
                    is SpotifyReturn.Accepted -> return spotifyFinish(context, answer.code)
                    SpotifyReturn.Refused -> return false
                    SpotifyReturn.Foreign -> Unit
                }
            }
        } finally {
            runCatching { server.close() }
            if (spotifyServer === server) spotifyServer = null
        }
    }

    /** Arrête d'attendre le retour du navigateur. */
    fun spotifyBrowserStop() {
        spotifyServer?.let { runCatching { it.close() } }
        spotifyServer = null
    }

    fun spotifyFinish(
        context: Context,
        code: String,
    ): Boolean {
        val p = prefs(context)
        val verifier = vault(context).get("spotify.verifier") ?: return false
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
        vault(context).remove("spotify.verifier", "spotify.state")
        val me = runCatching { getJson("https://api.spotify.com/v1/me", bearer(spotifyToken(context))) }.getOrNull()
        val editor = p.edit().putString("spotify.who", me?.text("display_name").orEmpty().ifBlank { "Compte Spotify" })
        if (me != null) editor.putString("spotify.img", spotifyPicture(me))
        editor.apply()
        return true
    }

    private fun saveSpotify(
        context: Context,
        json: JSONObject,
    ) {
        vault(context).put("spotify.token" to json.getString("access_token"))
        json.text("refresh_token").takeIf { it.isNotBlank() }?.let { vault(context).put("spotify.refresh" to it) }
        prefs(context)
            .edit()
            .putLong("spotify.expires", System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000 - 30_000)
            .apply()
    }

    private fun bearer(token: String) = mapOf("Authorization" to "Bearer $token")

    /**
     * Le jeton en cours, renouvelé s'il a expiré. Un seul renouvellement à la fois : Spotify change le
     * jeton de renouvellement à chaque usage, donc deux demandes en même temps déconnectaient le compte.
     */
    @Synchronized
    private fun spotifyToken(context: Context): String {
        val secrets = vault(context)
        if (System.currentTimeMillis() < prefs(context).getLong("spotify.expires", 0)) secrets.get("spotify.token")?.let { return it }
        val refresh = secrets.get("spotify.refresh") ?: error("Reconnecte Spotify")
        val (status, text) =
            http(
                "https://accounts.spotify.com/api/token",
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded"),
                form("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to SPOTIFY_CLIENT),
            )
        // Seul un refus demande de se reconnecter ; une panne de Spotify passe toute seule.
        if (status in 400..499 && status != 429) error("Reconnecte Spotify")
        if (status >= 400) error("Spotify ne répond pas ($status), réessaie plus tard")
        saveSpotify(context, JSONObject(text))
        return secrets.get("spotify.token").orEmpty()
    }

    private class Pages(
        val items: List<JSONObject>,
        val total: Int,
    )

    private fun spotifyPages(
        context: Context,
        first: String,
        limit: Int,
    ): Pages {
        val out = mutableListOf<JSONObject>()
        var total = 0
        var next: String? = first
        while (next != null && out.size < limit) {
            val page = getJson(next, bearer(spotifyToken(context)))
            total = maxOf(total, page.optInt("total"))
            val items = page.optJSONArray("items") ?: break
            for (k in 0 until items.length()) items.optJSONObject(k)?.let { out += it }
            next = page.text("next").takeIf { it.isNotBlank() }
        }
        return Pages(out.take(limit), maxOf(total, out.size))
    }

    private fun spotifyTracks(items: List<JSONObject>): List<Pair<String, String>> =
        items.mapNotNull {
            val track = it.optJSONObject("track") ?: it
            val title = track.text("name")
            if (title.isBlank()) {
                null
            } else {
                title to (track.optJSONArray("artists")?.optJSONObject(0)?.text("name").orEmpty())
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
            if (plain.isBlank()) plain = json.text("plainLyrics").takeIf { it.isNotBlank() }.orEmpty()
            return json.text("syncedLyrics").takeIf { it.isNotBlank() }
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
            if (main.isNotBlank()) items = items.filter { it.text("artistName").contains(main, ignoreCase = true) }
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
                        ?.text("lyric")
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
            val extract = json.text("extract")
            if (json.text("type") != "standard" || extract.isBlank()) continue
            val low = extract.lowercase()
            val words = listOf("chant", "musici", "rappeu", "groupe", "band", "singer", "rapper", "musical", "compositeur", "producteur", "dj", "songwriter")
            if (words.none { low.contains(it) }) continue
            return JSONObject()
                .put("bio", extract)
                .put("img", json.optJSONObject("thumbnail")?.text("source").orEmpty())
                .put("url", json.optJSONObject("content_urls")?.optJSONObject("mobile")?.text("page").orEmpty())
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
        val link = json.text("verificationUriComplete").ifBlank { json.text("verificationUri") }
        return JSONObject()
            .put("code", json.text("userCode"))
            .put("device", json.text("deviceCode"))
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
        if (status >= 400) {
            val reason = runCatching { JSONObject(text).text("error") }.getOrDefault("")
            if (reason == "expired_token" || reason == "access_denied") error("Le code Tidal a expiré ou a été refusé, recommence")
            return false
        }
        val json = JSONObject(text)
        val token = json.getString("access_token")
        val session = getJson("https://api.tidal.com/v1/sessions", bearer(token))
        val userId = session.optString("userId", json.optJSONObject("user")?.text("userId").orEmpty())
        val picture =
            runCatching {
                getJson("https://api.tidal.com/v1/users/$userId?countryCode=${session.optString("countryCode", "US")}", bearer(token))
                    .text("picture")
                    .takeIf { it.isNotBlank() }
                    ?.let { "https://resources.tidal.com/images/${it.replace('-', '/')}/210x210.jpg" }
            }.getOrNull().orEmpty()
        saveTidal(context, json)
        prefs(context)
            .edit()
            .putString("tidal.img", picture)
            .putString("tidal.user", userId)
            .putString("tidal.country", session.optString("countryCode", "US"))
            .putString("tidal.who", json.optJSONObject("user")?.text("username").orEmpty().ifBlank { "Compte Tidal" })
            .apply()
        return true
    }

    private fun saveTidal(
        context: Context,
        json: JSONObject,
    ) {
        vault(context).put("tidal.token" to json.getString("access_token"))
        json.text("refresh_token").takeIf { it.isNotBlank() }?.let { vault(context).put("tidal.refresh" to it) }
        prefs(context)
            .edit()
            .putLong("tidal.expires", System.currentTimeMillis() + json.optLong("expires_in", 86_400) * 1000 - 60_000)
            .apply()
    }

    /** Le jeton Tidal, renouvelé s'il a expiré. */
    @Synchronized
    private fun tidalToken(context: Context): String {
        val secrets = vault(context)
        val token = secrets.get("tidal.token")
        val refresh = secrets.get("tidal.refresh")
        // Les comptes connectés avant cette version n'ont ni date ni jeton de renouvellement.
        if (token != null && (refresh == null || System.currentTimeMillis() < prefs(context).getLong("tidal.expires", 0))) return token
        if (refresh == null) error("Reconnecte Tidal")
        val basic = Base64.encodeToString("$TIDAL_ID:$TIDAL_SECRET".toByteArray(), Base64.NO_WRAP)
        val (status, text) =
            http(
                "https://auth.tidal.com/v1/oauth2/token",
                "POST",
                mapOf("Content-Type" to "application/x-www-form-urlencoded", "Authorization" to "Basic $basic"),
                form("client_id" to TIDAL_ID, "refresh_token" to refresh, "grant_type" to "refresh_token", "scope" to TIDAL_SCOPE),
            )
        if (status in 400..499 && status != 429) error("Reconnecte Tidal")
        if (status >= 400) error("Tidal ne répond pas ($status), réessaie plus tard")
        saveTidal(context, JSONObject(text))
        return secrets.get("tidal.token").orEmpty()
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
        val sid = dzGateway("deezer.ping", "", "arl=$arl", null).text("SESSION")
        val data = dzGateway("deezer.getUserData", "", "arl=$arl; sid=$sid", "{}")
        val user = data.optJSONObject("USER")
        val id = user?.opt("USER_ID")?.toString().orEmpty()
        if (id.isBlank() || id == "0") error("Session Deezer invalide : reconnecte-toi")
        val md5 = user?.text("USER_PICTURE").orEmpty()
        val picture = if (md5.isNotBlank()) "https://cdn-images.dzcdn.net/images/user/$md5/250x250-000000-80-0-0.jpg" else ""
        val made = Dz(sid, data.text("checkForm"), id, user?.text("BLOG_NAME").orEmpty(), System.currentTimeMillis() + 20 * 60_000L, picture)
        dzCache[arl] = made
        return made
    }

    private fun dzCall(
        context: Context,
        method: String,
        body: JSONObject,
    ): JSONObject {
        val arl = vault(context).get("deezer.token").orEmpty()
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
        vault(context).put("deezer.token" to arl)
        prefs(context)
            .edit()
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
            "&t=${md5(vault(context).get("subsonic.token").orEmpty() + salt)}&s=$salt&v=1.16.1&c=ondelya&f=json$extra"
    }

    private fun subsonicCall(
        context: Context,
        path: String,
        extra: String = "",
    ): JSONObject {
        val answer = getJson(subsonicUrl(context, path, extra)).getJSONObject("subsonic-response")
        if (answer.text("status") != "ok") error(answer.optJSONObject("error")?.text("message") ?: "Le serveur a refusé")
        return answer
    }

    // ---------- Jellyfin ----------

    /**
     * L'en-tête d'identification. Chaque installation a son propre identifiant : Jellyfin ne garde
     * qu'une session par appareil, donc un identifiant commun déconnectait l'autre téléphone.
     */
    private fun jellyAuth(context: Context): String {
        val p = prefs(context)
        val id = p.getString("device.id", null) ?: "ondelya-${b64url(random(9))}".also { p.edit().putString("device.id", it).apply() }
        return "MediaBrowser Client=\"Ondelya\", Device=\"Android\", DeviceId=\"$id\", Version=\"2\""
    }

    private fun jelly(
        context: Context,
        path: String,
    ): JSONObject {
        val p = prefs(context)
        return getJson(
            "${p.getString("jellyfin.server", "")}$path",
            mapOf("X-Emby-Authorization" to "${jellyAuth(context)}, Token=\"${vault(context).get("jellyfin.token").orEmpty()}\""),
        )
    }

    // ---------- connexion par formulaire ----------

    /** L'adresse complète du serveur. Android bloque les connexions en clair : autant le dire simplement. */
    internal fun serverAddress(typed: String): String {
        val address = typed.trim().trimEnd('/')
        if (address.isBlank()) error("Indique l'adresse du serveur")
        if (address.startsWith("http://", ignoreCase = true)) error("Ce serveur doit être en HTTPS : le mot de passe partirait en clair")
        return if (address.startsWith("https://", ignoreCase = true)) address else "https://$address"
    }

    fun connectForm(
        context: Context,
        platform: String,
        server: String,
        user: String,
        pass: String,
    ) {
        val base = serverAddress(server)
        val p = prefs(context)
        when (platform) {
            "subsonic" -> {
                // « token » garde le mot de passe, chiffré, pour recalculer la signature à chaque appel.
                vault(context).put("subsonic.token" to pass)
                p.edit()
                    .putString("subsonic.server", base)
                    .putString("subsonic.user", user)
                    .putString("subsonic.who", "$user · ${base.substringAfter("//")}")
                    .apply()
                try {
                    subsonicCall(context, "ping")
                } catch (e: Exception) {
                    disconnect(context, "subsonic")
                    throw e
                }
            }

            "jellyfin" -> {
                val (status, text) =
                    http(
                        "$base/Users/AuthenticateByName",
                        "POST",
                        mapOf("Content-Type" to "application/json", "X-Emby-Authorization" to jellyAuth(context)),
                        JSONObject().put("Username", user).put("Pw", pass).toString(),
                    )
                if (status >= 400) error(if (status == 401) "Identifiants refusés" else "Serveur injoignable ($status)")
                val json = JSONObject(text)
                val who = json.getJSONObject("User")
                vault(context).put("jellyfin.token" to json.getString("AccessToken"))
                val picture = if (who.text("PrimaryImageTag").isNotBlank()) "$base/Users/${who.getString("Id")}/Images/Primary?maxWidth=200" else ""
                p.edit()
                    .putString("jellyfin.img", picture)
                    .putString("jellyfin.server", base)
                    .putString("jellyfin.user", who.getString("Id"))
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
                spotifyPages(context, "https://api.spotify.com/v1/me/playlists?limit=50", 300).items.forEach {
                    add(
                        it.text("id"),
                        it.text("name"),
                        it.optJSONObject("tracks")?.optInt("total", -1) ?: -1,
                        it.optJSONArray("images")?.optJSONObject(0)?.text("url"),
                    )
                }
            }

            "tidal" -> {
                add("liked", "Titres likés", -1)
                val json =
                    getJson(
                        "https://api.tidal.com/v1/users/${p.getString("tidal.user", "")}/playlists?countryCode=${p.getString("tidal.country", "US")}&limit=50",
                        bearer(tidalToken(context)),
                    )
                val items = json.optJSONArray("items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val x = items.getJSONObject(k)
                    val image = x.text("squareImage").ifBlank { x.text("image") }
                    add(
                        x.text("uuid"),
                        x.text("title"),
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
                    add(x.text("id"), x.text("name"), x.optInt("songCount", -1))
                }
            }

            "deezer" -> {
                add("liked", "Titres favoris", -1)
                val me = dz(vault(context).get("deezer.token").orEmpty())
                val result = dzCall(context, "deezer.pageProfile", JSONObject().put("user_id", me.user).put("tab", "playlists").put("nb", 100))
                val list = result.optJSONObject("TAB")?.optJSONObject("playlists")?.optJSONArray("data") ?: JSONArray()
                for (k in 0 until list.length()) {
                    val x = list.optJSONObject(k) ?: continue
                    val md5 = x.text("PLAYLIST_PICTURE")
                    val kind = x.text("PICTURE_TYPE").ifBlank { "playlist" }
                    add(
                        x.opt("PLAYLIST_ID")?.toString().orEmpty(),
                        x.text("TITLE"),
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
                    add(x.text("Id"), x.text("Name"), x.optInt("ChildCount", -1))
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
        var total = 0
        when (platform) {
            "spotify" ->
                when (id) {
                    "liked" -> {
                        name = "Titres likés"
                        val pages = spotifyPages(context, "https://api.spotify.com/v1/me/tracks?limit=50", CAP)
                        total = pages.total
                        list += spotifyTracks(pages.items)
                    }

                    "top" -> {
                        name = "Tes titres les plus écoutés"
                        val page = getJson("https://api.spotify.com/v1/me/top/tracks?limit=50&time_range=medium_term", bearer(spotifyToken(context)))
                        val items = page.optJSONArray("items") ?: JSONArray()
                        list += spotifyTracks((0 until items.length()).mapNotNull { items.optJSONObject(it) })
                    }

                    else -> {
                        val about = runCatching { getJson("https://api.spotify.com/v1/playlists/$id?fields=name,images", bearer(spotifyToken(context))) }.getOrNull()
                        name = about?.text("name").orEmpty()
                        cover = about?.optJSONArray("images")?.optJSONObject(0)?.text("url")
                        val pages = spotifyPages(context, "https://api.spotify.com/v1/playlists/$id/tracks?limit=100", CAP)
                        total = pages.total
                        list += spotifyTracks(pages.items)
                    }
                }

            "tidal" -> {
                val country = p.getString("tidal.country", "US")
                val auth = bearer(tidalToken(context))
                val url =
                    if (id == "liked") {
                        name = "Titres likés"
                        "https://api.tidal.com/v1/users/${p.getString("tidal.user", "")}/favorites/tracks?countryCode=$country&limit=$CAP"
                    } else {
                        name = runCatching { getJson("https://api.tidal.com/v1/playlists/$id?countryCode=$country", auth).text("title") }.getOrDefault("")
                        "https://api.tidal.com/v1/playlists/$id/items?countryCode=$country&limit=$CAP"
                    }
                val answer = getJson(url, auth)
                total = answer.optInt("totalNumberOfItems")
                val items = answer.optJSONArray("items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val track = items.getJSONObject(k).let { it.optJSONObject("item") ?: it }
                    val title = track.text("title")
                    if (title.isNotBlank()) list += title to track.optJSONObject("artist")?.text("name").orEmpty()
                }
            }

            "subsonic" -> {
                val found: JSONArray?
                if (id == "liked") {
                    name = "Titres favoris"
                    found = subsonicCall(context, "getStarred2").optJSONObject("starred2")?.optJSONArray("song")
                } else {
                    val playlist = subsonicCall(context, "getPlaylist", "&id=${enc(id)}").optJSONObject("playlist")
                    name = playlist?.text("name").orEmpty()
                    found = playlist?.optJSONArray("entry")
                }
                val songs = found ?: JSONArray()
                total = songs.length()
                for (k in 0 until minOf(songs.length(), CAP)) {
                    val x = songs.getJSONObject(k)
                    list += x.text("title") to x.text("artist")
                }
            }

            "deezer" -> {
                val songs: JSONArray?
                if (id == "liked") {
                    name = "Titres favoris"
                    val me = dz(vault(context).get("deezer.token").orEmpty())
                    val result = dzCall(context, "favorite_song.getList", JSONObject().put("user_id", me.user).put("start", 0).put("nb", CAP))
                    total = result.optInt("total")
                    songs = result.optJSONArray("data")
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
                    name = result.optJSONObject("DATA")?.text("TITLE").orEmpty()
                    total = result.optJSONObject("SONGS")?.optInt("total") ?: 0
                    songs = result.optJSONObject("SONGS")?.optJSONArray("data")
                }
                for (k in 0 until (songs?.length() ?: 0)) {
                    val x = songs?.optJSONObject(k) ?: continue
                    list += x.text("SNG_TITLE") to x.text("ART_NAME")
                }
            }

            "jellyfin" -> {
                val uid = p.getString("jellyfin.user", "")
                val answer: JSONObject
                if (id == "liked") {
                    name = "Titres favoris"
                    answer = jelly(context, "/Users/$uid/Items?Filters=IsFavorite&IncludeItemTypes=Audio&Recursive=true&Limit=$CAP")
                } else {
                    name = runCatching { jelly(context, "/Users/$uid/Items/$id").text("Name") }.getOrDefault("")
                    answer = jelly(context, "/Playlists/$id/Items?UserId=$uid&Limit=$CAP")
                }
                total = answer.optInt("TotalRecordCount")
                val items = answer.optJSONArray("Items") ?: JSONArray()
                for (k in 0 until items.length()) {
                    val x = items.getJSONObject(k)
                    list += x.text("Name") to (x.optJSONArray("Artists")?.optString(0).orEmpty())
                }
            }

            else -> error("Plateforme inconnue")
        }
        val named = list.filter { it.first.isNotBlank() }
        return Wanted(name.ifBlank { "Playlist" }, cover, named, maxOf(total, named.size))
    }
}
