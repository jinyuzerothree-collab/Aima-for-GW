package com.watchbetter.aimawatch

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text

/**
 * 首页：车辆列表（TransformingLazyColumn）。
 * 卡片 = 官方胶囊条（车名居中，无箭头）；底部小齿轮 = 主页设置（导入钥匙/启用车辆）。
 */
@Composable
fun GarageScreen(
    appState: AimaAppState,
    onOpenVehicle: (String) -> Unit,
    onOpenHomeSettings: () -> Unit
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
                    // 标题+副标题：紧凑块，下移避开时间
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 0.dp)
                    ) {
                        Text("Aima  for gw", style = MaterialTheme.typography.titleLarge)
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
                            onClick = { AimaCloudApi.showLoginDialog(ctx, appState) },
                            icon = { Icon(Icons.Default.Add, contentDescription = null) },
                            label = { Text("免Root登录取钥匙", style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(46.dp)
                        )
                    }
                } else {
                    items(appState.vehicles.size) { idx ->
                        val v = appState.vehicles[idx]
                        VehicleCard(v) { onOpenVehicle(v.mac) }
                    }
                }
                item {
                    // 小齿轮：进入全局设置（小组件配色 / 免Root登录 / 手动导入 / 关于开发者）
                    Box(
                        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        IconButton(
                            onClick = onOpenHomeSettings,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = "全局设置",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VehicleCard(v: Vehicle, onClick: () -> Unit) {
    // 官方胶囊形 + 容器色：车名居中，无箭头，窄条刚好包住内容
    val shape = CardDefaults.shape
    val containerColor = CardDefaults.cardColors().containerColor
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 3.dp)
            .clip(shape)
            .background(containerColor)
            .clickable(onClick = onClick)
    ) {
        Text(
            v.name,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp)
        )
    }
}
