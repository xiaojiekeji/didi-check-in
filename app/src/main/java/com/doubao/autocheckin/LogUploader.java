package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 2.1.307（用户口径）：每个新版本都要「自带日志 + 日志可上传」，方便远程取回查看。
 *
 * <p>一次上传打包这些内容（纯文本，直接能看）：</p>
 * <ul>
 *   <li>版本 / 机型 / 真实分辨率（Screen）/ 机器码 / 识别号 / 时间；</li>
 *   <li>device_profile.txt（真实分辨率档案）、coord_book.txt（坐标配置）、popup_buttons.txt（弹窗特征库）；</li>
 *   <li>最近两天的运行日志（按大小截断，默认取末尾，保证能发出）；</li>
 *   <li>records.tsv 最近几轮记录。</li>
 * </ul>
 *
 * <p>两条上传路径，任一可用就走：</p>
 * <ol>
 *   <li>邮件：复用激活存档的 SMTP 配置（手机上的 mail.txt），主题带机型/版本/时间，正文就是打包文本 —— 不需要自建服务器；</li>
 *   <li>HTTP：本机配置里填了上传地址（SharedPreferences {@code log_upload_url}，可 adb/设置写入）就 POST 纯文本。</li>
 * </ol>
 *
 * <p>无论哪种，都先在本机留一份：{@code files/exports/upload-<时间>.txt}，方便用户自己取。</p>
 *
 * <p>自动上传：每轮结束后异步执行，3 小时节流、每天最多 3 次；失败只写日志，不弹任何提示。</p>
 */
public final class LogUploader {

    private static final String SP = "log_upload";
    private static final long AUTO_GAP_MS = 3 * 3600 * 1000L;
    private static final int AUTO_MAX_PER_DAY = 3;
    private static final int PAYLOAD_LIMIT = 160 * 1024;
    private static final int LOG_TAIL_DEFAULT = 4000;

    public interface Callback {
        void onDone(boolean ok, String detail);
    }

    private LogUploader() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static boolean autoEnabled(Context c) {
        return sp(c).getBoolean("auto", true);
    }

    public static void setAutoEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("auto", on).apply();
    }

    public static String uploadUrl(Context c) {
        String s = sp(c).getString("url", "");
        return s == null ? "" : s.trim();
    }

    public static void setUploadUrl(Context c, String url) {
        sp(c).edit().putString("url", url == null ? "" : url.trim()).apply();
    }

    public static String lastResult(Context c) {
        long at = sp(c).getLong("lastAt", 0L);
        String detail = sp(c).getString("lastDetail", "");
        if (at <= 0L) {
            return "还没上传过";
        }
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(at)) + " " + (detail == null ? "" : detail);
    }

    /** 打包这次要发出去的文本。 */
    public static String buildPayload(Context c, String reason) {
        StringBuilder sb = new StringBuilder();
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
        sb.append("==== 充电签到助手 运行日志包 ====\n");
        sb.append("时间：").append(now).append('\n');
        sb.append("原因：").append(reason == null ? "" : reason).append('\n');
        sb.append("版本：").append(versionName(c)).append(" / vc").append(versionCode(c)).append('\n');
        sb.append("机型：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("（Android ").append(Build.VERSION.RELEASE).append("，sdk ").append(Build.VERSION.SDK_INT).append("）\n");
        try {
            sb.append(Screen.describe(c)).append('\n');
        } catch (Throwable ignored) {
        }
        try {
            sb.append("机器码：").append(License.machineCode(c)).append('\n');
        } catch (Throwable ignored) {
        }
        try {
            License.State st = License.state(c);
            sb.append("授权：").append(st.desc()).append("（识别号 ").append(st.idCode).append("）\n");
        } catch (Throwable ignored) {
        }
        sb.append("坐标配置状态：").append(CoordBook.dump(c)).append('\n');
        sb.append("弹窗关闭库：").append(PopupBook.status(c)).append('\n');
        sb.append('\n');

        appendFile(sb, "---- device_profile.txt（真实分辨率档案）----", Pub.read(c, CoordBook.PROFILE_FILE));
        appendFile(sb, "---- coord_book.txt（坐标配置）----", Pub.read(c, Pub.COORD_FILE));
        appendFile(sb, "---- popup_buttons.txt（弹窗特征库）----", Pub.read(c, PopupBook.FILE));
        appendFile(sb, "---- records.tsv（最近几轮记录）----", readPriv(c, "records.tsv"));

        sb.append("---- 运行日志（末尾 ").append(LOG_TAIL_DEFAULT).append(" 行）----\n");
        String log;
        try {
            log = Logger.tail(c, LOG_TAIL_DEFAULT);
        } catch (Throwable t) {
            log = "（读取日志失败：" + t + "）";
        }
        sb.append(log).append('\n');
        String all = sb.toString();
        if (all.length() > PAYLOAD_LIMIT) {
            // 超长就从末尾截（末尾是本轮实况，最有用），前面留个标记
            all = "（日志过长，已截断只保留末尾 " + PAYLOAD_LIMIT + " 字符）\n"
                    + all.substring(all.length() - PAYLOAD_LIMIT);
        }
        return all;
    }

    private static void appendFile(StringBuilder sb, String title, String text) {
        sb.append(title).append('\n');
        if (text == null || text.trim().isEmpty()) {
            sb.append("（空 / 文件还不存在）\n\n");
            return;
        }
        sb.append(text.trim()).append("\n\n");
    }

    private static String readPriv(Context c, String name) {
        try {
            File f = new File(c.getFilesDir(), name);
            if (!f.exists()) {
                return null;
            }
            byte[] buf = new byte[(int) Math.min(f.length(), 64 * 1024)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int n = in.read(buf);
                return n <= 0 ? null : new String(buf, 0, n, StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 上传一次。auto=true 时走节流（3 小时、每天 3 次），失败只写日志不打扰用户。
     */
    public static void uploadAsync(Context c, String reason, boolean auto, Callback cb) {
        if (c == null) {
            return;
        }
        if (auto && !autoEnabled(c)) {
            return;
        }
        if (auto && !dueForAuto(c)) {
            return;
        }
        final Context app = c.getApplicationContext();
        final String why = reason == null ? "" : reason;
        new Thread(() -> {
            String detail;
            boolean ok = false;
            try {
                String payload = buildPayload(app, why);
                File saved = saveLocal(app, payload);
                String publicCopy = saveToDownloads(app, payload);
                String url = uploadUrl(app);
                String via = null;
                String err = null;
                if (!url.isEmpty()) {
                    String r = post(app, url, payload);
                    if (r == null) {
                        via = "HTTP";
                        ok = true;
                    } else {
                        err = "HTTP " + r;
                    }
                }
                if (!ok && Mailer.configured(app)) {
                    String subject = "[签到日志] " + Build.MODEL + " " + versionName(app) + " "
                            + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date());
                    String mailErr = sendMailSync(app, subject, payload);
                    if (mailErr == null) {
                        via = "邮件";
                        ok = true;
                    } else {
                        err = (err == null ? "" : err + "；") + "邮件 " + mailErr;
                    }
                }
                if (ok) {
                    detail = "上传成功（" + via + "），本机留档 " + (saved == null ? "失败" : saved.getName())
                            + (publicCopy == null ? "" : "，另存「下载/充电签到助手/" + publicCopy + "」");
                    sp(app).edit().putLong("lastAt", System.currentTimeMillis())
                            .putString("lastDetail", detail)
                            .putLong("dayStamp", dayStamp())
                            .putInt("dayCount", dayCount(app) + 1)
                            .apply();
                    Logger.log(app, "日志上传：" + detail + "（" + why + "）");
                } else {
                    detail = "上传失败：" + (err == null
                            ? "既没有上传地址也没配邮件（手机上放 /sdcard/Pictures/didi/mail.txt 写 SMTP 配置即可）"
                            : err) + (publicCopy == null ? "" : "；已在「下载/充电签到助手」留一份 " + publicCopy);
                    sp(app).edit().putLong("lastAt", System.currentTimeMillis())
                            .putString("lastDetail", detail).apply();
                    Logger.log(app, "日志上传失败：" + detail + "（" + why + "，本机留档 "
                            + (saved == null ? "失败" : saved.getAbsolutePath()) + "）");
                }
            } catch (Throwable t) {
                ok = false;
                detail = "上传异常：" + t;
                Logger.log(app, "日志上传异常：" + t);
            }
            final boolean fok = ok;
            final String fdetail = detail;
            if (cb != null) {
                try {
                    cb.onDone(fok, fdetail);
                } catch (Throwable ignored) {
                }
            }
        }, "log-upload").start();
    }

    /** 每轮结束时的自动上传（内部有节流）。 */
    public static void autoIfDue(Context c, String reason) {
        try {
            uploadAsync(c, reason, true, null);
        } catch (Throwable ignored) {
        }
    }

    private static boolean dueForAuto(Context c) {
        long last = sp(c).getLong("lastAt", 0L);
        if (last > 0L && System.currentTimeMillis() - last < AUTO_GAP_MS) {
            return false;
        }
        if (dayStamp() != sp(c).getLong("dayStamp", 0L)) {
            return true;
        }
        return dayCount(c) < AUTO_MAX_PER_DAY;
    }

    private static int dayCount(Context c) {
        return dayStamp() == sp(c).getLong("dayStamp", 0L) ? sp(c).getInt("dayCount", 0) : 0;
    }

    private static long dayStamp() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        return cal.get(java.util.Calendar.YEAR) * 1000L + cal.get(java.util.Calendar.DAY_OF_YEAR);
    }

    private static File saveLocal(Context c, String payload) {
        try {
            File dir = new File(c.getFilesDir(), "exports");
            if (!dir.exists() && !dir.mkdirs()) {
                return null;
            }
            File f = new File(dir, "upload-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(new Date()) + ".txt");
            FileOutputStream fos = new FileOutputStream(f);
            try {
                fos.write(payload.getBytes(StandardCharsets.UTF_8));
            } finally {
                fos.close();
            }
            prune(dir);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 2.1.308：再存一份到系统「下载/充电签到助手/」。
     * 没配邮件、也没传上传地址时，用户也能在手机文件管理器里直接找到日志包拷出来；
     * 电脑端 adb 也能直接 pull，不必再走 run-as。
     */
    private static String saveToDownloads(Context c, String payload) {
        try {
            if (Build.VERSION.SDK_INT < 29) {
                return null;
            }
            String name = "checkin-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(new Date()) + ".txt";
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    android.os.Environment.DIRECTORY_DOWNLOADS + "/充电签到助手");
            android.net.Uri uri = c.getContentResolver().insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                return null;
            }
            java.io.OutputStream os = c.getContentResolver().openOutputStream(uri);
            if (os == null) {
                return null;
            }
            try {
                os.write(payload.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } finally {
                os.close();
            }
            return name;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void prune(File dir) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null || fs.length <= 20) {
                return;
            }
            java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < fs.length - 20; i++) {
                //noinspection ResultOfMethodCallIgnored
                fs[i].delete();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 返回 null 表示成功，否则是错误原因。 */
    private static String post(Context c, String url, String payload) {
        java.net.HttpURLConnection conn = null;
        try {
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            conn = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            conn.setRequestProperty("X-Device", Build.MODEL == null ? "" : Build.MODEL);
            conn.setRequestProperty("X-Version", versionName(c));
            conn.getOutputStream().write(body);
            conn.getOutputStream().flush();
            int code = conn.getResponseCode();
            return code >= 200 && code < 300 ? null : ("返回 " + code);
        } catch (Throwable t) {
            return String.valueOf(t);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 同步发一封邮件（返回 null 表示成功）。 */
    private static String sendMailSync(Context c, String subject, String body) {
        final Object lock = new Object();
        final String[] err = {null};
        final boolean[] done = {false};
        try {
            Mailer.sendArchiveAsync(c, subject, body, (ok, detail) -> {
                synchronized (lock) {
                    err[0] = ok ? null : detail;
                    done[0] = true;
                    lock.notifyAll();
                }
            });
            synchronized (lock) {
                long deadline = System.currentTimeMillis() + 30000L;
                while (!done[0]) {
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) {
                        return "发送超时";
                    }
                    lock.wait(left);
                }
            }
            return err[0];
        } catch (Throwable t) {
            return String.valueOf(t);
        }
    }

    private static String versionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static int versionCode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }
}
