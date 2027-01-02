package com.doubao.autocheckin;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;

/**
 * 无障碍保活（2.1.98）。
 *
 * <p>用户口径：软件关掉十几天、或者进程被系统结束后，无障碍服务仍要保持在开启状态；
 * 而且全程不能弹 root 授权窗口（root 由用户自己在 root 管理器里给本应用开通）。</p>
 *
 * <p>所以这里按「代价从低到高、绝不主动讨 root」的顺序自愈：</p>
 * <ol>
 *   <li>已经在开启列表里 → 什么都不做；</li>
 *   <li>用户用 adb 一次性授过 WRITE_SECURE_SETTINGS → 直接写系统设置，不需要 root、不弹窗；</li>
 *   <li>用户在设置页勾了「静默 root」→ 走 root 写回（此时 root 早已在管理器授权过，不会弹窗）；</li>
 *   <li>以上都不满足 → 只记日志，绝不执行 su（避免 KernelSU / Magisk 弹授权框）。</li>
 * </ol>
 *
 * <p>另外用一个每 4 小时一次的兜底闹钟 + 15 分钟一次的心跳任务互相补位，
 * 保证进程被杀后还能被系统重新拉起来做自愈。</p>
 */
public final class A11yKeeper {

    public static final String ACTION_GUARD = "com.doubao.autocheckin.ACTION_A11Y_GUARD";
    private static final int REQ_GUARD = 1203;
    /** 兜底自愈间隔：4 小时（不精确闹钟，系统会合并唤醒，几乎不耗电）。 */
    private static final long GUARD_INTERVAL_MS = 4 * 60 * 60 * 1000L;

    private A11yKeeper() {
    }

    private static String component(Context c) {
        return c.getPackageName() + "/.CheckinAccessibilityService";
    }

    /** 无障碍服务当前是否真的在开启列表里（总开关为 1 且列表含本服务）。 */
    public static boolean isOn(Context c) {
        try {
            int on = Settings.Secure.getInt(c.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            String cur = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return on == 1 && cur != null && cur.contains(component(c));
        } catch (Throwable t) {
            Logger.log(c, "读无障碍开关失败：" + t);
            return false;
        }
    }

    private static final String PREF = "a11y_state";
    private static final String KEY_HB = "hb";

    /** 无障碍服务每次连上、每轮心跳都写一笔，用来区分「设置里写着开、其实已经被系统解绑」。 */
    public static void beat(Context c) {
        try {
            c.getSharedPreferences(PREF, 0).edit().putLong(KEY_HB, System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static long lastBeat(Context c) {
        try {
            return c.getSharedPreferences(PREF, 0).getLong(KEY_HB, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 2.1.300：心跳由服务每 10 秒写一次，所以 90 秒内有过心跳就算「服务实例真的活着」。 */
    public static boolean aliveByBeat(Context c) {
        long t = lastBeat(c);
        return t > 0 && System.currentTimeMillis() - t < 90 * 1000L;
    }

    /** 服务掉线时的快速自愈：3 秒 / 20 秒各补一次，比 4 小时兜底闹钟快得多。 */
    public static void scheduleQuickGuard(Context c, long delayMs, int reqCode) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(c, KeepAliveReceiver.class);
            i.setAction(ACTION_GUARD);
            PendingIntent pi = PendingIntent.getBroadcast(c, reqCode, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            long at = System.currentTimeMillis() + delayMs;
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (Throwable t) {
                am.set(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Throwable t) {
            Logger.log(c, "排无障碍快速自愈失败：" + t);
        }
    }

    /** 是否拿到了 adb 一次性授权的 WRITE_SECURE_SETTINGS（有它就能无 root 自愈）。 */
    public static boolean hasWriteSecure(Context c) {
        try {
            if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        // 2.1.297：实测 vivo OriginOS 上 pm grant 之后 checkSelfPermission 仍然报 DENIED，
        // 保活因此一直判成「没有双写权限」、掉线也不自愈。这里改成用「把当前值原样写回」探一次：
        // 能写成功就说明真有 WRITE_SECURE_SETTINGS，写不了会抛 SecurityException。
        try {
            android.content.ContentResolver cr = c.getContentResolver();
            int cur = Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, cur);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final String KEY_RESUME_STAGE = "resume_stage";
    private static final String KEY_RESUME_AT = "resume_at";
    private static final String KEY_NO_PERM_TOAST = "no_perm_toast_at";

    /** 流程跑到一半无障碍被系统断开时记一笔，重连后从这一步续跑。 */
    public static void markResume(Context c, int stage) {
        try {
            c.getSharedPreferences(PREF, 0).edit()
                    .putInt(KEY_RESUME_STAGE, stage)
                    .putLong(KEY_RESUME_AT, System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /** 取续跑点（取完即清）：只认 3 分钟内的中断，太久就不追了。 */
    public static int takeResume(Context c) {
        try {
            android.content.SharedPreferences sp = c.getSharedPreferences(PREF, 0);
            int stage = sp.getInt(KEY_RESUME_STAGE, 0);
            long at = sp.getLong(KEY_RESUME_AT, 0L);
            sp.edit().remove(KEY_RESUME_STAGE).remove(KEY_RESUME_AT).apply();
            if (stage >= 2 && at > 0 && System.currentTimeMillis() - at < 3 * 60 * 1000L) {
                return stage;
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 2.1.300：「无障碍未开启」提示 60 分钟内只弹一次，而且只允许在前台界面里弹，
     *  绝不在后台/跑流程时弹（那是挡住滴滴页面的原「关不掉的弹窗」）。 */
    public static boolean shouldToastNoPerm(Context c) {
        try {
            android.content.SharedPreferences sp = c.getSharedPreferences(PREF, 0);
            long at = sp.getLong(KEY_NO_PERM_TOAST, 0L);
            long now = System.currentTimeMillis();
            if (now - at < 60 * 60 * 1000L) {
                return false;
            }
            sp.edit().putLong(KEY_NO_PERM_TOAST, now).apply();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 自愈入口：真没开才动手，正常时一动不动（避免打断正在跑的签到）。
     * 返回一行摘要，写日志用。
     */
    public static String ensure(Context c) {
        return ensure(c, false);
    }

    private static long lastRebindAt = 0L;

    /**
     * 2.1.300（真机取证后的根因修复）：
     *
     * <p>老逻辑 hard=true 时只要「10 分钟没心跳」就重写无障碍设置，而重写里第一步是
     * {@code ACCESSIBILITY_ENABLED=0} —— 这一下手写会把**正在运行**的无障碍服务直接解绑，
     * 于是表现为「无障碍频繁掉、流程走到一半就断」。真机日志已对上：
     * 05:10:44 重写设置 → 05:10:59 服务被系统解绑 → 05:11:01 重连，每 10 分钟来一次。</p>
     *
     * <p>现在改成：① 心跳每 10 秒写一次，判活窗口 90 秒；② 只要进程里有活的服务实例
     * （{@link CheckinAccessibilityService#isConnected()}）就绝不重写，直接 already；
     * ③ 重写拆成「非破坏式补齐」（不动总开关）和「强制重绑」（只在服务确实不在时才做，
     * 且 90 秒内最多一次）。全程仍然不用 root、不弹窗。</p>
     */
    public static String ensure(Context c, boolean hard) {
        boolean connected = CheckinAccessibilityService.isConnected();
        if (isOn(c)) {
            if (connected || aliveByBeat(c) || !hard) {
                return "acc=already";
            }
            long now = System.currentTimeMillis();
            if (now - lastRebindAt < 90 * 1000L) {
                return "acc=already";
            }
            if (hasWriteSecure(c)) {
                lastRebindAt = now;
                boolean ok = forceRebind(c);
                Logger.log(c, "无障碍保活：设置写着已开但进程里没有活的实例（真掉线），强制重绑" + (ok ? "成功" : "失败")
                        + "（已确认此时没有在跑的服务，不会被自己打断）");
                return "acc=" + (ok ? "rebind" : "already");
            }
            return "acc=already";
        }
        // ① 无 root 路线：写系统设置（需要 WRITE_SECURE_SETTINGS，adb 一次性授权即可）
        if (hasWriteSecure(c) && writeSecure(c)) {
            boolean ok = isOn(c);
            Logger.log(c, "无障碍保活：无 root 写系统设置" + (ok ? "成功" : "失败") + "（无需 root，未弹任何框）");
            return "acc=" + (ok ? "fixed-secure" : "fail-secure");
        }
        // ② root 路线：只有用户在设置页勾了「静默 root」才走，绝不主动讨授权
        if (Config.silentRoot(c)) {
            String r = PermGuard.enableAccessibility(c);
            return "acc=" + r;
        }
        Logger.log(c, "无障碍保活：没开，且既无双写权限也没开「静默 root」，保持不动（不弹 root 授权框）");
        return "acc=no-perm";
    }

    /**
     * 非破坏式写回：只补齐「本服务在开启列表里」+「总开关为 1」。
     * 绝不再先把总开关写成 0 —— 那样会把正在运行的无障碍服务解绑（老版本的掉线根因）。
     */
    private static boolean writeSecure(Context c) {
        try {
            String acc = component(c);
            String cur = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean listed = cur != null && cur.contains(acc);
            if (!listed) {
                String rest = "";
                if (cur != null && !"null".equals(cur)) {
                    StringBuilder sb = new StringBuilder();
                    for (String it : cur.split(":")) {
                        if (it == null || it.isEmpty() || it.equals(acc)) {
                            continue;
                        }
                        if (sb.length() > 0) {
                            sb.append(':');
                        }
                        sb.append(it);
                    }
                    rest = sb.toString();
                }
                Settings.Secure.putString(c.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, rest.isEmpty() ? acc : rest + ":" + acc);
            }
            int on = Settings.Secure.getInt(c.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (on != 1) {
                Settings.Secure.putInt(c.getContentResolver(),
                        Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            }
            return true;
        } catch (Throwable t) {
            Logger.log(c, "无障碍保活：写系统设置失败：" + t);
            return false;
        }
    }

    /**
     * 强制重绑：只有在「设置写着已开、但进程里没有活的服务实例」时才允许走这里。
     * 这时摘掉再写回不会打断任何正在跑的流程；否则一律用非破坏式 writeSecure。
     */
    private static boolean forceRebind(Context c) {
        try {
            String acc = component(c);
            String cur = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String rest = "";
            if (cur != null && !"null".equals(cur)) {
                StringBuilder sb = new StringBuilder();
                for (String it : cur.split(":")) {
                    if (it == null || it.isEmpty() || it.equals(acc)) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append(':');
                    }
                    sb.append(it);
                }
                rest = sb.toString();
            }
            Settings.Secure.putString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, rest.isEmpty() ? acc : rest + ":" + acc);
            Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            try {
                Thread.sleep(150L);
            } catch (Throwable ignored) {
            }
            Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            return isOn(c);
        } catch (Throwable t) {
            Logger.log(c, "无障碍保活：强制重绑失败：" + t);
            return false;
        }
    }

    /** 排一个 4 小时一次的兜底自愈闹钟（幂等，重复调用不会叠加）。 */
    public static void scheduleGuard(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            Intent i = new Intent(c, KeepAliveReceiver.class);
            i.setAction(ACTION_GUARD);
            PendingIntent pi = PendingIntent.getBroadcast(c, REQ_GUARD, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + GUARD_INTERVAL_MS, GUARD_INTERVAL_MS, pi);
        } catch (Throwable t) {
            Logger.log(c, "排无障碍兜底闹钟失败：" + t);
        }
    }

    /** 用 adb 一次性授权的命令（设置页展示给用户，复制到电脑执行即可）。 */
    public static String adbGrantHint(Context c) {
        return "adb shell pm grant " + c.getPackageName()
                + " android.permission.WRITE_SECURE_SETTINGS";
    }
}
