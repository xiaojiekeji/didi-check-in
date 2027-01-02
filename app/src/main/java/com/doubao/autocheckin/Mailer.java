package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import javax.net.ssl.SSLSocketFactory;

/**
 * 2.1.68：激活存档邮件（离线直连 SMTP，不需要自己的服务器）。
 *
 * 每次激活成功，App 自动把「机器码 + 套餐 + 订单号 + 支付/激活时间」发一封邮件存档。
 * 邮箱账号配置放在手机里，换邮箱不用重新打包：
 *   /sdcard/Pictures/didi/mail.txt（或 /sdcard/Download/mail.txt），每行 key=value：
 *   host=smtp.qq.com
 *   port=465
 *   from=xxxxx@qq.com
 *   pass=SMTP授权码（不是登录密码）
 *   to=收件邮箱@xx.com
 * 首次启动/每次发送前会把这个文件导入到 SharedPreferences（文件改了会覆盖）。
 */
public final class Mailer {

    private static final String SP = "checkin_mail";
    private static final String[] CONF_FILES = {
            "/storage/emulated/0/Pictures/didi/mail.txt",
            "/storage/emulated/0/Download/mail.txt"
    };

    public interface Callback {
        void onDone(boolean ok, String detail);
    }

    private Mailer() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    /** 把手机上的 mail.txt 读进配置（有就覆盖）。启动时调用一次即可。 */
    public static void bootstrapFromFile(Context c) {
        for (String path : CONF_FILES) {
            String txt = readText(path);
            if (txt == null || txt.trim().isEmpty()) {
                continue;
            }
            SharedPreferences.Editor e = sp(c).edit();
            for (String line : txt.split("\n")) {
                int i = line.indexOf('=');
                if (i <= 0) {
                    continue;
                }
                String k = line.substring(0, i).trim().toLowerCase();
                String v = line.substring(i + 1).trim();
                if (v.isEmpty()) {
                    continue;
                }
                if (k.equals("host")) {
                    e.putString("host", v);
                } else if (k.equals("port")) {
                    e.putString("port", v);
                } else if (k.equals("from")) {
                    e.putString("from", v);
                } else if (k.equals("pass") || k.equals("authcode")) {
                    e.putString("pass", v);
                } else if (k.equals("to")) {
                    e.putString("to", v);
                }
            }
            e.apply();
            Logger.log(c, "邮件配置：已从 " + path + " 读取");
            return;
        }
    }

    public static boolean configured(Context c) {
        SharedPreferences p = sp(c);
        return !str(p, "host").isEmpty() && !str(p, "from").isEmpty()
                && !str(p, "pass").isEmpty() && !str(p, "to").isEmpty();
    }

    private static String str(SharedPreferences p, String k) {
        String v = p.getString(k, "");
        return v == null ? "" : v.trim();
    }

    /** 异步发一封存档邮件，结果通过回调与日志给出。 */
    public static void sendArchiveAsync(Context c, String subject, String body, Callback cb) {
        final Context app = c.getApplicationContext();
        bootstrapFromFile(app);
        if (!configured(app)) {
            Logger.log(app, "激活存档邮件未发送：还没配置邮箱（/sdcard/Pictures/didi/mail.txt）");
            if (cb != null) {
                cb.onDone(false, "未配置邮箱");
            }
            return;
        }
        new Thread(() -> {
            String err = null;
            try {
                send(app, subject, body);
            } catch (Throwable t) {
                err = String.valueOf(t);
            }
            if (err == null) {
                Logger.log(app, "激活存档邮件已发送：" + subject);
            } else {
                Logger.log(app, "激活存档邮件发送失败：" + err);
            }
            if (cb != null) {
                cb.onDone(err == null, err == null ? "ok" : err);
            }
        }, "mail-archive").start();
    }

    // ---------------------------------------------------------------- 极简 SMTP over SSL

    private static void send(Context c, String subject, String body) throws Exception {
        SharedPreferences p = sp(c);
        String host = str(p, "host");
        int port = parseInt(str(p, "port"), 465);
        String from = str(p, "from");
        String pass = str(p, "pass");
        String to = str(p, "to");

        Socket socket = SSLSocketFactory.getDefault().createSocket(host, port);
        socket.setSoTimeout(20000);
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        OutputStreamWriter out = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
        try {
            expect(in, "220");
            command(in, out, "EHLO autocheckin.local", "250");
            command(in, out, "AUTH LOGIN", "334");
            command(in, out, b64(from), "334");
            command(in, out, b64(pass), "235");
            command(in, out, "MAIL FROM:<" + from + ">", "250");
            command(in, out, "RCPT TO:<" + to + ">", "250");
            command(in, out, "DATA", "354");
            out.write(buildMessage(from, to, subject, body));
            out.write("\r\n.\r\n");
            out.flush();
            expect(in, "250");
            try {
                command(in, out, "QUIT", "221");
            } catch (Throwable ignored) {
            }
        } finally {
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String buildMessage(String from, String to, String subject, String body) {
        String msg = "From: " + from + "\r\n"
                + "To: " + to + "\r\n"
                + "Subject: " + encodeHeader(subject) + "\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n"
                + "Content-Transfer-Encoding: base64\r\n"
                + "\r\n"
                + base64(body);
        return msg;
    }

    /** 中文主题按 RFC 2047 编码，否则部分邮箱会把标题显示成乱码。 */
    private static String encodeHeader(String s) {
        return "=?UTF-8?B?" + base64(s) + "?=";
    }

    private static String base64(String s) {
        return android.util.Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
    }

    private static String b64(String s) {
        return base64(s);
    }

    private static void command(BufferedReader in, OutputStreamWriter out, String cmd, String want) throws Exception {
        out.write(cmd + "\r\n");
        out.flush();
        expect(in, want);
    }

    /** SMTP 多行响应：一直读到「code + 空格」那一行为止。 */
    private static void expect(BufferedReader in, String code) throws Exception {
        String last = null;
        for (int i = 0; i < 40; i++) {
            String line = in.readLine();
            if (line == null) {
                throw new Exception("SMTP 连接被关闭（期望 " + code + "，最后 " + last + "）");
            }
            last = line;
            if (line.startsWith(code) && (line.length() == code.length() || line.charAt(code.length()) == ' ')) {
                return;
            }
            if (line.length() > 3 && line.charAt(3) == ' ') {
                // 服务器已经给出单行最终响应，但不是我们期望的码
                throw new Exception("SMTP 返回 " + line + "（期望 " + code + "）");
            }
        }
        throw new Exception("SMTP 响应超长（期望 " + code + "）");
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static String readText(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) {
                return null;
            }
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream fi = new java.io.FileInputStream(f);
            int n = fi.read(buf);
            fi.close();
            return n <= 0 ? null : new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 供设置页展示当前配置摘要。 */
    public static String summary(Context c) {
        SharedPreferences p = sp(c);
        if (!configured(c)) {
            return "未配置（把 mail.txt 放到 /sdcard/Pictures/didi/ 即可）";
        }
        return str(p, "from") + " → " + str(p, "to");
    }
}
