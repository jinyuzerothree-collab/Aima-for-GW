package com.watchbetter.aimawatch

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

/**
 * 电源控制（Wear OS Material 3 风格）：
 * - 未上电：胶囊滑轨，右滑到底触发上电（防误触）
 * - 已上电：官方 M3 胶囊 Button，点击直接断电
 */
@Composable
fun PowerSlideControl(
    powerOn: Boolean,
    onPowerOn: () -> Unit,
    onPowerOff: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (powerOn) {
        Button(
            onClick = onPowerOff,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            icon = {
                Icon(
                    painter = painterResource(R.drawable.ic_orig_power),
                    contentDescription = "断电",
                    modifier = Modifier.size(20.dp)
                )
            },
            label = {
                Text("点击断电", style = MaterialTheme.typography.titleSmall)
            },
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .height(46.dp)
        )
        return
    }

    var dragFraction by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val animated by animateFloatAsState(
        targetValue = if (dragging) dragFraction else 0f,
        animationSpec = tween(160),
        label = "slide"
    )

    val trackColor = MaterialTheme.colorScheme.surfaceContainer
    val fillColor = MaterialTheme.colorScheme.primaryContainer
    val handleColor = MaterialTheme.colorScheme.primary
    val iconColor = MaterialTheme.colorScheme.onPrimary
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(46.dp)
            .clip(RoundedCornerShape(50))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val trackWidth = (size.width - size.height).toFloat().coerceAtLeast(1f)
                    val startX = down.position.x
                    var committed = false
                    dragFraction = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) {
                            val reached = committed && dragFraction >= 0.75f
                            dragging = false
                            dragFraction = 0f
                            if (reached) onPowerOn()
                            break
                        }
                        val dx = change.position.x - startX
                        val dy = kotlin.math.abs(change.position.y - down.position.y)
                        if (!committed && dx > 12f && dx > dy * 1.2f) {
                            committed = true
                            dragging = true
                        }
                        if (committed) {
                            change.consume()
                            dragFraction = (dx / trackWidth).coerceIn(0f, 1f)
                        }
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val h = size.height
            val r = h / 2f
            // 胶囊轨道
            drawRoundRect(
                color = trackColor,
                cornerRadius = CornerRadius(r, r),
                size = size
            )
            // 滑动进度填充
            val handleR = h * 0.41f
            val maxTravel = (size.width - 2f * handleR - 6f).coerceAtLeast(1f)
            val cx = handleR + 3f + maxTravel * animated
            if (animated > 0.02f) {
                drawRoundRect(
                    color = fillColor,
                    cornerRadius = CornerRadius(r, r),
                    size = Size(cx + handleR + 3f, h)
                )
            }
            // 圆形电源把手
            drawCircle(
                color = handleColor,
                radius = handleR,
                center = Offset(cx, r)
            )
            // 把手内电源符号
            val stroke = handleR * 0.14f
            val ir = handleR * 0.45f
            drawArc(
                color = iconColor,
                startAngle = -55f,
                sweepAngle = 290f,
                useCenter = false,
                topLeft = Offset(cx - ir, r - ir),
                size = Size(ir * 2f, ir * 2f),
                style = Stroke(stroke)
            )
            drawLine(
                color = iconColor,
                start = Offset(cx, r - ir - stroke * 0.8f),
                end = Offset(cx, r - ir * 0.15f),
                strokeWidth = stroke
            )
        }
        Text(
            text = "右滑上电 ›",
            style = MaterialTheme.typography.labelMedium,
            color = labelColor.copy(alpha = (1f - animated * 1.6f).coerceIn(0f, 1f)),
            modifier = Modifier.padding(start = 28.dp)
        )
    }
}
