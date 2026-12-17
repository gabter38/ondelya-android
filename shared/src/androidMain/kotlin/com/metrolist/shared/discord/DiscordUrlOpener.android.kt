package com.metrolist.shared.discord

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri

fun Context.openDiscordUrl(url: String) {
    // OAuth uses the browser: Android hands the metrolist-auth://discord/callback redirect back to
    // Dandelya, without depending on the Discord app's internal link handling.
    if (url.startsWith("https://discord.com/oauth2/authorize")) {
        openInBrowser(url)
        return
    }
    val discordUri = buildDiscordSchemeUri(url)
    if (discordUri != null) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, discordUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: ActivityNotFoundException) {
        }
    }
    openInBrowser(url)
}

private fun Context.openInBrowser(url: String) {
    val customTabsPackage = CustomTabsClient.getPackageName(this, null)
    if (customTabsPackage != null) {
        val customTabsIntent = CustomTabsIntent.Builder().build()
        customTabsIntent.launchUrl(this, url.toUri())
        return
    }
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

actual fun openDiscordUrl(
    url: String,
    context: Any?,
) {
    val ctx = context as? Context ?: return
    ctx.openDiscordUrl(url)
}

private fun buildDiscordSchemeUri(url: String): Uri? =
    when {
        url.startsWith("https://discord.com/") -> url.replace("https://", "discord://").toUri()
        url.startsWith("https://discord.gg/") -> url.replace("https://", "discord://").toUri()
        url.startsWith("https://discord.gift/") -> url.replace("https://", "discord://").toUri()
        url.startsWith("https://discord.new/") -> url.replace("https://", "discord://").toUri()
        else -> null
    }
