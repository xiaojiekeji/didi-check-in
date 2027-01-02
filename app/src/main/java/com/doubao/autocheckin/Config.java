package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;

/** 全部配置存放在 SharedPreferences，卸载即清空。 */
public final class Config {

    private static final String SP = "checkin_cfg";
    /** 每日执行时刻：默认 07:00，用户可在设置里改成任意时刻，到点准点执行（不再随机偏移）。 */
    public static final int DEF_HOUR = 7;
    public static final int DEF_MINUTE = 0;
    public static final String DEF_PACKAGE = "com.sdu.didi.psnger";
    private Config() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static int hour(Context c) {
        return sp(c).getInt("hour", DEF_HOUR);
    }

    public static int minute(Context c) {
        return sp(c).getInt("minute", DEF_MINUTE);
    }

    public static void setTime(Context c, int hour, int minute) {
        sp(c).edit().putInt("hour", hour).putInt("minute", minute).apply();
    }

    /** 2.1.88：调试开关——强制按「无 root 手机」跑，用来在 root 机上验证无 root 分支。 */
    public static boolean forceNoRoot(Context c) {
        return sp(c).getBoolean("force_noroot", false);
    }

    public static void setForceNoRoot(Context c, boolean on) {
        sp(c).edit().putBoolean("force_noroot", on).apply();
    }

    /**
     * 2.1.98（用户口径）：静默 root 开关，默认关。
     * 关着的时候 App 一律不执行 su —— 也就永远不会触发 KernelSU / Magisk 的「超级用户」授权窗口；
     * 用户要 root 能力，先自己在 root 管理器里把本应用设为允许，再来设置页打开这个开关。
     */
    public static boolean silentRoot(Context c) {
        return sp(c).getBoolean("silent_root", false);
    }

    public static void setSilentRoot(Context c, boolean on) {
        sp(c).edit().putBoolean("silent_root", on).apply();
    }

    public static String targetPackage(Context c) {
        String v = sp(c).getString("pkg", DEF_PACKAGE);
        return (v == null || v.trim().isEmpty()) ? DEF_PACKAGE : v.trim();
    }

    /**
     * 锁屏解锁密码（v2.1.48）：**没有默认值**。
     * 只有用户在设置页「锁屏解锁密码」里亲手填过（pinUserSet=true）才会返回内容，
     * 没填过一律返回空串 —— 自动打卡遇到锁屏时就不会瞎猜密码，也不会去动系统凭据。
     */
    public static String pin(Context c) {
        if (!sp(c).getBoolean("pinUserSet", false)) {
            return "";
        }
        String v = sp(c).getString("pin", "");
        return v == null ? "" : v.trim();
    }

    /** 用户是否已经填过解锁密码。 */
    public static boolean hasPin(Context c) {
        return !pin(c).isEmpty();
    }

    public static void setPin(Context c, String pin) {
        String v = pin == null ? "" : pin.replaceAll("[^0-9]", "");
        sp(c).edit().putString("pin", v)
                .putBoolean("pinUserSet", !v.isEmpty()).apply();
    }

    public static void setTargetPackage(Context c, String pkg) {
        sp(c).edit().putString("pkg", pkg == null ? DEF_PACKAGE : pkg.trim()).apply();
    }

    public static boolean isEnabled(Context c) {
        return sp(c).getBoolean("enabled", true);
    }

    /** 是否在「最近任务」里隐藏本应用（默认隐藏，避免一键清理把卡片划掉）。 */
    public static boolean hideFromRecents(Context c) {
        return sp(c).getBoolean("hideRecents", true);
    }

    public static void setHideFromRecents(Context c, boolean hide) {
        sp(c).edit().putBoolean("hideRecents", hide).apply();
    }

    public static void setEnabled(Context c, boolean enabled) {
        sp(c).edit().putBoolean("enabled", enabled).apply();
    }

    public static int failCount(Context c) {
        return sp(c).getInt("fail", 0);
    }

    public static int incFail(Context c) {
        int f = failCount(c) + 1;
        sp(c).edit().putInt("fail", f).apply();
        return f;
    }

    public static void resetFail(Context c) {
        sp(c).edit().putInt("fail", 0).apply();
    }

    public static String lastResult(Context c) {
        return sp(c).getString("lastResult", "暂无记录");
    }

    public static void setLastResult(Context c, String msg) {
        sp(c).edit().putString("lastResult", msg)
                .putLong("lastRunAt", System.currentTimeMillis()).apply();
    }

    public static long lastRunAt(Context c) {
        return sp(c).getLong("lastRunAt", 0L);
    }

    public static long nextTrigger(Context c) {
        return sp(c).getLong("nextTrigger", 0L);
    }

    public static void setNextTrigger(Context c, long at) {
        sp(c).edit().putLong("nextTrigger", at).apply();
    }

    public static String lastShot(Context c) {
        return sp(c).getString("lastShot", "");
    }

    public static void setLastShot(Context c, String path) {
        sp(c).edit().putString("lastShot", path).apply();
    }

    // ---------------------------------------------------------------- 未打卡提醒

    public static final int DEF_REMIND_HOUR = 21;
    public static final int DEF_REMIND_MINUTE = 0;

    public static int remindHour(Context c) {
        return sp(c).getInt("remindHour", DEF_REMIND_HOUR);
    }

    public static int remindMinute(Context c) {
        return sp(c).getInt("remindMinute", DEF_REMIND_MINUTE);
    }

    public static void setRemindTime(Context c, int hour, int minute) {
        sp(c).edit().putInt("remindHour", hour).putInt("remindMinute", minute).apply();
    }

    public static boolean isRemindEnabled(Context c) {
        return sp(c).getBoolean("remindEnabled", true);
    }

    public static void setRemindEnabled(Context c, boolean enabled) {
        sp(c).edit().putBoolean("remindEnabled", enabled).apply();
    }

    /** 今天是否已经弹过「未打卡」提醒，避免反复打扰。 */
    public static String lastPromptDay(Context c) {
        return sp(c).getString("lastPromptDay", "");
    }

    public static void setLastPromptDay(Context c, String day) {
        sp(c).edit().putString("lastPromptDay", day).apply();
    }

    public static long nextRemind(Context c) {
        return sp(c).getLong("nextRemind", 0L);
    }

    public static void setNextRemind(Context c, long at) {
        sp(c).edit().putLong("nextRemind", at).apply();
    }

    // ---------------------------------------------------------------- 2.1.67 签到按钮坐标记忆
    // 第一轮 5 天用图像识别找出「签到」按钮并逐天记坐标；一轮签完后第 6 天起直接按坐标点，不再识别。

    /** 第 day 天（1~5）的按钮坐标是否已经记过。 */
    public static boolean hasSignCoord(Context c, int day) {
        String v = sp(c).getString("sc" + day, "");
        return v != null && v.contains(",");
    }

    /** 记下第 day 天「签到」按钮在屏幕上的相对位置（0~1），换分辨率也能用。 */
    public static void setSignCoord(Context c, int day, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0 || day < 1 || day > 5) {
            return;
        }
        sp(c).edit().putString("sc" + day, (x * 1f / w) + "," + (y * 1f / h)).apply();
    }

    /** 取第 day 天按钮的绝对坐标；没记过返回 null。 */
    public static int[] signCoord(Context c, int day, int w, int h) {
        String v = sp(c).getString("sc" + day, "");
        if (v == null || !v.contains(",")) {
            return null;
        }
        try {
            String[] ps = v.split(",");
            int x = (int) (Float.parseFloat(ps[0].trim()) * w);
            int y = (int) (Float.parseFloat(ps[1].trim()) * h);
            if (x <= 0 || y <= 0 || x >= w || y >= h) {
                return null;
            }
            return new int[]{x, y};
        } catch (Throwable t) {
            return null;
        }
    }

    public static void clearSignCoord(Context c, int day) {
        sp(c).edit().remove("sc" + day).apply();
    }

    /** 已经记了几个坐标（0~5），用于日志与「一轮是否已经跑完」。 */
    public static int signCoordCount(Context c) {
        int n = 0;
        for (int d = 1; d <= 5; d++) {
            if (hasSignCoord(c, d)) {
                n++;
            }
        }
        return n;
    }

    /**
     * 2.1.207 调速开关（只用于真机压测）：files/jump_scale.txt 里写一个系数，
     * 所有「跳转等待」按这个系数缩放；文件不存在或非法 → 1.0（即当前最优取值，行为与 2.1.206 完全一致）。
     */
    public static float jumpScale(Context c) {
        java.io.BufferedReader br = null;
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "jump_scale.txt");
            if (!f.exists()) {
                return 1.0f;
            }
            br = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line = br.readLine();
            if (line == null) {
                return 1.0f;
            }
            float v = Float.parseFloat(line.trim());
            if (Float.isNaN(v) || v < 0.3f || v > 1.05f) {
                return 1.0f;
            }
            return v;
        } catch (Throwable t) {
            return 1.0f;
        } finally {
            try {
                if (br != null) {
                    br.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
