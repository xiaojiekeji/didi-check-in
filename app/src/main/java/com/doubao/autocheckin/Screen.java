package com.doubao.autocheckin;

import android.content.Context;
import android.graphics.Point;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

/**
 * 2.1.306（用户口径）：App 里禁止内置任何分辨率与像素坐标，屏幕尺寸一律读手机真实分辨率。
 *
 * <p>取尺寸的顺序（越靠前越权威）：</p>
 * <ol>
 *   <li>{@code Display.getRealSize()} —— 整屏物理像素（含状态栏/导航栏），截图与点击都用这套坐标；</li>
 *   <li>{@code Display.getRealMetrics()} —— 同上，老 API 兜底；</li>
 *   <li>{@code Resources.getDisplayMetrics()} —— 最后兜底（不含导航栏，只用于极端异常机型）。</li>
 * </ol>
 *
 * <p>结果按 5 秒缓存一次：一帧里几十处判断都要用尺寸，不能每次都去问 WindowManager；
 * 手机改分辨率/转屏后最多 5 秒就会重新读，不会一直用旧值。</p>
 */
public final class Screen {

    private static final long TTL_MS = 5000L;

    private static long cachedAt = 0L;
    private static int cw = 0;
    private static int ch = 0;
    private static int cdpi = 0;
    private static int cmw = 0;
    private static int cmh = 0;
    private static boolean cReal = false;

    private Screen() {
    }

    /** 丢掉缓存，下次访问重新读手机真实分辨率。 */
    public static synchronized void invalidate() {
        cachedAt = 0L;
    }

    private static synchronized void refresh(Context c) {
        long now = System.currentTimeMillis();
        if (cachedAt != 0L && now - cachedAt < TTL_MS && cw > 0 && ch > 0) {
            return;
        }
        int mw = 0;
        int mh = 0;
        int dpi = 0;
        try {
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            mw = dm.widthPixels;
            mh = dm.heightPixels;
            dpi = dm.densityDpi;
        } catch (Throwable ignore) {
        }
        int w = 0;
        int h = 0;
        boolean real = false;
        try {
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                Display d = wm.getDefaultDisplay();
                if (d != null) {
                    Point p = new Point();
                    d.getRealSize(p);
                    if (p.x > 0 && p.y > 0) {
                        w = p.x;
                        h = p.y;
                        real = true;
                    }
                    if (!real) {
                        DisplayMetrics rdm = new DisplayMetrics();
                        d.getRealMetrics(rdm);
                        if (rdm.widthPixels > 0 && rdm.heightPixels > 0) {
                            w = rdm.widthPixels;
                            h = rdm.heightPixels;
                            real = true;
                            if (rdm.densityDpi > 0) {
                                dpi = rdm.densityDpi;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        if (w <= 0 || h <= 0) {
            w = mw;
            h = mh;
            real = false;
        }
        cw = w;
        ch = h;
        cdpi = dpi > 0 ? dpi : 0;
        cmw = mw > 0 ? mw : w;
        cmh = mh > 0 ? mh : h;
        cReal = real;
        cachedAt = now;
    }

    /** [宽, 高]，单位像素，取自手机真实分辨率。 */
    public static synchronized int[] size(Context c) {
        refresh(c);
        return new int[]{cw, ch};
    }

    public static synchronized int w(Context c) {
        refresh(c);
        return cw;
    }

    public static synchronized int h(Context c) {
        refresh(c);
        return ch;
    }

    public static synchronized int dpi(Context c) {
        refresh(c);
        return cdpi;
    }

    /** 是否真的读到了系统级真实分辨率（false 表示退化到 metrics 兜底）。 */
    public static synchronized boolean isReal(Context c) {
        refresh(c);
        return cReal;
    }

    /** metrics 宽高（只做诊断对照用，不参与坐标计算）。 */
    public static synchronized int[] metricsSize(Context c) {
        refresh(c);
        return new int[]{cmw, cmh};
    }

    /** 本机键：厂商_机型_真实宽x真实高_密度。分辨率进键，换分辨率不会串坐标。 */
    public static String key(Context c) {
        String brand = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String model = Build.MODEL == null ? "" : Build.MODEL;
        int[] s = size(c);
        return (brand + "_" + model + "_").replace(' ', '_').replace('|', '_')
                + s[0] + "x" + s[1] + "_" + dpi(c);
    }

    /** 日志/界面用的一句话。 */
    public static String describe(Context c) {
        int[] s = size(c);
        int[] m = metricsSize(c);
        return "本机真实分辨率 " + s[0] + "×" + s[1] + "（dpi " + dpi(c) + "，来源 "
                + (isReal(c) ? "系统真实尺寸" : "metrics 兜底") + "；metrics 对照 " + m[0] + "×" + m[1] + "）";
    }
}
