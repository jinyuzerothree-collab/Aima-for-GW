package com.watchbetter.aimawatch

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text

/**
 * 首页：车辆列表（TransformingLazyColumn，滚动边缘自动缩放淡出）。
 * 每行 = 官方 Surface(cardShape) 扁胶囊：车名（自定义）+ 右侧箭头 → 驾驶页。
 */
@Composable
fun GarageScreen(
    appState: AimaAppState,
    onOpenVehicle: (String) -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()

    AppScaffold {
        ScreenScaffold(
                scrollState = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 2.dp, bottom = 2.dp)
            ) {
            TransformingLazyColumn(state = listState) {
                item {
                    Column(
                        horizontalAlignment = Alignment.Start,
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 0.dp, start = 8.dp)
                    ) {
                        Text("Aima for gw", style = MaterialTheme.typography.titleLarge)
                        Text(
                            when {
                                appState.vehicles.isEmpty() -> "未导入车辆钥匙"
                                appState.connState == AimaBleClient.STATE_CONNECTED -> "已连接"
                                else -> "共 ${appState.vehicles.size} 辆车"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
                if (appState.vehicles.isEmpty()) {
                    item {
                        Button(
                            onClick = { KeyImportHelper.showImport(ctx, appState) },
                            icon = { Icon(Icons.Default.Add, contentDescription = null) },
                            label = { Text("导入钥匙", style = MaterialTheme.typography.labelLarge) },
                            modifier = Modifier.fillMaxWidth().height(52.dp)
                        )
                    }
                } else {
                    items(appState.vehicles.size) { idx ->
                        val v = appState.vehicles[idx]
                        VehicleCard(v) { onOpenVehicle(v.mac) }
                    }
                }
            }
        }
    }
}

@Composable
private fun VehicleCard(v: Vehicle, onClick: () -> Unit) {
    // 官方 token 同款：cardShape 胶囊 + cardColors 容器色 + clickable，扁条刚好包住一行
    val shape = CardDefaults.shape
    val containerColor = CardDefaults.cardColors().containerColor
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(shape)
            .background(containerColor)
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp)
        ) {
            Text(
                v.name,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Start,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "进入",
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
