package com.doubao.autocheckin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 应用更新后恢复每日排程。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String act = intent == null ? "-" : intent.getAction();
        // 2.1.81：停在付费墙（没点试用 / 试用到期）时，后台一律不排程、不起服务
        if (License.locked(context)) {
            Logger.log(context, "开机/更新广播：" + act + "，未激活，不排程");
            return;
        }
        Logger.log(context, "开机/更新广播：" + act + "，恢复排程");
        CheckinScheduler.scheduleDaily(context);
        CheckinScheduler.scheduleReminderDaily(context);
        KeepAliveService.start(context);
        KeepAliveJobService.schedule(context);
        A11yKeeper.scheduleGuard(context);
        new Thread(() -> A11yKeeper.ensure(context), "a11y-keeper-boot").start();
    }
}
