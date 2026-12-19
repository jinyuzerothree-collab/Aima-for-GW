package com.watchbetter.aimawatch

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard

/**
 * 全局设置页（从车库主页底部齿轮进入）：
 * 小组件配色 / 免 Root 登录取钥匙 / 手动导入钥匙 / 切换启用车辆 / 开发者详情。
 */
@Composable
fun HomeSettingsScreen(
    appState: AimaAppState,
    onOpenAbout: () -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    var tileTheme by remember { mutableStateOf(TileTheme.current(ctx)) }

    AppScaffold {
        ScreenScaffold(scrollState = listState) {
            TransformingLazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 24.dp, bottom = 40.dp, start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    ListHeader { Text("全局设置", style = MaterialTheme.typography.titleMedium) }
                }
                item {
                    TileThemeCard(
                        selected = tileTheme,
                        onSelect = { next ->
                            tileTheme = next
                            TileTheme.save(ctx, next)
                        }
                    )
                }
                item {
                    CompactSettingButton(Icons.Default.AccountCircle, "免Root登录取钥匙") {
                        AimaCloudApi.showLoginDialog(ctx, appState)
                    }
                }
                item {
                    CompactSettingButton(Icons.Default.Add, "手动导入钥匙") {
                        KeyImportHelper.showImport(ctx, appState)
                    }
                }
                if (appState.vehicles.size > 1) {
                    item {
                        CompactSettingButton(Icons.Default.Refresh, "切换启用的车辆") {
                            val list = appState.vehicles
                            val cur = appState.currentMac ?: list[0].mac
                            val idx = list.indexOfFirst { it.mac == cur }
                            val next = list[(idx + 1).mod(list.size)]
                            appState.currentMac = next.mac
                            ctx.getSharedPreferences(ProximityService.PREF, Context.MODE_PRIVATE)
                                .edit().putString("enabled_mac", next.mac).apply()
                            Toast.makeText(ctx, "已启用: ${next.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                item {
                    CompactSettingButton(Icons.Default.Info, "关于与开发者") {
                        onOpenAbout()
                    }
                }
            }
        }
    }
}

/**
 * 开发者详情页：展示软件图标、版本、开发者头像与酷安 ID、24 小时学习交流免责声明。
 */
@Composable
fun AboutScreen() {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val verName = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.5.0" }
            .getOrDefault("0.5.0")
    }

    AppScaffold {
        ScreenScaffold(scrollState = listState) {
            TransformingLazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 24.dp, bottom = 42.dp, start = 14.dp, end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 软件图标 + 名称 + 当前版本
                item {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    ) {
                        Image(
                            painter = painterResource(R.mipmap.ic_launcher),
                            contentDescription = "Aima  for gw",
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "Aima  for gw",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "v$verName",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // 开发者头像 + 酷安名片
                item {
                    TitleCard(
                        onClick = {},
                        modifier = Modifier.fillMaxWidth(),
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            ) {
                                Image(
                                    painter = painterResource(R.drawable.ic_dev_avatar),
                                    contentDescription = "开发者头像",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                )
                                Column {
                                    Text(
                                        text = "开发者",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "酷安 @雪糕 Ovo",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    )
                }

                // 免责声明
                item {
                    TitleCard(
                        onClick = {},
                        modifier = Modifier.fillMaxWidth(),
                        title = {
                            Text(
                                text = "仅学习交流\n请在下载后 24 小时内删除",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            )
                        }
                    )
                }
            }
        }
    }
}

/**
 * 单车设置页（从驾驶页底部小圆齿轮进入）：
 * 仅保留本车设置：改名 / 靠近自动解锁 / 删除此车；行高紧凑为 46dp。
 */
@Composable
fun SettingsScreen(
    appState: AimaAppState,
    mac: String,
    onOpenProximity: () -> Unit
) {
    val ctx = LocalContext.current
    val vehicle = appState.vehicleByMac(mac)
    val listState = rememberTransformingLazyColumnState()

    AppScaffold {
        ScreenScaffold(scrollState = listState) {
            TransformingLazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 24.dp, bottom = 36.dp, start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    ListHeader { Text("车辆设置", style = MaterialTheme.typography.titleMedium) }
                }
                item {
                    CompactSettingButton(Icons.Default.Edit, "修改车名") {
                        if (vehicle != null) {
                            KeyImportHelper.showRename(ctx, vehicle, appState) { }
                        }
                    }
                }
                item {
                    CompactSettingButton(Icons.Default.LocationOn, "靠近自动解锁") {
                        onOpenProximity()
                    }
                }
                item {
                    CompactSettingButton(Icons.Default.Delete, "删除此车", destructive = true) {
                        vehicle?.let { Garage.remove(ctx, appState.vehicles, it.mac) }
                        appState.disconnect()
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSettingButton(
    icon: ImageVector,
    label: String,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (destructive) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surfaceContainer,
            contentColor = if (destructive) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onSurface
        ),
        icon = {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        },
        label = {
            Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
    )
}

@Composable
private fun TileThemeCard(
    selected: TileTheme,
    onSelect: (TileTheme) -> Unit
) {
    TitleCard(
        onClick = {
            val all = TileTheme.entries
            val next = all[(all.indexOf(selected) + 1) % all.size]
            onSelect(next)
        },
        modifier = Modifier.fillMaxWidth(),
        title = {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Favorite, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        "小组件配色 · ${selected.label}",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TileTheme.entries.forEach { t ->
                        val isSel = t == selected
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(t.swatchColor))
                                .then(
                                    if (isSel) Modifier.border(2.dp, Color.White, CircleShape)
                                    else Modifier.border(1.dp, Color(0x55FFFFFF), CircleShape)
                                )
                                .clickable { onSelect(t) }
                        )
                    }
                }
            }
        }
    )
}
