package com.doubao.autocheckin;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 2.1.66：设备绑定 + 7 天试用 + 付费激活（离线，不需要服务器）。
 *
 * 1) 机器码 / 识别号由 App 自己算，用户不需要填：
 *    机器码 = SHA-256(ANDROID_ID + 品牌/厂商/机型/设备/主板/硬件 + 固定盐) 前 16 位（4 组 4 位）；
 *    识别号 = 同一哈希再取 8 位（4+4）。
 *    ANDROID_ID 在 Android 8+ 按「签名 + 用户 + 设备」固定，卸载重装/覆盖升级都不变。
 *
 * 2) 激活码带「套餐 + 签发日期」，由卖家手上的生成器算出，本地校验：
 *    M-20261228-XXXX-XXXX-XXXX-XXXX  → 30 天
 *    Y-20261228-XXXX-XXXX-XXXX-XXXX  → 365 天
 *    校验串 = HMAC-SHA256(密钥, 机器码|识别号|套餐|签发日期)，取 16 位 32 进制。
 *    到期时间 = 签发日期 + 套餐天数；买两次取最晚的那次（续费往后顺延）。
 *
 * 3) 试用 7 天从第一次打开算。试用起点/激活记录写四处，卸载重装不重置：
 *    Android/media/<包名>/.didi_license（应用专属媒体目录，卸载不删）
 *    /sdcard/Pictures/didi/.didi_license_bak（截图目录里再藏一份）
 *    /data/local/tmp/.didi_license（root 可写）
 *    私有 license.dat（兜底）
 *    四份都带 HMAC 签名，读取取最早试用起点、最晚到期；全被改则判过期。
 */
public final class License {

    public static final int TRIAL_DAYS = 7;
    private static final long DAY_MS = 86400000L;
    private static final long TRIAL_MS = TRIAL_DAYS * DAY_MS;

    /** 与「激活码生成器.html」里的密钥必须一致，改这里就要同步改生成器。 */
    private static final String SECRET = "xoJ-didi-checkin-2026-license-v1";

    public static final String PLAN_MONTH = "M";
    public static final String PLAN_YEAR = "Y";

    // 2.1.81（用户口径）：试用/激活记录只能放在「没 root 读不到也改不了」的系统目录
    private static final String ROOT_FILE = "/data/local/tmp/.didi_license";
    private static final String SYS_FILE = "/data/system/.didi_license";
    private static final String PRIV_FILE = "license.dat";
    /** 2.1.92：无 root 手机唯一跨卸载能活下来的位置——需要「所有文件访问」权限。 */
    public static final String PUBLIC_FILE = "/storage/emulated/0/Documents/didi/didi_license.dat";

    /**
     * 2.1.388：系统设置里的那一份——实测「Android/media/&lt;包名&gt;」会被卸载连目录一起删掉，
     * MediaStore 里的副本重装后又读不出来，只有 Settings 里的键值：卸载、清数据都不删，
     * 而且「读」任何 App 都能做（「写」需要一次性给「修改系统设置」/「WRITE_SECURE_SETTINGS」）。
     */
    private static final String SYS_KEY = "didi_license_v2";
    private static final String SEC_KEY = "didi_license_v2";
    private static boolean sysWriteWarned;
    private static boolean secWriteWarned;
    private static boolean sysWriteOk;
    private static String systemWriteReason = "";
    /** 本次进程里最后一次成功读到跨卸载记录的来源（写日志用）。 */
    private static String lastSource = "";
    private static boolean crossLogged;

    /** 「修改系统设置」权限（Settings.System 写权限，用户在系统设置里一键给，Adb 也可 appops 授权）。 */
    public static boolean canWriteSystemSettings(Context c) {
        try {
            return Settings.System.canWrite(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 2.1.390：「所有文件访问」——开了之后 /sdcard/Documents/didi 里的副本才能在卸载重装后读回来。 */
    public static boolean canAllFiles(Context c) {
        return canPublic();
    }

    public static void askAllFilesAccess(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                android.content.Intent it = new android.content.Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:" + c.getPackageName()));
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(it);
                return;
            }
            android.content.Intent it = new android.content.Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + c.getPackageName()));
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
        } catch (Throwable t) {
            Logger.log(c, "授权：打不开「所有文件访问」页（" + t + "）");
        }
    }

    /** 引导用户去开「修改系统设置」；成功与否直接反映在 canWriteSystemSettings()。 */
    public static void askSystemSettingsPermission(Context c) {
        try {
            android.content.Intent it = new android.content.Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    android.net.Uri.parse("package:" + c.getPackageName()));
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
        } catch (Throwable t) {
            Logger.log(c, "授权：打不开「修改系统设置」页（" + t + "）");
        }
    }

    /**
     * 2.1.389：Settings.System 的直接写入。SDK 的 Settings.System.putString() 在本机抛
     * IllegalArgumentException（"You cannot keep your settings in the secure settings."），
     * 所以改成直接对 provider 做 update/insert——和系统 settings 命令走同一条路。
     */
    private static boolean putSystemString(Context c, String name, String value) {
        try {
            android.content.ContentResolver cr = c.getContentResolver();
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put("name", name);
            cv.put("value", value);
            int n = cr.update(Settings.System.CONTENT_URI, cv, "name=?", new String[]{name});
            if (n > 0) {
                return true;
            }
            android.net.Uri u = cr.insert(Settings.System.CONTENT_URI, cv);
            if (u != null) {
                return true;
            }
        } catch (Throwable t) {
            systemWriteReason = String.valueOf(t);
        }
        try {
            return Settings.System.putString(c.getContentResolver(), name, value);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readSettingsCopy(Context c, boolean secure) {
        try {
            String v = secure
                    ? Settings.Secure.getString(c.getContentResolver(), SEC_KEY)
                    : Settings.System.getString(c.getContentResolver(), SYS_KEY);
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 把记录写进系统设置；写不进去就只在日志里说一次，靠其它副本兜着。 */
    private static void writeSettingsCopy(Context c, String body) {
        if (c == null || body == null || body.isEmpty()) {
            return;
        }
        if (!sysWriteOk) {
            if (canWriteSystemSettings(c)) {
                if (putSystemString(c, SYS_KEY, body)) {
                    sysWriteOk = true;
                    Logger.log(c, "授权：试用/激活记录已写进系统设置（" + SYS_KEY + "），卸载重装不会重新计时");
                } else if (!sysWriteWarned) {
                    sysWriteWarned = true;
                    Logger.log(c, "授权：写系统设置失败（本机 Settings.System 只允许系统应用写自定义键），"
                            + "跨卸载改为靠系统 Secure 与「所有文件访问」目录里的副本");
                }
            } else if (!sysWriteWarned) {
                sysWriteWarned = true;
                Logger.log(c, "授权：还没有「修改系统设置」权限，本次记录无法写进系统设置"
                        + "（开了之后卸载重装也不会重置试用）");
            }
        }
        try {
            Settings.Secure.putString(c.getContentResolver(), SEC_KEY, body);
        } catch (Throwable t) {
            if (!secWriteWarned) {
                secWriteWarned = true;
                Logger.log(c, "授权：写 Settings.Secure 被拒（" + t.getClass().getSimpleName()
                        + "，需要 WRITE_SECURE_SETTINGS）");
            }
        }
    }

    /** 有没有「所有文件访问」权限（Android 11+）；老系统靠读写外部存储权限，默认算有。 */
    public static boolean canPublic() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                return android.os.Environment.isExternalStorageManager();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
    /** 旧版放在用户可见目录的两份（2.1.80 及以前），升级时清掉。 */
    private static final String[] LEGACY_FILES = {
            "/storage/emulated/0/Android/media/com.doubao.autocheckin/.didi_license",
            "/storage/emulated/0/Pictures/didi/.didi_license_bak"
    };

    public static final int ST_EXPIRED = 0;
    public static final int ST_TRIAL = 1;
    public static final int ST_ACTIVE = 2;
    /** 2.1.79：还没点过「试用」——付费墙要显示试用按钮，点了才开始计时。 */
    public static final int ST_NEW = 3;

    private License() {
    }

    public static final class State {
        public int mode = ST_TRIAL;
        /** 试用或订阅的剩余天数。 */
        public int daysLeft = TRIAL_DAYS;
        public long trialStart = 0L;
        public long activeUntil = 0L;
        public String machine = "";
        public String idCode = "";
        /** 当前生效的套餐（M/Y），未激活为空。 */
        public String plan = "";

        public boolean canRun() {
            return mode == ST_ACTIVE || mode == ST_TRIAL;
        }

        public String desc() {
            if (mode == ST_ACTIVE) {
                return "已激活，剩余 " + daysLeft + " 天";
            }
            if (mode == ST_TRIAL) {
                return "试用中，还剩 " + daysLeft + " 天";
            }
            if (mode == ST_NEW) {
                // 2.1.411（用户口径）：重装后没开「所有文件访问」时，外置副本读不到，
                // 这时绝不能直接显示「7 天」骗人——先提示去开权限，开完立刻按真实剩余天数校准
                if (!canPublic()) {
                    return "待校准（开「所有文件访问」后按真实剩余天数显示，不是重新计 7 天）";
                }
                return "尚未开始试用（" + TRIAL_DAYS + " 天）";
            }
            return "试用/订阅已到期，需要激活";
        }

        /** 会员名：月卡 / 年卡（未激活返回空）。 */
        public String planLabel() {
            if (mode != ST_ACTIVE) {
                return "";
            }
            return PLAN_YEAR.equals(plan) ? "年卡会员" : "月卡会员";
        }
    }

    // ---------------------------------------------------------------- 机器码 / 识别号（自动识别）

    /**
     * 2.1.388（用户口径）：机器码一律用 IMEI。
     * Android 10+ 起 IMEI 只对系统/特权应用开放，普通安装的 App 调用 getImei() 会拿到 null 或抛 SecurityException，
     * 这种情况下退回「硬件锚点哈希」口径（同一套老算法，保证老激活码还能用），并把原因写进日志。
     */
    public static String machineCode(Context c) {
        String imei = imeiOf(c);
        if (!imei.isEmpty()) {
            memMachine = imei;
            return imei;
        }
        String m = hashMachine(c);
        if (m.isEmpty()) {
            // 2.1.232：身份没就绪（开机未解锁 / 系统还没给出 ANDROID_ID）时不许拿空值算出一个假机器码
            return memMachine == null ? "识别中…" : memMachine;
        }
        memMachine = m;
        return m;
    }

    /** 2.1.388：机器码上一代口径（硬件锚点哈希），只用于「老激活码继续认」和 IMEI 取不到时的兜底。 */
    public static String hashMachine(Context c) {
        String h = rawHash(c, "MACH");
        return h.isEmpty() ? "" : formatHex(h, 16, 4);
    }

    /** 2.1.388：本机读到的 IMEI（双卡都试）；取不到返回空串，原因见 imeiReason()。 */
    private static String memImei;
    private static boolean imeiTried;
    private static String imeiReason = "";

    public static String imeiReason() {
        return imeiReason;
    }

    /** IMEI 是 15 位数字（老机型 14 位）；MEID 是 14 位十六进制。 */
    private static boolean okImei(String v) {
        if (v == null) {
            return false;
        }
        String s = v.trim().toUpperCase();
        if (s.length() < 14 || s.length() > 16 || s.contains("UNKNOWN") || s.contains("000000")) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** 权限刚给下来时清掉缓存，重新探一次 IMEI。 */
    public static void resetImeiCache() {
        imeiTried = false;
        memImei = "";
        imeiReason = "";
    }

    public static String imeiOf(Context c) {
        if (imeiTried) {
            return memImei == null ? "" : memImei;
        }
        imeiTried = true;
        memImei = "";
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
                    c.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) {
                imeiReason = "TelephonyManager 不存在";
                return "";
            }
            int slots = 2;
            for (int i = 0; i < slots; i++) {
                String v = "";
                try {
                    v = tm.getImei(i);
                } catch (Throwable ignored) {
                }
                if (!okImei(v)) {
                    try {
                        v = tm.getMeid(i);
                    } catch (Throwable ignored) {
                    }
                }
                if (!okImei(v)) {
                    try {
                        java.lang.reflect.Method m = tm.getClass().getMethod("getDeviceId", int.class);
                        Object o = m.invoke(tm, i);
                        v = o == null ? "" : String.valueOf(o);
                    } catch (Throwable ignored) {
                    }
                }
                if (okImei(v)) {
                    memImei = v.trim().toUpperCase();
                    imeiReason = "IMEI（卡槽 " + (i + 1) + "）";
                    return memImei;
                }
            }
            imeiReason = "系统不给读 IMEI（Android 10+ 仅限系统/特权应用，本机是普通安装）";
        } catch (Throwable t) {
            imeiReason = "读 IMEI 被拒（" + t.getClass().getSimpleName() + "：Android 10+ 限制）";
        }
        try {
            String serial = android.os.Build.getSerial();
            if (okImei(serial)) {
                memImei = serial.trim().toUpperCase();
                imeiReason = "序列号（Build.getSerial）";
                return memImei;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 2.1.388：激活码校验要同时认 IMEI 口径与老哈希口径的码，不能因为换口径把已买的码作废。 */
    private static String[] machineCandidates(Context c) {
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        String primary = machineCode(c);
        if (!primary.isEmpty() && !"识别中…".equals(primary)) {
            list.add(primary);
        }
        String legacy = hashMachine(c);
        if (!legacy.isEmpty() && !list.contains(legacy)) {
            list.add(legacy);
        }
        return list.toArray(new String[0]);
    }

    public static String idCode(Context c) {
        String h = rawHash(c, "ID");
        if (h.isEmpty()) {
            return memIdCode == null ? "识别中…" : memIdCode;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            sb.append(ALPHABET.charAt(Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16) & 31));
        }
        String v = sb.substring(0, 4) + "-" + sb.substring(4);
        memIdCode = v;
        return v;
    }

    // ------------------------------------------------- 2.1.232：机器码/识别号稳定性加固（用户口径：唯一机器 ID，重启/重装都不许变）
    // 「机器码会变」的两个真实根因：
    //  1) Android 8+ 的 ANDROID_ID 是「签名 + 用户 + 设备」派生值。老实现每次现读现算，
    //     一旦签名换了（自己用 Android Studio 出的 debug 包）、切到分身/隐私空间用户、或 ROM 更新换值，
    //     机器码立刻变成另一串，已买激活随之作废。
    //  2) 开机 LOCKED_BOOT_COMPLETED 阶段（还没解锁）Settings 尚未就绪，getString 返回 null，
    //     老实现直接拿空串去哈希 → 算出另一个机器码，还会写进 machine.txt / 身份文件，
    //     用户看到的就是「重启后机器码变了」。
    // 现在的规则：首次读到有效 ANDROID_ID 就固化存档（私有目录 + /sdcard/Android/media/<包名>，卸载不删），
    // 之后一律以存档为准；读不到就重试，未解锁阶段既不读也不写；存档机型与当前机型不符（换了手机）才重新学。
    private static String memAnchor;    // 本进程确认过的硬件锚点
    private static String memMachine;
    private static String memIdCode;

    private static String identityMediaPath(Context c) {
        return "/sdcard/Android/media/" + c.getPackageName() + "/didi_identity.dat";
    }

    private static File identityPrivateFile(Context c) {
        return new File(c.getFilesDir(), "identity.txt");
    }

    private static boolean userUnlocked(Context c) {
        try {
            android.os.UserManager um = (android.os.UserManager)
                    c.getSystemService(android.content.Context.USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) {
            return true;
        }
    }

    private static String[] identityBodies(Context c) {
        return new String[]{readText(identityMediaPath(c)), readFile(identityPrivateFile(c))};
    }

    /** 从身份存档里取某个字段；存档机型与当前机型不一致（换了手机）就当没有存档。 */
    private static String archiveField(Context c, String key) {
        for (String body : identityBodies(c)) {
            if (body == null || body.isEmpty()) {
                continue;
            }
            String val = "";
            String model = "";
            for (String line : body.split("\n")) {
                line = line.trim();
                if (line.startsWith(key)) {
                    val = line.substring(key.length()).trim();
                } else if (line.startsWith("MODEL=")) {
                    model = line.substring(6).trim();
                }
            }
            if (!val.isEmpty() && !"null".equalsIgnoreCase(val)
                    && (model.isEmpty() || model.equalsIgnoreCase(android.os.Build.MODEL))) {
                return val;
            }
        }
        return "";
    }

    private static String savedAnchor(Context c) {
        return archiveField(c, "ANCHOR=");
    }

    private static String savedAid(Context c) {
        return archiveField(c, "AID=");
    }

    private static void saveIdentity(Context c, String aid, String anchor) {
        String body = "# 滴滴充电自动签到 设备身份存档（首次识别写入，卸载重装也在，别删）\n"
                + "ANCHOR=" + anchor + "\n"
                + "AID=" + aid + "\n"
                + "MODEL=" + android.os.Build.MODEL + "\n"
                + "T=" + fmt(System.currentTimeMillis()) + "\n";
        writeFile(identityPrivateFile(c), body);
        writeText(identityMediaPath(c), body);
        writeRootFile(new File("/data/local/tmp/.didi_identity"), body);
    }

    /**
     * 2.1.234：硬件锚点。优先级 Widevine deviceUniqueId（TEE 里烧的，装卸载/换签名/重启都不变）
     * → SoC 序列号 → ANDROID_ID。首次学到就固化存档，之后永远用存档里的那个，不再现读现算。
     */
    private static boolean wvTried;
    private static String wvValue;

    private static String widevineId() {
        if (wvTried) {
            return wvValue == null ? "" : wvValue;
        }
        wvTried = true;
        wvValue = "";
        android.media.MediaDrm drm = null;
        try {
            java.util.UUID wv = java.util.UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed");
            drm = new android.media.MediaDrm(wv);
            byte[] id = drm.getPropertyByteArray(android.media.MediaDrm.PROPERTY_DEVICE_UNIQUE_ID);
            if (id != null && id.length >= 16) {
                StringBuilder sb = new StringBuilder();
                for (byte b : id) {
                    sb.append(String.format("%02x", b));
                }
                wvValue = sb.toString();
            }
        } catch (Throwable ignored) {
        } finally {
            if (drm != null) {
                try {
                    drm.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return wvValue;
    }

    private static String readSerial(String path) {
        String v = smallFile(path);
        return ("不可读".equals(v) || "空".equals(v) || v.startsWith("不可读(")) ? "" : v;
    }

    private static String anchorValue(Context c) {
        if (memAnchor != null && !memAnchor.isEmpty()) {
            return memAnchor;
        }
        String saved = savedAnchor(c);
        if (!saved.isEmpty()) {
            memAnchor = saved;
            if (savedAid(c).isEmpty()) {
                String live = androidId(c);
                if (!live.isEmpty()) {
                    saveIdentity(c, live, saved);
                }
            }
            return saved;
        }
        if (!userUnlocked(c)) {
            // 开机还没解锁：系统设置读不到，绝不能用空值定身份
            return "";
        }
        String aid = savedAid(c);
        if (aid.isEmpty()) {
            aid = androidId(c);
        }
        String wv = widevineId();
        String anchor;
        if (!wv.isEmpty()) {
            anchor = "WV:" + wv;
        } else {
            String soc = readSerial("/sys/devices/soc0/serial_number");
            if (!soc.isEmpty()) {
                anchor = "SOC:" + soc;
            } else if (!aid.isEmpty()) {
                anchor = "AID:" + aid;
            } else {
                return "";
            }
        }
        memAnchor = anchor;
        saveIdentity(c, aid, anchor);
        Logger.log(c, "身份：锁定本机硬件锚点 " + anchor + "（之后重启/重装/换签名都按这份走）");
        return anchor;
    }

    private static final String ALPHABET = "0123456789ABCDEFGHJKLMNPQRSTUVWXYZ";

    /** 某套餐某天签发的激活码（App 端只用于校验，卖家侧发码工具用同一算法）。 */
    public static String expectedCode(Context c, String plan, int ymd) {
        return expectedCodeForMachine(machineCode(c), plan, ymd);
    }

    /** 2.1.68：激活码只跟「机器码」绑定（用户口径：激活只需要机器码作为唯一身份 ID）。 */
    public static String expectedCodeForMachine(String machine, String plan, int ymd) {
        String h = hmacHex(SECRET, machine + "|" + plan + "|" + ymd);
        StringBuilder sb = new StringBuilder();
        sb.append(plan).append('-').append(ymd).append('-');
        for (int i = 0; i < 16; i++) {
            int b = Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
            sb.append(ALPHABET.charAt(b & 31));
            if (i % 4 == 3 && i != 15) {
                sb.append('-');
            }
        }
        return sb.toString();
    }

    private static String rawHash(Context c, String tag) {
        String anchor = anchorValue(c);
        if (anchor.isEmpty()) {
            return "";   // 身份没就绪：不拿空值哈希出「假机器码」
        }
        String raw = anchor + "|"
                + android.os.Build.BRAND + "|" + android.os.Build.MANUFACTURER + "|"
                + android.os.Build.MODEL + "|" + android.os.Build.DEVICE + "|"
                + android.os.Build.BOARD + "|" + android.os.Build.HARDWARE + "|" + tag;
        return sha256Hex(raw + "|" + SECRET);
    }

    private static String formatHex(String hex, int len, int group) {
        String s = hex.substring(0, len).toUpperCase();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && i % group == 0) {
                sb.append('-');
            }
            sb.append(s.charAt(i));
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- 状态

    /**
     * 2.1.409（用户口径）：用户刚在系统页把「所有文件访问」/「修改系统设置」打开后，
     * 必须立刻把写副本的静态缓存清掉、重新读全部副本并按真实剩余天数校准，
     * 不能等用户手点「试用」（那样会重新计时成 7 天）。
     */
    public static void reload(Context c) {
        try {
            crossLogged = false;
            lastSavedKey = null;
            lastSeenReal = false;
            lastSource = "";
            sysWriteOk = false;
            sysWriteWarned = false;
            secWriteWarned = false;
            State st = state(c);
            Logger.log(c, "授权：授权状态已重算（" + st.mode + "，剩余 " + st.daysLeft + " 天）");
        } catch (Throwable t) {
            Logger.log(c, "授权：重算失败（" + t + "）");
        }
    }

    /** 2.1.409：三项副本是否都写成功了（给界面/日志用）。 */
    public static String copyStatus(Context c) {
        return "所有文件访问=" + (canAllFiles(c) ? "已开" : "未开")
                + "，修改系统设置=" + (canWriteSystemSettings(c) ? "已开" : "未开")
                + "，系统副本=" + (sysWriteOk ? "已写" : "未写");
    }

    /** 2.1.81：付费墙模式下（没点过试用 / 试用用完 / 已到期），App 内后续逻辑一律不跑。 */
    public static boolean locked(Context c) {
        return !state(c).canRun();
    }

    public static State state(Context c) {
        appCtx = c == null ? appCtx : c.getApplicationContext();
        State st = new State();
        st.machine = machineCode(c);
        st.idCode = idCode(c);
        persistDeviceFile(c, st.machine, st.idCode);
        long now = System.currentTimeMillis();

        List<Info> all = loadAll(c);
        Info merged = merge(all);
        if (merged == null && !all.isEmpty()) {
            Logger.log(c, "授权：试用/激活记录签名校验全部失败（被改动或损坏），按已到期处理");
            st.mode = ST_EXPIRED;
            st.trialStart = now - (TRIAL_DAYS + 1) * DAY_MS;
            return st;
        }
        if (merged == null) {
            merged = new Info();
            merged.trialStart = 0L;     // 2.1.79：试用要用户点「试用」才开始，首次运行不自动计时
            merged.firstSeen = now;
            merged.lastSeen = now;
            save(c, merged);
            Logger.log(c, "授权：首次运行，停在付费墙；点「试用 " + TRIAL_DAYS + " 天」后才开始计时");
        }

        // 时钟回拨保护：按「已见过的最晚时间」算，改回系统时间不能续命
        long clock = Math.max(now, merged.lastSeen);
        if (now + 6L * 3600_000L < merged.lastSeen) {
            Logger.log(c, "授权：系统时间被调早（记录 " + fmt(merged.lastSeen) + "，当前 " + fmt(now)
                    + "），按记录时间计算");
        }
        merged.lastSeen = Math.max(merged.lastSeen, now);

        st.trialStart = merged.trialStart;

        // 1) 有效激活码优先：2.1.89 改成把每张码的 [签发日, 签发日+天数) 区间按时间排序后拼接，
        //    重叠/紧接着买的（提前续费）天数叠加；中间断档的，新码从自己的签发日重新起算，不白送空档。
        java.util.ArrayList<Parsed> segs = new java.util.ArrayList<>();
        for (String act : merged.acts) {
            Parsed p = parseAct(c, act);
            if (p == null || p.issue <= 0L) {
                continue;
            }
            segs.add(p);
        }
        segs.sort((a, b) -> Long.compare(a.issue, b.issue));
        long bestUntil = 0L;
        String bestPlan = "";
        String curPlan = "";
        if (!segs.isEmpty()) {
            long cursor = segs.get(0).issue;
            for (Parsed p : segs) {
                int days = PLAN_YEAR.equals(p.plan) ? 365 : 30;
                long start = Math.max(p.issue, cursor);   // 与上一段重叠 → 接在上一段后面
                long end = start + days * DAY_MS;
                if (end > cursor) {
                    cursor = end;
                    curPlan = p.plan;
                }
                if (cursor >= clock && curPlan.isEmpty()) {
                    curPlan = p.plan;
                }
            }
            bestUntil = cursor;
            // 展示用的套餐名：取「当前时刻落在哪一段」的套餐
            String cover = "";
            long c2 = segs.get(0).issue;
            for (Parsed p : segs) {
                int days = PLAN_YEAR.equals(p.plan) ? 365 : 30;
                long start = Math.max(p.issue, c2);
                long end = start + days * DAY_MS;
                if (end > c2) {
                    c2 = end;
                    if (clock >= start && clock < end) {
                        cover = p.plan;
                    }
                }
            }
            bestPlan = cover.isEmpty() ? curPlan : cover;
        }
        st.activeUntil = bestUntil;
        st.plan = bestPlan;
        if (bestUntil > clock) {
            st.mode = ST_ACTIVE;
            st.daysLeft = (int) Math.ceil((bestUntil - clock) / (double) DAY_MS);
            save(c, merged);
            return st;
        }

        // 2) 没有有效订阅就看试用；从没点过「试用」→ 付费墙上还要给试用按钮
        if (merged.trialStart <= 0L) {
            st.mode = ST_NEW;
            st.daysLeft = TRIAL_DAYS;
            save(c, merged);
            return st;
        }
        long used = clock - merged.trialStart;
        long left = TRIAL_MS - used;
        if (left <= 0) {
            st.mode = ST_EXPIRED;
            st.daysLeft = 0;
            Logger.log(c, "授权：试用已结束（起点 " + fmt(merged.trialStart) + "，已用 "
                    + (used / DAY_MS) + " 天），需要激活");
        } else {
            st.mode = ST_TRIAL;
            st.daysLeft = (int) Math.ceil(left / (double) DAY_MS);
        }
        if (!lastSource.isEmpty() && !crossLogged) {
            crossLogged = true;
            Logger.log(c, "授权：跨卸载记录来自 " + lastSource + "（试用起点 " + fmt(merged.trialStart)
                    + "，剩余 " + st.daysLeft + " 天，不重新计时）");
        }
        save(c, merged);
        return st;
    }

    /** 2.1.79：用户点了付费墙上的「试用」——从这一刻开始算 7 天，写进四处副本，卸载重装不重置。 */
    public static boolean startTrial(Context c) {
        Info info = merge(loadAll(c));
        if (info == null) {
            info = new Info();
            info.firstSeen = System.currentTimeMillis();
        }
        if (info.trialStart > 0L) {
            Logger.log(c, "授权：试用已经开过（起点 " + fmt(info.trialStart) + "），不再重新计时");
            return false;
        }
        long now = System.currentTimeMillis();
        info.trialStart = now;
        info.firstSeen = info.firstSeen > 0 ? info.firstSeen : now;
        info.lastSeen = Math.max(info.lastSeen, now);
        save(c, info);
        Logger.log(c, "授权：开始试用，起点 " + fmt(now) + "，" + TRIAL_DAYS + " 天后到期");
        return true;
    }

    /** 校验并保存激活码（30 天 / 365 天由码里的套餐位决定）。 */
    public static boolean activate(Context c, String input) {
        if (input == null) {
            return false;
        }
        String norm = normalized(input);
        // 2.1.85：套餐1+日期8+摘要16=25 位；旧版写 24，等于把所有合法码都拦掉
        if (norm.length() != 25) {
            Logger.log(c, "授权：激活码长度不对（" + norm + "，共 " + norm.length() + " 位，应为 25 位）");
            return false;
        }
        String plan = norm.substring(0, 1);
        int ymd;
        try {
            ymd = Integer.parseInt(norm.substring(1, 9));
        } catch (Throwable t) {
            return false;
        }
        String want = expectedCode(c, plan, ymd);
        if (!norm.equals(normalized(want))) {
            Logger.log(c, "授权：激活码与本机不匹配（输入 " + norm + "，本机对应 " + want + "）");
            return false;
        }
        Parsed p = parseAct(c, want);
        if (p == null || p.until < System.currentTimeMillis()) {
            Logger.log(c, "授权：激活码已过期（" + want + "）");
            return false;
        }
        Info info = merge(loadAll(c));
        if (info == null) {
            info = new Info();
            info.trialStart = System.currentTimeMillis();
            info.firstSeen = info.trialStart;
        }
        if (!info.acts.contains(normalize(want))) {
            info.acts.add(normalize(want));
        }
        info.lastSeen = Math.max(info.lastSeen, System.currentTimeMillis());
        save(c, info);
        Logger.log(c, "授权：激活成功（" + plan + " / " + ymd + "），到期 " + fmt(p.until)
                + "，机器码 " + machineCode(c));
        return true;
    }

    /** 2.1.68：把自动识别出来的机器码/识别号写进系统目录（卸载重装还在，方便对账与存档）。 */
    private static long lastPersistAt = 0L;

    private static void persistDeviceFile(Context c, String machine, String id) {
        // 2.1.232：身份没就绪 / 还没解锁，就不写身份文件，避免把「空 ANDROID_ID 算出来的假机器码」存档
        if (machine == null || machine.isEmpty() || anchorValue(c).isEmpty()) {
            return;
        }
        // root 写文件要起进程，别每次都写：一小时刷一次足够
        long now = System.currentTimeMillis();
        if (now - lastPersistAt < 3600_000L) {
            return;
        }
        lastPersistAt = now;
        String body = "# 滴滴充电自动签到 设备身份（App 自动识别，不需要填）\n"
                + "机器码=" + machine + "\n"
                + "识别号=" + id + "\n"
                + "ANDROID_ID=" + androidId(c) + "\n"
                + "硬件锚点=" + anchorValue(c) + "\n"
                + "品牌=" + android.os.Build.BRAND + "\n"
                + "厂商=" + android.os.Build.MANUFACTURER + "\n"
                + "机型=" + android.os.Build.MODEL + "\n"
                + "设备=" + android.os.Build.DEVICE + "\n"
                + "主板=" + android.os.Build.BOARD + "\n"
                + "硬件=" + android.os.Build.HARDWARE + "\n"
                + "更新时间=" + fmt(System.currentTimeMillis()) + "\n";
        // 2.1.81：身份文件也只放系统目录（没 root 读不到），用户不需要手动抄
        writeRootFile(new File("/data/local/tmp/.didi_machine"), body);
        writeText(new File(c.getFilesDir(), "machine.txt").getAbsolutePath(), body);
    }

    /** 2.1.68：激活存档（本机留一份，同时作为邮件的正文来源）。 */
    public static String buildActivationArchive(Context c, String code, String orderNo, long at) {
        State st = state(c);
        Parsed p = parseAct(c, code);
        String plan = p == null ? "?" : planName(p.plan);
        String until = p == null ? "?" : fmt(p.until);
        return "机器码：" + st.machine + "\n"
                + "识别号：" + st.idCode + "\n"
                + "套餐：" + plan + "\n"
                + "激活码：" + normalized(code) + "\n"
                + "订单号：" + (orderNo == null || orderNo.trim().isEmpty() ? "（未填写）" : orderNo.trim()) + "\n"
                + "支付/激活时间：" + fmt(at) + "\n"
                + "到期时间：" + until + "\n"
                + "设备：" + android.os.Build.BRAND + " " + android.os.Build.MANUFACTURER
                + " " + android.os.Build.MODEL + "（" + android.os.Build.DEVICE + "）\n";
    }

    public static void appendActivationLog(Context c, String text) {
        String path = "/storage/emulated/0/Pictures/didi/activations.txt";
        String old = readText(path);
        writeText(path, old + "\n===== " + fmt(System.currentTimeMillis()) + " =====\n" + text);
    }

    // ------------------------------------------------- 2.1.233：身份锚点自检（只记录，不动机器码算法）
    public static void logAnchors(Context c) {
        try {
            StringBuilder sb = new StringBuilder("身份锚点自检：");
            sb.append("\n  ANDROID_ID(app)=").append(androidId(c));
            sb.append("\n  机器码(当前)=").append(machineCode(c));
            sb.append("\n  soC serial=").append(smallFile("/sys/devices/soc0/serial_number"));
            sb.append("\n  soc_id=").append(smallFile("/sys/devices/soc0/soc_id"));
            sb.append("\n  dt serial=").append(smallFile("/proc/device-tree/serial-number"));
            sb.append("\n  ro.serialno=").append(prop("ro.serialno"));
            sb.append("\n  ro.boot.serialno=").append(prop("ro.boot.serialno"));
            sb.append("\n  widevine=").append(mediaDrmId());
            sb.append("\n  fingerprint=").append(android.os.Build.FINGERPRINT);
            sb.append("\n  IMEI=").append(imeiOf(c).isEmpty() ? ("不可读：" + imeiReason) : imeiOf(c));
            sb.append("\n  机器码口径=").append(imeiOf(c).isEmpty() ? "硬件锚点哈希（IMEI 不可读）" : "IMEI");
            sb.append("\n  持久化副本=系统设置(").append(sysWriteOk ? "可写" : "未授权写")
                    .append(") / 私有 / Android-media / MediaStore");
            Logger.log(c, sb.toString());
        } catch (Throwable t) {
            Logger.log(c, "身份锚点自检失败：" + t);
        }
    }

    private static String smallFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || !f.canRead() || f.length() <= 0 || f.length() > 4096) {
                return "不可读";
            }
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream fi = new java.io.FileInputStream(f);
            int n = fi.read(buf);
            fi.close();
            String v = new String(buf, 0, Math.max(n, 0), "UTF-8").trim().replace('\n', ' ');
            return v.isEmpty() ? "空" : v;
        } catch (Throwable t) {
            return "不可读(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("get", String.class, String.class);
            Object v = m.invoke(null, key, "");
            String s = v == null ? "" : String.valueOf(v).trim();
            return s.isEmpty() ? "空" : s;
        } catch (Throwable t) {
            return "不可读(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static String mediaDrmId() {
        String v = widevineId();
        return v.isEmpty() ? "不可读/空" : v;
    }

    private static String androidId(Context c) {
        try {
            String v = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private static void writeText(String path, String body) {
        try {
            File f = new File(path);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            FileOutputStream fo = new FileOutputStream(f, false);
            fo.write(body.getBytes("UTF-8"));
            fo.flush();
            fo.close();
        } catch (Throwable ignored) {
        }
    }

    private static String readText(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) {
                return "";
            }
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream fi = new java.io.FileInputStream(f);
            int n = fi.read(buf);
            fi.close();
            return n <= 0 ? "" : new String(buf, 0, n, "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    public static String statusText(Context c) {
        return state(c).desc();
    }

    /** 套餐名。 */
    public static String planName(String plan) {
        return PLAN_YEAR.equals(plan) ? "一年（365 天）" : "一个月（30 天）";
    }

    // ---------------------------------------------------------------- 激活码解析

    private static final class Parsed {
        String plan;
        int ymd;
        long until;
        /** 2.1.89：签发日零点，续费叠加要用它做区间起点。 */
        long issue;
    }

    private static Parsed parseAct(Context c, String code) {
        String norm = normalized(code);
        // 2.1.84：一张码去掉分隔符后是 1(套餐)+8(日期)+16(摘要)=25 位；旧版误写成 24，导致任何码都判「长度不对」
        if (norm.length() != 25) {
            return null;
        }
        String plan = norm.substring(0, 1);
        if (!PLAN_MONTH.equals(plan) && !PLAN_YEAR.equals(plan)) {
            return null;
        }
        int ymd;
        try {
            ymd = Integer.parseInt(norm.substring(1, 9));
        } catch (Throwable t) {
            return null;
        }
        // 2.1.388：本机所有机器码口径（IMEI / 硬件锚点哈希）都认，换口径不作废已买的码
        boolean okNow = false;
        String matched = "";
        int ymdNow = ymd;
        for (String mc : machineCandidates(c)) {
            if (norm.equals(normalized(expectedCodeForMachine(mc, plan, ymdNow)))) {
                okNow = true;
                matched = mc;
                break;
            }
        }
        if (!okNow) {
            return null;    // 不是这台设备的码
        }
        long issue = ymdToMillis(ymd);
        if (issue <= 0) {
            return null;
        }
        if (issue > System.currentTimeMillis() + 2L * DAY_MS) {
            return null;    // 签发日期在未来太远
        }
        int days = PLAN_YEAR.equals(plan) ? 365 : 30;
        Parsed p = new Parsed();
        p.plan = plan;
        p.ymd = ymd;
        p.until = issue + days * DAY_MS;
        p.issue = issue;
        return p;
    }

    private static long ymdToMillis(int ymd) {
        int y = ymd / 10000;
        int m = (ymd / 100) % 100;
        int d = ymd % 100;
        if (y < 2024 || y > 2100 || m < 1 || m > 12 || d < 1 || d > 31) {
            return 0L;
        }
        Calendar cal = Calendar.getInstance();
        cal.clear();
        cal.set(y, m - 1, d, 23, 59, 59);
        return cal.getTimeInMillis();
    }

    public static String todayYmd() {
        Calendar cal = Calendar.getInstance();
        return String.format(java.util.Locale.US, "%04d%02d%02d",
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
    }

    // ---------------------------------------------------------------- 记录读写

    private static final class Info {
        long trialStart;
        long firstSeen;
        long lastSeen;
        List<String> acts = new ArrayList<>();
        boolean tampered;
    }

    private static List<File> candidates(Context c) {
        List<File> list = new ArrayList<>();
        list.add(new File(ROOT_FILE));              // root 专属，普通用户/文件管理器读不到
        list.add(new File(SYS_FILE));               // /data/system，同样只有 root 能碰
        list.add(new File(c.getFilesDir(), PRIV_FILE));   // 私有目录兜底（卸载会删）
        return list;
    }

    /** 这两处必须借 root 读写。 */
    private static boolean isRootPath(File f) {
        String p = f.getAbsolutePath();
        return p.startsWith("/data/local/tmp/") || p.startsWith("/data/system/");
    }

    /** 升级时把旧版放在用户可见目录的副本清掉（留着等于给了用户一条删记录重开试用的路）。 */
    private static void cleanLegacy() {
        for (String path : LEGACY_FILES) {
            try {
                File f = new File(path);
                if (f.exists()) {
                    f.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static List<Info> loadAll(Context c) {
        List<Info> out = new ArrayList<>();
        lastSeenReal = false;
        lastSource = "";
        // 2.1.388：先读系统设置里的那份（唯一真正能活过卸载重装的副本）
        String[] settingsBodies = {readSettingsCopy(c, false), readSettingsCopy(c, true)};
        String[] settingsNames = {"系统设置 Settings.System", "系统设置 Settings.Secure"};
        for (int i = 0; i < settingsBodies.length; i++) {
            String body = settingsBodies[i];
            if (body == null || body.trim().isEmpty()) {
                continue;
            }
            Info si = parse(c, body);
            if (si != null) {
                out.add(si);
                if (si.trialStart > 0L || !si.acts.isEmpty()) {
                    lastSeenReal = true;
                    lastSource = settingsNames[i];
                }
            }
        }
        if (canPublic()) {
            String pub = readFile(new File(PUBLIC_FILE));
            if (pub != null && !pub.trim().isEmpty()) {
                Info pi = parse(c, pub);
                if (pi != null) {
                    out.add(pi);
                    if (pi.trialStart > 0L || !pi.acts.isEmpty()) {
                        lastSeenReal = true;
                    }
                }
            }
        }
        String media = readMedia(c);
        if (media != null && !media.trim().isEmpty()) {
            Info mi = parse(c, media);
            if (mi != null) {
                out.add(mi);
                if (mi.trialStart > 0L || !mi.acts.isEmpty()) {
                    lastSeenReal = true;
                }
            } else {
                Info bad = new Info();
                bad.tampered = true;
                out.add(bad);
            }
        }
        for (File f : candidates(c)) {
            // 2.1.87：系统目录里的记录设成 0644——像 /data/local/tmp 这种目录任何 App 都进得去，
            // 于是「读」不再依赖 su（重装后 root 授权没下来也能认出老用户），但「写」仍然只有 root 能做。
            String raw = isRootPath(f) ? readRootFile(f) : readFile(f);
            if (raw == null || raw.trim().isEmpty()) {
                continue;
            }
            Info i = parse(c, raw);
            if (i != null) {
                out.add(i);
                if (i.trialStart > 0L || !i.acts.isEmpty()) {
                    lastSeenReal = true;
                }
            } else {
                Info bad = new Info();
                bad.tampered = true;
                out.add(bad);
            }
        }
        return out;
    }

    private static Info merge(List<Info> all) {
        Info merged = null;
        for (Info i : all) {
            if (i.tampered) {
                continue;
            }
            if (merged == null) {
                merged = new Info();
                merged.trialStart = i.trialStart;
                merged.firstSeen = i.firstSeen;
                merged.lastSeen = i.lastSeen;
                merged.acts = new ArrayList<>(i.acts);
            } else {
                if (i.trialStart > 0L) {
                    merged.trialStart = merged.trialStart <= 0L
                            ? i.trialStart : Math.min(merged.trialStart, i.trialStart);
                }
                merged.firstSeen = Math.min(merged.firstSeen, i.firstSeen);
                merged.lastSeen = Math.max(merged.lastSeen, i.lastSeen);
                for (String a : i.acts) {
                    if (!merged.acts.contains(a)) {
                        merged.acts.add(a);
                    }
                }
            }
        }
        return merged;
    }

    private static String lastSavedKey;
    /** 2.1.91：本次进程内是否从任一副本读到过有效记录（读到过才允许写系统目录/公共副本）。 */
    private static boolean lastSeenReal = false;

    private static void save(Context c, Info info) {
        // 2.1.232：签名里带机器码，身份没就绪时写进去的签名事后一定校验失败（等于试用/激活丢失）
        if (anchorValue(c).isEmpty()) {
            Logger.log(c, "授权：设备身份未就绪，本次不写试用/激活记录");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("V2\n")
                .append("T=").append(info.trialStart).append('\n')
                .append("F=").append(info.firstSeen).append('\n')
                .append("L=").append(info.lastSeen).append('\n');
        for (String a : info.acts) {
            sb.append("A=").append(normalize(a)).append('\n');
        }
        sb.append("S=").append(sign(c, info)).append('\n');
        String body = sb.toString();
        // 私有目录每次都写（便宜、卸载会删）；系统目录 + 公共目录只在关键字段变化时写，
        // 否则每次刷新界面都要起一次 su、刷一次 MediaStore。
        writeFile(new File(c.getFilesDir(), PRIV_FILE), body);
        writeSettingsCopy(c, body);
        String key = info.trialStart + "|" + info.firstSeen + "|" + info.acts;
        if (key.equals(lastSavedKey)) {
            return;
        }
        lastSavedKey = key;
        // 2.1.91（关键）：一份「空记录」（没点过试用、也没有激活码）绝不能去覆盖外面已经存在的真记录。
        // 之前某次系统目录读不到时，App 当成首次运行，把公共副本里的有效记录冲成了空白，等于把用户已买的激活烧掉。
        if (info.trialStart <= 0L && info.acts.isEmpty() && !lastSeenReal) {
            Logger.log(c, "授权：本次只写私有目录（空白记录），不动系统目录/公共副本，避免覆盖已有记录");
            return;
        }
        for (File f : candidates(c)) {
            if (isRootPath(f)) {
                writeFile(f, body);
            }
        }
        writeMedia(c, body);
        cleanLegacy();
    }

    /**
     * 2.1.238（用户口径）：试用记录签名不再绑机器码。
     * 机器码口径一变（换硬件锚点 / 刷机 / 恢复出厂 / 重装），试用不能跟着被判到期；
     * 会员资格仍由「激活码按本机机器码校验」把关，所以拷档到别的手机拿不到会员。
     */
    private static String sign(Context c, Info i) {
        StringBuilder acts = new StringBuilder();
        for (String a : i.acts) {
            acts.append(normalize(a)).append(';');
        }
        return hmacHex(SECRET, "V4|" + i.trialStart + "|" + i.firstSeen + "|"
                + i.lastSeen + "|" + acts);
    }

    private static String signWithMachine(String machine, Info i) {
        StringBuilder acts = new StringBuilder();
        for (String a : i.acts) {
            acts.append(normalize(a)).append(';');
        }
        return hmacHex(SECRET, "V3|" + machine + "|" + i.trialStart + "|"
                + i.firstSeen + "|" + i.lastSeen + "|" + acts);
    }


    private static Info parse(Context c, String raw) {
        long t = -1, f = -1, l = -1;
        String sig = "";
        List<String> acts = new ArrayList<>();
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.startsWith("T=")) {
                t = parseLong(line.substring(2));
            } else if (line.startsWith("F=")) {
                f = parseLong(line.substring(2));
            } else if (line.startsWith("L=")) {
                l = parseLong(line.substring(2));
            } else if (line.startsWith("A=")) {
                acts.add(line.substring(2).trim());
            } else if (line.startsWith("S=")) {
                sig = line.substring(2).trim();
            }
        }
        // 2.1.79：T=0 表示「还没点过试用」，是合法状态，不能当篡改（否则全新安装会直接判到期）
        if (t < 0 || sig.isEmpty()) {
            return null;
        }
        Info i = new Info();
        i.trialStart = t;
        i.firstSeen = f > 0 ? f : Math.max(t, 1L);
        i.lastSeen = l > 0 ? l : Math.max(t, 1L);
        i.acts = acts;
        if (sig.equalsIgnoreCase(sign(c, i))) {
            return i;       // 2.1.238 起的记录（签名不绑机器码）
        }
        for (String mc : machineCandidates(c)) {
            if (sig.equalsIgnoreCase(signWithMachine(mc, i))) {
                return i;   // 2.1.234~2.1.237 在本机写下的记录
            }
        }
        // 2.1.238：旧机器码口径签的记录（2.1.233 及更早）已经无法用新机器码复算签名，
        // 但绝不能因此把试用判成到期——只沿用明文里的试用时间，激活码一律不带（按新机器码重发）。
        Logger.log(c, "授权：读到旧口径记录（机器码已换代），沿用试用时间 "
                + fmt(t) + "，激活码不作数");
        Info only = new Info();
        only.trialStart = t;
        only.firstSeen = f > 0 ? f : Math.max(t, 1L);
        only.lastSeen = l > 0 ? l : Math.max(t, 1L);
        return only;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable t) {
            return -1;
        }
    }

    // ---------------------------------------------------------------- 文件读写

    // 2.1.88：无 root 手机也要能「卸载重装不重置试用」。
    // 系统目录只有 root 能写，所以再放一份到公共存储的 Documents/didi（用 MediaStore 写，
    // 不需要任何存储权限；卸载 App 不会删，用户不拿文件管理器去删它就一直在）。
    private static final String[] MEDIA_PATHS = {"Documents/didi", "Pictures/didi"};
    private static final String[] MEDIA_FILES = {"didi_license.dat", "didi_license2.dat"};
    /** 2.1.90：MediaStore 会把 DISPLAY_NAME 的前导点替换成下划线，老版本写出来的就是这两个名字，读取时兼容一下。 */
    private static final String[] MEDIA_LEGACY_NAMES = {"_.didi_license.dat", "_.didi_license (1).dat",
            "_.didi_license2.dat", ".didi_license.dat", ".didi_license2.dat"};
    /** 2.1.90：Android/media/<包名> 卸载不清，且不需要任何权限，作最稳的一份副本。 */
    private static final String[] FILE_COPIES = {
            "/sdcard/Android/media/com.doubao.autocheckin/didi_license.dat",
            "/sdcard/Android/media/com.doubao.autocheckin/didi_license2.dat"
    };

    private static final String[] SU_PATHS = {
            "/system/bin/su", "/system/xbin/su", "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su", "/sbin/su", "/su/bin/su"
    };

    private static android.content.Context appCtx;

    private static String suPath() {
        // 2.1.98：用户没在设置页打开「静默 root」时，这里直接返回 null，
        // 所有靠 su 读写系统目录的路径都不执行，也就不会弹 root 授权框。
        if (appCtx != null && !Config.silentRoot(appCtx)) {
            return null;
        }
        for (String p : SU_PATHS) {
            if (new File(p).exists()) {
                return p;
            }
        }
        // 某些 KernelSU 配置会把 su 从文件系统里隐藏（只对已授权应用可见），
        // 这时靠 PATH 找一个可执行的 su 兜底。
        for (String p : new String[]{"su", "/system/bin/su", "/debug_ramdisk/su"}) {
            try {
                Process pr = new ProcessBuilder(p, "-c", "id").redirectErrorStream(true).start();
                BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()));
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("uid=0")) {
                        pr.destroy();
                        return p;
                    }
                }
                pr.destroy();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String readFile(File f) {
        try {
            if (!f.exists() || !f.canRead()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new java.io.FileReader(f));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            } finally {
                br.close();
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeFile(File f, String body) {
        if (isRootPath(f)) {
            writeRootFile(f, body);
            return;
        }
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            if (!f.exists() && !f.createNewFile()) {
                return;
            }
            FileOutputStream fos = new FileOutputStream(f, false);
            try {
                fos.write(body.getBytes("UTF-8"));
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {
            // 某一份写不进去没关系，其它几份还在
        }
    }

    /** 2.1.88：读公共存储里的那份授权记录（Documents/didi/.didi_license.dat）。 */
    private static String readMedia(Context c) {
        if (c == null) {
            return null;
        }
        for (int k = 0; k < MEDIA_PATHS.length; k++) {
            String one = readOneMedia(c, MEDIA_PATHS[k], MEDIA_FILES[k]);
            if (one != null && !one.trim().isEmpty()) {
                return one;
            }
        }
        for (String path : FILE_COPIES) {
            String one = readFile(new File(path));
            if (one != null && !one.trim().isEmpty()) {
                return one;
            }
        }
        return null;
    }

    private static String readOneMedia(Context c, String rel, String name) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                android.net.Uri uri = findMediaUri(c, rel, name);
                if (uri == null) {
                    return null;
                }
                java.io.InputStream in = c.getContentResolver().openInputStream(uri);
                if (in == null) {
                    return null;
                }
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                br.close();
                return sb.toString();
            }
            File f = legacyMediaFile(rel, name);
            return f != null && f.exists() ? readFile(f) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static android.net.Uri findMediaUri(Context c, String rel, String name) {
        try {
            android.net.Uri collection = android.provider.MediaStore.Files
                    .getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
            String[] proj = {android.provider.MediaStore.Files.FileColumns._ID};
            StringBuilder in = new StringBuilder("?");
            java.util.ArrayList<String> args = new java.util.ArrayList<>();
            args.add(name);
            for (String n : MEDIA_LEGACY_NAMES) {
                if (!n.equals(name)) {
                    in.append(",?");
                    args.add(n);
                }
            }
            String where = android.provider.MediaStore.Files.FileColumns.DISPLAY_NAME + " IN (" + in + ") AND "
                    + android.provider.MediaStore.Files.FileColumns.RELATIVE_PATH + " LIKE ?";
            args.add(rel + "%");
            android.database.Cursor cur = c.getContentResolver().query(collection, proj, where,
                    args.toArray(new String[0]), null);
            if (cur == null) {
                return null;
            }
            try {
                if (cur.moveToFirst()) {
                    long id = cur.getLong(0);
                    return android.content.ContentUris.withAppendedId(collection, id);
                }
            } finally {
                cur.close();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void writeMedia(Context c, String body) {
        if (c == null) {
            return;
        }
        for (int k = 0; k < MEDIA_PATHS.length; k++) {
            writeOneMedia(c, MEDIA_PATHS[k], MEDIA_FILES[k], body);
        }
        // 2.1.92：有「所有文件访问」时再落一份到 Documents —— 这份是卸载重装后唯一还能读到的那份
        if (canPublic()) {
            try {
                File pub = new File(PUBLIC_FILE);
                File parent = pub.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                java.io.FileOutputStream fos = new java.io.FileOutputStream(pub, false);
                try {
                    fos.write(body.getBytes("UTF-8"));
                } finally {
                    fos.close();
                }
            } catch (Throwable t) {
                Logger.log(c, "授权：写公共副本失败（" + t + "）");
            }
        }
        // Android/media/<包名> 两份：卸载重装不会被清掉，也不需要任何权限
        for (String path : FILE_COPIES) {
            try {
                File f = new File(path);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
                try {
                    fos.write(body.getBytes("UTF-8"));
                } finally {
                    fos.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeOneMedia(Context c, String rel, String name, String body) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                android.net.Uri uri = findMediaUri(c, rel, name);
                java.io.OutputStream os = null;
                if (uri != null) {
                    os = c.getContentResolver().openOutputStream(uri, "wt");
                } else {
                    android.content.ContentValues cv = new android.content.ContentValues();
                    cv.put(android.provider.MediaStore.Files.FileColumns.DISPLAY_NAME, name);
                    cv.put(android.provider.MediaStore.Files.FileColumns.MIME_TYPE,
                            "application/octet-stream");
                    cv.put(android.provider.MediaStore.Files.FileColumns.RELATIVE_PATH, rel);
                    uri = c.getContentResolver().insert(android.provider.MediaStore.Files
                            .getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
                    os = uri == null ? null : c.getContentResolver().openOutputStream(uri, "wt");
                }
                if (os != null) {
                    os.write(body.getBytes("UTF-8"));
                    os.flush();
                    os.close();
                }
                // 2.1.90：清掉老版本被 MediaStore 改名后留下的 _.didi_license.dat 之类脏文件，只留规范名字的那份
                purgeLegacyMedia(c, rel, name);
                // 2.1.388：MediaStore 同名重复插入会被自动改名成 didi_license (1).dat …，一天几十个，顺手清掉
                purgeDupMedia(c, rel, name);
                return;
            }
            File f = legacyMediaFile(rel, name);
            if (f != null) {
                if (f.getParentFile() != null) {
                    f.getParentFile().mkdirs();
                }
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                fos.write(body.getBytes("UTF-8"));
                fos.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 删掉同一目录下本 App 自己写出来的历史脏名字副本（只删我们认识的那几个名字）。 */
    private static void purgeLegacyMedia(Context c, String rel, String keep) {
        try {
            if (Build.VERSION.SDK_INT < 29) {
                return;
            }
            android.net.Uri collection = android.provider.MediaStore.Files
                    .getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
            StringBuilder in = new StringBuilder("?");
            java.util.ArrayList<String> args = new java.util.ArrayList<>();
            args.add("__none__");
            for (String n : MEDIA_LEGACY_NAMES) {
                if (!n.equals(keep)) {
                    in.append(",?");
                    args.add(n);
                }
            }
            String where = android.provider.MediaStore.Files.FileColumns.DISPLAY_NAME + " IN (" + in + ") AND "
                    + android.provider.MediaStore.Files.FileColumns.RELATIVE_PATH + " LIKE ?";
            args.add(rel + "%");
            android.database.Cursor cur = c.getContentResolver().query(collection,
                    new String[]{android.provider.MediaStore.Files.FileColumns._ID}, where,
                    args.toArray(new String[0]), null);
            if (cur == null) {
                return;
            }
            java.util.ArrayList<Long> ids = new java.util.ArrayList<>();
            try {
                while (cur.moveToNext()) {
                    ids.add(cur.getLong(0));
                }
            } finally {
                cur.close();
            }
            for (Long id : ids) {
                try {
                    c.getContentResolver().delete(
                            android.content.ContentUris.withAppendedId(collection, id), null, null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 2.1.388：删掉同目录里本 App 产生的重复副本（didi_license (N).dat / _.didi_license*.dat），只留 keep 那份。 */
    private static void purgeDupMedia(Context c, String rel, String keep) {
        try {
            if (Build.VERSION.SDK_INT < 29) {
                return;
            }
            android.net.Uri collection = android.provider.MediaStore.Files
                    .getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
            String where = "(" + android.provider.MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ? OR "
                    + android.provider.MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ?)"
                    + " AND " + android.provider.MediaStore.Files.FileColumns.DISPLAY_NAME + " <> ?"
                    + " AND " + android.provider.MediaStore.Files.FileColumns.RELATIVE_PATH + " LIKE ?";
            android.database.Cursor cur = c.getContentResolver().query(collection,
                    new String[]{android.provider.MediaStore.Files.FileColumns._ID}, where,
                    new String[]{"didi_license%", "_.didi_license%", keep, rel + "%"}, null);
            if (cur == null) {
                return;
            }
            java.util.ArrayList<Long> ids = new java.util.ArrayList<>();
            try {
                while (cur.moveToNext()) {
                    ids.add(cur.getLong(0));
                }
            } finally {
                cur.close();
            }
            for (Long id : ids) {
                try {
                    c.getContentResolver().delete(
                            android.content.ContentUris.withAppendedId(collection, id), null, null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static File legacyMediaFile(String rel, String name) {
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), rel);
            return new File(dir, name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readRootFile(File f) {
        String plain = readFile(f);
        if (plain != null && !plain.trim().isEmpty()) {
            return plain;
        }
        String su = suPath();
        if (su == null) {
            return null;
        }
        // 2.1.86：刚重装时 root 授权还没下来，第一次 su 可能被静默拒绝 → 多试几次，
        // 否则会把「已激活的老用户」误判成首次运行（永远解不开）。
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Process p = new ProcessBuilder(su, "-c", "cat " + f.getAbsolutePath())
                        .redirectErrorStream(true).start();
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("uid=0") || line.contains("Permission denied")
                            || line.contains("No such file")) {
                        continue;
                    }
                    sb.append(line).append('\n');
                }
                p.waitFor();
                String out = sb.toString();
                if (out != null && !out.trim().isEmpty()) {
                    return out;
                }
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(300);
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /** 主动探一次 root（会弹出 KernelSU/Magisk 的授权框），让重装后的新 UID 立刻拿到权限。 */
    public static boolean probeRoot(Context c) {
        appCtx = c == null ? appCtx : c.getApplicationContext();
        if (!Config.silentRoot(c)) {
            Logger.log(c, "授权：未开启「静默 root」，不做 root 探测（不弹授权框）");
            return false;
        }
        String su = suPath();
        if (su == null) {
            Logger.log(c, "授权：本机没有 su，读不到系统目录里的授权记录");
            return false;
        }
        try {
            Process p = new ProcessBuilder(su, "-c", "id").redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            p.waitFor();
            boolean ok = sb.toString().contains("uid=0");
            Logger.log(c, "授权：root 探测 " + (ok ? "通过（可读取系统目录授权记录）"
                    : "未通过：" + sb.toString().trim() + "（请在 root 管理器里给本应用授权）"));
            return ok;
        } catch (Throwable t) {
            Logger.log(c, "授权：root 探测失败 " + t.getMessage());
            return false;
        }
    }

    private static void writeRootFile(File f, String body) {
        String su = suPath();
        if (su == null) {
            return;
        }
        String path = f.getAbsolutePath();
        try {
            // root 直接写目标文件并锁成 600（普通文件管理器/其它 App 读不到）
            Process p = new ProcessBuilder(su, "-c",
                    "cat > " + path + " && chmod 644 " + path + " && echo ok").start();
            java.io.OutputStream os = p.getOutputStream();
            os.write(body.getBytes("UTF-8"));
            os.flush();
            os.close();
            p.waitFor();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- 小工具

    static String normalized(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char raw : s.toUpperCase().toCharArray()) {
            char ch = raw;
            // 2.1.83：微信/输入法里复制出来的码常见全角连字符、全角字母数字，统一折算成 ASCII
            if (ch >= '０' && ch <= '９') {
                ch = (char) ('0' + (ch - '０'));
            } else if (ch >= 'Ａ' && ch <= 'Ｚ') {
                ch = (char) ('A' + (ch - 'Ａ'));
            }
            if (ch == '-' || ch == ' ' || ch == '_' || ch == '\t' || ch == '\n' || ch == '\r'
                    || ch == '\uFF0D' || ch == '\uFF3F' || ch == '\u3000' || ch == '\u2010'
                    || ch == '\u2011' || ch == '\u2012' || ch == '\u2013' || ch == '\u2014'
                    || ch == '\u2015' || ch == '\u2212' || ch == '\u30FC') {
                continue;
            }
            sb.append(ch == 'O' ? '0' : (ch == 'I' ? '1' : ch));
        }
        return sb.toString();
    }

    private static String normalize(String s) {
        return normalized(s);
    }

    private static String sha256Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            return hex(md.digest(s.getBytes("UTF-8")));
        } catch (Throwable t) {
            return "0";
        }
    }

    private static String hmacHex(String key, String msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes("UTF-8"), "HmacSHA256"));
            return hex(mac.doFinal(msg.getBytes("UTF-8")));
        } catch (Throwable t) {
            return sha256Hex(key + "|" + msg);
        }
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static String fmt(long ms) {
        java.text.SimpleDateFormat sdf =
                new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA);
        return sdf.format(new java.util.Date(ms));
    }
}
