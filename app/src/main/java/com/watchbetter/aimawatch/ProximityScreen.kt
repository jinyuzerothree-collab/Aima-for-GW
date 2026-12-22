package com.watchbetter.aimawatch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton
import androidx.wear.compose.material3.TimePicker
import androidx.wear.compose.material3.TimePickerType
import androidx.wear.compose.material3.TitleCard
import java.time.LocalTime

/**
 * 靠近自动上电 / 离开自动断电设置：
 * - 总开关 + 搜寻时段（支持一周 7 天独立排程 + 三星闹钟同款旋转表圈滚轮时间选择器）
 * - 三档搜寻强度（省电/均衡/灵敏）+ 动作开关 + 触发距离
 */
@Composable
fun ProximityScreen(appState: AimaAppState, mac: String) {
    val ctx = LocalContext.current
    appState.vehicleByMac(mac) ?: return
    val cfg = remember(mac) { ProximityConfig.load(ctx, mac) }
    var enabled by remember { mutableStateOf(cfg.enabled) }
    var showBatteryWarn by remember { mutableStateOf(false) }
    var showSlotList by remember { mutableStateOf(false) }
    var showWheelWizard by remember { mutableStateOf(false) }
    var mode by remember { mutableIntStateOf(cfg.mode) }
    var allDayToday by remember { mutableStateOf(cfg.isAllDayToday()) }
    var scanStrength by remember { mutableIntStateOf(cfg.scanStrength) }
    var nearRssi by remember { mutableIntStateOf(cfg.nearRssi) }
    var revision by remember { mutableIntStateOf(0) }
    val listState = rememberTransformingLazyColumnState()

    fun persist() {
        cfg.enabled = enabled
        cfg.mode = mode
        cfg.allDayOverrideDate = if (allDayToday) ProximityConfig.todayDateStr() else ""
        cfg.scanStrength = scanStrength
        cfg.nearRssi = nearRssi
        cfg.farRssi = nearRssi - 16
        cfg.save(ctx, mac)
        val svc = android.content.Intent(ctx, ProximityService::class.java)
        if (enabled) {
            svc.action = ProximityService.ACTION_START
            svc.putExtra(ProximityService.ACTION_MAC, mac)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc)
            else ctx.startService(svc)
        } else {
            svc.action = ProximityService.ACTION_STOP
            ctx.startService(svc)
        }
        revision++
    }

    // 全屏三星闹钟风格滚轮时段向导（优先级最高，彻底取代拥挤弹窗）
    if (showWheelWizard) {
        RotarySlotWizard(
            onCancel = { showWheelWizard = false },
            onSave = { startStr, endStr, daysMask ->
                cfg.slots.add(ProximityConfig.Slot(startStr, endStr, daysMask))
                mode = 1
                persist()
                showWheelWizard = false
            }
        )
        return
    }

    // 全屏时段列表管理页（可按周 7 天查看与增删多时段）
    if (showSlotList) {
        @Suppress("UNUSED_EXPRESSION")
        revision
        SlotScheduleScreen(
            mode = mode,
            slots = cfg.slots.toList(),
            onSetAllDay = {
                mode = 0
                persist()
            },
            onSetTimed = {
                mode = 1
                persist()
            },
            onAddSlot = { showWheelWizard = true },
            onDeleteSlot = { idx ->
                if (idx in cfg.slots.indices) {
                    cfg.slots.removeAt(idx)
                    persist()
                }
            },
            onDone = { showSlotList = false }
        )
        return
    }

    AppScaffold {
        ScreenScaffold(scrollState = listState) {
            TransformingLazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 28.dp, bottom = 44.dp, start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    ListHeader { Text("靠近感应", style = MaterialTheme.typography.titleMedium) }
                }
                item {
                    SwitchButton(
                        checked = enabled,
                        onCheckedChange = {
                            if (it) showBatteryWarn = true
                            else { enabled = false; persist() }
                        },
                        label = { Text("开启感应") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (enabled) {
                    item {
                        @Suppress("UNUSED_EXPRESSION")
                        revision
                        TitleCard(
                            onClick = { showSlotList = true },
                            modifier = Modifier.fillMaxWidth(),
                            title = {
                                Column {
                                    Text("每周搜寻时段", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        when {
                                            mode == 0 -> "全天 24 小时生效"
                                            allDayToday -> "今日临时全天生效 · 次日恢复定时"
                                            cfg.slots.isEmpty() -> "定时（点此滚轮添加）"
                                            else -> "已配 ${cfg.slots.size} 个时段 · 点此管理"
                                        },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        )
                    }

                    if (mode == 1) {
                        item {
                            SwitchButton(
                                checked = allDayToday,
                                onCheckedChange = {
                                    allDayToday = it
                                    persist()
                                },
                                label = { Text("仅今日全天扫描") },
                                secondaryLabel = {
                                    Text(
                                        if (allDayToday) "今日有效，次日0点自动恢复定时"
                                        else "临时出门一键开启，不改原有排程"
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    item {
                        cfg.scanStrength = scanStrength
                        TitleCard(
                            onClick = {
                                scanStrength = (scanStrength + 1) % 3
                                persist()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            title = {
                                Column {
                                    Text("搜寻强度（点按切换）", style = MaterialTheme.typography.titleSmall)
                                    Text(cfg.strengthLabel(), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        )
                    }

                    item {
                        var doPowerOn by remember {
                            mutableStateOf(
                                ctx.getSharedPreferences(ProximityService.PREF, android.content.Context.MODE_PRIVATE)
                                    .getBoolean("prox_do_power_on", true)
                            )
                        }
                        SwitchButton(
                            checked = doPowerOn,
                            onCheckedChange = {
                                doPowerOn = it
                                ctx.getSharedPreferences(ProximityService.PREF, android.content.Context.MODE_PRIVATE)
                                    .edit().putBoolean("prox_do_power_on", it).apply()
                            },
                            label = { Text("靠近自动上电") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    item {
                        var doPowerOff by remember {
                            mutableStateOf(
                                ctx.getSharedPreferences(ProximityService.PREF, android.content.Context.MODE_PRIVATE)
                                    .getBoolean("prox_do_power_off", true)
                            )
                        }
                        SwitchButton(
                            checked = doPowerOff,
                            onCheckedChange = {
                                doPowerOff = it
                                ctx.getSharedPreferences(ProximityService.PREF, android.content.Context.MODE_PRIVATE)
                                    .edit().putBoolean("prox_do_power_off", it).apply()
                            },
                            label = { Text("离开自动断电") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    item {
                        TitleCard(
                            onClick = {},
                            modifier = Modifier.fillMaxWidth(),
                            title = {
                                Column {
                                    Text("触发距离（越近越大）", style = MaterialTheme.typography.titleSmall)
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                                .clickable { nearRssi = (nearRssi - 5).coerceAtLeast(-85); persist() }
                                        ) {
                                            Text(
                                                "−",
                                                fontSize = 22.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                        Text("$nearRssi dBm", style = MaterialTheme.typography.titleMedium)
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                                .clickable { nearRssi = (nearRssi + 5).coerceAtMost(-35); persist() }
                                        ) {
                                            Text(
                                                "+",
                                                fontSize = 22.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    AlertDialog(
        visible = showBatteryWarn,
        onDismissRequest = { showBatteryWarn = false },
        title = { Text("开启靠近感应") },
        text = { Text("使用芯片硬件过滤 + 广播预筛选，可全天挂机或按周一至周日分时段排程。") },
        confirmButton = {
            Button(onClick = {
                enabled = true
                persist()
                showBatteryWarn = false
            }) { Text("开启") }
        },
        dismissButton = {
            TextButton(onClick = { showBatteryWarn = false }) { Text("取消") }
        }
    )
}

/** 每周 7 天独立排程列表页 */
@Composable
private fun SlotScheduleScreen(
    mode: Int,
    slots: List<ProximityConfig.Slot>,
    onSetAllDay: () -> Unit,
    onSetTimed: () -> Unit,
    onAddSlot: () -> Unit,
    onDeleteSlot: (Int) -> Unit,
    onDone: () -> Unit
) {
    val listState = rememberTransformingLazyColumnState()
    AppScaffold {
        ScreenScaffold(scrollState = listState) {
            TransformingLazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 26.dp, bottom = 40.dp, start = 12.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    ListHeader { Text("每周搜寻时段", style = MaterialTheme.typography.titleMedium) }
                }
                item {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = onSetAllDay,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (mode == 0) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = if (mode == 0) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface
                            ),
                            label = {
                                Text(
                                    "全天",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (mode == 0) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            modifier = Modifier.weight(1f).height(42.dp)
                        )
                        Button(
                            onClick = onSetTimed,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (mode == 1) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = if (mode == 1) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface
                            ),
                            label = {
                                Text(
                                    "按周定时",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (mode == 1) FontWeight.Bold else FontWeight.Medium
                                )
                            },
                            modifier = Modifier.weight(1f).height(42.dp)
                        )
                    }
                }
                if (mode == 1) {
                    if (slots.isEmpty()) {
                        item {
                            Text(
                                "暂无时段，点下方用滚轮添加",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    } else {
                        items(slots.size) { idx ->
                            val s = slots[idx]
                            TitleCard(
                                onClick = {},
                                modifier = Modifier.fillMaxWidth(),
                                title = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${s.start} - ${s.end}", style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                ProximityConfig.formatDays(s.daysMask),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteSlot(idx) },
                                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                                            ),
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "删除",
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            )
                        }
                    }
                    item {
                        Button(
                            onClick = onAddSlot,
                            icon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            label = { Text("滚轮添加时段", style = MaterialTheme.typography.labelMedium) },
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        )
                    }
                }
                item {
                    TextButton(
                        onClick = onDone,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("返回") }
                }
            }
        }
    }
}

/**
 * 三星闹钟同款旋转滚轮时段向导（原生 Wear M3 PickerGroup + 表圈/旋转表冠支持）：
 * Step 0: 开始时间 HH : MM 滚轮
 * Step 1: 结束时间 HH : MM 滚轮
 * Step 2: 周一~周日 7 天独立多选
 */
@Composable
private fun RotarySlotWizard(
    onCancel: () -> Unit,
    onSave: (String, String, Int) -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    var startHour by remember { mutableIntStateOf(7) }
    var startMin by remember { mutableIntStateOf(30) }
    var endHour by remember { mutableIntStateOf(9) }
    var endMin by remember { mutableIntStateOf(0) }
    var daysMask by remember { mutableIntStateOf(0) }

    when (step) {
        0 -> RotaryTimeWheelStep(
            title = "开始时间",
            initialHour = startHour,
            initialMin = startMin,
            confirmLabel = "下一步",
            onBack = onCancel,
            onConfirm = { h, m ->
                startHour = h
                startMin = m
                step = 1
            }
        )
        1 -> RotaryTimeWheelStep(
            title = "结束时间",
            initialHour = endHour,
            initialMin = endMin,
            confirmLabel = "选星期",
            onBack = { step = 0 },
            onConfirm = { h, m ->
                endHour = h
                endMin = m
                step = 2
            }
        )
        else -> WeekdaySelectorStep(
            summary = "%02d:%02d - %02d:%02d".format(startHour, startMin, endHour, endMin),
            mask = daysMask,
            onMaskChange = { daysMask = it },
            onBack = { step = 1 },
            onSave = {
                val safeMask = if (daysMask == 0) ProximityConfig.ALL_DAYS else daysMask
                onSave(
                    "%02d:%02d".format(startHour, startMin),
                    "%02d:%02d".format(endHour, endMin),
                    safeMask
                )
            }
        )
    }
}

@Composable
private fun RotaryTimeWheelStep(
    title: String,
    initialHour: Int,
    initialMin: Int,
    confirmLabel: String,
    onBack: () -> Unit,
    onConfirm: (Int, Int) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 谷歌 Wear OS Material 3 原生时间滚轮（纯黑透明底、大字顺滑滑动、原生表圈支持）
        TimePicker(
            onTimePicked = { picked -> onConfirm(picked.hour, picked.minute) },
            initialTime = LocalTime.of(initialHour.coerceIn(0, 23), initialMin.coerceIn(0, 59)),
            timePickerType = TimePickerType.HoursMinutes24H,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 10.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
        )
    }
}

/** 周一至周日 7 天独立选择器 */
@Composable
private fun WeekdaySelectorStep(
    summary: String,
    mask: Int,
    onMaskChange: (Int) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(top = 16.dp, bottom = 14.dp, start = 14.dp, end = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("选择生效星期", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (mask == 0) "$summary · 未选(默认每天)"
                    else "$summary · ${ProximityConfig.formatDays(mask)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
            }

            // 第一排：周一 ~ 周四
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 0..3) {
                        DayCircle(ProximityConfig.DAY_NAMES[i], (mask and (1 shl i)) != 0) {
                            onMaskChange(mask xor (1 shl i))
                        }
                    }
                }
                // 第二排：周五 ~ 周日
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (i in 4..6) {
                        DayCircle(ProximityConfig.DAY_NAMES[i], (mask and (1 shl i)) != 0) {
                            onMaskChange(mask xor (1 shl i))
                        }
                    }
                }
                // 快捷预设
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QuickDayChip("每天", mask == ProximityConfig.ALL_DAYS) { onMaskChange(ProximityConfig.ALL_DAYS) }
                    QuickDayChip("工作日", mask == ProximityConfig.WORKDAYS) { onMaskChange(ProximityConfig.WORKDAYS) }
                    QuickDayChip("周末", mask == ProximityConfig.WEEKEND) { onMaskChange(ProximityConfig.WEEKEND) }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onBack) { Text("上一步") }
                Button(
                    onClick = onSave,
                    icon = { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("保存", style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.height(38.dp)
                )
            }
        }
    }
}

@Composable
private fun DayCircle(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainer
            )
            .then(
                if (!selected) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                else Modifier
            )
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun QuickDayChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainer
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurface
        )
    }
}
