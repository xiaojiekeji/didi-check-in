package com.doubao.autocheckin;

import android.content.Context;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 2.1.157（用户口径）：坐标配置与激活配置一律放进 data 系统目录，
 * 普通用户/文件管理器在没有 root 的情况下读不到、也改不了。
 *
 * <p>三处落点，读的时候按顺序找：</p>
 * <ol>
 *   <li>{@code /data/system/doubao-checkin/} —— 真正的系统目录，只有 root 能读写，卸载重装也还在；</li>
 *   <li>{@code /data/local/tmp/didi-checkin/} —— 有 root 时的第二份（普通 App 既进不去也改不了）；</li>
 *   <li>{@code /data/data/<包名>/files/config/} —— 应用私有目录兜底，本 App 自己随时可写。</li>
 * </ol>
 * 没有 root 的手机只有第 3 处可用；有 root 时三处同步，卸载重装后能读回。
 */
public final class Pub {

    /** 坐标配置文件名。 */
    public static final String COORD_FILE = "coord_book.txt";
    /** 系统目录（root 专属）。 */
    public static final String SYS_DIR = "/data/system/doubao-checkin";
    /** root 环境下的第二落点，普通 App 无权限。 */
    public static final String TMP_DIR = "/data/local/tmp/didi-checkin";
    /** 2.1.156 及以前放在用户可见目录的旧副本，升级时清掉。 */
    private static final String LEGACY_PUBLIC = "/storage/emulated/0/Documents/didi/coord_book.txt";

    private Pub() {
    }

    /** 应用私有目录（无 root 手机的唯一落点）。 */
    public static File privDir(Context c) {
        File d = new File(c.getFilesDir(), "config");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** 2.1.157：配置都进 data 目录，所以永远「已保护」。 */
    public static boolean granted(Context c) {
        return true;
    }

    /** 首页状态格里的一句话。 */
    public static String status(Context c) {
        return hasRoot(c) ? "已保护（data 目录）" : "已保护（应用私有）";
    }

    /** 展示用的存放位置说明。 */
    public static String where(Context c) {
        return hasRoot(c) ? "data 目录：/data/system/doubao-checkin（无 root 不可改）"
                : "data 目录：/data/data/" + c.getPackageName() + "/files/config（无 root 不可改）";
    }

    public static boolean hasRoot(Context c) {
        return PermGuard.suAvailable(c);
    }

    public static boolean write(Context c, String name, String text) {
        if (text == null) {
            return false;
        }
        boolean ok = writePriv(c, name, text);
        if (hasRoot(c)) {
            writeRoot(name, text);
        }
        return ok;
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

    /** 借 root 把同一份内容写进 /data/system 与 /data/local/tmp（base64 传，避免中文/换行被 shell 拆坏）。 */
    private static void writeRoot(String name, String text) {
        try {
            String b64 = Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String script = "mkdir -p " + SYS_DIR + " " + TMP_DIR + ";"
                    + "echo " + b64 + " | base64 -d > " + SYS_DIR + "/" + name + ";"
                    + "echo " + b64 + " | base64 -d > " + TMP_DIR + "/" + name + ";"
                    + "chmod 600 " + SYS_DIR + "/" + name + " " + TMP_DIR + "/" + name + ";"
                    + "chown root:root " + SYS_DIR + "/" + name + " 2>/dev/null;"
                    + "echo saved;";
            PermGuard.suExecQuiet(script);
        } catch (Throwable ignored) {
        }
    }

    /** 读：先私有目录，再 /data/system，最后 /data/local/tmp。都读不到返回 null。 */
    public static String read(Context c, String name) {
        String s = readPriv(c, name);
        if (s != null && !s.isEmpty()) {
            return s;
        }
        if (hasRoot(c)) {
            s = PermGuard.suReadFile(SYS_DIR + "/" + name);
            if (s != null && !s.isEmpty()) {
                return s;
            }
            s = PermGuard.suReadFile(TMP_DIR + "/" + name);
            if (s != null && !s.isEmpty()) {
                return s;
            }
        }
        return null;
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
