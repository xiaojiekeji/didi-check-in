package com.doubao.autocheckin;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * 权限自检（v1.8.2）：
 * 冷启动/心跳时用 root 把缺的权限一次性补齐——通知、电池白名单、精确闹钟、后台运行、
 * 前台服务、待机分桶；无障碍服务要是被人关掉了，也由 root 直接写回开启。
 * 全部幂等，反复跑没有副作用；已有其他无障碍服务时会追加我们这一项，不会顶掉别人。
 */
public class PermGuard {

    private static final String[] SU_PATHS = {
            "/system/bin/su",
            "/system/xbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/sbin/su",
            "/su/bin/su"
    };

    private static String su() {
        for (String p : SU_PATHS) {
            if (new java.io.File(p).exists()) {
                return p;
            }
        }
        return null;
    }

    private static String script(Context c) {
        String pkg = c.getPackageName();
        String acc = pkg + "/.CheckinAccessibilityService";
        return "pm grant " + pkg + " android.permission.POST_NOTIFICATIONS >/dev/null 2>&1;"
                + "echo notify=$?;"
                + "dumpsys deviceidle whitelist +" + pkg + " >/dev/null 2>&1;echo idle=$?;"
                + "appops set " + pkg + " SCHEDULE_EXACT_ALARM allow >/dev/null 2>&1;echo alarm=$?;"
                + "appops set " + pkg + " RUN_IN_BACKGROUND allow >/dev/null 2>&1;"
                + "appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1;"
                + "appops set " + pkg + " START_FOREGROUND allow >/dev/null 2>&1;"
                + "appops set " + pkg + " WAKE_LOCK allow >/dev/null 2>&1;echo appops=$?;"
                + "am set-standby-bucket " + pkg + " active >/dev/null 2>&1;echo bucket=$?;"
                + "CUR=$(settings get secure enabled_accessibility_services);"
                + "[ \"$CUR\" = \"null\" ] && CUR='';"
                + "case \"$CUR\" in *" + acc + "*) settings put secure accessibility_enabled 1; echo acc=already;;"
                + "*) if [ -z \"$CUR\" ]; then NEW=\"" + acc + "\"; else NEW=\"$CUR:" + acc + "\"; fi;"
                + " settings put secure enabled_accessibility_services \"$NEW\";"
                + " settings put secure accessibility_enabled 1; echo acc=fixed;; esac;"
                // 只关不开：自动旋转一律置 0，绝不回写 1
                + "settings put system accelerometer_rotation 0 >/dev/null 2>&1;"
                + "echo rot=$(settings get system accelerometer_rotation);";
    }

    /**
     * 关掉系统「自动旋转」（只允许写 0，任何情况下都不会打开）。
     * App 启动、每次签到开跑前各调一次，防止界面/截图跟着手机转。
     */
    public static String offAutoRotate(Context c) {
        if (!Config.silentRoot(c)) {
            return "root-off";   // 2.1.98：没开「静默 root」就绝不执行 su，避免弹授权框
        }
        String s = su();
        if (s == null) {
            return "no-root";
        }
        String r = runSu(s, "settings put system accelerometer_rotation 0;"
                + "echo rot=$(settings get system accelerometer_rotation);");
        Logger.log(c, "自动旋转已关闭(root)：" + r);
        return r;
    }

    /** 同步执行（调用方自己放后台线程），返回一行摘要便于看日志。 */
    public static String fix(Context c) {
        if (!Config.silentRoot(c)) {
            Logger.log(c, "权限自检：未开启「静默 root」，跳过（不申请 root，不弹授权框）");
            return "root-off";
        }
        String s = su();
        if (s == null) {
            Logger.log(c, "权限自检：本机找不到 su，跳过自动补齐");
            return "no-root";
        }
        try {
            Process p = new ProcessBuilder(s, "-c", script(c)).redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (!t.isEmpty()) {
                    sb.append(t).append(' ');
                }
            }
            int code = p.waitFor();
            String out = sb.toString().trim();
            Logger.log(c, "权限自检(root) 退出码 " + code + "：" + out);
            return out;
        } catch (Throwable t) {
            Logger.log(c, "权限自检失败：" + t);
            return "fail:" + t;
        }
    }


    /** 有 root 且用户已允许静默 root，且本机找得到 su。 */
    public static boolean suAvailable(Context c) {
        try {
            if (!Config.silentRoot(c)) {
                return false;
            }
            return su() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 静默执行一段 su 脚本（2.1.157：给 Pub 写 /data/system 用），不做任何 UI。 */
    public static String suExecQuiet(String script) {
        try {
            String s = su();
            if (s == null) {
                return "no-root";
            }
            return runSu(s, script);
        } catch (Throwable t) {
            return "fail:" + t;
        }
    }

    /** 用 su 读一个普通用户读不到的文件（2.1.157：读回 /data/system 里的配置）。 */
    public static String suReadFile(String path) {
        try {
            String s = su();
            if (s == null) {
                return null;
            }
            String out = runSu(s, "cat " + path + " 2>/dev/null;");
            if (out == null || out.isEmpty() || out.startsWith("fail:") || out.equals("no-root")) {
                return null;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 2.1.154（用户口径）：把手机存储权限「默认」拿到手。
     * Android 11+ 的「所有文件访问」是 appops，root 环境可以直接放开；
     * 没开静默 root / 没 root 时返回 root-off / no-root，由界面跳系统授权页。
     */
    public static String grantAllFiles(Context c) {
        if (!Config.silentRoot(c)) {
            return "root-off";
        }
        String s = su();
        if (s == null) {
            return "no-root";
        }
        String pkg = c.getPackageName();
        String out = runSu(s, "appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow;"
                + "appops set " + pkg + " LEGACY_STORAGE allow;"
                + "pm grant " + pkg + " android.permission.MANAGE_EXTERNAL_STORAGE 2>/dev/null;"
                + "pm grant " + pkg + " android.permission.READ_EXTERNAL_STORAGE 2>/dev/null;"
                + "pm grant " + pkg + " android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null;"
                + "echo done;");
        Logger.log(c, "存储权限(root)：" + out);
        return out;
    }

    /**
     * 2.1.410（用户口径）：一键强制开「所有文件访问」+「修改系统设置」。
     * 有静默 root 时直接 appops 放开，零点击、最快；返回 root-off / no-root 时由无障碍自动点击或界面引导。
     */
    public static String grantCorePerms(Context c) {
        if (!Config.silentRoot(c)) {
            return "root-off";
        }
        String s = su();
        if (s == null) {
            return "no-root";
        }
        String pkg = c.getPackageName();
        String out = runSu(s, "appops set " + pkg + " MANAGE_EXTERNAL_STORAGE allow;"
                + "appops set " + pkg + " WRITE_SETTINGS allow;"
                + "echo done;");
        Logger.log(c, "权限(root)：所有文件访问+修改系统设置 → " + out);
        return out;
    }

    /** 只补无障碍：心跳里调用，代价最小。 */
    /** 兼容旧调用：直接走强制重绑定 */
    public static String fixAccessibility(Context c) {
        return enableAccessibility(c);
    }

    /**
     * 强制用 root 重绑定无障碍服务。
     * 关键：settings 里残留着本服务名、但服务实际没跑时，只「追加」是没用的，
     * 必须先把它从列表里摘掉、把总开关置 0，等系统释放旧绑定，再写回并开总开关，
     * 最后读回校验；一轮没成再来一轮。
     */
    public static String enableAccessibility(Context c) {
        if (!Config.silentRoot(c)) {
            Logger.log(c, "无障碍自愈：未开启「静默 root」，不执行 su（不弹授权框）");
            return "root-off";
        }
        String s = su();
        if (s == null) {
            Logger.log(c, "无障碍自愈：本机找不到 su");
            return "no-root";
        }
        String acc = c.getPackageName() + "/.CheckinAccessibilityService";
        StringBuilder out = new StringBuilder();
        for (int round = 1; round <= 2; round++) {
            String r = runSu(s, toggleScript(acc));
            out.append("round").append(round).append('=').append(r).append(' ');
            if (r.equals("no-root")) {
                Logger.log(c, "无障碍自愈：su 被拒绝，未授权 root");
                return "no-root";
            }
            if (r.contains("acc=on")) {
                break;
            }
            try {
                Thread.sleep(700);
            } catch (Throwable ignored) {
            }
        }
        String res = out.toString().trim();
        Logger.log(c, "无障碍自愈结果：" + res);
        return res;
    }

    /** 心跳用：真没开才折腾，正常时一动不动，避免打断正在跑的签到。 */
    public static String ensureAccessibility(Context c) {
        try {
            String cur = android.provider.Settings.Secure.getString(
                    c.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            int on = android.provider.Settings.Secure.getInt(
                    c.getContentResolver(),
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (on == 1 && cur != null && cur.contains(c.getPackageName() + "/.CheckinAccessibilityService")) {
                return "acc=already";
            }
        } catch (Throwable ignored) {
        }
        return enableAccessibility(c);
    }

    private static String toggleScript(String acc) {
        return "ACCS='" + acc + "';"
                + "CUR=$(settings get secure enabled_accessibility_services);"
                + "[ \"$CUR\" = \"null\" ] && CUR='';"
                + "NEW=''; OLDIFS=$IFS; IFS=':';"
                + "for it in $CUR; do [ \"$it\" = \"$ACCS\" ] && continue;"
                + " if [ -z \"$NEW\" ]; then NEW=\"$it\"; else NEW=\"$NEW:$it\"; fi; done;"
                + "IFS=$OLDIFS;"
                + "settings put secure enabled_accessibility_services \"$NEW\";"
                + "settings put secure accessibility_enabled 0;"
                + "sleep 1;"
                + "if [ -z \"$NEW\" ]; then REST=\"$ACCS\"; else REST=\"$NEW:$ACCS\"; fi;"
                + "settings put secure enabled_accessibility_services \"$REST\";"
                + "settings put secure accessibility_enabled 1;"
                + "sleep 2;"
                + "CUR2=$(settings get secure enabled_accessibility_services);"
                + "case \"$CUR2\" in *\"$ACCS\"*) echo acc=on;; *) echo acc=miss;; esac;";
    }

    private static String runSu(String su, String script) {
        try {
            Process p = new ProcessBuilder(su, "-c", script).redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (!t.isEmpty()) {
                    sb.append(t).append(' ');
                }
            }
            p.waitFor();
            String o = sb.toString().trim();
            if (o.contains("Permission denied") || o.contains("not allowed") || o.contains("denied")) {
                return "no-root";
            }
            return o;
        } catch (Throwable t) {
            return "fail:" + t;
        }
    }
}
