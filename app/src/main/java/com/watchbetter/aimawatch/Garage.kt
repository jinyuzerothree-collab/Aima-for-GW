package com.watchbetter.aimawatch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 车辆条目：钥匙四元组（来自爱玛出行手机端）+ 手表端自定义显示名 + 功能开关。
 * 存储为 JSON 数组（支持多车），协议层零改动。
 */
data class Vehicle(
    var id: String,            // = mac（天然唯一）
    var name: String,          // 首页展示名，可自定义（如"雪糕的电动"）
    var mac: String,
    var key: String,           // bluetoothKey
    var userId: String,
    var type: String,          // "1"一代 "2"二代 "3"三代绑定
    var hasSeat: Boolean = true,      // 支持开座垫
    var hasQuery: Boolean = true,     // 支持查询状态
    var photoUri: String? = null      // 自定义车辆照片（为空用内置默认车图）
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("bluetoothMac", mac)
        put("bluetoothKey", key); put("userId", userId); put("type", type)
        put("hasSeat", hasSeat); put("hasQuery", hasQuery)
        if (photoUri != null) put("photoUri", photoUri)
    }

    companion object {
        fun fromJson(o: JSONObject): Vehicle = Vehicle(
            id = o.optString("id", o.optString("bluetoothMac", "")).uppercase(),
            name = o.optString("name", "我的车辆"),
            mac = o.optString("bluetoothMac", o.optString("mac", "")).uppercase(),
            key = o.optString("bluetoothKey", o.optString("key", "")),
            userId = o.optString("userId", o.optString("uuid", "")),
            type = o.optString("type", "2"),
            hasSeat = o.optBoolean("hasSeat", true),
            hasQuery = o.optBoolean("hasQuery", true),
            photoUri = if (o.has("photoUri")) o.optString("photoUri") else null
        )
    }
}

object Garage {
    private const val FILE = "garage.json"

    fun load(ctx: Context): MutableList<Vehicle> {
        val out = mutableListOf<Vehicle>()
        val f = File(ctx.filesDir, FILE)
        try {
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    val v = Vehicle.fromJson(arr.optJSONObject(i) ?: continue)
                    if (v.mac.isNotEmpty() && v.key.isNotEmpty()) out.add(v)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun save(ctx: Context, list: List<Vehicle>) {
        try {
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            File(ctx.filesDir, FILE).writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    /** 从旧版单钥匙 vehicle.json / /sdcard 导入（兼容迁移） */
    fun importLegacy(ctx: Context, list: MutableList<Vehicle>): Boolean {
        for (f in listOf(File("/sdcard/aima_watch/vehicle.json"), File(ctx.filesDir, "vehicle.json"))) {
            try {
                if (f.exists()) {
                    val v = Vehicle.fromJson(JSONObject(f.readText()))
                    if (v.mac.isNotEmpty() && v.key.isNotEmpty() && list.none { it.mac == v.mac }) {
                        list.add(v)
                        return true
                    }
                }
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun upsert(ctx: Context, list: MutableList<Vehicle>, v: Vehicle) {
        val idx = list.indexOfFirst { it.mac == v.mac }
        if (idx >= 0) list[idx] = v else list.add(v)
        save(ctx, list)
    }

    fun remove(ctx: Context, list: MutableList<Vehicle>, mac: String) {
        list.removeAll { it.mac == mac }
        save(ctx, list)
    }
}
