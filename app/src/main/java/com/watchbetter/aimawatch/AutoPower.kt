package com.watchbetter.aimawatch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextButton

/**
 * 自动上电 / 自动下电（原版 autoSeeting）：
 * - autolock（自动下电距离，type=1）：RSSI 低于阈值且静止 → 断电
 * - autopower（自动上电距离，type=2）：RSSI 高于阈值 → 上电
 * 两者下发 short 值（原版 short2byte(commandParameter)），值含义为感应距离档位。
 * 发送走 V2 帧 group=3 type=2。
 */
object AutoPowerHelper {

    /** 下发自动下电设置（autolock） */
    fun sendAutoLock(appState: AimaAppState, value: Int) {
        appState.autoSeeting(1, value)
    }

    /** 下发自动上电设置（autopower） */
    fun sendAutoPower(appState: AimaAppState, value: Int) {
        appState.autoSeeting(2, value)
    }

    /** 下发感应解锁方向开关（autosensing direction=5 总开关） */
    fun sendSensing(appState: AimaAppState, on: Boolean) {
        appState.autosensing(5, if (on) 1 else 0)
    }
}

/**
 * 自动上电/下电设置对话框：RSSI 步进 + 说明。
 */
@Composable
fun AutoPowerDialog(
    title: String,
    description: String,
    initial: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var value by remember { mutableIntStateOf(initial) }
    AlertDialog(
        visible = true,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(description, style = MaterialTheme.typography.bodySmall)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CompactButton(onClick = { value -= 5 }, modifier = Modifier.size(32.dp)) {
                        Text("−", style = MaterialTheme.typography.titleMedium)
                    }
                    Text("$value", style = MaterialTheme.typography.titleMedium)
                    CompactButton(onClick = { value += 5 }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null)
                    }
                }
                Text("(RSSI 阈值，越大越近才触发)", style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(value); onDismiss() }) { Text("下发") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
