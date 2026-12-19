package com.watchbetter.aimawatch

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalView

/**
 * 拦截横向滑动手势（用于驾驶页禁用 Wear OS 滑动返回）：
 * 在 Initial pass 上消费所有水平位移事件，使 SwipeToDismiss 收不到有效滑动。
 * 纵向滚动不受影响。
 */
fun Modifier.blockSwipeDismiss(): Modifier = composed {
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            var totalX = 0f
            var totalY = 0f
            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: break
                val delta: Offset = change.positionChange()
                totalX += kotlin.math.abs(delta.x)
                totalY += kotlin.math.abs(delta.y)
                // 水平滑动为主时，吃掉事件，滑动返回/其它横滑手势都拿不到
                if (totalX > totalY * 1.2f && totalX > 24f) {
                    change.consume()
                }
                if (!change.pressed) break
            }
        }
    }
}
