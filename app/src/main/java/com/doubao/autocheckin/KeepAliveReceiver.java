package com.doubao.autocheckin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 保活重启广播：最近任务被划掉、或心跳任务发现服务没在跑时，把前台服务重新拉起来。 */
public class KeepAliveReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String act = intent == null ? "-" : intent.getAction();
        // 2.1.81：停在付费墙（没点试用 / 试用到期）时，后台一律不排程、不起服务
        if (License.locked(context)) {
            Logger.log(context, "保活广播：" + act + "，未激活，不拉起服务");
            return;
        }
        Logger.log(context, "保活广播：" + act + "，重新拉起服务");
        KeepAliveService.start(context);
        CheckinScheduler.scheduleDaily(context);
        CheckinScheduler.scheduleReminderDaily(context);
        // 2.1.98：4 小时一次的兜底自愈闹钟也走这里 —— 进程被杀十几天后仍能把无障碍拉回开启
        A11yKeeper.scheduleGuard(context);
        final BroadcastReceiver.PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                A11yKeeper.ensure(context);
            } catch (Throwable t) {
                Logger.log(context, "保活广播自愈无障碍异常：" + t);
            } finally {
                if (pr != null) {
                    pr.finish();
                }
            }
        }, "a11y-keeper-rcv").start();
    }
}
