package com.metrolist.shared.discord

fun resolveDiscordButtonLabel(
    configured: String,
    default: String,
    localized: String,
): String = if (configured.isEmpty() || configured == default) localized else configured

object DiscordDefaults {
    const val YOUTUBE_WATCH_URL = "https://music.youtube.com/watch?v="

    const val BUTTON1_LABEL = "Écouter sur Dandelya"
    const val BUTTON1_URL_TEMPLATE = "{song.url}"

    const val BUTTON2_LABEL = "Télécharger la dernière version"
    const val BUTTON2_URL = "https://github.com/sdqnqsldhjoqsndjbqsijdbnqsjhdb/dandelya-android/releases/latest/download/Dandelya.apk"

    const val APP_NAME = "Dandelya"
    const val LOGO_URL = "https://sdqnqsldhjoqsndjbqsijdbnqsjhdb.github.io/dandelya-android/logo.png"

    const val STATE_TEMPLATE = "{artist.name}"
    const val DETAILS_TEMPLATE = "{song.name}"

    const val DISCORD_OAUTH_AUTHORIZE = "https://discord.com/oauth2/authorize"
    const val DISCORD_OAUTH_TOKEN = "https://discord.com/api/v10/oauth2/token"
    const val DISCORD_REDIRECT_URI = "metrolist-auth://discord/callback"

    const val DISCORD_SCOPES = "openid sdk.social_layer_presence"
}
