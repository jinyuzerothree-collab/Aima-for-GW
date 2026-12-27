package com.watchbetter.aimawatch

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 爱玛双协议 BLE 客户端：
 * 1. 新款车（硬件 2.0 / 9E00 / evcuType=10，服务 0000FF78，特征 7800/7801/7802/7803）：
 *    扫描连接 → discoverServices → MTU 517 → 依次订阅 7800/7803/7801/7802 →
 *    7800 resetAuth(0x05) → 200ms → 7800 authDevice(0x03, k1) → 收到 0x83 派生 sk →
 *    7800 心跳(0x11) + 7801 控车(sk) + 7802 查询(sk) + 7803 上报(sk)。
 * 2. 老款车（adb_bluetooth_plugin V2，特征 adb1/adb2）：自动兼容回退。
 */
@SuppressLint("MissingPermission")
class AimaBleClient(
    private val ctx: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onState(state: Int, msg: String)
        fun onCommandResult(commandId: Int, ok: Boolean, msg: String)
        fun onQueryStatus(json: String)
        fun onRssi(rssi: Int)
    }

    companion object {
        const val STATE_DISCONNECTED = 0
        const val STATE_CONNECTING = 1
        const val STATE_CONNECTED = 2
        private const val MODE_UNKNOWN = 0
        private const val MODE_AIMA_BLUE = 1
        private const val MODE_ADB_V2 = 2
        private const val TAG = "AimaBle"
        private const val TARGET_MTU = 517
        private const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"
        private const val MAX_LOG_BYTES = 64 * 1024L
        private const val HEART_INTERVAL_MS = 15000L
    }

    private data class WriteOp(
        val ch: BluetoothGattCharacteristic,
        val data: ByteArray,
        var retries: Int = 0
    )

    private val main = Handler(Looper.getMainLooper())
    private val logTimeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var gatt: BluetoothGatt? = null
    private var protoMode = MODE_UNKNOWN
    private var state = STATE_DISCONNECTED
    private var negotiatedMtu = 247
    private var serial: Short = 1
    private var vehicle: Vehicle? = null
    private val scanning = AtomicBoolean(false)

    // 新款 AimaBlue (0000FF78) 特征与密钥
    private var charBind: BluetoothGattCharacteristic? = null     // 7800
    private var charCtrl: BluetoothGattCharacteristic? = null     // 7801
    private var charQuery: BluetoothGattCharacteristic? = null    // 7802
    private var charReport: BluetoothGattCharacteristic? = null   // 7803
    private var k1Key: ByteArray? = null
    private var sessionKey: ByteArray? = null
    private val subscribeQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private var lastPower = 0
    private var lastLock = 0
    private var lastBattery = -1

    // 老款 AdbV2 特征与缓冲
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val rxBuffer = StringBuilder()

    // 通用流程控制
    private var handshakeSent = false
    private var mtuRequested = false
    private var skipMtuOnce = false
    private var refreshCacheOnce = false
    private val outQueue = ArrayDeque<WriteOp>()
    private var writing = false

    private var scanTimeoutTask: Runnable? = null
    private var discoverTask: Runnable? = null
    private var discoverTimeoutTask: Runnable? = null
    private var cccdTimeoutTask: Runnable? = null
    private var mtuTimeoutTask: Runnable? = null
    private var handshakeTimeoutTask: Runnable? = null
    private var authStepTask: Runnable? = null
    private var authResendTask: Runnable? = null
    private var heartTask: Runnable? = null
    private var retryWriteTask: Runnable? = null
    private var authRetryCount = 0

    private fun trace(msg: String, warn: Boolean = false) {
        if (warn) Log.w(TAG, msg) else Log.d(TAG, msg)
        runCatching {
            val f = File(ctx.filesDir, "ble_debug.log")
            if (f.exists() && f.length() > MAX_LOG_BYTES) {
                val tail = f.readBytes().takeLast(32 * 1024).toByteArray()
                f.writeBytes(tail)
            }
            f.appendText("${logTimeFmt.format(Date())} ${if (warn) "W" else "D"} $msg\n")
        }
    }

    fun getState() = state
    fun connectedMac(): String? = gatt?.device?.address

    fun connect(v: Vehicle) {
        scanAndConnect(v, 8000, ScanSettings.SCAN_MODE_LOW_LATENCY)
    }

    /** 硬件扫描已命中设备时直接建连，跳过重复二次扫描 */
    fun connectDevice(v: Vehicle, device: BluetoothDevice) {
        vehicle = v
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null || !adapter.isEnabled) {
            setState(STATE_DISCONNECTED, "蓝牙未开启")
            return
        }
        stopScan()
        closeGattQuietly()
        authRetryCount = 0
        skipMtuOnce = false
        refreshCacheOnce = false
        setState(STATE_CONNECTING, "连接中")
        trace("connectDevice direct mac=${device.address} keyLen=${v.key.length}")
        connectGattDevice(device)
    }

    fun scanAndConnect(
        v: Vehicle,
        timeoutMs: Int = 8000,
        scanMode: Int = ScanSettings.SCAN_MODE_LOW_LATENCY
    ) {
        vehicle = v
        val adapter = BluetoothAdapter.getDefaultAdapter()
        if (adapter == null || !adapter.isEnabled) {
            setState(STATE_DISCONNECTED, "蓝牙未开启")
            return
        }
        stopScan()
        closeGattQuietly()
        authRetryCount = 0
        skipMtuOnce = false
        refreshCacheOnce = false
        setState(STATE_CONNECTING, "搜索车辆中")
        trace("scanAndConnect mac=${v.mac} keyLen=${v.key.length} scanMode=$scanMode")

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            connectGattDevice(adapter.getRemoteDevice(v.mac))
            return
        }
        val filters = listOf(ScanFilter.Builder().setDeviceAddress(v.mac).build())
        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .build()
        scanning.set(true)
        val started = runCatching {
            scanner.startScan(filters, settings, scanCallback)
            true
        }.getOrDefault(false)

        if (!started) {
            scanning.set(false)
            connectGattDevice(adapter.getRemoteDevice(v.mac))
            return
        }

        val timeout = Runnable {
            stopScan()
            if (state == STATE_CONNECTING && gatt == null) {
                trace("scan timeout, fallback direct connect ${v.mac}")
                setState(STATE_CONNECTING, "尝试直连")
                connectGattDevice(adapter.getRemoteDevice(v.mac))
            }
        }
        scanTimeoutTask = timeout
        main.postDelayed(timeout, timeoutMs.toLong())
    }

    private fun stopScan() {
        scanTimeoutTask?.let { main.removeCallbacks(it) }
        scanTimeoutTask = null
        if (scanning.compareAndSet(true, false)) {
            runCatching { BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
    }

    private val scanCallback: ScanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            // 原子抢占，防止 Binder 并发回调在 50ms 内多次触发 connectGatt()
            if (!scanning.compareAndSet(true, false)) return
            scanTimeoutTask?.let { main.removeCallbacks(it) }
            scanTimeoutTask = null
            runCatching { BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
            trace("found ${r.device.address} rssi=${r.rssi}")
            main.post { listener.onRssi(r.rssi) }
            setState(STATE_CONNECTING, "连接中")
            connectGattDevice(r.device)
        }

        override fun onScanFailed(errorCode: Int) {
            trace("scan failed code=$errorCode", warn = true)
            stopScan()
            val v = vehicle
            if (v != null && state == STATE_CONNECTING) {
                connectGattDevice(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(v.mac))
            } else {
                setState(STATE_DISCONNECTED, "扫描失败")
            }
        }
    }

    private fun connectGattDevice(dev: BluetoothDevice) {
        closeGattQuietly()
        negotiatedMtu = 247
        protoMode = MODE_UNKNOWN
        trace("connectGatt mac=${dev.address} bond=${dev.bondState} type=${dev.type}")
        gatt = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun clearStepTimers() {
        discoverTask?.let { main.removeCallbacks(it) }; discoverTask = null
        discoverTimeoutTask?.let { main.removeCallbacks(it) }; discoverTimeoutTask = null
        cccdTimeoutTask?.let { main.removeCallbacks(it) }; cccdTimeoutTask = null
        mtuTimeoutTask?.let { main.removeCallbacks(it) }; mtuTimeoutTask = null
        handshakeTimeoutTask?.let { main.removeCallbacks(it) }; handshakeTimeoutTask = null
        authStepTask?.let { main.removeCallbacks(it) }; authStepTask = null
        authResendTask?.let { main.removeCallbacks(it) }; authResendTask = null
        heartTask?.let { main.removeCallbacks(it) }; heartTask = null
        retryWriteTask?.let { main.removeCallbacks(it) }; retryWriteTask = null
    }

    private fun closeGattQuietly() {
        clearStepTimers()
        outQueue.clear()
        subscribeQueue.clear()
        writing = false
        handshakeSent = false
        mtuRequested = false
        protoMode = MODE_UNKNOWN
        k1Key = null
        sessionKey = null
        lastPower = 0
        lastLock = 0
        rxBuffer.setLength(0)
        charBind = null
        charCtrl = null
        charQuery = null
        charReport = null
        notifyChar = null
        writeChar = null
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            trace("onConnectionStateChange state=$newState status=$status mac=${g.device?.address}")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    setState(STATE_CONNECTING, "初始化链路")
                    discoverTask?.let { main.removeCallbacks(it) }
                    val t = Runnable {
                        if (gatt === g && state == STATE_CONNECTING) {
                            if (refreshCacheOnce) {
                                refreshCacheOnce = false
                                val refreshed = runCatching {
                                    val m = g.javaClass.getMethod("refresh")
                                    m.invoke(g) as? Boolean ?: false
                                }.getOrDefault(false)
                                trace("gatt.refresh() -> $refreshed")
                            }
                            if (skipMtuOnce) {
                                trace("skipMtuOnce=true, discoverServices directly")
                                startDiscoverServices(g)
                            } else {
                                // 对齐官方爱玛 App 顺序：先 requestMtu(517) → 等 DLE(27=>251) 稳定 → 再 discoverServices()
                                requestMtuBeforeDiscover(g)
                            }
                        }
                    }
                    discoverTask = t
                    main.postDelayed(t, 250)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val wasConnecting = (state == STATE_CONNECTING)
                    val curV = vehicle
                    clearStepTimers()
                    outQueue.clear()
                    subscribeQueue.clear()
                    writing = false
                    handshakeSent = false
                    mtuRequested = false
                    sessionKey = null
                    rxBuffer.setLength(0)
                    runCatching { g.close() }
                    if (gatt === g) gatt = null
                    if (wasConnecting && curV != null && authRetryCount < 1 && (status == 36 || status == 133 || status == 8 || status == 19 || status == 22)) {
                        retryOrFail("连接被中断($status)")
                    } else {
                        setState(STATE_DISCONNECTED, "未连接")
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            discoverTimeoutTask?.let { main.removeCallbacks(it) }; discoverTimeoutTask = null
            trace("onServicesDiscovered status=$status services=${g.services.size}")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                retryOrFail("服务发现失败")
                return
            }
            pickCharacteristics(g)
            when (protoMode) {
                MODE_AIMA_BLUE -> {
                    trace("protocol=AIMA_BLUE(0000FF78)")
                    startAimaBlueSubscriptions(g)
                }
                MODE_ADB_V2 -> {
                    trace("protocol=ADB_V2(adb1/adb2)")
                    subscribeQueue.clear()
                    notifyChar?.let { subscribeQueue.add(it) }
                    subscribeNext(g)
                }
                else -> {
                    trace("no matching vehicle service/chars found", warn = true)
                    setState(STATE_DISCONNECTED, "未找到车端特征")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            mtuTimeoutTask?.let { main.removeCallbacks(it) }; mtuTimeoutTask = null
            trace("onMtuChanged mtu=$mtu status=$status")
            if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                negotiatedMtu = mtu
            }
            if (protoMode == MODE_UNKNOWN) {
                // 等 400ms 让三星 BLE 栈自动触发的 LE Data Length Extension (27=>251) 彻底完成再查服务
                main.postDelayed({
                    if (gatt === g && state == STATE_CONNECTING && protoMode == MODE_UNKNOWN) {
                        startDiscoverServices(g)
                    }
                }, 400)
            } else if (protoMode == MODE_ADB_V2) {
                sendAdbV2Handshake()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            cccdTimeoutTask?.let { main.removeCallbacks(it) }; cccdTimeoutTask = null
            trace("onDescriptorWrite status=$status uuid=${d.characteristic?.uuid}")
            subscribeNext(g)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            trace("onCharacteristicWrite status=$status uuid=${c.uuid.toString().substring(4, 8)}")
            writing = false
            pump()
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            c: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleCharacteristicNotify(c, value)
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                c.value?.let { handleCharacteristicNotify(c, it) }
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                main.post { listener.onRssi(rssi) }
            }
        }
    }

    private fun pickCharacteristics(g: BluetoothGatt) {
        charBind = null; charCtrl = null; charQuery = null; charReport = null
        notifyChar = null; writeChar = null
        for (s in g.services) {
            val su = s.uuid.toString().lowercase()
            for (c in s.characteristics) {
                val u = c.uuid.toString().lowercase()
                val p = c.properties
                if (su == AimaBlueProtocol.SVC_MAIN || u.contains("7800") || u.contains("7801") || u.contains("7802") || u.contains("7803") || u.contains("adb")) {
                    trace("  svc=${su.substring(4, 8)} char=${u.substring(4, 8)} props=0x${p.toString(16)}")
                }
                when (u) {
                    AimaBlueProtocol.CHAR_BIND -> charBind = c
                    AimaBlueProtocol.CHAR_CTRL -> charCtrl = c
                    AimaBlueProtocol.CHAR_QUERY -> charQuery = c
                    AimaBlueProtocol.CHAR_REPORT -> charReport = c
                }
                if (u.contains("adb1") && (p and (BluetoothGattCharacteristic.PROPERTY_INDICATE or BluetoothGattCharacteristic.PROPERTY_NOTIFY)) != 0) {
                    notifyChar = c
                }
                if (u.contains("adb2") && (p and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0) {
                    writeChar = c
                }
            }
        }
        protoMode = when {
            charBind != null && charCtrl != null -> MODE_AIMA_BLUE
            notifyChar != null && writeChar != null -> MODE_ADB_V2
            else -> MODE_UNKNOWN
        }
    }

    // ==================== MTU & 订阅流程 ====================

    private fun startDiscoverServices(g: BluetoothGatt) {
        setState(STATE_CONNECTING, "发现服务")
        val ok = runCatching { g.discoverServices() }.getOrDefault(false)
        trace("discoverServices() -> $ok")
        if (!ok) {
            retryOrFail("服务发现启动失败")
            return
        }
        discoverTimeoutTask?.let { main.removeCallbacks(it) }
        val dt = Runnable {
            if (gatt === g && state == STATE_CONNECTING && protoMode == MODE_UNKNOWN) {
                trace("discoverServices timeout", warn = true)
                retryOrFail("服务发现超时")
            }
        }
        discoverTimeoutTask = dt
        main.postDelayed(dt, 6000)
    }

    private fun requestMtuBeforeDiscover(g: BluetoothGatt) {
        if (mtuRequested) return
        mtuRequested = true
        val ok = runCatching { g.requestMtu(TARGET_MTU) }.getOrDefault(false)
        trace("requestMtu($TARGET_MTU) -> $ok")
        if (!ok) {
            startDiscoverServices(g)
            return
        }
        mtuTimeoutTask?.let { main.removeCallbacks(it) }
        val fallback = Runnable {
            if (gatt === g && state == STATE_CONNECTING && protoMode == MODE_UNKNOWN) {
                trace("onMtuChanged timeout, proceed discoverServices", warn = true)
                startDiscoverServices(g)
            }
        }
        mtuTimeoutTask = fallback
        main.postDelayed(fallback, 1500)
    }

    private fun startAimaBlueSubscriptions(g: BluetoothGatt) {
        if (handshakeSent) return
        subscribeQueue.clear()
        // 对齐官方日志顺序：7800 → 7803 → 7801 → 7802
        charBind?.let { subscribeQueue.add(it) }
        charReport?.let { subscribeQueue.add(it) }
        charCtrl?.let { subscribeQueue.add(it) }
        charQuery?.let { subscribeQueue.add(it) }
        subscribeNext(g)
    }

    private fun subscribeNext(g: BluetoothGatt) {
        val next = subscribeQueue.removeFirstOrNull()
        if (next == null) {
            if (protoMode == MODE_AIMA_BLUE) {
                startAimaBlueAuth()
            } else {
                requestMtuThenAdbV2Handshake(g)
            }
            return
        }
        val notifOk = g.setCharacteristicNotification(next, true)
        val cccd = next.getDescriptor(UUID.fromString(CCCD))
        if (cccd == null) {
            trace("cccd null on ${next.uuid.toString().substring(4, 8)}, skip", warn = true)
            subscribeNext(g)
            return
        }
        val useNotify = (next.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
        val enableVal = if (useNotify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val res = if (Build.VERSION.SDK_INT >= 33) {
            runCatching { g.writeDescriptor(cccd, enableVal) }.getOrDefault(-1)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = enableVal
            @Suppress("DEPRECATION")
            if (runCatching { g.writeDescriptor(cccd) }.getOrDefault(false)) 0 else -1
        }
        trace("sub ${next.uuid.toString().substring(4, 8)} notify=$useNotify notifOk=$notifOk res=$res")
        if (res != BluetoothStatusCodes.SUCCESS) {
            main.postDelayed({ if (gatt === g) subscribeNext(g) }, 150)
            return
        }
        cccdTimeoutTask?.let { main.removeCallbacks(it) }
        val fallback = Runnable {
            if (gatt === g && !handshakeSent) {
                trace("cccd timeout on ${next.uuid.toString().substring(4, 8)}, continue", warn = true)
                subscribeNext(g)
            }
        }
        cccdTimeoutTask = fallback
        main.postDelayed(fallback, 1500)
    }

    // ==================== 新款 AimaBlue (0000FF78) 鉴权与通信 ====================

    private fun startAimaBlueAuth() {
        if (handshakeSent) return
        val v = vehicle ?: return
        val bindCh = charBind ?: return
        val k1 = runCatching { AimaProtocol.hex(v.key.trim()) }.getOrNull()
        if (k1 == null || k1.size != 16) {
            trace("invalid k1 key len=${v.key.length}", warn = true)
            setState(STATE_DISCONNECTED, "车钥匙格式无效")
            return
        }
        handshakeSent = true
        k1Key = k1
        sessionKey = null
        setState(STATE_CONNECTING, "鉴权中")

        // Step 1: 7800 resetAuth (0x05, 明文 48B)
        val f05 = AimaBlueProtocol.resetAuthFrame(k1)
        trace("AimaBlue tx 7800 resetAuth(0x05) len=${f05.size}")
        enqueueOp(bindCh, f05)

        // Step 2: 200ms 后发 7800 authDevice (0x03, [0], k1 加密)
        val step2 = Runnable {
            if (gatt != null && sessionKey == null) {
                val f03 = AimaBlueProtocol.authDeviceFrame(k1)
                trace("AimaBlue tx 7800 authDevice(0x03) len=${f03.size} hex=${AimaProtocol.toHex(f03)}")
                enqueueOp(bindCh, f03)
            }
        }
        authStepTask = step2
        main.postDelayed(step2, 200)

        // Step 2b: 车端刚唤醒可能丢首帧，2.2s 未收到 0x83 自动补发一次
        val resend = Runnable {
            if (gatt != null && sessionKey == null && state == STATE_CONNECTING) {
                val f03 = AimaBlueProtocol.authDeviceFrame(k1)
                trace("AimaBlue resend 7800 authDevice(0x03)", warn = true)
                enqueueOp(bindCh, f03)
            }
        }
        authResendTask = resend
        main.postDelayed(resend, 2200)

        // 鉴权超时保护（6s 未收到 0x83 则自动重连一次，再失败才断开报错）
        handshakeTimeoutTask?.let { main.removeCallbacks(it) }
        val timeout = Runnable {
            if (state == STATE_CONNECTING && sessionKey == null && gatt != null) {
                trace("AimaBlue auth 0x83 timeout (retry=$authRetryCount)", warn = true)
                retryOrFail("鉴权超时")
            }
        }
        handshakeTimeoutTask = timeout
        main.postDelayed(timeout, 6000)
    }

    private fun retryOrFail(reason: String) {
        val v = vehicle
        if (v != null && authRetryCount < 1) {
            authRetryCount++
            val isLmpErr = reason.contains("36") || reason.contains("133")
            if (isLmpErr) {
                // 遇 HCI 0x24 (LMP_PDU_NOT_ALLOWED / status=36)：重连时跳过 requestMtu(517) 防触发 DLE(27=>251) 并刷新 GATT 缓存
                skipMtuOnce = true
                refreshCacheOnce = true
            }
            val delayMs = if (isLmpErr) 2500L else 800L
            trace("auto retry connect once after: $reason (delay=${delayMs}ms skipMtu=$skipMtuOnce)", warn = true)
            closeGattQuietly()
            setState(STATE_CONNECTING, "重连中")
            main.postDelayed({
                if (state == STATE_CONNECTING && vehicle?.mac == v.mac) {
                    val adapter = BluetoothAdapter.getDefaultAdapter()
                    if (adapter != null && adapter.isEnabled) {
                        connectGattDevice(adapter.getRemoteDevice(v.mac))
                    } else {
                        setState(STATE_DISCONNECTED, reason)
                    }
                }
            }, delayMs)
        } else {
            setState(STATE_DISCONNECTED, reason)
            closeGattQuietly()
        }
    }

    private fun scheduleHeartBeat() {
        heartTask?.let { main.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (state == STATE_CONNECTED && protoMode == MODE_AIMA_BLUE && gatt != null) {
                    charBind?.let { enqueueOp(it, AimaBlueProtocol.heartFrame()) }
                    main.postDelayed(this, HEART_INTERVAL_MS)
                }
            }
        }
        heartTask = r
        main.postDelayed(r, HEART_INTERVAL_MS)
    }

    private fun handleCharacteristicNotify(c: BluetoothGattCharacteristic, data: ByteArray) {
        if (protoMode == MODE_ADB_V2) {
            handleAdbV2Notify(data)
            return
        }
        val u = c.uuid.toString().lowercase()
        val shortU = if (u.length >= 8) u.substring(4, 8) else u
        trace("rx[$shortU](${data.size}B): ${AimaProtocol.toHex(data)}")

        when (u) {
            AimaBlueProtocol.CHAR_BIND -> {
                val k1 = k1Key ?: return
                val decoded = AimaBlueProtocol.decode(data, k1)
                    ?: AimaBlueProtocol.decode(data, sessionKey)
                if (decoded == null) {
                    trace("7800 decode failed", warn = true)
                    return
                }
                trace("7800 decoded cmd=0x${decoded.cmd.toString(16)} bodyLen=${decoded.body.size}")
                if (decoded.cmd == AimaBlueProtocol.BIND_RESP_AUTH && decoded.body.size >= 16) {
                    handshakeTimeoutTask?.let { main.removeCallbacks(it) }; handshakeTimeoutTask = null
                    val r83 = decoded.body.copyOfRange(0, 16)
                    val sk = AimaBlueProtocol.deriveSessionKey(k1, r83)
                    sessionKey = sk
                    trace("AimaBlue AUTH OK! sk=${AimaProtocol.toHex(sk).substring(0, 8)}...")
                    setState(STATE_CONNECTED, "已连接")
                    // 发心跳 + 查一次车辆状态
                    charBind?.let { enqueueOp(it, AimaBlueProtocol.heartFrame()) }
                    scheduleHeartBeat()
                    main.postDelayed({ query() }, 180)
                }
            }
            AimaBlueProtocol.CHAR_CTRL -> {
                val sk = sessionKey ?: return
                val decoded = AimaBlueProtocol.decode(data, sk) ?: return
                val ok = decoded.body.isNotEmpty() && decoded.body[0] == 0x00.toByte()
                trace("7801 resp cmd=0x${decoded.cmd.toString(16)} ok=$ok body=${AimaProtocol.toHex(decoded.body)}")
                val cmdId = when (decoded.cmd) {
                    0x81 -> AimaProtocol.CMD_LOCK
                    0x82 -> AimaProtocol.CMD_POWER
                    0x84 -> AimaProtocol.CMD_BEEP
                    0x8B -> AimaProtocol.CMD_SEAT
                    else -> decoded.cmd
                }
                notifyCmd(cmdId, ok, if (ok) "成功" else "操作失败")
            }
            AimaBlueProtocol.CHAR_QUERY, AimaBlueProtocol.CHAR_REPORT -> {
                val sk = sessionKey ?: return
                val decoded = AimaBlueProtocol.decode(data, sk) ?: return
                trace("$shortU resp cmd=0x${decoded.cmd.toString(16)} body=${AimaProtocol.toHex(decoded.body)}")
                when (decoded.cmd) {
                    0x82 -> if (decoded.body.isNotEmpty()) {
                        lastPower = decoded.body[0].toInt() and 0xFF
                        if (lastPower != 0) lastLock = 0 // 车在上电态时必然非设防，防旧状态误显已设防
                        emitStatusJson()
                    }
                    0x83 -> if (decoded.body.size >= 3) {
                        val lv = decoded.body[2].toInt() and 0xFF
                        if (lv in 0..100) {
                            lastBattery = lv
                            emitStatusJson()
                        }
                    }
                    0x88 -> if (decoded.body.isNotEmpty()) {
                        val lk = decoded.body[0].toInt() and 0xFF
                        // 仅当未上电时采信设防标志，避免骑行上电刚连上时 UI 误显已设防
                        lastLock = if (lastPower != 0) 0 else lk
                        emitStatusJson()
                    }
                    0x89 -> if (decoded.body.size >= 14) {
                        val lv = decoded.body[13].toInt() and 0xFF
                        if (lv in 0..100) {
                            lastBattery = lv
                            emitStatusJson()
                        }
                    }
                }
            }
        }
    }

    private fun emitStatusJson() {
        val json = JSONObject().apply {
            put("time", System.currentTimeMillis())
            put("beep", 0)
            put("lock", lastLock)
            put("power", lastPower)
            put("seat", 0)
            if (lastBattery in 0..100) put("battery", lastBattery)
        }.toString()
        main.post { listener.onQueryStatus(json) }
    }

    // ==================== 老款 AdbV2 (adb1/adb2) 兼容 ====================

    private fun requestMtuThenAdbV2Handshake(g: BluetoothGatt) {
        if (mtuRequested || handshakeSent) return
        mtuRequested = true
        val ok = runCatching { g.requestMtu(TARGET_MTU) }.getOrDefault(false)
        trace("AdbV2 requestMtu($TARGET_MTU) -> $ok")
        if (!ok) {
            sendAdbV2Handshake()
            return
        }
        mtuTimeoutTask?.let { main.removeCallbacks(it) }
        val fallback = Runnable {
            if (gatt === g && !handshakeSent) {
                trace("AdbV2 onMtuChanged timeout, sendHandshake", warn = true)
                sendAdbV2Handshake()
            }
        }
        mtuTimeoutTask = fallback
        main.postDelayed(fallback, 1500)
    }

    private fun sendAdbV2Handshake() {
        if (handshakeSent) return
        val v = vehicle ?: return
        val wc = writeChar ?: return
        handshakeSent = true
        setState(STATE_CONNECTING, "握手中")
        val frame = AimaProtocol.connectFrame(v.userId, v.key, nextSerial())
        trace("AdbV2 sendHandshake len=${frame.size}")
        enqueueOp(wc, frame)

        handshakeTimeoutTask?.let { main.removeCallbacks(it) }
        val fallback = Runnable {
            if (state == STATE_CONNECTING && gatt != null) {
                trace("AdbV2 handshake timeout, mark connected fallback", warn = true)
                setState(STATE_CONNECTED, "已连接")
            }
        }
        handshakeTimeoutTask = fallback
        main.postDelayed(fallback, 2500)
    }

    private fun handleAdbV2Notify(data: ByteArray) {
        val hex = AimaProtocol.toHex(data)
        trace("AdbV2 rx(${data.size}B): $hex")
        if (hex.startsWith("2626")) rxBuffer.setLength(0)
        rxBuffer.append(hex)
        val buf = rxBuffer.toString()
        var tryLen = 100
        while (tryLen <= buf.length) {
            val raw = AimaProtocol.hex(buf.substring(0, tryLen))
            val plain = runCatching { AimaProtocol.parseResponse(raw) }.getOrNull()
            if (plain != null) {
                rxBuffer.setLength(0)
                if (tryLen < buf.length) rxBuffer.append(buf.substring(tryLen))
                dispatchAdbV2(plain)
                return
            }
            tryLen += 32
        }
        if (buf.length > 4096) rxBuffer.setLength(0)
    }

    private fun dispatchAdbV2(plain: ByteArray) {
        val t = AimaProtocol.respType(plain)
        when (t) {
            0x01, 0x02 -> {
                handshakeTimeoutTask?.let { main.removeCallbacks(it) }; handshakeTimeoutTask = null
                runCatching { gatt?.device?.createBond() }
                setState(STATE_CONNECTED, "已连接")
            }
            0x40 -> {
                val r = AimaProtocol.resp40Result(plain) ?: return
                if (r.size < 4) return
                val sub = r[2].toInt() and 0xFF
                val success = r[3] == 0x01.toByte()
                when (sub) {
                    1 -> {
                        val cmdByte = if (r.size > 20) r[20].toInt() and 0xFF else -1
                        notifyCmd(cmdByteToCmdId(cmdByte), success, if (success) "成功" else "失败")
                    }
                    2 -> notifyCmd(0, success, if (success) "设置成功" else "设置失败")
                    3 -> AimaProtocol.parseQueryResult(r)?.let { json ->
                        main.post { listener.onQueryStatus(json) }
                    }
                    4 -> notifyCmd(100, success, if (success) "感应设置成功" else "感应设置失败")
                    5 -> {
                        val ai = (r[r.size - 5].toInt() and 0xFF)
                        notifyCmd(101, success, "感应:${if (ai == 1) "开" else "关"}")
                    }
                }
            }
        }
    }

    // ==================== 发送队列 ====================

    @Synchronized
    private fun enqueueOp(ch: BluetoothGattCharacteristic, frame: ByteArray) {
        val maxPayload = (negotiatedMtu - 3).coerceAtLeast(20)
        if (frame.size <= maxPayload) {
            outQueue.add(WriteOp(ch, frame))
        } else {
            var i = 0
            while (i < frame.size) {
                val end = minOf(frame.size, i + maxPayload)
                outQueue.add(WriteOp(ch, frame.copyOfRange(i, end)))
                i += maxPayload
            }
        }
        pump()
    }

    @Synchronized
    private fun pump() {
        if (writing || gatt == null) return
        val op = outQueue.removeFirstOrNull() ?: return
        val g = gatt!!
        val wc = op.ch
        val writeType = if ((wc.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val status = if (Build.VERSION.SDK_INT >= 33) {
            runCatching { g.writeCharacteristic(wc, op.data, writeType) }.getOrDefault(-1)
        } else {
            @Suppress("DEPRECATION")
            wc.value = op.data
            wc.writeType = writeType
            @Suppress("DEPRECATION")
            if (runCatching { g.writeCharacteristic(wc) }.getOrDefault(false)) 0 else -1
        }
        writing = (status == BluetoothStatusCodes.SUCCESS)
        val shortU = wc.uuid.toString().substring(4, 8)
        trace("tx[$shortU](${op.data.size}B, t=$writeType) s=$status", warn = !writing)
        if (!writing) {
            if (op.retries < 2) {
                op.retries++
                outQueue.addFirst(op)
                retryWriteTask?.let { main.removeCallbacks(it) }
                val rt = Runnable { pump() }
                retryWriteTask = rt
                main.postDelayed(rt, 120)
            } else {
                main.post { pump() }
            }
        }
    }

    private fun nextSerial(): Short {
        val cur = serial
        serial = if (serial < Short.MAX_VALUE) (serial + 1).toShort() else 1
        return cur
    }

    private fun cmdByteToCmdId(b: Int): Int {
        for (i in AimaProtocol.CMD_MAP.indices) if (AimaProtocol.CMD_MAP[i] == b) return i + 1
        return b
    }

    private fun notifyCmd(cmdId: Int, ok: Boolean, msg: String) {
        main.post { listener.onCommandResult(cmdId, ok, msg) }
    }

    private fun setState(s: Int, msg: String) {
        state = s
        main.post { listener.onState(s, msg) }
    }

    // ==================== 对外业务接口 ====================

    fun command(commandId: Int, param: Int) {
        if (state != STATE_CONNECTED) return
        if (protoMode == MODE_AIMA_BLUE) {
            val sk = sessionKey ?: return
            val ctrl = charCtrl ?: return
            val frame = AimaBlueProtocol.controlFrame(commandId, param, sk) ?: return
            trace("AimaBlue cmd=$commandId param=$param")
            enqueueOp(ctrl, frame)
            return
        }
        val wc = writeChar ?: return
        val cmdByte = when (commandId) {
            in 1..5 -> AimaProtocol.CMD_MAP[commandId - 1]
            16 -> 0x10
            else -> return
        }
        enqueueOp(wc, AimaProtocol.commandFrame(nextSerial(), cmdByte, param))
    }

    fun query() {
        if (state != STATE_CONNECTED) return
        if (protoMode == MODE_AIMA_BLUE) {
            val sk = sessionKey ?: return
            val qch = charQuery ?: return
            enqueueOp(qch, AimaBlueProtocol.queryPowerFrame(sk))
            enqueueOp(qch, AimaBlueProtocol.queryLockFrame(sk))
            enqueueOp(qch, AimaBlueProtocol.queryBatteryFrame(sk))
            return
        }
        val wc = writeChar ?: return
        enqueueOp(wc, AimaProtocol.queryFrame(nextSerial()))
    }

    fun autoSeeting(commandId: Int, commandParameter: Int) {
        if (state != STATE_CONNECTED || protoMode != MODE_ADB_V2) return
        val wc = writeChar ?: return
        val paramType = when (commandId) {
            1 -> 1; 2 -> 2; 4 -> 4; else -> return
        }
        val payload = java.nio.ByteBuffer.allocate(11)
            .put(AimaProtocol.time6())
            .putShort(nextSerial())
            .put(paramType.toByte())
            .putShort(commandParameter.toShort())
            .array()
        enqueueOp(wc, AimaProtocol.buildSettingFrame(payload))
    }

    fun autosensing(direction: Int, onOff: Int) {
        if (state != STATE_CONNECTED || protoMode != MODE_ADB_V2) return
        val wc = writeChar ?: return
        val payload = java.nio.ByteBuffer.allocate(10)
            .put(AimaProtocol.time6())
            .putShort(nextSerial())
            .put(direction.toByte())
            .put(onOff.toByte())
            .array()
        enqueueOp(wc, AimaProtocol.buildSensingFrame(payload))
    }

    fun readRssi() {
        runCatching { gatt?.readRemoteRssi() }
    }

    fun disconnect() {
        stopScan()
        closeGattQuietly()
        setState(STATE_DISCONNECTED, "未连接")
    }

    fun destroy() {
        stopScan()
        closeGattQuietly()
        setState(STATE_DISCONNECTED, "已关闭")
    }
}
