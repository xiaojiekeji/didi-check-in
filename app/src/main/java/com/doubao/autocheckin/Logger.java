package com.doubao.autocheckin;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 极简本地日志：按天写文件，保留 30 天。 */
public final class Logger {

    private static final String TAG = "DidiCheckin";
    private static final SimpleDateFormat TS = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA);
    private static final SimpleDateFormat DAY = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
    private static final int KEEP_DAYS = 30;

    private Logger() {
    }

    public static synchronized void log(Context c, String msg) {
        String line = TS.format(new Date()) + "  " + msg + "\n";
        try {
            File dir = new File(c.getFilesDir(), "logs");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            File f = new File(dir, "checkin-" + DAY.format(new Date()) + ".log");
            FileOutputStream fos = new FileOutputStream(f, true);
            try {
                fos.write(line.getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            prune(dir);
        } catch (Exception e) {
            Log.w(TAG, "write log failed", e);
        }
        Log.i(TAG, msg);
    }

    private static void prune(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= KEEP_DAYS) {
            return;
        }
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (int i = 0; i < files.length - KEEP_DAYS; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    /**
     * 2.1.222：只读文件末尾一段（最多 256KB）拼出最后 N 行。
     * 之前是「整文件 readLines 再倒序取 200 行」——当天日志上万行时，
     * 每次刷新记录页/设置页都要在主线程把几 MB 文本重新解析一遍，界面就卡。
     */
    public static String tail(Context c, int maxLines) {
        List<String> lines = new ArrayList<>();
        try {
            File dir = new File(c.getFilesDir(), "logs");
            File[] files = dir.listFiles();
            if (files == null) {
                return "（暂无日志）";
            }
            Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = files.length - 1; i >= 0 && lines.size() < maxLines; i--) {
                List<String> one = tailLines(files[i], maxLines - lines.size());
                if (one.isEmpty()) {
                    continue;
                }
                lines.addAll(0, one);
            }
        } catch (Exception e) {
            return "读取日志失败：" + e;
        }
        if (lines.isEmpty()) {
            return "（暂无日志）";
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        return sb.toString();
    }

    /** 从文件尾部反向读，只解析末尾 256KB，最多取 maxLines 行。 */
    private static List<String> tailLines(File f, int maxLines) {
        List<String> out = new ArrayList<>();
        if (maxLines <= 0) {
            return out;
        }
        java.io.RandomAccessFile raf = null;
        try {
            raf = new java.io.RandomAccessFile(f, "r");
            long len = raf.length();
            if (len <= 0) {
                return out;
            }
            int chunk = 256 * 1024;
            long pos = Math.max(0, len - chunk);
            raf.seek(pos);
            byte[] buf = new byte[(int) (len - pos)];
            raf.readFully(buf);
            String all = new String(buf, "UTF-8");
            String[] parts = all.split("\n");
            // 从中间截断时，第一行是半行（还可能切坏一个多字节字符），丢掉
            int begin = pos > 0 ? 1 : 0;
            for (int i = parts.length - 1; i >= begin && out.size() < maxLines; i--) {
                String s = parts[i].trim();
                if (s.isEmpty()) {
                    continue;
                }
                out.add(0, s);
            }
        } catch (Exception ignored) {
            // 读不到就当没有，调用方会给「（暂无日志）」
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    private static List<String> readLines(File f) throws Exception {
        List<String> out = new ArrayList<>();
        java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
        try {
            String l;
            while ((l = r.readLine()) != null) {
                out.add(l);
            }
        } finally {
            r.close();
        }
        return out;
    }

    public static void clear(Context c) {
        File dir = new File(c.getFilesDir(), "logs");
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
