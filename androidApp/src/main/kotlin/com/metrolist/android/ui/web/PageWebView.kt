/*
 * Ondelya (version modifiée de Metrolist, 2026)
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * Une WebView réglée pour une page plein écran.
 *
 * Les dimensions MATCH_PARENT sont indispensables : AndroidView donne sinon WRAP_CONTENT à la vue, et
 * Chromium met alors en page une fenêtre haute de zéro. « 100vh » vaut 0 et tout ce qui en dépend
 * disparaît : le formulaire de connexion de Spotify, la file d'attente, le choix d'une playlist.
 */
@SuppressLint("SetJavaScriptEnabled")
internal fun pageWebView(context: Context): WebView =
    WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.parseColor("#070707"))
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.setSupportMultipleWindows(false)
    }
