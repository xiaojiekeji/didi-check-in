package com.doubao.autocheckin;

import android.content.Context;
import android.provider.Settings;

/**
 * 2.1.174（用户口径）：首次启动软件时，静默关掉系统自带的「口袋防误触」。
 *
 * 背景：NX809J（nubia/ZTE）在「手机上部被遮挡 + 屏幕被点亮」时会弹出整屏「口袋防误触」页，
 * 该页把所有触摸事件拦在系统层，无障碍的点击/滑动全部无效，签到流程只能失败。
 *
 * 该系统页由 com.zte.zgesture 控制，开关键是 zgesture_touch_disable_mode（1=开启，0=关闭）。
 * 该键在 NX809J 的 Android 16 ROM 上被登记为 Secure 命名空间的键（写 System 会抛
 * IllegalArgumentException: You cannot keep your settings in the secure settings），
 * 因此这里先读/写 Secure，再兜底读/写 System，任一命名空间读回 0 即视为已关闭。
 * 拿不到权限只记一条日志，不重试、不弹窗、不阻塞启动。
 */
public final class PocketGuard {

    private static final String KEY = "zgesture_touch_disable_mode";
    private static volatile boolean done = false;
    private static volatile String last = "";

    private PocketGuard() {
    }

    private static String putOne(Context c, boolean secureNs, int value) {
        try {
            if (secureNs) {
                Settings.Secure.putInt(c.getContentResolver(), KEY, value);
            } else {
                Settings.System.putInt(c.getContentResolver(), KEY, value);
            }
            return "ok";
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    private static int getOne(Context c, boolean secureNs) {
        try {
            if (secureNs) {
                return Settings.Secure.getInt(c.getContentResolver(), KEY, -1);
            }
            return Settings.System.getInt(c.getContentResolver(), KEY, -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 幂等：一次进程生命周期内只真正执行一次；返回一行摘要方便看日志。 */
    public static String apply(Context c) {
        if (done) {
            return last;
        }
        done = true;
        try {
            int sec = getOne(c, true);
            int sys = getOne(c, false);
            if (sec < 0 && sys < 0) {
                last = "no-key";
                return last;   // 非 nubia 机器没有这个键，什么都不做
            }
            if (sec == 0 || sys == 0) {
                last = "already-off";
                Logger.log(c, "口袋防误触：本来就是关闭状态（secure=" + sec + " / system=" + sys + "），不重复写");
                return last;   // 已经是关闭状态，不重复写
            }
            String r1 = putOne(c, true, 0);
            String r2 = putOne(c, false, 0);
            int afterSec = getOne(c, true);
            int afterSys = getOne(c, false);
            boolean off = (afterSec == 0) || (afterSys == 0);
            last = off ? "off" : "stuck";
            Logger.log(c, "口袋防误触：静默关闭" + (off ? "成功" : "未生效（需 adb: settings put secure " + KEY + " 0）")
                    + "（secure:" + r1 + " system:" + r2 + "）读回 secure=" + afterSec + " system=" + afterSys);
            return last;
        } catch (SecurityException se) {
            last = "no-perm";
            Logger.log(c, "口袋防误触：没有写系统设置的权限，跳过（可 adb 执行 settings put secure " + KEY + " 0）");
            return last;
        } catch (Throwable t) {
            last = "fail:" + t;
            Logger.log(c, "口袋防误触：关闭失败 " + t);
            return last;
        }
    }
}
