package com.bydassistantng.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale

/**
 * Song PLUS 1.7.12: one small motion vocabulary for the app's own screens, so everything moves the same way.
 *
 * The taste behind it: motion is used on purpose, never for its own sake. Enters and exits settle with a strong ease-out
 * (fast to start, gentle to land) and never grow from nothing. The one thing that is animated everywhere is the press —
 * a quick, subtle scale-down under the finger — because a car's touchscreen gives no physical click and that tiny give
 * is the only sign a tap landed. All of it is switched off at once when the driver turns animations off
 * (Settings -> App -> Appearance), which [NeonLook.motion] carries.
 */
object Motion {
    /** A press should feel instant; anything slower reads as lag on a tap the driver wants to repeat. */
    const val PRESS_MS = 110

    /** Enters and exits of the app's own panels and dialogs. */
    const val ENTER_MS = 240
    const val EXIT_MS = 180

    /** Strong ease-out: quick to begin, soft to land. The house curve for enters. */
    val EaseOut: Easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

    /** How far a control shrinks under the finger — felt, not seen. */
    const val PRESS_SCALE = 0.96f
}

/**
 * A subtle scale-down while [interaction] is pressed — fast, honest tactile feedback on a screen with no click. Does
 * nothing when the driver has animations off, so a "repeat" tap is never slowed by motion.
 */
@Composable
fun Modifier.pressScale(interaction: InteractionSource, enabled: Boolean = true): Modifier {
    val motion = LocalNeonLook.current.motion
    if (!motion || !enabled) return this
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) Motion.PRESS_SCALE else 1f,
        animationSpec = tween(durationMillis = Motion.PRESS_MS, easing = Motion.EaseOut),
        label = "pressScale",
    )
    return this.scale(scale)
}
