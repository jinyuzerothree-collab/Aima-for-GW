package com.watchbetter.aimawatch

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 全局状态：车辆库 + BLE 单例连接 + 命令结果流。
 * UI 层唯一数据源；协议层不变。
 */
class AimaAppState : Application() {
    val vehicles = mutableStateListOf<Vehicle>()
    val handler = Handler(Looper.getMainLooper())

    // BLE
    var client: AimaBleClient? = null
    var connState by mutableStateOf(AimaBleClient.STATE_DISCONNECTED)
    var statusMsg by mutableStateOf("就绪")
    var lastResult by mutableStateOf("")
    var connectedMac by mutableStateOf<String?>(null)
    val cmdListeners = mutableMapOf<String, (Int, Boolean, String) -> Unit>()

    // 当前聚焦车辆（驾驶页）
    var currentMac by mutableStateOf<String?>(null)

    // 驾驶页滑条与锁车状态（跨页面/重建保留，与车端查询同步）
    var powerOn by mutableStateOf(false)
    var locked by mutableStateOf(false)

    private var appCtx: Context? = null

    fun initBle(context: Context) {
        appCtx = context.applicationContext
        client = AimaBleHub.ensure(context)
        AimaBleHub.addListener(bleListener)
        // 立刻同步全局连接池当前态：若后台服务已连车，进驾驶页直接「已连接」无需重连
        connState = AimaBleHub.getState()
        statusMsg = AimaBleHub.lastMsg
        connectedMac = AimaBleHub.connectedMac()
    }

    fun detachBle() {
        AimaBleHub.removeListener(bleListener)
    }

    private val bleListener = object : AimaBleClient.Listener {
        override fun onState(state: Int, msg: String) {
            connState = state
            statusMsg = msg
            if (state == AimaBleClient.STATE_CONNECTED) {
                connectedMac = client?.connectedMac()
                lastResult = ""
                appCtx?.let { TileBleController.syncFromApp(it, connected = true) }
            } else if (state == AimaBleClient.STATE_DISCONNECTED) {
                connectedMac = null
                appCtx?.let { TileBleController.syncFromApp(it, connected = false) }
            }
        }

        override fun onCommandResult(commandId: Int, ok: Boolean, msg: String) {
            lastResult = if (ok) "✓ $msg" else "✗ $msg"
            cmdListeners.values.forEach { it(commandId, ok, msg) }
            cmdListeners.clear()
        }

        override fun onQueryStatus(json: String) {
            // 解析车端状态同步 UI，绝不把原始 JSON/时间戳透出到状态横幅
            runCatching {
                val o = org.json.JSONObject(json)
                val p = if (o.has("power")) o.optInt("power", 0) != 0 else null
                val l = if (o.has("lock")) o.optInt("lock", 0) != 0 else null
                val b = if (o.has("battery")) o.optInt("battery", -1).takeIf { it in 0..100 } else null
                if (p != null) powerOn = p
                if (l != null) locked = l
                appCtx?.let { TileBleController.syncFromApp(it, powerOn = p, locked = l, battery = b) }
            }
            cmdListeners.values.forEach { it(0, true, json) }
            cmdListeners.clear()
        }

        override fun onRssi(rssi: Int) {}
    }

    // ---------- 车辆库 ----------
    fun reload(context: Context) {
        vehicles.clear()
        vehicles.addAll(Garage.load(context))
        Garage.importLegacy(context, vehicles)
        if (vehicles.isNotEmpty()) Garage.save(context, vehicles)
    }

    fun currentVehicle(): Vehicle? =
        vehicles.firstOrNull { it.mac == currentMac }

    fun vehicleByMac(mac: String): Vehicle? =
        vehicles.firstOrNull { it.mac == mac }

    fun connect(context: Context, v: Vehicle) {
        initBle(context)
        lastResult = ""
        AimaBleHub.connectIfNeeded(context, v)
    }

    fun disconnect() {
        AimaBleHub.disconnect()
    }

    fun command(context: Context, cmd: Int, param: Int, onResult: ((Int, Boolean, String) -> Unit)? = null) {
        if (client?.getState() != AimaBleClient.STATE_CONNECTED) return
        when (cmd) {
            AimaProtocol.CMD_POWER -> TileBleController.syncFromApp(context, powerOn = param != 0)
            AimaProtocol.CMD_LOCK -> TileBleController.syncFromApp(context, locked = param != 0)
        }
        if (onResult != null) cmdListeners["c$cmd"] = onResult
        client?.command(cmd, param)
    }

    fun query(context: Context, onResult: ((Int, Boolean, String) -> Unit)? = null) {
        if (client?.getState() != AimaBleClient.STATE_CONNECTED) return
        if (onResult != null) cmdListeners["q"] = onResult
        client?.query()
    }

    /** 原版 autoSeeting：commandId 1=autolock 2=autopower 4=模式，下发前需要已连接 */
    fun autoSeeting(commandId: Int, commandParameter: Int) {
        if (client?.getState() != AimaBleClient.STATE_CONNECTED) return
        client?.autoSeeting(commandId, commandParameter)
    }

    /** 原版 autosensing：direction 1..4 / 5=总开关 */
    fun autosensing(commandId: Int, commandParameter: Int) {
        if (client?.getState() != AimaBleClient.STATE_CONNECTED) return
        client?.autosensing(commandId, commandParameter)
    }
}
