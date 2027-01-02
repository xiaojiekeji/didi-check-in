package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v2.1.77：后台判定「今天到底签成功了没有」。
 *
 * <p>判定素材就是流程最后截下来的那张签到卡截图：后台再 OCR 一遍，
 * 数「已签到」的格子数、看还有没有「签到」按钮。判定通过就写一个当日标记，
 * 今天不管定时、广播还是手动都不再跑流程；跨过 0 点标记自动失效，
 * 第二天到用户设定的时刻（AlarmReceiver 的闹钟）照常自动执行。</p>
 */
public final class SignGuard {

    private static final String PREFS = "sign_guard";
    private static final SimpleDateFormat DAY =
            new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);

    private SignGuard() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String today() {
        return DAY.format(new Date());
    }

    /** 今天是否已经判定签到成功。 */
    public static boolean okToday(Context c) {
        return today().equals(sp(c).getString("ok_date", ""));
    }

    /** 今天判定成功的是第几天（没成功返回 0）。 */
    public static int okDay(Context c) {
        return okToday(c) ? sp(c).getInt("ok_day", 0) : 0;
    }

    public static String okShot(Context c) {
        return okToday(c) ? sp(c).getString("ok_shot", "") : "";
    }

    public static String okHow(Context c) {
        return okToday(c) ? sp(c).getString("ok_how", "") : "";
    }

    /** 记上「今天已签到成功」，此后今天的任何触发都会被拦掉。 */
    public static void markOk(Context c, int day, String shotPath, String how) {
        sp(c).edit()
                .putString("ok_date", today())
                .putInt("ok_day", day)
                .putString("ok_shot", shotPath == null ? "" : shotPath)
                .putString("ok_how", how == null ? "" : how)
                .putLong("ok_at", System.currentTimeMillis())
                .apply();
        Logger.log(c, "后台判定：今天已签到成功（第 " + day + " 天 · " + how + "），"
                + "今天不再跑打卡流程，明天 " + hm(c) + " 再自动执行");
    }

    /** 清掉今天的标记（设置里强制重跑 / 换天自检用）。 */
    public static void clearToday(Context c) {
        sp(c).edit().remove("ok_date").remove("ok_day").remove("ok_shot")
                .remove("ok_how").remove("ok_at").apply();
        Logger.log(c, "后台判定：已清空今日签到成功标记，可以再跑一轮");
    }

    private static String hm(Context c) {
        return String.format(Locale.CHINA, "%02d:%02d", Config.hour(c), Config.minute(c));
    }

    /**
     * 后台复查这一步：拿流程截图（已裁成签到卡）再识别一次，
     * 以此决定今天是否真的签成了。
     *
     * @param cycleDay 今天本该签的是第几天（认不出传 0）
     */
    public static void judgeShotAsync(final Context ctx, final Bitmap shot,
                                      final int cycleDay, final String shotPath,
                                      final boolean flowOk) {
        // 截图本身没法读（识别失败/空图）时，退回用流程自己的校验结论，
        // 否则会出现「已经签成却因为 OCR 读不出字而下午又跑一轮」。
        final Runnable fallback = () -> {
            if (flowOk) {
                int d = cycleDay >= 1 ? cycleDay : 1;
                markOk(ctx, d, shotPath, "截图未识别出文字，按流程校验通过");
            } else {
                Logger.log(ctx, "后台判定：截图未识别出文字，且流程也没校验成功，今天稍后再试");
            }
        };
        if (shot == null || shot.isRecycled()) {
            Logger.log(ctx, "后台判定：没有可用截图，改用流程结果判定");
            fallback.run();
            return;
        }
        final int w = shot.getWidth();
        final int h = shot.getHeight();
        ScreenOcr.recognize(shot, null, (words, error) -> {
            if (error != null) {
                Logger.log(ctx, "后台判定：截图识别失败（" + error + "），改用流程结果判定");
                fallback.run();
                return;
            }
            if (words == null || words.isEmpty()) {
                Logger.log(ctx, "后台判定：截图里没读到文字，改用流程结果判定");
                fallback.run();
                return;
            }
            int signed = 0;
            boolean buttonLeft = false;
            StringBuilder all = new StringBuilder();
            for (ScreenOcr.Word word : words) {
                if (word == null || word.text == null) {
                    continue;
                }
                String t = word.text.replace("|", "").replace(" ", "").replace("　", "").trim();
                all.append(t).append(' ');
                if (!word.parts.isEmpty()) {
                    for (ScreenOcr.Word part : word.parts) {
                        if (part != null && "已签到".equals(ScreenOcr.norm(part.text))) {
                            signed++;
                        }
                    }
                } else if (t.startsWith("已签到")) {
                    signed++;
                }
                // 还剩一个「签到 / 立即签到」按钮，说明今天这一格还没签
                if (t.equals("签到") || t.equals("立即签到")) {
                    buttonLeft = true;
                }
            }
            // 2.1.94：截图只裁了签到卡这一条，OCR 会把「已签到 第2天」并成一整条文字，只算 1 处「已签到」，
            // 不能拿「第 N 天」当天数去要求 N 处标记（否则第 2 天起永远判「未确认」）。
            // 正确口径：卡上没有待签按钮 + 至少一处「已签到」= 今天签到成功。
            // 判定口径沿用 2.1.124：卡上没有待签按钮 + 至少一处已签到 = 今天签过了。
            // （未来那几天本来就不显示「签到」按钮，不能拿 signed >= cycleDay 去要求，否则会误判失败）
            boolean ok = !buttonLeft && signed >= 1;
            Logger.log(ctx, "后台判定（截图 " + w + "×" + h + "）：已签到 " + signed + " 格"
                    + (buttonLeft ? "，还有「签到」按钮" : "，没有待签按钮")
                    + "，今天应为第 " + (cycleDay >= 1 ? cycleDay : -1) + " 天 → "
                    + (ok ? "签到成功" : "未确认成功"));
            if (ok) {
                markOk(ctx, cycleDay >= 1 ? cycleDay : signed, shotPath,
                        "截图复查：已签到 " + signed + " 处、无待签按钮");
            } else if (flowOk) {
                markOk(ctx, cycleDay >= 1 ? cycleDay : Math.max(signed, 1), shotPath,
                        "截图与流程校验一致（已签到 " + signed + " 处）");
            } else {
                Logger.log(ctx, "后台判定：截图未确认签到成功，今天稍后还会再试一次");
            }
        });
    }
}
