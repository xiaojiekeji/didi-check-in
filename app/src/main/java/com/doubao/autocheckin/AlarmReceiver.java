package com.doubao.autocheckin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 闹钟到点后触发执行，并排下一次。 */
public class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        String act = intent == null ? "-" : intent.getAction();
        // 2.1.81：停在付费墙（没点试用 / 试用到期）时，后台一律不排程、不起服务
        if (License.locked(context)) {
            Logger.log(context, "闹钟触发（" + act + "），未激活，不执行");
            return;
        }
        Logger.log(context, "闹钟触发（" + act + "）");
        // 2.1.350（开屏预加载）：和滴滴冷启动并行把 OCR 引擎热起来。
        try {
            ScreenOcr.warmup(context);
        } catch (Throwable ignored) {
        }
        // 先排好下一天的日常任务，避免中途异常导致排程丢失
        CheckinScheduler.scheduleDaily(context);
        A11yKeeper.scheduleGuard(context);

        CheckinAccessibilityService service = CheckinAccessibilityService.getInstance();
        if (service == null) {
            // 2.1.98：先尝试静默自愈（有 WRITE_SECURE_SETTINGS 或已开「静默 root」时才会真的动手，
            // 否则只记日志，绝不弹 root 授权框），再决定是否报失败。
            String fixed = A11yKeeper.ensure(context);
            Logger.log(context, "闹钟到点时无障碍未连上，自愈结果：" + fixed);
            if (fixed.startsWith("acc=fixed") || fixed.startsWith("acc=on")) {
                Notifier.notify(context, Notifier.ID_FAIL, "无障碍已自动恢复",
                        "本次定时任务因服务刚恢复未赶上，已重新排程，明天到点会正常执行。");
                CheckinScheduler.scheduleDaily(context);
                return;
            }
            Logger.log(context, "无障碍服务未运行，本次无法自动签到");
            Notifier.notify(context, Notifier.ID_FAIL, "签到失败：无障碍服务未开启",
                    "请在「设置 → 无障碍」中开启本应用的服务，然后点「立即测试执行一次」验证。");
            return;
        }
        service.startTask("定时任务");
    }
}
