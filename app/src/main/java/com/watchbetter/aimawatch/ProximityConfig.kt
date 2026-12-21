package com.watchbetter.aimawatch

import android.bluetooth.le.ScanSettings
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 靠近自动解锁 / 上下电设置（每车独立存储）。
 * mode: 0=全天  1=定时（按周一~周日 7 天各自时段生效，非时段 0 功耗休眠）
 * scanStrength: 0=省电(8s/LOW_POWER)  1=均衡(4s/BALANCED)  2=灵敏(2s/LOW_LATENCY)
 * Slot.daysMask: 7 位掩码，bit0=周一 .. bit6=周日，默认 0b1111111（每天）
 * allDayOverrideDate: "yyyy-MM-dd"，若等于今日日期则仅今天全天扫描，次日 00:00 自动恢复按周定时
 */
data class ProximityConfig(
    var enabled: Boolean = false,
    var nearRssi: Int = -68,
    var farRssi: Int = -84,
    var intervalMs: Int = 4000,
    var scanStrength: Int = 1,
    var mode: Int = 0,
    var slots: MutableList<Slot> = mutableListOf(),
    var allDayOverrideDate: String = ""
) {
    fun isAllDayToday(): Boolean = allDayOverrideDate.isNotEmpty() && allDayOverrideDate == todayDateStr()
    data class Slot(
        var start: String,
        var end: String,
        var daysMask: Int = ALL_DAYS
    )

    fun effectiveIntervalMs(): Long = when (scanStrength) {
        0 -> 8000L
        2 -> 2000L
        else -> 4000L
    }

    fun effectiveScanMode(): Int = when (scanStrength) {
        0 -> ScanSettings.SCAN_MODE_LOW_POWER
        2 -> ScanSettings.SCAN_MODE_LOW_LATENCY
        else -> ScanSettings.SCAN_MODE_BALANCED
    }

    fun strengthLabel(): String = when (scanStrength) {
        0 -> "省电（8秒/次）"
        2 -> "灵敏（2秒/次）"
        else -> "均衡（4秒/次）"
    }

    fun save(ctx: Context, mac: String) {
        val arr = JSONArray()
        slots.forEach { s ->
            arr.put(
                JSONObject()
                    .put("start", s.start)
                    .put("end", s.end)
                    .put("daysMask", s.daysMask)
            )
        }
        JSONObject()
            .put("enabled", enabled)
            .put("nearRssi", nearRssi)
            .put("farRssi", farRssi)
            .put("intervalMs", effectiveIntervalMs().toInt())
            .put("scanStrength", scanStrength)
            .put("mode", mode)
            .put("slots", arr)
            .put("allDayOverrideDate", allDayOverrideDate)
            .let {
                ctx.getSharedPreferences("aima_watch", Context.MODE_PRIVATE)
                    .edit().putString("prox_$mac", it.toString()).apply()
            }
    }

    companion object {
        const val ALL_DAYS = 0b1111111
        const val WORKDAYS = 0b0011111
        const val WEEKEND = 0b1100000
        val DAY_NAMES = arrayOf("一", "二", "三", "四", "五", "六", "日")

        fun formatDays(mask: Int): String = when (mask and ALL_DAYS) {
            ALL_DAYS -> "每天"
            WORKDAYS -> "工作日（周一~周五）"
            0b0111111 -> "周一~周六"
            WEEKEND -> "周末（周六、周日）"
            0 -> "未选星期"
            else -> buildString {
                for (i in 0..6) {
                    if ((mask and (1 shl i)) != 0) {
                        if (isNotEmpty()) append(" ")
                        append("周").append(DAY_NAMES[i])
                    }
                }
            }
        }

        fun todayDateStr(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        fun todayBitIndex(cal: Calendar = Calendar.getInstance()): Int {
            return when (cal.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> 0
                Calendar.TUESDAY -> 1
                Calendar.WEDNESDAY -> 2
                Calendar.THURSDAY -> 3
                Calendar.FRIDAY -> 4
                Calendar.SATURDAY -> 5
                else -> 6 // SUNDAY
            }
        }

        fun load(ctx: Context, mac: String): ProximityConfig {
            val s = ctx.getSharedPreferences("aima_watch", Context.MODE_PRIVATE)
                .getString("prox_$mac", null) ?: return ProximityConfig()
            return try {
                val o = JSONObject(s)
                val cfg = ProximityConfig(
                    enabled = o.optBoolean("enabled", false),
                    nearRssi = o.optInt("nearRssi", -68),
                    farRssi = o.optInt("farRssi", -84),
                    intervalMs = o.optInt("intervalMs", 4000),
                    scanStrength = o.optInt("scanStrength", 1).coerceIn(0, 2),
                    mode = o.optInt("mode", 0),
                    allDayOverrideDate = o.optString("allDayOverrideDate", "")
                )
                val arr = o.optJSONArray("slots") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val so = arr.optJSONObject(i) ?: continue
                    cfg.slots.add(
                        Slot(
                            start = so.optString("start", "08:00"),
                            end = so.optString("end", "22:00"),
                            daysMask = so.optInt("daysMask", ALL_DAYS)
                        )
                    )
                }
                cfg
            } catch (e: Exception) {
                ProximityConfig()
            }
        }

        fun inActiveWindow(cfg: ProximityConfig, hhmm: String): Boolean {
            if (cfg.mode == 0) return true
            if (cfg.isAllDayToday()) return true
            if (cfg.slots.isEmpty()) return false
            val now = parseMinutes(hhmm)
            val todayMask = 1 shl todayBitIndex()
            return cfg.slots.any { s ->
                if ((s.daysMask and todayMask) == 0) return@any false
                val a = parseMinutes(s.start)
                val b = parseMinutes(s.end)
                if (a <= b) now in a..b else now >= a || now <= b
            }
        }

        /** 计算未来 7 天内下一次进入定时扫描窗口的毫秒时间戳（用于 AlarmManager 准点唤醒 Doze） */
        fun nextWindowStartMillis(cfg: ProximityConfig, nowMs: Long = System.currentTimeMillis()): Long? {
            if (cfg.mode == 0 || cfg.isAllDayToday() || cfg.slots.isEmpty()) return null
            var best: Long? = null
            for (dayOffset in 0..7) {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    add(Calendar.DAY_OF_YEAR, dayOffset)
                }
                val dayBit = 1 shl todayBitIndex(cal)
                for (s in cfg.slots) {
                    if ((s.daysMask and dayBit) == 0) continue
                    val p = s.start.split(":")
                    val h = p.getOrNull(0)?.toIntOrNull() ?: continue
                    val m = p.getOrNull(1)?.toIntOrNull() ?: continue
                    val target = (cal.clone() as Calendar).apply {
                        set(Calendar.HOUR_OF_DAY, h.coerceIn(0, 23))
                        set(Calendar.MINUTE, m.coerceIn(0, 59))
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    if (target > nowMs + 1000L && (best == null || target < best)) {
                        best = target
                    }
                }
                if (best != null) break
            }
            return best
        }

        private fun parseMinutes(hhmm: String): Int {
            val p = hhmm.split(":")
            if (p.size < 2) return 0
            return (p[0].toIntOrNull() ?: 0) * 60 + (p[1].toIntOrNull() ?: 0)
        }
    }
}
