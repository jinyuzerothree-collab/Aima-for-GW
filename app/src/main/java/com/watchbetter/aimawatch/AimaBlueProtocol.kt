package com.watchbetter.aimawatch

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * 爱玛新款车（硬件版本 2.0 / 9E00，evcuType=10）BLE 协议编解码。
 * 逆向自爱玛出行 5.9.6 Flutter Dart 层 `package:aima_ble_core/aima_blue/` + 实车 AimaLog 验证。
 *
 * 服务 UUID: 0000FF78-0000-1000-8000-00805F9B34FB
 *   - 7800: 绑定/鉴权/心跳 (Write + Notify)
 *   - 7801: 控车 (Write + Notify)
 *   - 7802: 查询 (Write + Notify)
 *   - 7803: 车端主动上报 (Notify)
 *
 * 帧格式:
 *   1. tmp = [body.size + 2, cmd, 0x00, ...body]
 *   2. crcLo = crc16(tmp, poly=0xA8B3, init=0) & 0xFF
 *   3. plain = [cmd, crcLo, ...body]
 *   4. key != null → data = AES-128-ECB/PKCS7(plain, key), encFlag = 1
 *      key == null → data = plain, encFlag = 0
 *   5. padLen = abs(data.size - plain.size)
 *   6. header = (encFlag << 7) | (padLen & 0x8F)
 *   7. wire = [header, data.size, ...data]
 */
object AimaBlueProtocol {

    const val SVC_MAIN = "0000ff78-0000-1000-8000-00805f9b34fb"
    const val CHAR_BIND = "00007800-0000-1000-8000-00805f9b34fb"
    const val CHAR_CTRL = "00007801-0000-1000-8000-00805f9b34fb"
    const val CHAR_QUERY = "00007802-0000-1000-8000-00805f9b34fb"
    const val CHAR_REPORT = "00007803-0000-1000-8000-00805f9b34fb"

    // 7800 绑定鉴权指令
    const val BIND_CMD_AUTH = 0x03
    const val BIND_CMD_RESET_AUTH = 0x05
    const val BIND_CMD_HEART = 0x11
    const val BIND_RESP_AUTH = 0x83

    // 7801 控车指令
    const val CTRL_CMD_FORTIFY = 0x01   // 设防(1) / 撤防(0)
    const val CTRL_CMD_STARTUP = 0x02   // 上电(1) / 断电(0)
    const val CTRL_CMD_FIND = 0x04      // 寻车鸣笛 [1, 3]
    const val CTRL_CMD_SEAT = 0x0B      // 开座垫 [1]

    // 7802 查询指令
    const val QUERY_CMD_POWER = 0x02    // 上下电状态 → 0x82 [power]
    const val QUERY_CMD_BATTERY = 0x03  // 电池A状态 → 0x83 [voltage, ?, level(0..100), ...]
    const val QUERY_CMD_LOCK = 0x08     // 安防状态 → 0x88 [lock]

    private val rng = SecureRandom()

    data class DecodedFrame(val cmd: Int, val body: ByteArray)

    fun crc16(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = (crc xor ((b.toInt() and 0xFF) shl 8)) and 0xFFFF
            for (i in 0 until 8) {
                crc = if ((crc and 0x8000) == 0x8000) {
                    ((crc shl 1) and 0xFFFF) xor 0xA8B3
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc
    }

    private fun calcCrcLo(cmd: Int, body: ByteArray): Int {
        val tmp = ByteArray(body.size + 3)
        tmp[0] = (body.size + 2).toByte()
        tmp[1] = cmd.toByte()
        tmp[2] = 0
        System.arraycopy(body, 0, tmp, 3, body.size)
        return crc16(tmp) and 0xFF
    }

    private fun aesEcbEncrypt(plain: ByteArray, key: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/ECB/PKCS7Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return c.doFinal(plain)
    }

    private fun aesEcbDecrypt(cipher: ByteArray, key: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/ECB/PKCS7Padding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return c.doFinal(cipher)
    }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    fun encode(cmd: Int, body: ByteArray, key: ByteArray?): ByteArray {
        val crcLo = calcCrcLo(cmd, body)
        val plain = ByteArray(body.size + 2)
        plain[0] = cmd.toByte()
        plain[1] = crcLo.toByte()
        System.arraycopy(body, 0, plain, 2, body.size)

        val payload = if (key != null) aesEcbEncrypt(plain, key) else plain
        val encFlag = if (key != null) 1 else 0
        val padLen = abs(payload.size - plain.size)
        val header = (encFlag shl 7) or (padLen and 0x8F)

        val out = ByteArray(payload.size + 2)
        out[0] = header.toByte()
        out[1] = payload.size.toByte()
        System.arraycopy(payload, 0, out, 2, payload.size)
        return out
    }

    fun decode(raw: ByteArray, key: ByteArray?): DecodedFrame? {
        if (raw.size < 4) return null
        val header = raw[0].toInt() and 0xFF
        val len = raw[1].toInt() and 0xFF
        if (raw.size < 2 + len) return null
        val payload = raw.copyOfRange(2, 2 + len)
        val encrypted = (header and 0x80) != 0
        val plain = if (encrypted) {
            if (key == null || payload.size % 16 != 0) return null
            runCatching { aesEcbDecrypt(payload, key) }.getOrNull() ?: return null
        } else {
            payload
        }
        if (plain.size < 2) return null
        val cmd = plain[0].toInt() and 0xFF
        val gotCrc = plain[1].toInt() and 0xFF
        val body = plain.copyOfRange(2, plain.size)
        val expectCrc = calcCrcLo(cmd, body)
        if (gotCrc != expectCrc) return null
        return DecodedFrame(cmd, body)
    }

    /** 7800 重新鉴权帧（明文）：body = rand16 || SHA256(rand16 || k1) */
    fun resetAuthFrame(k1: ByteArray): ByteArray {
        val r16 = ByteArray(16).also { rng.nextBytes(it) }
        val sig = sha256(r16, k1)
        return encode(BIND_CMD_RESET_AUTH, r16 + sig, null)
    }

    /** 7800 设备鉴权帧（k1 加密）：cmd=0x03, body=[0] */
    fun authDeviceFrame(k1: ByteArray): ByteArray {
        return encode(BIND_CMD_AUTH, byteArrayOf(0x00), k1)
    }

    /** 会话密钥派生：sk = SHA256(k1 || r83)[0..16] */
    fun deriveSessionKey(k1: ByteArray, r83: ByteArray): ByteArray {
        return sha256(k1, r83).copyOfRange(0, 16)
    }

    /** 7800 心跳包（明文）：cmd=0x11, body=[0xFF] */
    fun heartFrame(): ByteArray {
        return encode(BIND_CMD_HEART, byteArrayOf(0xFF.toByte()), null)
    }

    /** 7801 控车指令（sk 加密），映射原有 commandId 常量 */
    fun controlFrame(commandId: Int, param: Int, sk: ByteArray): ByteArray? {
        return when (commandId) {
            AimaProtocol.CMD_BEEP -> encode(CTRL_CMD_FIND, byteArrayOf(0x01, 0x03), sk)
            AimaProtocol.CMD_LOCK -> encode(CTRL_CMD_FORTIFY, byteArrayOf(if (param != 0) 1 else 0), sk)
            AimaProtocol.CMD_POWER -> encode(CTRL_CMD_STARTUP, byteArrayOf(if (param != 0) 1 else 0), sk)
            AimaProtocol.CMD_SEAT -> encode(CTRL_CMD_SEAT, byteArrayOf(0x01), sk)
            else -> null
        }
    }

    /** 7802 查询上下电状态 */
    fun queryPowerFrame(sk: ByteArray): ByteArray = encode(QUERY_CMD_POWER, ByteArray(0), sk)

    /** 7802 查询安防状态 */
    fun queryLockFrame(sk: ByteArray): ByteArray = encode(QUERY_CMD_LOCK, ByteArray(0), sk)

    /** 7802 查询电池A状态（应答 0x83 body[2]=电量%） */
    fun queryBatteryFrame(sk: ByteArray): ByteArray = encode(QUERY_CMD_BATTERY, ByteArray(0), sk)
}
