package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 2.1.166（用户口径）：截图只存到 App 自己的 data 目录（/data/data/<包名>/files/shots），
 * 不再写 Pictures/didi，也不往 MediaStore 插记录 —— 相册/文件管理器里看不到这些图，
 * 只有本 App（或 root）能读到；每 7 天清理一次超过 7 天的旧图。
 */
public class ShotArchive {

    /** 旧版本在手机存储里的文件夹名（只用于清理历史残留）。 */
    public static final String FOLDER = "didi";
    /** 保留天数：一周。 */
    private static final long KEEP_DAYS = 7L;
    private static final long DAY_MS = 24L * 3600L * 1000L;
    private static final String PREFS = "shot_archive";
    private static final String KEY_PRUNE_AT = "prune_at";

    private ShotArchive() {
    }

    /** 本 App 的截图目录（data 目录，相册看不到）。 */
    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "shots");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** 存一张图到 App 私有截图目录。 */
    public static void save(Context ctx, Bitmap bmp, String name) {
        if (ctx == null || bmp == null || name == null || name.isEmpty()) {
            return;
        }
        FileOutputStream fos = null;
        try {
            File f = new File(dir(ctx), name);
            fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            Logger.log(ctx, "截图已存 data 目录（相册不可见）：files/shots/" + name);
        } catch (Throwable t) {
            Logger.log(ctx, "存截图失败：" + t);
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 距上次清理满 7 天就清一次。 */
    public static void pruneIfDue(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long last = sp.getLong(KEY_PRUNE_AT, 0L);
            if (last > 0 && System.currentTimeMillis() - last < KEEP_DAYS * DAY_MS) {
                return;
            }
            int removed = prune(ctx);
            sp.edit().putLong(KEY_PRUNE_AT, System.currentTimeMillis()).apply();
            Logger.log(ctx, "截图清理完成，删除超过 7 天的截图 " + removed + " 张");
        } catch (Throwable t) {
            Logger.log(ctx, "清理截图失败：" + t);
        }
    }

    /** 删除私有目录里超过 7 天的截图，返回删除数量。 */
    public static int prune(Context ctx) {
        long cutoffMs = System.currentTimeMillis() - KEEP_DAYS * DAY_MS;
        int removed = 0;
        try {
            File[] fs = dir(ctx).listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f.isFile() && f.lastModified() < cutoffMs && f.delete()) {
                        removed++;
                    }
                }
            }
        } catch (Throwable t) {
            Logger.log(ctx, "清理截图目录失败：" + t);
        }
        return removed;
    }
}
