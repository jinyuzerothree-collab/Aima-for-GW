package com.watchbetter.aimawatch

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay

/**
 * 驾驶页（Wear OS Material 3 原生布局）：
 * - 首屏：居中车名 + 实车图 + 连接状态动态胶囊横幅（点击可手动重连）
 * - 下滑：右滑上电 / 已上电点击断电 + 设防(锁)/寻车(喇叭)双圆形按钮
 * - 底部：官方 EdgeButton（贴圆屏底部弧形）进入车辆设置
 * - 所有按钮点击（含未连接提示）统一联动连接状态横幅反馈
 */
@Composable
fun RideScreen(
    appState: AimaAppState,
    mac: String,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val vehicle = appState.vehicleByMac(mac)
    val listState = rememberTransformingLazyColumnState()

    var ringing by remember { mutableStateOf(false) }
    var feedbackText by remember { mutableStateOf<String?>(null) }
    var feedbackSeq by remember { mutableIntStateOf(0) }

    fun triggerFeedback(msg: String) {
        feedbackText = msg
        feedbackSeq++
    }

    // 连接成功瞬间清掉之前残留的“未连接”等提示，防止拼出“已连接 · 未连接”
    LaunchedEffect(appState.connState) {
        if (appState.connState == AimaBleClient.STATE_CONNECTED) {
            feedbackText = null
        }
    }

    // 动作反馈 2s 后淡回常驻状态
    LaunchedEffect(feedbackSeq) {
        if (feedbackText != null) {
            delay(2000)
            feedbackText = null
        }
    }

    // 车端命令回包同步到状态横幅（忽略原始 JSON/空串）
    LaunchedEffect(appState.lastResult) {
        val raw = appState.lastResult.trim()
        if (raw.isNotEmpty() && !raw.startsWith("{")) {
            val clean = raw.removePrefix("✓ ").removePrefix("✗ ")
            if (clean != "成功") triggerFeedback(clean)
        }
    }

    // 响铃声波动画 2s 自动复位
    LaunchedEffect(ringing) {
        if (ringing) {
            delay(2000)
            ringing = false
        }
    }

    // 进入页面自动搜索并连接
    LaunchedEffect(mac) {
        appState.currentMac = mac
        val v = appState.vehicleByMac(mac)
        if (v != null && appState.connState == AimaBleClient.STATE_DISCONNECTED) {
            appState.connect(ctx, v)
        }
    }

    val isConnected = appState.connState == AimaBleClient.STATE_CONNECTED

    AppScaffold {
        ScreenScaffold(
            scrollState = listState,
            contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp)
        ) {
            TransformingLazyColumn(state = listState) {
                // ---- 首屏：标题 + 实车图 + 连接状态横幅（占满首屏，操作区自然下移） ----
                item {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(186.dp)
                            .padding(top = 18.dp, bottom = 12.dp)
                    ) {
                        Text(
                            text = vehicle?.name ?: "车辆",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            maxLines = 1
                        )
                        Spacer(Modifier.height(8.dp))
                        VehicleHero(
                            vehicle = vehicle,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(86.dp)
                                .padding(horizontal = 24.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        ConnectionBanner(
                            connState = appState.connState,
                            statusMsg = appState.statusMsg,
                            locked = appState.locked,
                            ringing = ringing,
                            powerOn = appState.powerOn,
                            feedbackText = feedbackText,
                            onTapReconnect = {
                                if (!isConnected && vehicle != null) {
                                    appState.connect(ctx, vehicle)
                                    triggerFeedback("重新搜索车辆")
                                }
                            }
                        )
                    }
                }

                // ---- 下滑操作区：右滑上电 / 点击断电 ----
                item {
                    PowerSlideControl(
                        powerOn = appState.powerOn,
                        onPowerOn = {
                            if (isConnected) {
                                appState.powerOn = true
                                appState.locked = false
                                appState.command(ctx, AimaProtocol.CMD_POWER, 1)
                                triggerFeedback("已上电")
                            } else {
                                triggerFeedback("请先连接车辆")
                            }
                        },
                        onPowerOff = {
                            if (isConnected) {
                                appState.powerOn = false
                                appState.command(ctx, AimaProtocol.CMD_POWER, 0)
                                triggerFeedback("已断电")
                            } else {
                                appState.powerOn = false
                                triggerFeedback("请先连接车辆")
                            }
                        },
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }

                // ---- 设防（上锁/解锁） + 鸣笛寻车 ----
                item {
                    val bellPulse = rememberInfiniteTransition(label = "bell")
                    val pulseAlpha by bellPulse.animateFloat(
                        initialValue = 0.35f,
                        targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(450),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "pulse"
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 6.dp)
                    ) {
                        // 设防 / 撤防按钮
                        IconButton(
                            onClick = {
                                if (isConnected) {
                                    val nextLock = !appState.locked
                                    appState.locked = nextLock
                                    appState.command(ctx, AimaProtocol.CMD_LOCK, if (nextLock) 1 else 0)
                                    triggerFeedback(if (nextLock) "已上锁" else "已解锁")
                                } else {
                                    triggerFeedback("请先连接车辆")
                                }
                            },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = if (appState.locked) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = if (appState.locked) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.size(54.dp)
                        ) {
                            OrigIcon(
                                resId = if (appState.locked) R.drawable.ic_orig_lock else R.drawable.ic_orig_unlock,
                                size = 28
                            )
                        }

                        // 鸣笛寻车按钮
                        IconButton(
                            onClick = {
                                if (isConnected) {
                                    ringing = true
                                    appState.command(ctx, AimaProtocol.CMD_BEEP, 1)
                                    triggerFeedback("响铃中")
                                } else {
                                    triggerFeedback("未连接，无法寻车")
                                }
                            },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = if (ringing) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = if (ringing) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.size(54.dp)
                        ) {
                            OrigIcon(
                                resId = R.drawable.ic_orig_bell,
                                size = 28,
                                alpha = if (ringing) pulseAlpha else 1f
                            )
                        }
                    }
                }

                // ---- 底部居中紧凑圆形设置按钮（与设防/寻车视觉统一，不再用突兀长条） ----
                item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 14.dp)
                    ) {
                        IconButton(
                            onClick = onOpenSettings,
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier.size(42.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "车辆设置",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 动态胶囊状态横幅：随内容平滑变长，展示连接状态 + 动作反馈（已上锁/响铃中/已上电等）。
 * 配色完全走 Wear Material 3 语义色。
 */
@Composable
private fun ConnectionBanner(
    connState: Int,
    statusMsg: String,
    locked: Boolean,
    ringing: Boolean,
    powerOn: Boolean,
    feedbackText: String?,
    onTapReconnect: () -> Unit
) {
    val label = when {
        feedbackText != null -> feedbackText
        connState == AimaBleClient.STATE_CONNECTED -> when {
            ringing -> "响铃中"
            powerOn -> "已连接 · 已上电"
            locked -> "已连接 · 已设防"
            else -> "已连接"
        }
        connState == AimaBleClient.STATE_CONNECTING -> statusMsg.ifEmpty { "连接中" }
        else -> "未连接 · 点此重连"
    }

    val (bg, fg) = when {
        connState == AimaBleClient.STATE_CONNECTED ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        feedbackText != null ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else ->
            MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .animateContentSize()
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onTapReconnect)
            .padding(horizontal = 14.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1
        )
    }
}
