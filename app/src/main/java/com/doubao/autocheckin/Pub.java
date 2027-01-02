package com.doubao.autocheckin;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 2.1.417（用户口径）：软件全程不使用 root，坐标配置与弹窗特征一律放在应用私有目录
 * {@code /data/data/<包名>/files/config/} —— 普通用户与文件管理器都读不到、也改不了。
 *
 * <p>早期版本曾尝试往 /data/system、/data/local/tmp 这类只有 root 才能读写的系统目录同步一份，
 * 随「软件不需要 root」这一口径已整块删除，这里只保留私有目录这一处落点。</p>
 */
public final class Pub {

    /** 坐标配置文件名。 */
    public static final String COORD_FILE = "coord_book.txt";
    /** 2.1.156 及以前放在用户可见目录的旧副本，升级时清掉。 */
    private static final String LEGACY_PUBLIC = "/storage/emulated/0/Documents/didi/coord_book.txt";

    private Pub() {
    }

    /** 应用私有目录（唯一落点）。 */
    public static File privDir(Context c) {
        File d = new File(c.getFilesDir(), "config");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** 配置都在应用私有目录里，所以永远「已保护」。 */
    public static boolean granted(Context c) {
        return true;
    }

    /** 首页状态格里的一句话。 */
    public static String status(Context c) {
        return "已保护（应用私有）";
    }

    /** 展示用的存放位置说明。 */
    public static String where(Context c) {
        return "应用私有目录：/data/data/" + c.getPackageName() + "/files/config（其它应用读不到，也改不了）";
    }

    public static boolean write(Context c, String name, String text) {
        if (text == null) {
            return false;
        }
        return writePriv(c, name, text);
    }

    private static boolean writePriv(Context c, String name, String text) {
        try {
            File f = new File(privDir(c), name);
            FileOutputStream out = new FileOutputStream(f, false);
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.close();
            try {
                f.setReadable(false, false);
                f.setReadable(true, true);
                f.setWritable(false, false);
                f.setWritable(true, true);
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读应用私有目录里的配置；读不到返回 null。 */
    public static String read(Context c, String name) {
        return readPriv(c, name);
    }

    private static String readPriv(Context c, String name) {
        try {
            File f = new File(privDir(c), name);
            if (!f.exists() || f.length() <= 0) {
                return null;
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 升级清理：把 2.1.156 放在用户可见目录里的那份删掉（留着就是给用户一条改坐标的路）。 */
    public static void cleanLegacy(Context c) {
        try {
            File f = new File(LEGACY_PUBLIC);
            if (f.exists()) {
                f.delete();
                Logger.log(c, "已清理用户可改的旧坐标副本：" + LEGACY_PUBLIC);
            }
        } catch (Throwable ignored) {
        }
    }
}
