package app.glowmap

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * A tap that feels physical: the thing squishes a little while pressed, springs back, and the
 * phone gives a tiny tick. Put it first in the chain so the whole button scales.
 */
fun Modifier.pressClick(
  shape: Shape = RoundedCornerShape(4.dp),
  squish: Float = 0.93F,
  onClick: () -> Unit,
): Modifier = composed {
  val source = remember { MutableInteractionSource() }
  val pressed by source.collectIsPressedAsState()
  val scale by
    animateFloatAsState(
      if (pressed) squish else 1F,
      spring(dampingRatio = 0.45F, stiffness = Spring.StiffnessMedium),
      label = "press",
    )
  val haptics = LocalHapticFeedback.current
  graphicsLayer {
      scaleX = scale
      scaleY = scale
      this.shape = shape
      clip = true
    }
    .clickable(interactionSource = source, indication = LocalIndication.current) {
      haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
      onClick()
    }
}

/**
 * Slides and fades a list row in a beat after the one above it, so a list cascades open like a
 * game menu. Rows far down the list skip the wait.
 */
fun Modifier.staggerIn(index: Int, key: Any? = Unit): Modifier = composed {
  val shown = remember(key) { Animatable(if (index > 12) 1F else 0F) }
  LaunchedEffect(key) {
    if (shown.value < 1F) {
      delay(38L * index)
      shown.animateTo(1F, tween(280, easing = FastOutSlowInEasing))
    }
  }
  graphicsLayer {
    val v = shown.value
    alpha = v
    translationX = (1F - v) * 36.dp.toPx()
  }
}

/** A card that pops up out of its pin: a quick springy grow from the bottom middle. */
fun Modifier.popIn(key: Any?): Modifier = composed {
  val shown = remember(key) { Animatable(0F) }
  LaunchedEffect(key) { shown.animateTo(1F, spring(dampingRatio = 0.62F, stiffness = Spring.StiffnessMediumLow)) }
  graphicsLayer {
    val v = shown.value
    val s = 0.82F + 0.18F * v
    scaleX = s
    scaleY = s
    alpha = v.coerceIn(0F, 1F)
    transformOrigin = TransformOrigin(0.5F, 1F)
  }
}
