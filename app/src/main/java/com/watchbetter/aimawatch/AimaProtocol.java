package com.watchbetter.aimawatch;

/**
 * 爱玛二代车（V2）BLE 协议帧编解码。
 * 逆向自 com.aimatech.adb_bluetooth_plugin + com.example.btInteraction（爱玛出行 5.9.6）。
 * 详见 Analysis/AIMA-BLE-PROTOCOL.md
 */
public final class AimaProtocol {

    // 静态密钥（二代车，硬编码于爱玛出行 APK）
    static final byte[] OUTER_AES_KEY = hex("FBBEC2E10221F96FB56E625AB71D91B2");
    static final byte[] OUTER_AES_IV = hex("E3177768FB213BAE066632E3676575F8");
    static final byte[] STATIC_HMAC_KEY = "01234567890123456789012345678912".getBytes();

    // 帧头
    private static final byte[] HEAD = {0x25, 0x25}; // %%
    private static final byte[] LAYER2_HEAD = {0x40, 0x40}; // @@

    // 帧类型 (byte5 group / byte6 type)
    static final byte GROUP_LINK = 1;
    static final byte TYPE_BIND = 1;
    static final byte TYPE_CONNECT = 2;
    static final byte TYPE_CHECK = 3;
    static final byte GROUP_CTRL = 3;
    static final byte TYPE_CMD = 1;
    static final byte TYPE_SETTING = 2;
    static final byte TYPE_QUERY = 3;
    static final byte TYPE_SENSING = 4;
    static final byte TYPE_SETTING_QUERY = 5;

    // 应用层指令（commandId → 车端 cmd 字节）
    public static final int CMD_BEEP = 1;      // 鸣笛寻车
    public static final int CMD_LOCK = 2;      // 上锁/设防（param 1）/解锁（param 0）
    public static final int CMD_POWER = 3;     // 上电/启动（1）/断电（0）
    public static final int CMD_SEAT = 4;      // 座垫
    public static final int CMD_TAILBOX = 16;  // 尾箱

    static final int CMD_MAP[] = {0x01, 0x02, 0x03, 0x04, 0x10};

    private AimaProtocol() {}

    static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) {
            String h = Integer.toHexString(v & 0xFF);
            if (h.length() == 1) sb.append('0');
            sb.append(h.toUpperCase());
        }
        return sb.toString();
    }

    static byte[] short2byte(short v) {
        return new byte[]{(byte) (v >> 8), (byte) v};
    }

    static int bytes2int(byte[] b) {
        int r = 0;
        for (byte v : b) r = (r << 8) | (v & 0xFF);
        return r;
    }

    static byte[] concat(byte[]... arrays) {
        int len = 0;
        for (byte[] a : arrays) len += a.length;
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, out, pos, a.length);
            pos += a.length;
        }
        return out;
    }

    /** XOR 校验字节：逐字节异或 */
    private static byte xorCheck(byte[] data) {
        byte x = 0;
        for (byte v : data) x ^= v;
        return x;
    }

    /**
     * 构造完整发送帧（二代车）。
     * layer2 = 40 40 <type> FE len(2) payload
     * 明文   = 25 25 01 00 group type last len(2) layer2
     * 明文追加 XOR → AES/CBC/PKCS7 → 密文 || HMAC(hex(密文).ascii)
     */
    static byte[] buildFrame(byte group, byte type, byte last, byte[] payload) {
        byte[] layer2 = concat(LAYER2_HEAD, new byte[]{type, (byte) 0xFE},
                short2byte((short) payload.length), payload);
        byte[] plain = concat(HEAD, new byte[]{0x01, 0x00, group, type, last},
                short2byte((short) layer2.length), layer2);
        plain = concat(plain, new byte[]{xorCheck(plain)});
        byte[] cipher = AesCrypto.encrypt(plain, OUTER_AES_KEY, OUTER_AES_IV);
        byte[] hmac = AesCrypto.hmacSha256(toHex(cipher).getBytes(), STATIC_HMAC_KEY);
        return concat(cipher, hmac);
    }

    /** 控制指令 payload：time6 | serial(2) | cmd | param */
    public static byte[] commandFrame(short serial, int cmdByte, int param) {
        byte[] payload = concat(time6(), short2byte(serial), new byte[]{(byte) cmdByte, (byte) param});
        return buildFrame(GROUP_CTRL, TYPE_CMD, (byte) 0, payload);
    }

    /** 状态查询 payload：time6 | serial(2) */
    public static byte[] queryFrame(short serial) {
        return buildFrame(GROUP_CTRL, TYPE_QUERY, (byte) 0, concat(time6(), short2byte(serial)));
    }

    /** 时间六字节（供 Kotlin 层组帧） */
    public static byte[] time6() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return new byte[]{
                (byte) (c.get(java.util.Calendar.YEAR) - 2000),
                (byte) (c.get(java.util.Calendar.MONTH) + 1),
                (byte) c.get(java.util.Calendar.DAY_OF_MONTH),
                (byte) c.get(java.util.Calendar.HOUR_OF_DAY),
                (byte) c.get(java.util.Calendar.MINUTE),
                (byte) c.get(java.util.Calendar.SECOND)};
    }

    /** 自动上下电设置帧（V2 type=2）：payload = time6 | serial(2) | paramType | short(value) */
    public static byte[] buildSettingFrame(byte[] payload) {
        return buildFrame(GROUP_CTRL, TYPE_SETTING, (byte) 0, payload);
    }

    /** 感应解锁设置帧（V2 type=4）：payload = time6 | serial(2) | dir | onoff */
    public static byte[] buildSensingFrame(byte[] payload) {
        return buildFrame(GROUP_CTRL, TYPE_SENSING, (byte) 0, payload);
    }

    /** 连接握手（V2）：[0x00] | uuid | keyBluetooth；layer2 = [0x02, 0xFE, len(2), serial(2)] | payload */
    public static byte[] connectFrame(String uuid, String keyBluetooth, short serial) {
        byte[] payload = concat(new byte[]{0x00},
                uuid.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                keyBluetooth.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] layer2 = concat(new byte[]{TYPE_CONNECT, (byte) 0xFE},
                short2byte((short) payload.length), short2byte(serial), payload);
        byte[] plain = concat(HEAD, new byte[]{0x01, 0x00, GROUP_LINK, TYPE_CONNECT, 0x00},
                short2byte((short) layer2.length), layer2);
        plain = concat(plain, new byte[]{xorCheck(plain)});
        byte[] cipher = AesCrypto.encrypt(plain, OUTER_AES_KEY, OUTER_AES_IV);
        byte[] hmac = AesCrypto.hmacSha256(toHex(cipher).getBytes(), STATIC_HMAC_KEY);
        return concat(cipher, hmac);
    }

    /** 绑定握手（V2，type=1）：[0x00] | uuid | keyBluetooth；layer2 = [0x01, 0xFE, len(2), serial(2)] | payload */
    public static byte[] bindFrame(String uuid, String keyBluetooth, short serial) {
        byte[] payload = concat(new byte[]{0x00},
                uuid.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                keyBluetooth.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] layer2 = concat(new byte[]{TYPE_BIND, (byte) 0xFE},
                short2byte((short) payload.length), short2byte(serial), payload);
        byte[] plain = concat(HEAD, new byte[]{0x01, 0x00, GROUP_LINK, TYPE_BIND, 0x00},
                short2byte((short) layer2.length), layer2);
        plain = concat(plain, new byte[]{xorCheck(plain)});
        byte[] cipher = AesCrypto.encrypt(plain, OUTER_AES_KEY, OUTER_AES_IV);
        byte[] hmac = AesCrypto.hmacSha256(toHex(cipher).getBytes(), STATIC_HMAC_KEY);
        return concat(cipher, hmac);
    }

    /**
     * 解析车端应答。
     * 输入 = 26 26 | 密文(16的倍数) | HMAC(32B)
     * 校验 HMAC 后 AES 解密返回明文，失败返回 null。
     */
    public static byte[] parseResponse(byte[] data) {
        if (data == null || data.length < 2 + 16 + 32) return null;
        if ((data[0] & 0xFF) != 0x26 || (data[1] & 0xFF) != 0x26) return null;
        int bodyLen = data.length - 2 - 32;
        if (bodyLen % 16 != 0) return null;
        try {
            byte[] body = new byte[bodyLen];
            System.arraycopy(data, 2, body, 0, bodyLen);
            byte[] expectedHmac = AesCrypto.hmacSha256(toHex(body).getBytes(), STATIC_HMAC_KEY);
            for (int i = 0; i < 32; i++) {
                if (expectedHmac[i] != data[2 + bodyLen + i]) return null;
            }
            return AesCrypto.decrypt(body, OUTER_AES_KEY, OUTER_AES_IV);
        } catch (Exception e) {
            return null;
        }
    }

    /** 明文应答类型：byte9 */
    public static int respType(byte[] plain) {
        return plain.length > 9 ? (plain[9] & 0xFF) : -1;
    }

    /** 明文应答结果：byte10 == 1 成功 */
    public static boolean respOk(byte[] plain) {
        return plain.length > 10 && plain[10] == 0x01;
    }

    /**
     * 类型 0x40 命令应答 → result 子结构（= 明文[9:]，对应原版 Hex 索引 18）。
     * result[0..1]=40 40, result[2]=子类型 1命令 2设置 3查询 4感应 5设置查询
     * result[3]=01 成功
     */
    public static byte[] resp40Result(byte[] plain) {
        if (respType(plain) != 0x40 || plain.length <= 9) return null;
        byte[] r = new byte[plain.length - 9];
        System.arraycopy(plain, 9, r, 0, r.length);
        return r;
    }

    /** 查询应答 → 状态 JSON（鸣笛/锁/电源/座垫） */
    public static String parseQueryResult(byte[] result) {
        if (result == null || result.length < 25) return null;
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("time", System.currentTimeMillis());
            o.put("beep", result[21] & 0xFF);
            o.put("lock", result[22] & 0xFF);
            o.put("power", result[23] & 0xFF);
            o.put("seat", result[24] & 0xFF);
            return o.toString();
        } catch (Exception e) {
            return null;
        }
    }
}
