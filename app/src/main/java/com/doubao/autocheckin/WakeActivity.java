package com.doubao.autocheckin;

import android.app.Activity;
import android.app.KeyguardManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;

/**
 * 2.1.88：无 root 手机专用的「点亮屏幕 + 请求解锁」界面。
 * 2.1.169：改成「点亮后一直保亮到解锁完」。
 *
 * 息屏实测（809 / NX809J / Android 16）：后台 App 申请的 SCREEN_BRIGHT 唤醒锁只能把设备从
 * Dozing 拉成 Awake，屏幕本身并不亮（screencap 全黑）；再叠加系统 15 秒息屏，刚要截的那一帧又变黑，
 * 整轮就在「黑帧 -> 触摸点亮 -> 还是黑」里空转。唯一稳的路子是系统给 Activity 的正规入口：
 * setTurnScreenOn（点亮屏幕）+ FLAG_KEEP_SCREEN_ON（一直亮着不超时）+ requestDismissKeyguard
 * （直接弹系统解锁键盘，不用先上滑）。
 *
 * 界面透明、不驻留：解锁成功、或超过 MAX_ALIVE_MS 后自动结束，不会挡住签到流程。
 */
public class WakeActivity extends Activity {

    /** 最长保亮时间：解锁预算 45 秒 + 余量。 */
    private static final long MAX_ALIVE_MS = 80000L;
    private static final long TICK_MS = 600L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long startedAt;
    private int dismissAsked;
    private boolean closing;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (closing) {
                return;
            }
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            boolean locked = km != null && km.isKeyguardLocked();
            long alive = System.currentTimeMillis() - startedAt;
            if (!locked) {
                Logger.log(WakeActivity.this, "点亮界面：锁屏已解开，收起点亮界面（保亮 " + (alive / 1000) + " 秒）");
                close();
                return;
            }
            if (alive > MAX_ALIVE_MS) {
                Logger.log(WakeActivity.this, "点亮界面：锁屏仍未解开，已保亮 " + (alive / 1000) + " 秒，先收起");
                close();
                return;
            }
            if (dismissAsked < 3 && alive > dismissAsked * 4000L && km != null) {
                dismissAsked++;
                try {
                    km.requestDismissKeyguard(WakeActivity.this, null);
                    Logger.log(WakeActivity.this, "点亮界面：第 " + dismissAsked + " 次请求系统解锁键盘");
                } catch (Throwable ignored) {
                }
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startedAt = System.currentTimeMillis();
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                setShowWhenLocked(true);
                setTurnScreenOn(true);
            } else {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
            }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked()) {
                km.requestDismissKeyguard(this, null);
                dismissAsked = 1;
                Logger.log(this, "点亮界面：已点亮屏幕并请求系统解除锁屏（保亮 80 秒）");
            } else {
                Logger.log(this, "点亮界面：已点亮屏幕（当前没有锁屏）");
            }
        } catch (Throwable t) {
            Logger.log(this, "点亮/请求解锁失败：" + t);
        }
        handler.postDelayed(tick, TICK_MS);
    }

    private void close() {
        closing = true;
        try {
            handler.removeCallbacksAndMessages(null);
        } catch (Throwable ignored) {
        }
        try {
            finish();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        closing = true;
        try {
            handler.removeCallbacksAndMessages(null);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
