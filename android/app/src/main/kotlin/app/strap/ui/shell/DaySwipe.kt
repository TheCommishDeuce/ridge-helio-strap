package app.strap.ui.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.strap.ui.theme.RidgeType
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs

/**
 * A day's screen that steps through days sideways: drag right for the day before, left for
 * the day after (never past today). Charts that scrub sideways keep their own drags, since
 * they take the gesture first. On a past day a "Back to today" chip sits at the bottom.
 */
@Composable
internal fun DaySwipe(day: LocalDate, onDay: (LocalDate) -> Unit, content: @Composable () -> Unit) {
    val today = LocalDate.now()
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    // A day changed elsewhere (week strip, calendar, chip) starts from rest.
    LaunchedEffect(day) { if (!offset.isRunning) offset.snapTo(0f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = with(LocalDensity.current) { maxWidth.toPx() }
        val threshold = width * 0.22f
        Box(
            Modifier.fillMaxSize()
                .pointerInput(day) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dx ->
                            change.consume()
                            // Past today the drag only gives a little.
                            val resist = if (offset.value + dx < 0 && day >= today) 0.25f else 1f
                            scope.launch { offset.snapTo(offset.value + dx * resist) }
                        },
                        onDragCancel = { scope.launch { offset.animateTo(0f, tween(180)) } },
                        onDragEnd = {
                            val v = offset.value
                            val target = when {
                                v > threshold -> day.minusDays(1)
                                v < -threshold && day < today -> day.plusDays(1)
                                else -> null
                            }
                            scope.launch {
                                if (target == null) {
                                    offset.animateTo(0f, tween(180))
                                } else {
                                    val out = if (v > 0) width else -width
                                    offset.animateTo(out, tween(140))
                                    onDay(target)
                                    offset.snapTo(-out * 0.35f)
                                    offset.animateTo(0f, tween(200))
                                }
                            }
                        },
                    )
                }
                .graphicsLayer {
                    translationX = offset.value
                    alpha = 1f - (abs(offset.value) / width).coerceAtMost(0.6f)
                },
        ) { content() }
        AnimatedVisibility(
            day < today,
            Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
        ) { BackToToday { onDay(LocalDate.now()) } }
    }
}

@Composable
private fun BackToToday(onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 6.dp,
        modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Today, null, Modifier.size(18.dp))
            Text("Back to today", style = RidgeType.label)
        }
    }
}
