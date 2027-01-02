package com.doubao.autocheckin;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * 签到周期进度（v1.7.6）：
 * 天数不靠本地记录推算，而是签到成功后对签到页截图做 OCR，
 * 以滴滴签到页面上显示的「第N天 / 已签到」为准，落盘成一行小文件。
 * 超过 36 小时没更新就视为过期，UI 再退回本地记录推算，避免显示陈旧的进度。
 */
public final class SignCycle {

    private static final String FILE = "signcycle.txt";
    private static final long TTL_MS = 36L * 60 * 60 * 1000;

    private SignCycle() {
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    /** 记录页面识别出来的天数（1~5）。 */
    public static void save(Context c, int day, String src) {
        save(c, day, src, 0);
    }

    /**
     * v2.1.31：额外落盘「已连续签到 N 天」——滴滴会员中心页顶部那句连续天数，
     * 可能大于 5（跨周期），首页「连续打卡 N 天」直接用它，不再用格子天数回推。
     */
    public static void save(Context c, int day, String src, int streak) {
        if ((day < 1 || day > 5) && streak < 1) {
            return;
        }
        try (FileOutputStream fos = new FileOutputStream(file(c))) {
            String s = "day=" + day + "\nat=" + System.currentTimeMillis()
                    + "\nsrc=" + (src == null ? "ocr" : src)
                    + "\nstreak=" + streak + "\n";
            fos.write(s.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            // 落盘失败不影响签到
        }
    }

    /** 最近一次识别到的「已连续签到 N 天」；没记录或已过期返回 0。 */
    public static int streak(Context c) {
        File f = file(c);
        if (!f.exists()) {
            return 0;
        }
        int streak = 0;
        long at = 0;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            for (int i = 0; i < 8; i++) {
                String line = raf.readLine();
                if (line == null) {
                    break;
                }
                line = line.trim();
                if (line.startsWith("streak=")) {
                    try {
                        streak = Integer.parseInt(line.substring(7).trim());
                    } catch (Throwable ignored) {
                    }
                } else if (line.startsWith("at=")) {
                    try {
                        at = Long.parseLong(line.substring(3).trim());
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
            return 0;
        }
        if (streak < 1 || streak > 400) {
            return 0;
        }
        if (at > 0 && System.currentTimeMillis() - at > TTL_MS) {
            return 0;
        }
        return streak;
    }

    /** 返回最近一次识别到的天数；没记录或已过期返回 0。 */
    public static int day(Context c) {
        File f = file(c);
        if (!f.exists()) {
            return 0;
        }
        int day = 0;
        long at = 0;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            for (int i = 0; i < 5; i++) {
                String line = raf.readLine();
                if (line == null) {
                    break;
                }
                line = line.trim();
                if (line.startsWith("day=")) {
                    day = Integer.parseInt(line.substring(4).trim());
                } else if (line.startsWith("at=")) {
                    at = Long.parseLong(line.substring(3).trim());
                }
            }
        } catch (Throwable ignored) {
            return 0;
        }
        if (day < 1 || day > 5) {
            return 0;
        }
        if (at > 0 && System.currentTimeMillis() - at > TTL_MS) {
            return 0;
        }
        return day;
    }

    /** 最近一次识别到天数的采集时间（毫秒）；没有则 0。 */
    public static long at(Context c) {
        File f = file(c);
        if (!f.exists()) {
            return 0;
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            for (int i = 0; i < 5; i++) {
                String line = raf.readLine();
                if (line == null) {
                    break;
                }
                line = line.trim();
                if (line.startsWith("at=")) {
                    return Long.parseLong(line.substring(3).trim());
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /**
     * v2.1.39：本地进度是不是「今天」写的 —— 是就说明今天已经成功签过一次。
     * 滴滴签到完成后，卡片上的按钮文案仍然是「立即签到」（灰态 OCR 读不出），
     * 光看页面文字分不出今天签没签，只能靠这条时间戳兜住「重复点 4 次并误报失败」。
     */
    public static boolean updatedToday(Context c) {
        long at = at(c);
        if (at <= 0) {
            return false;
        }
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA);
        return f.format(new java.util.Date(at)).equals(f.format(new java.util.Date()));
    }

    /** 最近一次识别的原始天数（不做新鲜度判断，供日志排查用）。 */
    public static String raw(Context c) {
        File f = file(c);
        if (!f.exists()) {
            return "";
        }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 5; i++) {
                String line = raf.readLine();
                if (line == null) {
                    break;
                }
                sb.append(line.trim()).append(' ');
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }
}
