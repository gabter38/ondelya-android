/**
 * Dandelya (GPL-3.0): l'appui de la version Windows. L'élément s'enfonce et s'éclaircit à
 * peine, sans l'onde de Material. Les valeurs sont celles de crates/ui/src/motion.rs.
 */

package com.metrolist.shared.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val PRESS_SCALE = 0.96f
private const val PRESS_SCALE_CARD = 0.975f
private const val PRESS_LANDED = 0.85f
private const val PRESS_MILLIS = 110
private const val RELEASE_MILLIS = 200
private const val PRESS_FILL = 0.08f
private val Expo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

internal data class DandelyaPressIndication(
    private val fill: Color,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource, fill)

    private class PressNode(
        private val interactions: InteractionSource,
        private val fill: Color,
    ) : Modifier.Node(),
        DrawModifierNode {
        private val depth = Animatable(0f)

        override fun onAttach() {
            coroutineScope.launch {
                var running: Job? = null
                interactions.interactions.collect { interaction ->
                    when (interaction) {
                        is PressInteraction.Press -> {
                            running?.cancel()
                            running = launch { depth.animateTo(1f, tween(PRESS_MILLIS, easing = Expo)) }
                        }

                        is PressInteraction.Release, is PressInteraction.Cancel -> {
                            running?.cancel()
                            running =
                                launch {
                                    // Un appui bref reste visible avant de remonter.
                                    if (interaction is PressInteraction.Release && depth.value < PRESS_LANDED) {
                                        depth.animateTo(PRESS_LANDED, tween(PRESS_MILLIS / 2))
                                    }
                                    depth.animateTo(0f, tween(RELEASE_MILLIS, easing = Expo))
                                }
                        }
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            val pressed = depth.value
            if (pressed <= 0f) {
                drawContent()
                return
            }
            // Un grand élément s'enfonce moins qu'un bouton.
            val deepest = if (size.width > 120.dp.toPx()) PRESS_SCALE_CARD else PRESS_SCALE
            scale(1f - (1f - deepest) * pressed) {
                this@draw.drawContent()
                drawRect(fill.copy(alpha = PRESS_FILL * pressed))
            }
        }
    }
}
