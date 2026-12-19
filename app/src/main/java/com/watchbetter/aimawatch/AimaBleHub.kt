package com.watchbetter.aimawatch

import android.bluetooth.le.ScanSettings
import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 进程级唯一 BLE 连接池（MainActivity 与 ProximityService 共享同一条物理连接）：
 * - 后台 ProximityService 已连上车时，打开驾驶页秒显「已连接」，下车手动关车无需再次重连。
 * - 前台退后台不断开物理连接，由 ProximityService 无缝接管离开自动断电。
 */
object AimaBleHub {
    private var client: AimaBleClient? = null
    private val listeners = CopyOnWriteArraySet<AimaBleClient.Listener>()

    @Volatile var lastState: Int = AimaBleClient.STATE_DISCONNECTED
        private set
    @Volatile var lastMsg: String = "就绪"
        private set
    @Volatile var lastMac: String? = null
        private set

    private val fanout = object : AimaBleClient.Listener {
        override fun onState(state: Int, msg: String) {
            lastState = state
            lastMsg = msg
            lastMac = if (state == AimaBleClient.STATE_CONNECTED) client?.connectedMac() else null
            listeners.forEach { it.onState(state, msg) }
        }

        override fun onCommandResult(commandId: Int, ok: Boolean, msg: String) {
            listeners.forEach { it.onCommandResult(commandId, ok, msg) }
        }

        override fun onQueryStatus(json: String) {
            listeners.forEach { it.onQueryStatus(json) }
        }

        override fun onRssi(rssi: Int) {
            listeners.forEach { it.onRssi(rssi) }
        }
    }

    @Synchronized
    fun ensure(ctx: Context): AimaBleClient {
        return client ?: AimaBleClient(ctx.applicationContext, fanout).also { client = it }
    }

    fun addListener(l: AimaBleClient.Listener) {
        listeners.add(l)
    }

    fun removeListener(l: AimaBleClient.Listener) {
        listeners.remove(l)
    }

    fun getState(): Int = client?.getState() ?: AimaBleClient.STATE_DISCONNECTED
    fun connectedMac(): String? = client?.connectedMac()

    fun connectIfNeeded(
        ctx: Context,
        v: Vehicle,
        timeoutMs: Int = 8000,
        scanMode: Int = ScanSettings.SCAN_MODE_LOW_LATENCY
    ) {
        val c = ensure(ctx)
        if (c.getState() == AimaBleClient.STATE_CONNECTED && c.connectedMac().equals(v.mac, ignoreCase = true)) {
            c.query()
            return
        }
        if (c.getState() == AimaBleClient.STATE_CONNECTING) return
        c.scanAndConnect(v, timeoutMs, scanMode)
    }

    fun command(cmd: Int, param: Int) = client?.command(cmd, param)
    fun query() = client?.query()
    fun readRssi() = client?.readRssi()
    fun autoSeeting(commandId: Int, commandParameter: Int) = client?.autoSeeting(commandId, commandParameter)
    fun autosensing(direction: Int, onOff: Int) = client?.autosensing(direction, onOff)
    fun disconnect() = client?.disconnect()
}
