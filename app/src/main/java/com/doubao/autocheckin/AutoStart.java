package com.doubao.autocheckin;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;

/**
 * 2.1.411（用户口径）：「开机自启」这一项各家 ROM 都不给查询接口，也没法用无障碍直接改开关，
 * 所以这里负责：①尽量把用户带到本机厂商的「自启动/后台启动」管理页；②记一个「已引导过」的标记，
 * 让权限弹窗不再天天催（用户已经点过就当他设置过了）。
 */
public final class AutoStart {

    private static final String PREFS = "perm_gate";
    private static final String KEY_SEEN = "autostart_seen";

    private AutoStart() {
    }

    public static boolean seen(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return sp.getBoolean(KEY_SEEN, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void markSeen(Context c) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SEEN, true).apply();
            Logger.log(c, "权限：已打开「开机自启」引导页，记为已引导");
        } catch (Throwable ignored) {
        }
    }

    /** 打开本机厂商的自启动管理页；都不认就退到「应用详情」。 */
    public static void openPage(Context c) {
        String[][] vendor = new String[][]{
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
                {"com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"},
                {"com.nubia.security", "com.nubia.security.autostart.AutoStartActivity"},
        };
        for (String[] v : vendor) {
            try {
                Intent it = new Intent();
                it.setComponent(new ComponentName(v[0], v[1]));
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(it);
                Logger.log(c, "权限：已打开厂商自启动页 " + v[0] + "/" + v[1]);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            Intent it = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + c.getPackageName()));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(it);
            Logger.log(c, "权限：厂商自启动页都打不开，退到应用详情页");
        } catch (Throwable t) {
            Logger.log(c, "权限：连应用详情页都打不开（" + t + "）");
        }
    }
}
