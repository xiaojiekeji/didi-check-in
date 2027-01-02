package com.doubao.autocheckin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 检测升级（v1.7.3 重写）：
 * 不再访问 github.com（国内基本不可达），改为读取仓库里的 tools/update.json 清单，
 * 清单里直接给出安装包的国内 CDN 直链。清单本身按 jsDelivr / gitmirror / gh-proxy 等
 * 多条国内可达线路依次尝试，任意一条通就能拿到新版本信息并直接下载安装。
 * 发新版时只要把 update.json 的 versionCode / versionName / url 改成新的即可。
 */
public class UpdateChecker {

    private static final String RAW =
            "https://raw.githubusercontent.com/xiaojiekeji8/didi-check-in/main/tools/update.json";

    /** GitHub 内容接口：不带 CDN 文件缓存（几秒就刷新），比 raw/jsDelivr 更能第一时间看到新版清单。 */
    private static final String API_CONTENTS =
            "https://api.github.com/repos/xiaojiekeji8/didi-check-in/contents/tools/update.json?ref=main";

    /**
     * 清单候选线路（2.1.55 重排）：先放即时刷新的线路，把有 12 小时边缘缓存的 jsDelivr 排到最后，
     * 只做「别的地方全挂」时的兜底。标签用于把每条线路的结果写进日志/界面，方便定位。
     */
    private static final String[] MANIFEST_URLS = {
            API_CONTENTS,                                   // api.github.com（内容接口，无文件缓存）
            "https://gh-proxy.com/" + RAW,
            "https://ghproxy.net/" + RAW,
            "https://ghfast.top/" + RAW,
            "https://raw.gitmirror.com/xiaojiekeji8/didi-check-in/main/tools/update.json",
            RAW,
            "https://cdn.jsdelivr.net/gh/xiaojiekeji8/didi-check-in@main/tools/update.json",
            "https://fastly.jsdelivr.net/gh/xiaojiekeji8/didi-check-in@main/tools/update.json",
            "https://gcore.jsdelivr.net/gh/xiaojiekeji8/didi-check-in@main/tools/update.json"
    };

    private static final String[] MANIFEST_TAGS = {
            "api", "gh-proxy", "ghproxy.net", "ghfast", "gitmirror", "raw", "jsdelivr", "fastly", "gcore"
    };

    /** 最近一次检查的各线路结果（诊断用，例如「api=124 gh-proxy=124 raw=123 …」）。 */
    private static String lastDiag = "";

    static String lastDiag() {
        return lastDiag;
    }

    /** 清单里的 CDN 直链失效时，用 GitHub Release 兜底下载的加速前缀。 */
    private static final String[] GH_MIRRORS = {
            "",
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://ghproxy.net/"
    };

    private static final String GH_RELEASE =
            "https://github.com/xiaojiekeji8/didi-check-in/releases/download/";
    private static final String ASSET = "app-debug.apk";

    private static final Handler UI = new Handler(Looper.getMainLooper());

    /** 清单并发拉取的硬截止时间：到点不管有没有拿全，都按已拿到的最大值继续/报失败。 */
    private static final long MANIFEST_DEADLINE_MS = 14000L;

    /** 看门狗：超过这个时间界面还没拿到任何结果，就直接判超时，避免永远停在“正在检查更新…”。 */
    private static final long CHECK_WATCHDOG_MS = 20000L;

    /** 检测结果回调（都在主线程），给设置页版本卡片回写用。 */
    public interface Result {
        /** 过程状态：正在检查… / 发现新版本 x / 正在下载…（n%） / 下载完成… / 检查失败… */
        void onStatus(String text);

        void onLatest(String version);

        void onNew(String version);

        void onFail(String reason);

        /** 新版本安装包已经在后台下载好了，随时可以安装 */
        default void onReady(String version) {
        }
    }

    /** 下载进度（0~100，主线程回调） */
    public interface Progress {
        void onPercent(int percent);
    }

    private static volatile java.io.File pendingApk = null;
    private static volatile String pendingVer = "";

    private static android.content.SharedPreferences sp(Activity a) {
        return a.getSharedPreferences("update_cfg", android.content.Context.MODE_PRIVATE);
    }

    /** 只负责把上次下载的包读进来，不判断它是不是已经装过了 */
    private static boolean loadPending(Activity act) {
        if (pendingApk != null && pendingApk.exists()) {
            return true;
        }
        String p = sp(act).getString("apk", "");
        if (p == null || p.isEmpty()) {
            return false;
        }
        java.io.File f = new java.io.File(p);
        if (!f.exists()) {
            clearPending(act);
            return false;
        }
        pendingApk = f;
        pendingVer = sp(act).getString("ver", "");
        return true;
    }

    /** 后台是否已经有下载好、等安装的包（已经开始装、且版本已经追上来了的不算） */
    public static boolean hasPending(Activity act) {
        if (!loadPending(act)) {
            return false;
        }
        int code = apkVersionCode(act, pendingApk);
        if (code > 0 && code <= currentVersionCode(act)) {
            return false; // 这个包已经装上了 / 比当前还旧，不再提示安装
        }
        return true;
    }

    /** 读缓存 APK 自己的 versionCode，读不出来返回 -1 */
    private static int apkVersionCode(Activity act, java.io.File f) {
        try {
            android.content.pm.PackageInfo pi = act.getPackageManager()
                    .getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (pi == null) {
                return -1;
            }
            return Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 装完之后的收尾：如果缓存包的版本号已经 ≤ 当前运行版本，说明它确实装上去了，
     * 把安装包删掉、清掉清单记录，并把「刚装好的版本号」交给界面显示成「已是最新」。
     *
     * @return 刚装上来的版本名；没装/还没装完返回 null
     */
    public static String consumeInstalled(Activity act) {
        if (!loadPending(act)) {
            return null;
        }
        int apkCode = apkVersionCode(act, pendingApk);
        int nowCode = currentVersionCode(act);
        if (apkCode <= 0 || apkCode > nowCode) {
            return null; // 还没装上，或者装的是更新的包（不该发生），都保持原样
        }
        String ver = pendingVer;
        java.io.File f = pendingApk;
        boolean ok = deleteQuietly(f);
        Logger.log(act, "已安装 " + ver + "（v" + apkCode + "），当前 v" + nowCode
                + "，删除缓存安装包 " + f.getAbsolutePath() + (ok ? " 成功" : " 失败"));
        clearPending(act);
        // 刚装完别马上又自动查一遍，免得「安装完成」的提示被「正在检查」顶掉
        sp(act).edit().putLong("checked", System.currentTimeMillis()).apply();
        return ver;
    }

    private static boolean deleteQuietly(java.io.File f) {
        try {
            return f == null || !f.exists() || f.delete();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 清掉「有包待安装」的记录（不动已经删掉的静态引用以外的任何东西） */
    private static void clearPending(Activity act) {
        pendingApk = null;
        pendingVer = "";
        if (act != null) {
            sp(act).edit().remove("apk").remove("ver").remove("pcode").apply();
        }
    }

    public static String pendingVersion(Activity act) {
        hasPending(act);
        return pendingVer;
    }

    /** 点「安装更新」：把后台下载好的包交给系统安装器 */
    public static void installPending(Activity act) {
        if (!hasPending(act)) {
            toast(act, "还没有下载好的安装包，正在重新检查");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            toast(act, "请允许「安装未知应用」后再点一次安装");
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Throwable t) {
                toast(act, "打不开设置页，请手动到「设置 → 应用 → 安装未知应用」里允许");
            }
            return;
        }
        toast(act, "正在安装 " + pendingVer + "…");
        install(act, pendingApk);
    }

    /** 打开 App / 点按钮时的静默检查：有新版本直接后台下载，不弹窗 */
    public static void silentCheck(final Activity act, final Result cb) {
        if (hasPending(act)) {
            status(cb, "新版本 " + pendingVer + " 已下载完成，点「安装更新」");
            ready(cb, pendingVer);
            return;
        }
        status(cb, "正在检查更新…");
        final java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        armWatchdog(act, cb, done);
        new Thread(() -> {
            JSONObject m = null;
            try {
                m = fetchManifest();
            } catch (Throwable ignored) {
                // fetchManifest 内部已吞异常，这里再兜一层，绝不让线程悄悄死掉
            }
            if (!done.compareAndSet(false, true)) {
                return; // 看门狗已经报过超时，别再让界面来回跳
            }
            if (m == null) {
                Logger.log(act, "检查更新失败：所有清单线路都不可达");
                status(cb, "检查失败：没有线路可达，请检查网络后重试");
                fail(cb, "没有线路可达");
                return;
            }
            try {
                final int remoteCode = m.optInt("versionCode", 0);
                final String remoteName = m.optString("versionName", "");
                final String url = m.optString("url", "");
                final long size = m.optLong("size", 0);
                Logger.log(act, "检查更新：远程 " + remoteName + "(" + remoteCode
                        + ")，本地 " + currentVersion(act) + "(" + currentVersionCode(act) + ")");

                Logger.log(act, "检查更新各线路：" + lastDiag);
                if (remoteCode <= currentVersionCode(act) || url.isEmpty()) {
                    sp(act).edit().putLong("checked", System.currentTimeMillis()).apply();
                    consumerStale(act, remoteCode);
                    // 2.1.55：把各线路看到的版本号一起显示出来，万一没检测到新版能一眼看出卡在哪条线上
                    status(cb, "已是最新版本（" + currentVersion(act) + "）\n线路：" + lastDiag);
                    latest(cb, currentVersion(act));
                    return;
                }

                status(cb, "发现新版本 " + remoteName + "，后台下载中…");
                newer(cb, remoteName);

                try {
                    java.io.File apk = download(act, remoteName, url, size,
                            pct -> status(cb, "正在后台下载 " + remoteName + "…（" + pct + "%）"));
                    pendingApk = apk;
                    pendingVer = remoteName;
                    sp(act).edit().putString("apk", apk.getAbsolutePath())
                            .putString("ver", remoteName)
                            .putInt("pcode", remoteCode)
                            .putLong("checked", System.currentTimeMillis())
                            .apply();
                    Logger.log(act, "新版本 " + remoteName + " 后台下载完成：" + apk.getAbsolutePath());
                    status(cb, "新版本 " + remoteName + " 已下载完成，点「安装更新」");
                    ready(cb, remoteName);
                } catch (Throwable t) {
                    String why = t.getMessage() == null ? t.toString() : t.getMessage();
                    Logger.log(act, "新版本后台下载失败：" + why);
                    status(cb, "下载失败：" + why);
                    fail(cb, "下载失败：" + why);
                }
            } catch (Throwable t) {
                String why = t.getMessage() == null ? t.toString() : t.getMessage();
                Logger.log(act, "检查更新异常：" + why);
                status(cb, "检查失败：" + why);
                fail(cb, why);
            }
        }, "update-silent").start();
    }

    /** 线上已经是最新（没有比本机更高的版本）时，缓存包里凡是 ≤ 本机的都该删掉 */
    private static void consumerStale(Activity act, int remoteCode) {
        if (!loadPending(act)) {
            return;
        }
        int code = apkVersionCode(act, pendingApk);
        if (code > 0 && code <= currentVersionCode(act)) {
            Logger.log(act, "线上最新 v" + remoteCode + "，缓存包 v" + code
                    + " 已是旧包，删除 " + pendingApk.getAbsolutePath());
            deleteQuietly(pendingApk);
            clearPending(act);
        }
    }

    /**
     * 看门狗：检查过程无论卡在网络、DNS 还是别的什么地方，到点都要给界面一个结论。
     * 正常路径会先把 done 置 true，看门狗就不再插手。
     */
    private static void armWatchdog(final Activity act, final Result cb,
                                   final java.util.concurrent.atomic.AtomicBoolean done) {
        postDelay(() -> {
            if (!done.compareAndSet(false, true)) {
                return;
            }
            Logger.log(act, "检查更新超时（" + (CHECK_WATCHDOG_MS / 1000) + " 秒无结果）");
            status(cb, "检查超时（网络太慢），点「检查更新」重试");
            fail(cb, "检查超时，请检查网络后重试");
        }, CHECK_WATCHDOG_MS);
    }

    public static void check(final Activity act) {
        check(act, null);
    }

    public static void check(final Activity act, final Result cb) {
        status(cb, "正在检查…");
        toast(act, "正在检查新版本…");

        final String curVer = currentVersion(act);
        final int curCode = currentVersionCode(act);

        final java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        armWatchdog(act, cb, done);
        new Thread(() -> {
            JSONObject m = null;
            try {
                m = fetchManifest();
            } catch (Throwable ignored) {
            }
            if (!done.compareAndSet(false, true)) {
                return;
            }
            if (m == null) {
                status(cb, "检查失败：没有线路可达");
                fail(cb, "没有线路可达");
                toast(act, "检查失败：没有线路可达");
                return;
            }
            try {
            final int remoteCode = m.optInt("versionCode", 0);
            final String remoteName = m.optString("versionName", "");
            final String url = m.optString("url", "");
            final long size = m.optLong("size", 0);
            final String note = m.optString("note", "");

            Logger.log(act, "检查更新各线路：" + lastDiag);
            if (remoteCode <= curCode || url.isEmpty()) {
                status(cb, "已是最新版本（" + curVer + "）\n线路：" + lastDiag);
                latest(cb, curVer);
                toast(act, "已是最新版本");
                return;
            }

            status(cb, "发现新版本 " + remoteName);
            newer(cb, remoteName);

            final String msg = "当前版本 " + curVer + " → 新版本 " + remoteName
                    + "\n\n" + (note == null || note.trim().isEmpty() ? "常规更新" : note.trim())
                    + (size > 0 ? "\n\n安装包 " + fmtSize(size) : "")
                    + "\n走国内 CDN 直连下载，不需要挂 VPN。";

            post(() -> new AlertDialog.Builder(act)
                    .setTitle("发现新版本")
                    .setMessage(msg)
                    .setNegativeButton("取消", null)
                    .setPositiveButton("立即升级",
                            (d, w) -> startDownload(act, remoteName, url, size, cb))
                    .show());
            } catch (Throwable t) {
                String why = t.getMessage() == null ? t.toString() : t.getMessage();
                Logger.log(act, "检查更新异常：" + why);
                status(cb, "检查失败：" + why);
                fail(cb, why);
                toast(act, "检查失败：" + why);
            }
        }, "update-check").start();
    }

    // ------------------------------------------------------------ 清单

    /**
     * 遍历所有线路，取版本号最大的那份清单。
     * 必须取最大而不是第一份：jsDelivr 有 12 小时边缘缓存，可能还吐旧版本，
     * 若用第一份就会误判"已是最新"而错过真正的更新。
     */
    private static JSONObject fetchManifest() {
        // 全部线路并发拉：以前是串行 for 循环，任何一条线路DNS卡住或连接挂死，
        // 界面就停在「正在检查更新…」不动（2.1.48 卡死的直接原因）。
        final java.util.List<JSONObject> got = new java.util.ArrayList<>();
        final Object lock = new Object();
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(MANIFEST_URLS.length);
        final String[] diag = new String[MANIFEST_URLS.length];
        for (int i = 0; i < MANIFEST_URLS.length; i++) {
            final String line = MANIFEST_URLS[i];
            final String tag = i < MANIFEST_TAGS.length ? MANIFEST_TAGS[i] : ("l" + i);
            final int slot = i;
            Thread t = new Thread(() -> {
                try {
                    String body = httpGet(line, 5000, 6000);
                    if (body != null && body.contains("encoding") && body.contains("base64")) {
                        // api.github.com 的内容接口：正文是 base64
                        org.json.JSONObject wrap = new org.json.JSONObject(body.trim());
                        String b64 = wrap.optString("content", "").replace("\n", "").replace("\r", "").trim();
                        if (!b64.isEmpty()) {
                            body = new String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT), "UTF-8");
                        }
                    }
                    if (body != null && body.contains("versionCode")) {
                        JSONObject o = new JSONObject(body.trim());
                        synchronized (lock) {
                            got.add(o);
                            diag[slot] = tag + "=" + o.optInt("versionCode", 0);
                        }
                    } else {
                        synchronized (lock) {
                            diag[slot] = tag + "=x";
                        }
                    }
                } catch (Throwable e) {
                    synchronized (lock) {
                        diag[slot] = tag + "=x";
                    }
                } finally {
                    latch.countDown();
                }
            }, "manifest-" + i);
            t.setDaemon(true);
            t.start();
        }
        try {
            latch.await(MANIFEST_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // 取版本号最大的那份：jsDelivr 有 12 小时边缘缓存，可能还吐旧版本，
        // 若用第一份就会误判"已是最新"而错过真正的更新。
        JSONObject best = null;
        int bestCode = -1;
        StringBuilder sb = new StringBuilder();
        synchronized (lock) {
            for (JSONObject o : got) {
                int code = o.optInt("versionCode", 0);
                if (code > bestCode) {
                    bestCode = code;
                    best = o;
                }
            }
            for (String d : diag) {
                if (d != null) {
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(d);
                }
            }
        }
        lastDiag = sb.toString();
        return best;
    }

    private static String httpGet(String url, int connectMs, int readMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) DidiCheckinUpdater");
        c.setRequestProperty("Accept", "application/json,*/*");
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new Exception("HTTP " + code);
        }
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 512 * 1024) {
                    break;
                }
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------ 下载安装

    private static void startDownload(final Activity act, final String ver,
                                      final String url, final long size, final Result cb) {
        if (url == null || url.isEmpty()) {
            toast(act, "最新版本没有提供安装包");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            toast(act, "请允许「安装未知应用」后再点一次升级");
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + act.getPackageName())));
            } catch (Throwable t) {
                toast(act, "打不开设置页，请手动到「设置 → 应用 → 安装未知应用」里允许");
            }
            return;
        }

        status(cb, "正在下载 " + ver + "…（0%）");
        new Thread(() -> {
            try {
                File apk = download(act, ver, url, size,
                        pct -> status(cb, "正在下载 " + ver + "…（" + pct + "%）"));
                status(cb, "下载完成，正在调起系统安装器…");
                post(() -> install(act, apk));
            } catch (Throwable t) {
                String why = t.getMessage() == null ? t.toString() : t.getMessage();
                status(cb, "下载失败：" + why);
                toast(act, "下载失败：" + why);
            }
        }, "update-download").start();
    }

    private static File download(Activity act, String ver, String url, long expect,
                                 Progress cb) throws Exception {
        File dir = new File(act.getCacheDir(), "apk");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("无法创建缓存目录");
        }
        File out = new File(dir, "update-" + safeName(ver) + ".apk");
        Exception last = new Exception("没有可用线路");

        // 1) 先用清单里的国内 CDN 直链（不挂 VPN 也能下载）
        try {
            fetchTo(url, out, expect, cb);
            verify(out, expect);
            Logger.log(act, "升级包下载成功（CDN）：" + url + " 大小 " + out.length());
            return out;
        } catch (Exception e) {
            last = e;
            Logger.log(act, "CDN 下载失败 " + url + " ：" + e);
        }

        // 2) CDN 不行就退回 GitHub Release + 国内加速前缀
        String rel = GH_RELEASE + "v" + ver + "/" + ASSET;
        for (String prefix : GH_MIRRORS) {
            String u = prefix + rel;
            try {
                fetchTo(u, out, expect, cb);
                verify(out, expect);
                Logger.log(act, "升级包下载成功（Release）：" + u + " 大小 " + out.length());
                return out;
            } catch (Exception e) {
                last = e;
                Logger.log(act, "Release 线路失败 " + u + " ：" + e);
            }
        }
        throw last;
    }

    private static void verify(File f, long expect) throws Exception {
        if (!f.exists() || f.length() < 20L * 1024 * 1024) {
            throw new Exception("文件太小，疑似被拦截：" + (f.exists() ? f.length() : 0));
        }
        if (expect > 0 && Math.abs(f.length() - expect) > 65536) {
            throw new Exception("大小不符：期望 " + expect + "，实际 " + f.length());
        }
    }

    private static void fetchTo(String url, File out, long expect, Progress cb) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(90000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) DidiCheckinUpdater");
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new Exception("HTTP " + code);
        }
        try (InputStream in = c.getInputStream(); FileOutputStream fos = new FileOutputStream(out)) {
            long total = expect > 0 ? expect : c.getContentLength();
            long done = 0;
            int lastPct = -1;
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                if (total > 0 && cb != null) {
                    int pct = (int) Math.min(100, done * 100 / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        final int p = pct;
                        UI.post(() -> cb.onPercent(p));
                    }
                }
            }
            fos.flush();
        } finally {
            c.disconnect();
        }
    }

    private static String safeName(String ver) {
        String s = ver == null ? "" : ver.replaceAll("[^0-9A-Za-z._-]", "_");
        return s.isEmpty() ? "latest" : s;
    }

    private static void install(Activity act, File apk) {
        Uri uri = new Uri.Builder()
                .scheme("content")
                .authority(ApkProvider.AUTHORITY)
                .appendPath(apk.getName())
                .build();
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            act.startActivity(i);
        } catch (Throwable t) {
            toast(act, "拉起安装器失败：" + t);
        }
    }

    // ------------------------------------------------------------ 后台版本提醒（不需要 Activity）

    /**
     * 2.1.307（用户口径）：每个新版本都要让老版本能自己发现升级。
     * 后台服务隔几小时调一次：拉到清单、比版本号，比本机新就发一条通知（同一个版本只提醒一次，6 小时节流），
     * 用户点开 App 就能走「后台下载 → 安装」那条现成链路。
     */
    public static void notifyIfNewer(android.content.Context c) {
        if (c == null) {
            return;
        }
        final android.content.Context app = c.getApplicationContext();
        final android.content.SharedPreferences sp = app.getSharedPreferences("update_cfg", android.content.Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (now - sp.getLong("notifyAt", 0L) < 6 * 3600 * 1000L) {
            return;
        }
        sp.edit().putLong("notifyAt", now).apply();
        new Thread(() -> {
            JSONObject m;
            try {
                m = fetchManifest();
            } catch (Throwable t) {
                return;
            }
            if (m == null) {
                return;
            }
            int remote = m.optInt("versionCode", 0);
            String name = m.optString("versionName", "");
            String url = m.optString("url", "");
            int local = versionCodeOf(app);
            Logger.log(app, "后台检查更新：远程 " + name + "(" + remote + ")，本机 vc" + local);
            if (remote <= local || url.isEmpty()) {
                return;
            }
            if (remote == sp.getInt("notifyCode", 0)) {
                return;
            }
            sp.edit().putInt("notifyCode", remote).apply();
            Logger.log(app, "后台发现新版本 " + name + "，已提醒用户打开 App 升级");
            try {
                Notifier.notify(app, 6, "发现新版本 " + name,
                        "打开「充电签到助手」点「安装更新」即可升级（当前 vc" + local + " → vc" + remote + "）");
            } catch (Throwable ignored) {
            }
        }, "update-notify").start();
    }

    private static int versionCodeOf(android.content.Context c) {
        try {
            android.content.pm.PackageInfo pi =
                    c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------ 版本

    private static String currentVersion(Activity act) {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "0";
        }
    }

    private static int currentVersionCode(Activity act) {
        try {
            android.content.pm.PackageInfo pi =
                    act.getPackageManager().getPackageInfo(act.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String fmtSize(long bytes) {
        return String.format(java.util.Locale.CHINA, "%.1f MB", bytes / 1048576.0);
    }

    // ------------------------------------------------------------ UI 小工具

    private static void dialog(Activity act, String title, String msg) {
        dialog(act, title, msg, null, null);
    }

    private static void dialog(Activity act, String title, String msg,
                               String posText, Runnable posAction) {
        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton(posText == null ? "知道了" : posText,
                        (d, w) -> {
                            if (posAction != null) {
                                posAction.run();
                            }
                        });
        b.show();
    }

    private static void ready(Result cb, String ver) {
        if (cb != null) {
            post(() -> cb.onReady(ver));
        }
    }

    private static void status(Result cb, String text) {
        if (cb == null) {
            return;
        }
        UI.post(() -> cb.onStatus(text));
    }

    private static void latest(Result cb, String ver) {
        if (cb != null) {
            UI.post(() -> cb.onLatest(ver));
        }
    }

    private static void newer(Result cb, String ver) {
        if (cb != null) {
            UI.post(() -> cb.onNew(ver));
        }
    }

    private static void fail(Result cb, String why) {
        if (cb != null) {
            UI.post(() -> cb.onFail(why));
        }
    }

    private static void toast(Activity act, String msg) {
        UI.post(() -> Toast.makeText(act, msg, Toast.LENGTH_SHORT).show());
    }

    private static void post(Runnable r) {
        UI.post(r);
    }

    private static void postDelay(Runnable r, long ms) {
        UI.postDelayed(r, ms);
    }
}
