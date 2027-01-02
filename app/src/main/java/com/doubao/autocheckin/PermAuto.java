package com.doubao.autocheckin;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 2.1.410（用户口径）：用无障碍服务「一键强制开启」两项保命权限——
 * ①「所有文件访问」（MANAGE_EXTERNAL_STORAGE）：签到记录/截图/试用副本写到 Documents/didi，
 *    卸载重装后能回灌，记录不会跟着卸载一起没了；
 * ②「修改系统设置」（WRITE_SETTINGS）：试用/激活起点写进 Settings.System，卸载重装不重新计时成 7 天。
 *
 * <p>执行顺序：有静默 root 就直接 appops 放开（零点击）；没有 root 就由本类打开系统授权页，
 * 靠无障碍节点找开关、点一下、再读回状态校验，两步都成后回到 App 自动校准。</p>
 */
public final class PermAuto {

    /** 自动开启结束时发这个广播，App 收到就立刻重算试用天数并回灌记录。 */
    public static final String ACTION_PERM_DONE = "com.doubao.autocheckin.ACTION_PERM_DONE";

    private static final long TICK_MS = 400L;
    private static final long STEP_TIMEOUT_MS = 12000L;
    private static final Handler H = new Handler(Looper.getMainLooper());

    private static volatile boolean running;
    /** 1 = 所有文件访问，2 = 修改系统设置，3 = 无限制后台运行，4 = 开机自启。 */
    private static int step;
    private static long stepStart;
    private static Context appCtx;

    private PermAuto() {
    }

    public static boolean running() {
        return running;
    }

    /**
     * 一键开启。返回 true 表示已开始（或本来就已经开全），false 表示无障碍没跑、只能手动。
     */
    public static boolean start(Context c) {
        if (c == null) {
            return false;
        }
        final Context ctx = c.getApplicationContext();
        appCtx = ctx;
        if (License.canAllFiles(ctx) && License.canWriteSystemSettings(ctx) && batteryOk(ctx)) {
            Logger.log(ctx, "权限自动开启：可自动开的几项已全开，无需动作");
            return true;
        }
        // 1）有静默 root：appops 直接放开，不用点任何开关
        try {
            String r = PermGuard.grantCorePerms(ctx);
            if (r != null && r.startsWith("root-off")) {
                Logger.log(ctx, "权限自动开启：未开启「静默 root」，改走无障碍点击");
            }
        } catch (Throwable ignored) {
        }
        if (License.canAllFiles(ctx) && License.canWriteSystemSettings(ctx)) {
            Logger.log(ctx, "权限自动开启：root 已直接授予两项权限");
            return true;
        }
        // 2）没有 root：无障碍逐页点开关
        if (CheckinAccessibilityService.getInstance() == null) {
            Logger.log(ctx, "权限自动开启：无障碍服务没在运行，无法自动点开关，改由界面引导");
            return false;
        }
        // 从第一项还没开的开始
        if (!License.canAllFiles(ctx)) {
            step = 1;
        } else if (!License.canWriteSystemSettings(ctx)) {
            step = 2;
        } else if (!batteryOk(ctx)) {
            step = 3;
        } else {
            step = 4;
        }
        running = true;
        triesInStep = 0;
        H.removeCallbacks(ticker);
        openStepPage();
        H.postDelayed(ticker, 700L);
        Logger.log(ctx, "权限自动开启：开始（第 " + step + " 步，无障碍点击模式）");
        return true;
    }

    public static void stop(String why) {
        if (!running) {
            return;
        }
        running = false;
        H.removeCallbacks(ticker);
        Logger.log(appCtx, "权限自动开启：停止（" + why + "）");
    }

    private static int triesInStep;

    private static final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            try {
                tickOnce();
            } catch (Throwable t) {
                Logger.log(appCtx, "权限自动开启：本轮异常（" + t + "）");
            }
            if (running) {
                H.postDelayed(this, TICK_MS);
            }
        }
    };

    private static void openStepPage() {
        stepStart = System.currentTimeMillis();
        triesInStep = 0;
        try {
            if (step == 1) {
                License.askAllFilesAccess(appCtx);
            } else if (step == 2) {
                License.askSystemSettingsPermission(appCtx);
            } else if (step == 3) {
                // 无限制后台运行：系统会弹「是否允许…忽略电池优化」，无障碍点「允许」
                android.content.Intent i = new android.content.Intent(
                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(android.net.Uri.parse("package:" + appCtx.getPackageName()));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                appCtx.startActivity(i);
            } else {
                AutoStart.openPage(appCtx);
            }
        } catch (Throwable t) {
            Logger.log(appCtx, "权限自动开启：打不开第 " + step + " 步授权页（" + t + "）");
        }
    }

    private static void tickOnce() {
        Context ctx = appCtx;
        if (ctx == null) {
            stop("上下文丢失");
            return;
        }
        // 已经开好了就前进
        if (step == 1 && License.canAllFiles(ctx)) {
            Logger.log(ctx, "权限自动开启：「所有文件访问」已开");
            advance();
            return;
        }
        if (step == 2 && License.canWriteSystemSettings(ctx)) {
            Logger.log(ctx, "权限自动开启：「修改系统设置」已开");
            advance();
            return;
        }
        if (step == 3 && batteryOk(ctx)) {
            Logger.log(ctx, "权限自动开启：已加入「无限制后台运行」白名单");
            advance();
            return;
        }
        if (step == 4) {
            // 自启动只能由用户在厂商页面确认：跳过去、等 3 秒、记下「已引导」就收工
            if (AutoStart.seen(ctx)) {
                finish(true);
                return;
            }
            if (System.currentTimeMillis() - stepStart > 3000L) {
                AutoStart.markSeen(ctx);
                Logger.log(ctx, "权限自动开启：已打开「开机自启」页，请在里面把本 App 允许一次");
                finish(true);
            }
            return;
        }
        // 第 3 步：系统弹窗只有「允许 / 取消」两个按钮，不走开关识别
        if (step == 3) {
            CheckinAccessibilityService svc3 = CheckinAccessibilityService.getInstance();
            if (svc3 == null) {
                advance();
                return;
            }
            AccessibilityNodeInfo r3 = null;
            try {
                r3 = svc3.getRootInActiveWindow();
            } catch (Throwable ignored) {
            }
            if (System.currentTimeMillis() - stepStart > STEP_TIMEOUT_MS) {
                Logger.log(ctx, "权限自动开启：第 3 步超时（没弹出允许框），跳过");
                advance();
                return;
            }
            AccessibilityNodeInfo allow = r3 == null ? null : findButtonByText(r3, "允许", "确定", "始终允许");
            if (allow != null) {
                triesInStep++;
                if (triesInStep <= 3) {
                    click(svc3, allow);
                    Logger.log(ctx, "权限自动开启：第 3 步点「允许」（第 " + triesInStep + " 次）");
                }
            }
            return;
        }
        if (System.currentTimeMillis() - stepStart > STEP_TIMEOUT_MS) {
            Logger.log(ctx, "权限自动开启：第 " + step + " 步超时（页面没认到开关），交给界面手动开");
            finish(false);
            return;
        }
        CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
        if (svc == null) {
            finish(false);
            return;
        }
        AccessibilityNodeInfo root = null;
        try {
            root = svc.getRootInActiveWindow();
        } catch (Throwable ignored) {
        }
        if (root == null) {
            return;
        }
        AccessibilityNodeInfo node = findToggle(root);
        if (node == null) {
            return;
        }
        boolean checked = node.isChecked();
        if (checked) {
            advance();
            return;
        }
        if (triesInStep >= 4) {
            return; // 已经点过几次还在等状态回读，别继续猛点
        }
        triesInStep++;
        boolean ok = click(svc, node);
        Logger.log(ctx, "权限自动开启：第 " + step + " 步找到开关（" + describe(node)
                + "），第 " + triesInStep + " 次点击 → " + (ok ? "已发出" : "失败"));
    }

    private static void advance() {
        if (step == 1) {
            step = 2;
            if (License.canWriteSystemSettings(appCtx)) {
                advance();
            } else {
                openStepPage();
            }
            return;
        }
        if (step == 2) {
            step = 3;
            if (batteryOk(appCtx)) {
                advance();
            } else {
                openStepPage();
            }
            return;
        }
        if (step == 3) {
            step = 4;
            openStepPage();
            return;
        }
        finish(true);
    }

    /** 「无限制后台运行」= 已在电池优化白名单里。 */
    public static boolean batteryOk(Context c) {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) {
            return true;
        }
    }

    private static void finish(boolean ok) {
        running = false;
        H.removeCallbacks(ticker);
        Logger.log(appCtx, "权限自动开启：结束（" + (ok ? "能自动开的都开了" : "没自动开成，需要手动开") + "）");
        try {
            android.content.Intent it = new android.content.Intent(ACTION_PERM_DONE);
            it.setPackage(appCtx.getPackageName());
            appCtx.sendBroadcast(it);
        } catch (Throwable ignored) {
        }
        // 2.1.414（用户口径）：一键开启结束（不管成没成）都自动切回「充电签到助手」首页，
        // 不把用户丢在系统设置页；回首页后缺哪项，清单会继续显示在那里。
        // 回首页要反复「拉起重试 + sleep」，放后台线程跑，别占主线程
        new Thread(() -> {
            try {
                Thread.sleep(450L);
            } catch (InterruptedException ignored) {
            }
            returnToMain();
        }, "perm-return-home").start();
    }

    /**
     * 2.1.415（用户口径）：开完权限一定回到「充电签到助手」首页。
     * 实测在 vivo/红魔 上后台 startActivity 会被系统静默丢掉（日志说成功、屏幕还停在系统页），
     * 所以这里改成「拉起 + 回读前台包名」，没回来就用无障碍按返回键把它退回去，最多试 6 次。
     */
    private static void returnToMain() {
        final Context c = appCtx;
        if (c == null) {
            return;
        }
        for (int attempt = 0; attempt < 6; attempt++) {
            if (attempt > 0) {
                try {
                    CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
                    if (svc != null) {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                android.content.Intent it = new android.content.Intent();
                it.setClassName(c.getPackageName(), "com.doubao.autocheckin.MainActivity");
                it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                c.startActivity(it);
            } catch (Throwable t) {
                Logger.log(c, "权限自动开启：第 " + (attempt + 1) + " 次拉起首页失败（" + t + "）");
            }
            try {
                Thread.sleep(500L);
            } catch (InterruptedException ignored) {
            }
            CheckinAccessibilityService svc = CheckinAccessibilityService.getInstance();
            if (svc != null && svc.isOwnAppForeground()) {
                Logger.log(c, "权限自动开启：已切回签到助手首页（第 " + (attempt + 1) + " 次尝试）");
                return;
            }
        }
        Logger.log(c, "权限自动开启：6 次都没能自动切回首页，需要用户手动返回");
    }

    private static String describe(AccessibilityNodeInfo n) {
        try {
            String t = n.getText() == null ? "" : n.getText().toString();
            String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString();
            return (n.getClassName() == null ? "" : n.getClassName().toString())
                    + " text=" + t + " desc=" + d + " checked=" + n.isChecked();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 在授权页里找那个开关：优先 checkable 的 Switch/Toggle，退而求其次找带「允许」的可点节点。 */
    private static AccessibilityNodeInfo findToggle(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 2000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) {
                continue;
            }
            all.add(n);
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) {
                    q.add(ch);
                }
            }
        }
        AccessibilityNodeInfo fallback = null;
        for (AccessibilityNodeInfo n : all) {
            String cls = n.getClassName() == null ? "" : n.getClassName().toString();
            String txt = (n.getText() == null ? "" : n.getText().toString())
                    + " " + (n.getContentDescription() == null ? "" : n.getContentDescription().toString());
            if (n.isCheckable() || cls.contains("Switch") || cls.contains("Toggle")) {
                if (n.isClickable() || n.isCheckable()) {
                    return n;
                }
                if (fallback == null) {
                    fallback = n;
                }
            }
            if (fallback == null && (txt.contains("允许管理所有文件") || txt.contains("允许访问所有文件")
                    || txt.contains("允许修改系统设置")) && n.isClickable()) {
                fallback = n;
            }
        }
        return fallback;
    }

    /** 在系统弹窗里按文字找按钮（「允许」「确定」这类）。 */
    private static AccessibilityNodeInfo findButtonByText(AccessibilityNodeInfo root, String... texts) {
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 2000) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) {
                continue;
            }
            CharSequence t = n.getText();
            CharSequence d = n.getContentDescription();
            String all = (t == null ? "" : t.toString()) + "|" + (d == null ? "" : d.toString());
            for (String want : texts) {
                if (all.contains(want) && (n.isClickable() || "android.widget.Button".contentEquals(
                        n.getClassName() == null ? "" : n.getClassName()))) {
                    return n;
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) {
                    q.add(ch);
                }
            }
        }
        return null;
    }

    /** 点开关：节点自己点不动就点它最近的可点父节点，再不行就在中心点补一次手势点击。 */
    private static boolean click(AccessibilityService svc, AccessibilityNodeInfo node) {
        try {
            if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            AccessibilityNodeInfo p = node.getParent();
            int up = 0;
            while (p != null && up++ < 4) {
                if (p.isClickable() && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
                p = p.getParent();
            }
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                return false;
            }
            Path path = new Path();
            path.moveTo(r.centerX(), r.centerY());
            GestureDescription.Builder gb = new GestureDescription.Builder();
            gb.addStroke(new GestureDescription.StrokeDescription(path, 0L, 60L));
            return svc.dispatchGesture(gb.build(), null, null);
        } catch (Throwable t) {
            return false;
        }
    }
}
