package com.watchbetter.aimawatch

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.io.File

/** 车辆照片：优先加载登录态自动下载的官方车型图，未下载则回退内置实车图 */
@Composable
fun VehiclePhoto(
    vehicle: Vehicle?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null
) {
    val customBmp = remember(vehicle?.photoUri) {
        val p = vehicle?.photoUri
        if (!p.isNullOrBlank() && File(p).exists()) {
            runCatching { BitmapFactory.decodeFile(p)?.asImageBitmap() }.getOrNull()
        } else null
    }
    if (customBmp != null) {
        Image(
            bitmap = customBmp,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier
        )
    } else {
        Image(
            painter = painterResource(R.drawable.ic_vehicle_user),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier
        )
    }
}

/** 驾驶页大图：支持自动加载云端下载的本车官图 */
@Composable
fun VehicleHero(vehicle: Vehicle? = null, modifier: Modifier = Modifier) {
    VehiclePhoto(vehicle = vehicle, modifier = modifier)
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
