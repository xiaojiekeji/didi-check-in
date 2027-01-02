package com.doubao.autocheckin;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/**
 * root 授权（v1.5.7）：
 * 手动点一下，App 会主动执行 `su -c id`——这样「超级用户」弹窗会在你人在旁边的时候弹出来。
 * 弹够 10 秒，足够你点「允许」并勾上记住。
 */
public class RootHelper {

    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** Magisk / KernelSU / 老式 su 的常见绝对路径。 */
    private static final String[] SU_PATHS = {
            "/system/bin/su",
            "/system/xbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/sbin/su",
            "/su/bin/su"
    };

    /** 静默申请：执行 su -c id 触发超级用户弹窗，成功返回 true，不弹对话框。 */
    public static boolean requestQuiet(Activity act) {
        for (String path : SU_PATHS) {
            if (!new java.io.File(path).exists()) {
                continue;
            }
            try {
                Process p = new ProcessBuilder(path, "-c", "id")
                        .redirectErrorStream(true).start();
                // 留 30 秒给用户在弹窗里点「允许」
                if (!p.waitFor(30, TimeUnit.SECONDS)) {
                    p.destroy();
                    continue;
                }
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                String out = sb.toString().trim();
                boolean ok = p.exitValue() == 0 && out.contains("uid=0");
                Logger.log(act, "申请 root 授权(静默)：" + (ok ? "成功 " : "失败 ") + out);
                if (ok) {
                    return true;
                }
            } catch (Throwable t) {
                Logger.log(act, "申请 root 授权(静默)失败：" + t);
            }
        }
        return false;
    }

    public static void request(final Activity act) {
        Toast.makeText(act, "正在申请 root 授权，请留意手机上的「超级用户」弹窗…", Toast.LENGTH_LONG).show();
        new Thread(() -> {
            // App 沙箱里 PATH 是空的（实测 PATH=），写 "su" 一定报 inaccessible ——
            // 必须用绝对路径逐个试，这也是 KernelSU 机型上 root 一直「不可用」的原因。
            String out = "";
            boolean ok = false;
            String usedPath = "";
            for (String path : SU_PATHS) {
                if (!new java.io.File(path).exists()) {
                    continue;
                }
                try {
                    Process p = new ProcessBuilder(path, "-c", "id")
                            .redirectErrorStream(true).start();
                    if (p.waitFor(10, TimeUnit.SECONDS)) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) {
                            sb.append(line).append('\n');
                        }
                        out = sb.toString().trim();
                        ok = p.exitValue() == 0 && out.contains("uid=0");
                        usedPath = path;
                        if (ok) {
                            break;
                        }
                    } else {
                        p.destroy();
                        out = "10 秒内 su 没有返回（多半是弹窗在等授权，或者设备根本没有 su）";
                        usedPath = path;
                    }
                } catch (Throwable t) {
                    out = String.valueOf(t);
                }
            }
            if (usedPath.isEmpty()) {
                out = "本机 /system/bin/su 等常见路径都不存在，说明这台机器没有 root";
            } else if (ok) {
                out = usedPath + " → " + out;
            }
            final String result = out;
            final boolean granted = ok;
            Logger.log(act, "申请 root 授权：" + (granted ? "成功 " : "失败 ") + result);
            UI.post(() -> {
                new AlertDialog.Builder(act)
                        .setTitle(granted ? "root 已授权" : "root 没拿到")
                        .setMessage(granted
                                ? "已拿到 uid=0，早晨锁屏时可以直接用 root 注入按键解锁。\n\n" + result
                                : "su 的输出：\n" + result + "\n\n"
                                + "排查顺序：\n"
                                + "1) 打开 Magisk / KernelSU / APatch，找到「滴滴充电自动签到」，设为允许（永久）\n"
                                + "2) 如果列表里根本没有这个 App，说明 root 管理器开了白名单或隐藏，需要先把它加进去\n"
                                + "3) 如果这些管理器一个都没装，那这台机器其实没有 root，只能把锁屏改成无密码/滑动")
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "root-request").start();
    }
}
