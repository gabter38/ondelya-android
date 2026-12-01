/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.shared.constants.ThumbnailCornerRadius
import com.metrolist.shared.settings.Settings

val MetrolistShapes =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(6.dp),
        medium = RoundedCornerShape(8.dp),
        large = RoundedCornerShape(10.dp),
        extraLarge = RoundedCornerShape(12.dp),
    )

object ComponentShapes {
    val CardShape = RoundedCornerShape(8.dp)
    val BottomSheetShape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
    val SmallThumbnailShape get() = RoundedCornerShape(4.dp)
    val ThumbnailShape get() = RoundedCornerShape(6.dp)
    val AlbumArtShape get() = RoundedCornerShape(8.dp)
    val MenuExteriorShape = RoundedCornerShape(10.dp)
    val MenuGroupShape = RoundedCornerShape(8.dp)
    val MenuItemShape = RoundedCornerShape(6.dp)
    val SearchExteriorCornerRadius = 8.dp
    val SearchItemCornerRadius = 6.dp
}

fun <T> uiEnhanced(
    legacy: T,
    enhanced: T,
): T = if (Settings.shared.uiEnhancements) enhanced else legacy

fun gridCellShape(): RoundedCornerShape = RoundedCornerShape(uiEnhanced(ThumbnailCornerRadius, 6.dp))

fun gridCellInset(): Dp = uiEnhanced(1.dp, 4.dp)
