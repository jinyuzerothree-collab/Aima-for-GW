package com.watchbetter.aimawatch

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全天候超低功耗靠近自动上电 / 离开自动断电前台服务（v0.4.16）：
 * 1. 未连车态（全天 98% 时间）：0 WakeLock、无高频轮询，仅靠蓝牙芯片硬件 MAC 过滤扫描；
 *    直接用广播包自带的 result.rssi 预过滤（< nearRssi - 4 绝不发起连接），彻底杜绝室内隔墙偷电。
 * 2. 靠近上电态：走到车旁 ~2m 硬件唤醒秒连并自动上电，仅在骑行/已上电期间按需持 PARTIAL_WAKE_LOCK 监测走远。
 * 3. 离开断电态：连续 2 次读到 rssi <= farRssi 才触发「先断电 → 350ms 上锁」（防骑行抖动误断），
 *    完成后 2.5s 立刻断连释放 WakeLock + 15s 冷却，瞬间回归芯片级休眠。
 */
@SuppressLint("MissingPermission")
class ProximityService : Service(), AimaBleClient.Listener {
    companion object {
        const val ACTION_START = "com.watchbetter.aimawatch.PROXIMITY_START"
        const val ACTION_STOP = "com.watchbetter.aimawatch.PROXIMITY_STOP"
        const val ACTION_WAKE_WINDOW = "com.watchbetter.aimawatch.PROXIMITY_WAKE_WINDOW"
        const val ACTION_MAC = "proximity_mac"
        private const val TAG = "AimaProximity"
        private const val CHANNEL = "aima_proximity"
        const val PREF = "aima_watch"
        private const val NOTIF_ID = 1
        private const val WAKE_REQ_CODE = 20261

        private const val CONNECT_STUCK_MS = 18_000L
        private const val IDLE_NO_NEAR_TIMEOUT_MS = 22_000L
        private const val CMD_COOLDOWN_MS = 4_000L
        private const val POST_LEAVE_COOLDOWN_MS = 15_000L
        private const val PRE_CONNECT_MARGIN_DB = 4
        private val logFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

        fun ensureRunning(context: Context) {
            val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            if (!prefs.getBoolean("proximity_enabled", false)) return
            val svc = Intent(context, ProximityService::class.java).apply {
                action = ACTION_START
                putExtra(ACTION_MAC, prefs.getString("proximity_mac", null))
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc)
                else context.startService(svc)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var client: AimaBleClient? = null
    private var vehicle: Vehicle? = null
    private var nearState = false
    private var farStreak = 0
    private var busyUntilMs = 0L
    private var scanReconnectBlockUntilMs = 0L
    private var connectingSinceMs = 0L
    private var connectedSinceMs = 0L
    private var lastScanRssi: Int? = null
    private val hwScanning = AtomicBoolean(false)
    private var scheduledWakeMs = 0L
    private var cfg: ProximityConfig = ProximityConfig()
    private var pollRunnable: Runnable? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private fun proxLog(msg: String) {
        Log.i(TAG, msg)
        runCatching {
            val f = File(filesDir, "ble_debug.log")
            f.appendText("${logFmt.format(Date())} P [PROX] $msg\n")
        }
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        runCatching {
            if (wakeLock == null) {
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AimaWatch:Proximity")
                wakeLock?.setReferenceCounted(false)
            }
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(timeoutMs)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "靠近感应", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NOTIF_ID, buildNotification("感应待机中"))
    }

    private fun buildNotification(text: String): android.app.Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_RIDE, true)
            vehicle?.mac?.let { putExtra(MainActivity.EXTRA_OPEN_MAC, it) }
        }
        val touchPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(vehicle?.name ?: "Aima  for gw")
            .setContentText(text)
            .setContentIntent(touchPi)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        // 挂载 Wear OS / 三星 One UI 8 Watch 实时窗（Now Bar / Ongoing Activity）
        runCatching {
            val status = Status.Builder()
                .addTemplate("#status#")
                .addPart("status", Status.TextPart(text))
                .build()
            OngoingActivity.Builder(applicationContext, NOTIF_ID, builder)
                .setStaticIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setTouchIntent(touchPi)
                .setStatus(status)
                .build()
                .apply(applicationContext)
        }

        return builder.build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            getSharedPreferences(PREF, MODE_PRIVATE).edit()
                .putBoolean("proximity_enabled", false)
                .apply()
            proxLog("ACTION_STOP")
            stopAll()
            stopSelf()
            return START_NOT_STICKY
        }

        val mac = intent?.getStringExtra(ACTION_MAC)
            ?: getSharedPreferences(PREF, MODE_PRIVATE).getString("proximity_mac", null)
        val list = Garage.load(this)
        vehicle = list.firstOrNull { it.mac == mac } ?: list.firstOrNull()
        val v = vehicle
        if (v == null) {
            stopAll()
            stopSelf()
            return START_NOT_STICKY
        }

        cfg = ProximityConfig.load(this, v.mac)
        if (!cfg.enabled) {
            stopAll()
            stopSelf()
            return START_NOT_STICKY
        }

        getSharedPreferences(PREF, MODE_PRIVATE).edit()
            .putString("proximity_mac", v.mac)
            .putBoolean("proximity_enabled", true)
            .apply()

        client = AimaBleHub.ensure(this)
        AimaBleHub.addListener(this)
        proxLog("start(low-power) mac=${v.mac} near=${cfg.nearRssi} far=${cfg.farRssi} mode=${cfg.mode} strength=${cfg.scanStrength}")
        startMonitorLoop()
        return START_STICKY
    }

    private fun scheduleWindowWakeAlarm(triggerAtMs: Long, mac: String) {
        if (scheduledWakeMs == triggerAtMs) return
        val am = getSystemService(ALARM_SERVICE) as? AlarmManager ?: return
        val pi = wakeAlarmPendingIntent(mac)
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
            scheduledWakeMs = triggerAtMs
            proxLog("alarm scheduled for ${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(triggerAtMs))}")
        }
    }

    private fun cancelWindowWakeAlarm() {
        scheduledWakeMs = 0L
        val am = getSystemService(ALARM_SERVICE) as? AlarmManager ?: return
        val mac = vehicle?.mac ?: getSharedPreferences(PREF, MODE_PRIVATE).getString("proximity_mac", "") ?: ""
        runCatching { am.cancel(wakeAlarmPendingIntent(mac)) }
    }

    private fun wakeAlarmPendingIntent(mac: String): PendingIntent {
        val i = Intent(this, ProximityService::class.java).apply {
            action = ACTION_WAKE_WINDOW
            putExtra(ACTION_MAC, mac)
        }
        return if (Build.VERSION.SDK_INT >= 26) {
            PendingIntent.getForegroundService(
                this, WAKE_REQ_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                this, WAKE_REQ_CODE, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }

    // ---------- 蓝牙芯片硬件过滤常驻扫描（广播 RSSI 预过滤，隔墙不连车） ----------

    private fun startHardwareScan(v: Vehicle) {
        if (client?.getState() != AimaBleClient.STATE_DISCONNECTED) return
        if (hwScanning.get()) return
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        if (!adapter.isEnabled) {
            updateNotification("蓝牙未开启")
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return
        val filter = listOf(ScanFilter.Builder().setDeviceAddress(v.mac).build())
        val settings = ScanSettings.Builder()
            .setScanMode(cfg.effectiveScanMode())
            .build()
        val ok = runCatching {
            scanner.startScan(filter, settings, hwScanCallback)
            true
        }.getOrDefault(false)
        hwScanning.set(ok)
        if (ok) {
            val tag = if (cfg.isAllDayToday()) "今日全天待机" else "低功耗待机"
            updateNotification("$tag · 等待靠近 ${v.name}")
            proxLog("hwScan started mode=${cfg.effectiveScanMode()} gate>=${cfg.nearRssi - PRE_CONNECT_MARGIN_DB}")
        }
    }

    private fun stopHardwareScan() {
        if (!hwScanning.compareAndSet(true, false)) return
        runCatching {
            BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner?.stopScan(hwScanCallback)
        }
    }

    private val hwScanCallback: ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val v = vehicle ?: return
            val c = client ?: return
            if (c.getState() != AimaBleClient.STATE_DISCONNECTED) {
                stopHardwareScan()
                return
            }
            val now = System.currentTimeMillis()
            if (now < scanReconnectBlockUntilMs) return

            // 广播包自带 RSSI 预过滤：人在室内隔墙时信号弱，直接忽略，绝不建连也不持 WakeLock
            val gate = cfg.nearRssi - PRE_CONNECT_MARGIN_DB
            if (result.rssi < gate) return

            // 原子防重入，避免 50ms 内多次触发建连
            if (!hwScanning.compareAndSet(true, false)) return
            runCatching {
                BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner?.stopScan(hwScanCallback)
            }

            lastScanRssi = result.rssi
            proxLog("hwScan near hit rssi=${result.rssi} >= gate($gate) -> direct connect")
            acquireWakeLock(30_000L)
            connectingSinceMs = now
            updateNotification("靠近 ${v.name} (${result.rssi} dBm)，连接中")
            // 已拿到广播设备，直接建连跳过二次扫描
            c.connectDevice(v, result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            hwScanning.set(false)
            proxLog("hwScan failed code=$errorCode")
        }
    }

    private fun cancelPollTimer() {
        pollRunnable?.let { handler.removeCallbacks(it) }
        pollRunnable = null
    }

    /**
     * 自适应低功耗调度：
     * - 未连车态：仅启动一次硬件扫描后 60 秒才检查一次时段/扫描健康度（CPU 全程休眠）
     * - 已连车态：按设定间隔采样 RSSI；若未上电且超 22s 没触发靠近，主动断连释锁防偷电
     */
    private fun startMonitorLoop() {
        cancelPollTimer()
        val r = object : Runnable {
            override fun run() {
                val c = client ?: return
                val v = vehicle ?: return
                cfg = ProximityConfig.load(this@ProximityService, v.mac)
                if (!cfg.enabled) {
                    stopAll()
                    stopSelf()
                    return
                }

                val hhmm = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                if (!ProximityConfig.inActiveWindow(cfg, hhmm)) {
                    stopHardwareScan()
                    if (c.getState() != AimaBleClient.STATE_DISCONNECTED) c.disconnect()
                    releaseWakeLock()
                    nearState = false
                    farStreak = 0
                    val nextMs = ProximityConfig.nextWindowStartMillis(cfg)
                    if (nextMs != null) {
                        scheduleWindowWakeAlarm(nextMs, v.mac)
                        val nextLabel = SimpleDateFormat("HH:mm", Locale.US).format(Date(nextMs))
                        updateNotification("非感应时段 · 下次 $nextLabel 自动开扫")
                    } else {
                        updateNotification("非感应时段，0功耗休眠")
                    }
                    handler.postDelayed(this, 60_000L)
                    return
                }
                cancelWindowWakeAlarm()

                val now = System.currentTimeMillis()
                val nextDelayMs: Long = when (c.getState()) {
                    AimaBleClient.STATE_CONNECTED -> {
                        stopHardwareScan()
                        connectingSinceMs = 0L
                        if (!nearState && connectedSinceMs > 0L && now - connectedSinceMs > IDLE_NO_NEAR_TIMEOUT_MS) {
                            // 只是路过车边没触发上电 → 主动断开释锁 + 冷却 25s，绝不长连偷电
                            proxLog("connected >22s without power-on -> disconnect to save battery")
                            scanReconnectBlockUntilMs = now + 25_000L
                            c.disconnect()
                            releaseWakeLock()
                            25_000L
                        } else {
                            if (nearState) acquireWakeLock(20 * 60 * 1000L)
                            c.readRssi()
                            cfg.effectiveIntervalMs()
                        }
                    }
                    AimaBleClient.STATE_CONNECTING -> {
                        if (connectingSinceMs == 0L) connectingSinceMs = now
                        if (now - connectingSinceMs > CONNECT_STUCK_MS) {
                            proxLog("connect stuck >18s -> reset")
                            connectingSinceMs = 0L
                            c.disconnect()
                            releaseWakeLock()
                        }
                        3_000L
                    }
                    else -> {
                        connectingSinceMs = 0L
                        connectedSinceMs = 0L
                        releaseWakeLock()
                        startHardwareScan(v)
                        60_000L // 待机态 60s 低频巡检，平时完全由蓝牙芯片硬件唤醒
                    }
                }
                handler.postDelayed(this, nextDelayMs)
            }
        }
        pollRunnable = r
        handler.post(r)
    }

    private fun stopAll() {
        cancelPollTimer()
        cancelWindowWakeAlarm()
        stopHardwareScan()
        AimaBleHub.removeListener(this)
        client = null
        releaseWakeLock()
        nearState = false
        farStreak = 0
        connectingSinceMs = 0L
        connectedSinceMs = 0L
        lastScanRssi = null
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }

    // ---------- AimaBleClient.Listener ----------

    override fun onState(state: Int, msg: String) {
        val name = vehicle?.name ?: "车辆"
        when (state) {
            AimaBleClient.STATE_CONNECTED -> {
                connectingSinceMs = 0L
                connectedSinceMs = System.currentTimeMillis()
                farStreak = 0
                stopHardwareScan()
                updateNotification("已连接 $name")
                proxLog("connected $name, lastScanRssi=$lastScanRssi")
                TileBleController.syncFromApp(this, connected = true)
                client?.readRssi()
                lastScanRssi?.let { sr ->
                    lastScanRssi = null
                    if (sr >= cfg.nearRssi) {
                        handler.postDelayed({ evaluateRssi(sr) }, 280L)
                    }
                }
                // 立刻切回短间隔 RSSI 监测
                startMonitorLoop()
            }
            AimaBleClient.STATE_CONNECTING -> {
                updateNotification("$name · $msg")
            }
            AimaBleClient.STATE_DISCONNECTED -> {
                val failedDuringConnect = connectingSinceMs > 0L && connectedSinceMs == 0L
                connectingSinceMs = 0L
                connectedSinceMs = 0L
                nearState = false
                farStreak = 0
                releaseWakeLock()
                if (failedDuringConnect) {
                    // 握手期异常断连（如 HCI 0x24 status=36），退避 8s 给车端 TBOX 回收链路，防狂连死循环
                    scanReconnectBlockUntilMs = maxOf(scanReconnectBlockUntilMs, System.currentTimeMillis() + 8_000L)
                }
                TileBleController.syncFromApp(this, connected = false)
                updateNotification("低功耗待机 · 等待靠近 $name")
                vehicle?.let { v ->
                    val hhmm = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                    if (cfg.enabled && ProximityConfig.inActiveWindow(cfg, hhmm)) {
                        handler.postDelayed({ startHardwareScan(v) }, if (failedDuringConnect) 8_000L else 2_000L)
                    }
                }
            }
        }
    }

    override fun onCommandResult(commandId: Int, ok: Boolean, msg: String) {
        proxLog("cmd=$commandId ok=$ok msg=$msg")
    }

    override fun onQueryStatus(json: String) {
        runCatching {
            val o = org.json.JSONObject(json)
            val p = if (o.has("power")) o.optInt("power", 0) != 0 else null
            val l = if (o.has("lock")) o.optInt("lock", 0) != 0 else null
            val b = if (o.has("battery")) o.optInt("battery", -1).takeIf { it in 0..100 } else null
            if (p == true) {
                nearState = true
                acquireWakeLock(20 * 60 * 1000L)
            }
            TileBleController.syncFromApp(this, powerOn = p, locked = l, battery = b)
        }
    }

    override fun onRssi(rssi: Int) {
        evaluateRssi(rssi)
    }

    private fun evaluateRssi(rssi: Int) {
        val name = vehicle?.name ?: "车辆"
        val c = client ?: return
        if (c.getState() != AimaBleClient.STATE_CONNECTED) return
        updateNotification("已连接 $name ($rssi dBm)")

        val now = System.currentTimeMillis()
        if (now < busyUntilMs) return

        val prefs = getSharedPreferences(PREF, MODE_PRIVATE)
        val doUnlock = prefs.getBoolean("prox_do_unlock", true)
        val doLock = prefs.getBoolean("prox_do_lock", true)
        val doPowerOn = prefs.getBoolean("prox_do_power_on", true)
        val doPowerOff = prefs.getBoolean("prox_do_power_off", true)

        if (!nearState) {
            if (rssi >= cfg.nearRssi) {
                nearState = true
                farStreak = 0
                busyUntilMs = now + CMD_COOLDOWN_MS
                acquireWakeLock(20 * 60 * 1000L)
                proxLog("NEAR trigger rssi=$rssi >= ${cfg.nearRssi} unlock=$doUnlock powerOn=$doPowerOn")
                updateNotification("靠近上电 ($rssi dBm)")
                if (doUnlock) c.command(AimaProtocol.CMD_LOCK, 0)
                if (doPowerOn) {
                    if (doUnlock) handler.postDelayed({ c.command(AimaProtocol.CMD_POWER, 1) }, 350L)
                    else c.command(AimaProtocol.CMD_POWER, 1)
                }
            }
        } else {
            if (rssi <= cfg.farRssi) {
                farStreak++
                proxLog("FAR sample #$farStreak rssi=$rssi <= ${cfg.farRssi}")
                // 连续 2 次读到走远信号才断电，防骑行中单次信号抖动误断
                if (farStreak >= 2) {
                    nearState = false
                    farStreak = 0
                    busyUntilMs = now + CMD_COOLDOWN_MS
                    scanReconnectBlockUntilMs = now + POST_LEAVE_COOLDOWN_MS
                    proxLog("FAR trigger -> powerOff=$doPowerOff lock=$doLock then disconnect")
                    updateNotification("离开断电上锁 ($rssi dBm)")
                    if (doPowerOff) c.command(AimaProtocol.CMD_POWER, 0)
                    if (doLock) {
                        if (doPowerOff) handler.postDelayed({ c.command(AimaProtocol.CMD_LOCK, 1) }, 350L)
                        else c.command(AimaProtocol.CMD_LOCK, 1)
                    }
                    // 断电上锁完成后 2.5s 立即断连并释放 WakeLock，瞬间回到芯片级休眠
                    handler.postDelayed({
                        if (!nearState) {
                            proxLog("post-leave disconnect & release WakeLock")
                            client?.disconnect()
                            releaseWakeLock()
                        }
                    }, 2_500L)
                }
            } else {
                farStreak = 0
            }
        }
    }
}
