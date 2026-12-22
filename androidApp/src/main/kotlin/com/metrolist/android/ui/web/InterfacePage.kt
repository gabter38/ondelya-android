/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.web

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.IOException

/** Où l'interface est publiée. La copie embarquée sert quand la page ne se charge pas. */
private const val UI_BASE = "https://gabter38.github.io/ondelya-android/"
private const val READY_TIMEOUT_MS = 12_000L

private val TYPES =
    mapOf("html" to "text/html", "json" to "application/json", "ttf" to "font/ttf", "png" to "image/png")

/** Le fichier embarqué qui remplace cette adresse, ou null si elle ne fait pas partie de l'interface. */
internal fun bundledPath(url: String): String? {
    if (!url.startsWith(UI_BASE)) return null
    val path =
        url
            .removePrefix(UI_BASE)
            .substringBefore('#')
            .substringBefore('?')
            .ifEmpty { "index.html" }
    return path.takeIf { it.substringAfterLast('.') in TYPES && ".." !in it }?.let { "ui/$it" }
}

/**
 * Charge l'interface et garde la WebView dessus.
 *
 * La passerelle donne accès au compte et au lecteur : seule l'interface d'Ondelya a le droit de
 * s'afficher ici, tout autre lien s'ouvre dans le navigateur.
 *
 * La copie embarquée est servie sous la même adresse que la page en ligne. Le navigateur y voit une
 * seule et même page, donc les titres likés et les playlists restent là quand on passe de l'une à l'autre.
 */
internal class InterfacePage(
    private val context: Context,
    private val onGone: () -> Unit,
) : WebViewClient() {
    private val prefs = context.getSharedPreferences("ondelya_ui", Context.MODE_PRIVATE)

    @Volatile
    private var bundled = false
    private var ready = false
    private var address = ""

    fun open(view: WebView) {
        val online = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
        val cached = prefs.getString("url", null)?.takeIf { it.startsWith(UI_BASE) }
        // Hors connexion, la dernière page affichée est relue depuis le cache ; à défaut, la copie embarquée.
        when {
            online -> {
                address = "${UI_BASE}index.html?h=${System.currentTimeMillis() / 600_000}"
            }

            cached != null -> {
                address = cached
                view.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
            }

            else -> {
                openBundled(view)
                return
            }
        }
        view.loadUrl(address)
        view.postDelayed({ if (!ready) openBundled(view) }, READY_TIMEOUT_MS)
    }

    /** L'interface a démarré jusqu'au bout. Seule une page qui marche est gardée pour le mode sans connexion. */
    fun started(view: WebView) {
        ready = true
        view.settings.cacheMode = WebSettings.LOAD_DEFAULT
        if (!bundled) prefs.edit().putString("url", address).apply()
    }

    private fun openBundled(view: WebView) {
        if (bundled) return
        bundled = true
        view.settings.cacheMode = WebSettings.LOAD_DEFAULT
        view.loadUrl("${UI_BASE}index.html")
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        if (!bundled) return null
        val path = bundledPath(request.url.toString()) ?: return null
        return try {
            WebResourceResponse(TYPES[path.substringAfterLast('.')], "utf-8", context.assets.open(path))
        } catch (_: IOException) {
            null
        }
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        val url = request.url
        if (request.isForMainFrame && url.toString().startsWith(UI_BASE)) return false
        if (request.isForMainFrame && url.scheme == "https") openOutside(url)
        return true
    }

    private fun openOutside(url: Uri) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            // Pas de navigateur sur ce téléphone : le lien ne fait rien.
        }
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (request.isForMainFrame) openBundled(view)
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) {
        if (request.isForMainFrame) openBundled(view)
    }

    override fun onRenderProcessGone(
        view: WebView,
        detail: RenderProcessGoneDetail,
    ): Boolean {
        // Sans réponse ici, Android ferme toute l'appli et coupe la musique.
        onGone()
        return true
    }
}
