package io.github.oungy.wordnest.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp

// Keep the original layout and hit targets. Compose follows the system animator duration scale.
@Composable
internal fun Modifier.pressFeedback(source: MutableInteractionSource, depth: Float = .975f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) depth else 1f,
        tween(if (pressed) 72 else 155, easing = FastOutSlowInEasing), label = "press")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

// One live destination at a time. Never leave an old answer or an outgoing input
// field alive during a transition, even for a single frame.
@Composable
internal fun Modifier.appear(): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
    return graphicsLayer {
        alpha = .65f + .35f * progress.value
        translationY = 7.dp.toPx() * (1f - progress.value)
    }
}

@Composable
internal fun keyboardFocus(focused: Boolean) =
    focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
