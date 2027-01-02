package com.doubao.autocheckin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 远程测试入口（v1.5.6）：
 * <pre>
 * adb shell am broadcast -a com.doubao.autocheckin.ACTION_RUN
 * </pre>
 * 用来在不点屏幕的情况下立刻跑一轮完整打卡，方便在电脑上做真机验证。
 * 只做「启动一轮任务」这一件事，不做任何数据修改。
 */
public class TestReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "com.doubao.autocheckin.ACTION_RUN";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        if (!ACTION_RUN.equals(intent.getAction())) {
            return;
        }
        // 2.1.350（开屏预加载）：进程一起来就把 OCR 引擎热起来，等真正开跑时引擎已经是热态。
        try {
            ScreenOcr.warmup(context);
        } catch (Throwable ignored) {
        }
        CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
        if (svc == null) {
            Logger.log(context, "远程测试：无障碍服务未运行，请先在系统设置里打开无障碍开关");
            Notifier.notify(context, Notifier.ID_FAIL, "远程测试未启动", "无障碍服务未运行");
            return;
        }
        // 2.1.108：允许带 --es src 强制跑一轮（已签到也照跑），只用于真机调试
        String src = intent.getStringExtra("src");
        if (src == null || src.trim().isEmpty()) {
            src = "远程测试";
        }
        Logger.log(context, "收到远程测试指令（" + src + "），立即开始一轮打卡");
        svc.startTask(src);
    }
}
