package com.watchbetter.aimawatch

import android.app.Activity
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.app.AlertDialog

/** 钥匙导入 + 改名输入（系统对话框，保持原生样式） */
object KeyImportHelper {

    fun showImport(ctx: Context, appState: AimaAppState) {
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            hint = "{\"bluetoothName\":\"..\",\"bluetoothMac\":\"AA:BB:..\",\"bluetoothKey\":\"..\",\"userId\":\"..\",\"type\":\"2\",\"name\":\"雪糕的电动\"}"
        }
        AlertDialog.Builder(ctx)
            .setTitle("导入车辆（登录态）")
            .setMessage(
                "手机端提取（需 root）：\n" +
                "su -c 'tar -cf /data/local/tmp/a.tar /data/data/com.adb.useroperation/app_flutter'\n" +
                "adb pull 后在 adb_net_work_cache.hive 找 bluetoothKey / bluetoothMac / userId 拼 JSON（含 name 显示名）。\n\n" +
                "在下方粘贴整段 JSON："
            )
            .setView(input)
            .setPositiveButton("保存") { d, _ ->
                val json = input.text.toString()
                val v = runCatching { parseVehicleJson(json) }.getOrNull()
                if (v != null) {
                    Garage.upsert(ctx, appState.vehicles, v)
                    Garage.save(ctx, appState.vehicles)
                    d.dismiss()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    fun showRename(ctx: Context, v: Vehicle, appState: AimaAppState, onDone: () -> Unit) {
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "车辆显示名"
            setText(v.name)
            setSelection(v.name.length)
        }
        AlertDialog.Builder(ctx)
            .setTitle("车辆名称")
            .setView(input)
            .setPositiveButton("确定") { d, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    v.name = name
                    // 强制触发 Compose 重组：同位置替换对象
                    val idx = appState.vehicles.indexOfFirst { it.mac == v.mac }
                    if (idx >= 0) {
                        appState.vehicles[idx] = v.copy()
                    }
                    Garage.save(ctx, appState.vehicles)
                }
                d.dismiss()
                onDone()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun parseVehicleJson(json: String): Vehicle? {
        val v = Vehicle.fromJson(org.json.JSONObject(json))
        if (v.mac.isEmpty() || v.key.isEmpty()) throw IllegalArgumentException("mac/key missing")
        return v
    }
}
