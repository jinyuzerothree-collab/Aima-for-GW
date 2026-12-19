package com.watchbetter.aimawatch

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.TreeMap
import kotlin.concurrent.thread

/**
 * 爱玛出行免 Root 云端取钥匙客户端（逆向自爱玛出行 5.9.6 adb_http_v2）：
 * 1. POST /user/appUser/sendSmsCode  (mobile, type="2")
 * 2. POST /user/appUser/ssoLoginBySms (mobile, smsCode) -> Bearer token
 * 3. POST /veh/userVehicleRelation/myVehicleList -> 拉取全量蓝牙钥匙（mac/key/uuid/名称）直接写入车库
 */
object AimaCloudApi {
    private const val BASE_URL = "https://app.aimaiot.cn"
    private const val SIGN_SECRET = "doTVIzldF06eFQf0vBIinsZS3piuFEMJ"
    private const val NONCE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val rng = SecureRandom()

    private fun createNonce(): String {
        val sb = StringBuilder(20)
        repeat(20) { sb.append(NONCE_CHARS[rng.nextInt(NONCE_CHARS.length)]) }
        return sb.toString()
    }

    private fun sha1Upper(text: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val digest = md.digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }
    }

    /** 按官方 AdbRequestMethod._sign 规则生成签名（已对照实车 aimaNet.log 100% 校验） */
    private fun buildSignedBody(signUrlPath: String, extra: Map<String, Any> = emptyMap()): String {
        val sorted = TreeMap<String, Any>()
        sorted["nonce"] = createNonce()
        sorted["timestamp"] = System.currentTimeMillis()
        sorted["url"] = signUrlPath
        for ((k, v) in extra) sorted[k] = v

        val beforeSign = buildString {
            append(SIGN_SECRET)
            for ((k, v) in sorted) {
                append(k)
                append(v.toString())
            }
            append(SIGN_SECRET)
        }
        val sign = sha1Upper(beforeSign)

        val json = JSONObject()
        for ((k, v) in sorted) json.put(k, v)
        json.put("sign", sign)
        return json.toString()
    }

    private fun postJson(fullPath: String, signUrlPath: String, extra: Map<String, Any> = emptyMap(), token: String? = null): JSONObject {
        val conn = (URL(BASE_URL + fullPath).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("accept", "application/json;charset=UTF-8")
            setRequestProperty("brandType", "0")
            setRequestProperty("deviceType", "ANDROID")
            setRequestProperty("platformId", "android")
            setRequestProperty("currentVersion", "5.9.6")
            if (!token.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        val bodyBytes = buildSignedBody(signUrlPath, extra).toByteArray(Charsets.UTF_8)
        conn.outputStream.use { it.write(bodyBytes) }

        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()
        return JSONObject(text)
    }

    fun sendSmsCode(mobile: String): Result<String> = runCatching {
        val resp = postJson(
            fullPath = "/user/appUser/sendSmsCode",
            signUrlPath = "/appUser/sendSmsCode",
            extra = mapOf("mobile" to mobile.trim(), "type" to "2")
        )
        if (resp.optInt("code", -1) != 0) {
            error(resp.optString("message", "发送验证码失败"))
        }
        "验证码已发送"
    }

    fun loginBySmsAndFetchVehicles(ctx: Context, mobile: String, smsCode: String): Result<List<Vehicle>> = runCatching {
        val loginResp = postJson(
            fullPath = "/user/appUser/ssoLoginBySms",
            signUrlPath = "/appUser/ssoLoginBySms",
            extra = mapOf("mobile" to mobile.trim(), "smsCode" to smsCode.trim())
        )
        if (loginResp.optInt("code", -1) != 0) {
            error(loginResp.optString("message", "登录失败"))
        }
        val data = loginResp.optJSONObject("data")
        val token = extractToken(data) ?: extractToken(loginResp)
            ?: error("未获取到登录令牌")

        fetchVehiclesByToken(ctx, token).getOrThrow()
    }

    fun fetchVehiclesByToken(ctx: Context, token: String): Result<List<Vehicle>> = runCatching {
        val resp = postJson(
            fullPath = "/veh/userVehicleRelation/myVehicleList",
            signUrlPath = "/userVehicleRelation/myVehicleList",
            token = token.removePrefix("Bearer ").trim()
        )
        if (resp.optInt("code", -1) != 0) {
            error(resp.optString("message", "拉取车辆列表失败"))
        }
        val arr = resp.optJSONArray("data") ?: JSONArray()
        val out = mutableListOf<Vehicle>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val mac = o.optString("bluetoothMac", "").trim().uppercase()
            val key = o.optString("bluetoothKey", "").trim()
            if (mac.isEmpty() || key.isEmpty()) continue
            val uuid = o.optString("uuid", "").ifEmpty { o.optString("userId", "") }
            val nick = o.optString("vehicleNick", "").ifEmpty { o.optString("vehicleType", "我的爱玛") }
            val bleVer = o.optString("bleVersion", "2")
            val hasSeat = o.optInt("saddleLock", 0) != 0
            val imgUrl = o.optString("vehicleImageUrl", "").trim()
            val localPhoto = if (imgUrl.startsWith("http")) downloadVehicleImage(ctx, mac, imgUrl) else null
            out.add(
                Vehicle(
                    id = mac,
                    name = nick.take(12),
                    mac = mac,
                    key = key,
                    userId = uuid,
                    type = if (bleVer.startsWith("1")) "1" else "2",
                    hasSeat = hasSeat,
                    hasQuery = true,
                    photoUri = localPhoto
                )
            )
        }
        if (out.isEmpty()) error("账号下未找到带蓝牙钥匙的车辆")
        out
    }

    /** 自动下载官方车型图并等比缩放缓存到本地 filesDir，免去用户手动导入 */
    private fun downloadVehicleImage(ctx: Context, mac: String, urlStr: String): String? = runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
        }
        val raw = conn.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
        conn.disconnect()
        if (raw == null) return@runCatching null
        val maxW = 360
        val scaled = if (raw.width > maxW) {
            val h = (raw.height.toFloat() * maxW / raw.width).toInt().coerceAtLeast(1)
            android.graphics.Bitmap.createScaledBitmap(raw, maxW, h, true).also { raw.recycle() }
        } else raw
        val outFile = java.io.File(ctx.filesDir, "veh_${mac.replace(":", "")}.png")
        outFile.outputStream().use { scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, it) }
        scaled.recycle()
        outFile.absolutePath
    }.getOrNull()

    private fun extractToken(o: JSONObject?): String? {
        if (o == null) return null
        for (k in listOf("access_token", "accessToken", "token")) {
            val v = o.optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") return v
        }
        val nested = o.optJSONObject("tokenInfo") ?: o.optJSONObject("userToken")
        return if (nested != null) extractToken(nested) else null
    }

    /** 手表端免 Root 登录拉取钥匙弹窗（手机号 + 验证码直接写入车库） */
    fun showLoginDialog(ctx: Context, appState: AimaAppState) {
        val main = Handler(Looper.getMainLooper())
        val pad = (14 * ctx.resources.displayMetrics.density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val statusTv = TextView(ctx).apply {
            text = "免 Root 直连爱玛账号拉取蓝牙钥匙"
            textSize = 12f
        }
        val phoneEt = EditText(ctx).apply {
            hint = "爱玛手机号"
            inputType = InputType.TYPE_CLASS_PHONE
        }
        val sendBtn = Button(ctx).apply {
            text = "发送验证码"
        }
        val codeEt = EditText(ctx).apply {
            hint = "6位短信验证码"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        root.addView(statusTv)
        root.addView(phoneEt)
        root.addView(sendBtn)
        root.addView(codeEt)

        val scroll = ScrollView(ctx).apply { addView(root) }

        sendBtn.setOnClickListener {
            val phone = phoneEt.text.toString().trim()
            if (phone.length < 11) {
                statusTv.text = "请输入完整 11 位手机号"
                return@setOnClickListener
            }
            sendBtn.isEnabled = false
            statusTv.text = "正在发送验证码…"
            thread {
                val res = sendSmsCode(phone)
                main.post {
                    sendBtn.isEnabled = true
                    statusTv.text = res.fold(
                        onSuccess = { "✓ 验证码已发到手机，请填写" },
                        onFailure = { "✗ ${it.message}" }
                    )
                }
            }
        }

        val dlg = AlertDialog.Builder(ctx)
            .setTitle("免 Root 登录取钥匙")
            .setView(scroll)
            .setPositiveButton("登录并导入", null)
            .setNegativeButton("取消", null)
            .create()

        dlg.setOnShowListener {
            val okBtn = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            okBtn.setOnClickListener {
                val phone = phoneEt.text.toString().trim()
                val code = codeEt.text.toString().trim()
                if (phone.length < 11 || code.length < 4) {
                    statusTv.text = "请先填手机号和验证码"
                    return@setOnClickListener
                }
                okBtn.isEnabled = false
                statusTv.text = "正在登录并拉取车辆钥匙…"
                thread {
                    val res = loginBySmsAndFetchVehicles(ctx, phone, code)
                    main.post {
                        okBtn.isEnabled = true
                        res.fold(
                            onSuccess = { list ->
                                list.forEach { Garage.upsert(ctx, appState.vehicles, it) }
                                Toast.makeText(ctx, "已导入 ${list.size} 辆车钥匙", Toast.LENGTH_LONG).show()
                                dlg.dismiss()
                            },
                            onFailure = {
                                statusTv.text = "✗ ${it.message}"
                            }
                        )
                    }
                }
            }
        }
        dlg.show()
    }
}
