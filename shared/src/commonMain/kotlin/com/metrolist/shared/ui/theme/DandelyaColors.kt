/**
 * Dandelya (GPL-3.0): les couleurs des thèmes sombre et clair de la version Windows.
 */

package com.metrolist.shared.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

fun dandelyaColorScheme(dark: Boolean): ColorScheme = if (dark) DandelyaDark else DandelyaLight

private val DandelyaDark =
    darkColorScheme(
        primary = Color(0xFFFAFAFA),
        onPrimary = Color(0xFF171717),
        primaryContainer = Color(0xFF262626),
        onPrimaryContainer = Color(0xFFFAFAFA),
        inversePrimary = Color(0xFF171717),
        secondary = Color(0xFFE5E5E5),
        onSecondary = Color(0xFF171717),
        secondaryContainer = Color(0xFF262626),
        onSecondaryContainer = Color(0xFFFAFAFA),
        tertiary = Color(0xFF60A5FA),
        onTertiary = Color(0xFF0B0B0B),
        tertiaryContainer = Color(0xFF171717),
        onTertiaryContainer = Color(0xFFFAFAFA),
        background = Color(0xFF0B0B0B),
        onBackground = Color(0xFFFAFAFA),
        surface = Color(0xFF0B0B0B),
        onSurface = Color(0xFFFAFAFA),
        surfaceVariant = Color(0xFF262626),
        onSurfaceVariant = Color(0xFF919191),
        surfaceTint = Color(0xFF0B0B0B),
        inverseSurface = Color(0xFFFAFAFA),
        inverseOnSurface = Color(0xFF171717),
        error = Color(0xFFFF6369),
        onError = Color(0xFF0B0B0B),
        errorContainer = Color(0xFF7F1D1D),
        onErrorContainer = Color(0xFFFEF2F2),
        outline = Color(0xFF505050),
        outlineVariant = Color(0xFF262626),
        surfaceBright = Color(0xFF262626),
        surfaceDim = Color(0xFF070707),
        surfaceContainerLowest = Color(0xFF070707),
        surfaceContainerLow = Color(0xFF0F0F0F),
        surfaceContainer = Color(0xFF141414),
        surfaceContainerHigh = Color(0xFF171717),
        surfaceContainerHighest = Color(0xFF262626),
    )

private val DandelyaLight =
    lightColorScheme(
        primary = Color(0xFF171717),
        onPrimary = Color(0xFFFAFAFA),
        primaryContainer = Color(0xFFE5E5E5),
        onPrimaryContainer = Color(0xFF171717),
        inversePrimary = Color(0xFFFAFAFA),
        secondary = Color(0xFF262626),
        onSecondary = Color(0xFFFAFAFA),
        secondaryContainer = Color(0xFFE5E5E5),
        onSecondaryContainer = Color(0xFF171717),
        tertiary = Color(0xFF2563EB),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFF5F5F5),
        onTertiaryContainer = Color(0xFF171717),
        background = Color(0xFFFAFAFA),
        onBackground = Color(0xFF171717),
        surface = Color(0xFFFAFAFA),
        onSurface = Color(0xFF171717),
        surfaceVariant = Color(0xFFE5E5E5),
        onSurfaceVariant = Color(0xFF5E5E5E),
        surfaceTint = Color(0xFFFAFAFA),
        inverseSurface = Color(0xFF171717),
        inverseOnSurface = Color(0xFFFAFAFA),
        error = Color(0xFFB91C1C),
        onError = Color(0xFFFEF2F2),
        errorContainer = Color(0xFFFEF2F2),
        onErrorContainer = Color(0xFFB91C1C),
        outline = Color(0xFF9B9B9B),
        outlineVariant = Color(0xFFD4D4D4),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFE5E5E5),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF5F5F5),
        surfaceContainer = Color(0xFFEDEDED),
        surfaceContainerHigh = Color(0xFFE8E8E8),
        surfaceContainerHighest = Color(0xFFE5E5E5),
    )
