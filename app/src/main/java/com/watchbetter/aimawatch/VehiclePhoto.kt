package com.watchbetter.aimawatch

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** 车辆照片：用户实车图（Virtag），不含默认车图的场景用 photo 兜底 */
@Composable
fun VehiclePhoto(
    vehicle: Vehicle?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    Image(
        painter = painterResource(R.drawable.ic_vehicle_user),
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = modifier
    )
}

/** 驾驶页大图：实车照片 */
@Composable
fun VehicleHero(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.ic_vehicle_user),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier
    )
}

/** 原版图标（爱玛官方 PNG） */
@Composable
fun OrigIcon(resId: Int, size: Int, modifier: Modifier = Modifier, alpha: Float = 1f) {
    Image(
        painter = painterResource(resId),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size.dp).alpha(alpha)
    )
}
