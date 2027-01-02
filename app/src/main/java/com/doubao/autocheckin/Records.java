package com.doubao.autocheckin;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 打卡记录：按天存一条汇总记录，落盘为 records.tsv。
 * 每行格式：yyyy-MM-dd \t 时间戳 \t 状态码 \t 触发来源 \t 说明 \t 截图路径 \t 用时毫秒
 */
public final class Records {

    public static final int SUCCESS = 1;
    public static final int SKIP = 2;
    public static final int FAIL = 3;
    /** 用户手动停止 */
    public static final int STOP = 4;

    private static final String FILE_NAME = "records.tsv";
    private static final String TAB = "\t";
    /** 2.1.223（用户口径）：记录页只保留最近 5 天，超期记录连同截图一起删掉。 */
    public static final int KEEP_DAYS = 5;

    /** 2.1.230：记录只保留最近 5 条（= 最近一轮连续 5 天打卡），更早的一律删 */
    public static final int KEEP_RECORDS = 5;

    private static final SimpleDateFormat DAY = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA);
    private static final SimpleDateFormat HM = new SimpleDateFormat("HH:mm", Locale.CHINA);

    private Records() {
    }

    public static final class Item {
        public String day;
        public long at;
        public int status;
        public String source;
        public String msg;
        public String shotPath;
        /** 2.1.218：这一轮从开跑到收工的总用时（毫秒），0 表示老记录没有这个字段。 */
        public long durMs;
        /** 2.1.303（用户口径）：这一轮每一步的执行方式，文字显示，如「加油/充电（文字识别）→ 充电（坐标）…」 */
        public String steps;

        /** 记录列表里显示的「用时 12.1 秒」；老记录没有用时就不显示。 */
        public String durText() {
            if (durMs <= 0) {
                return "";
            }
            return "用时 " + String.format(Locale.CHINA, "%.1f", durMs / 1000.0d) + " 秒";
        }

        public String statusText() {
            switch (status) {
                case SUCCESS:
                    return "成功";
                case SKIP:
                    return "已签到";
                case STOP:
                    return "已停止";
                default:
                    return "失败";
            }
        }

        public String timeText() {
            return HM.format(new Date(at));
        }
    }

    // ---------------------------------------------------------------- 写入

    public static synchronized void add(Context c, int status, String msg, String source) {
        add(c, status, msg, source, "");
    }

    public static synchronized void add(Context c, int status, String msg, String source,
                                        String shotPath) {
        add(c, status, msg, source, shotPath, 0L);
    }

    public static synchronized void add(Context c, int status, String msg, String source,
                                        String shotPath, long durMs) {
        add(c, status, msg, source, shotPath, durMs, "");
    }

    public static synchronized void add(Context c, int status, String msg, String source,
                                        String shotPath, long durMs, String steps) {
        long now = System.currentTimeMillis();
        Item it = new Item();
        it.day = DAY.format(new Date(now));
        it.at = now;
        it.status = status;
        it.source = source == null ? "" : source;
        it.msg = msg == null ? "" : msg;
        it.shotPath = shotPath == null ? "" : shotPath;
        it.durMs = durMs > 0 ? durMs : 0L;
        it.steps = steps == null ? "" : steps;
        try {
            File f = new File(c.getFilesDir(), FILE_NAME);
            FileOutputStream fos = new FileOutputStream(f, true);
            try {
                fos.write((line(it) + "\n").getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            Config.setLastResult(c, it.statusText() + " · " + it.msg);
            prune(c);
            // 2.1.409（用户口径）：记录与截图同步一份到 Documents/didi，
            // 卸载重装后由 restoreFromPublic 回灌，用户「卸载连记录一起删」的问题才不会再有
            mirror(c);
        } catch (Exception e) {
            Logger.log(c, "写打卡记录失败：" + e);
        }
    }

    private static String line(Item it) {
        // 用 | 分隔说明字段，避免路径里的字符冲突；前 5 列保持旧格式兼容
        // 2.1.308：第 8 列是「每步执行方式」（如 加油/充电（文字识别） → 充电（坐标）…）。
        // 原来这一列只在内存里，落盘时被漏掉了，记录页一直显示不出来。
        return it.day + TAB + it.at + TAB + it.status + TAB
                + clean(it.source) + TAB + clean(it.msg) + TAB + clean(it.shotPath)
                + TAB + it.durMs + TAB + clean(it.steps);
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\t", " ").replace("\n", " ").replace("\r", " ");
    }

    /** 2.1.223：App 启动时也做一次清理（老记录不等下一次打卡才删）。 */
    public static synchronized void pruneNow(Context c) {
        try {
            prune(c);
        } catch (Exception e) {
            Logger.log(c, "记录清理失败：" + e);
        }
    }

    private static void prune(Context c) {
        // 2.1.230（用户口径）：完成连续 5 天打卡后，本轮这 5 条记录原样保留，
        // 上一轮那 5 条及更早的所有记录、以及它们的截图一律删除。
        // 也就是永远只留最近 KEEP_RECORDS 条记录。
        List<Item> all = readAll(c);
        if (all.isEmpty()) {
            return;
        }
        int keepFrom = Math.max(0, all.size() - KEEP_RECORDS);
        List<Item> keep = new ArrayList<>(all.subList(keepFrom, all.size()));
        List<Item> drop = new ArrayList<>(all.subList(0, keepFrom));
        if (drop.isEmpty() && all.size() == keep.size()) {
            // 2.1.229：没有超期记录也要顺手清截图目录 —— 之前这里直接 return，
            // 导致「超过 5 天的截图」只有在当天恰好有超期记录时才被删，实际经常不生效
            purgeOrphanShots(c, keep);
            return;
        }
        if (!drop.isEmpty()) {
            rewrite(c, keep);
            for (Item it : drop) {
                deleteShotFiles(it.shotPath);
            }
            Logger.log(c, "记录清理：只保留最近 " + KEEP_RECORDS + " 条，删掉更早的 "
                    + drop.size() + " 条记录及其截图");
        }
        purgeOrphanShots(c, keep);
    }

    /** 整屏图 20270101-074132-sign.png 对应的「签到领券」局部图名：同目录 20270101-074132-sign-card.png。 */
    private static String cardPathOf(String shotPath) {
        if (shotPath == null) {
            return "";
        }
        return shotPath.endsWith(".png")
                ? shotPath.substring(0, shotPath.length() - 4) + "-card.png"
                : shotPath + "-card.png";
    }

    /**
     * 2.1.375：老版本把局部图存成「HHmmss-signcard.png」，跟整屏图不同名，
     * 清理时认不出归属、被当孤儿图删掉。这里把老名字也算进来，
     * 兼容升级前落盘的记录，避免用户已经存好的局部签到图被清空。
     */
    private static String legacyCardPathOf(String shotPath) {
        if (shotPath == null || !shotPath.endsWith(".png")) {
            return "";
        }
        String name = new File(shotPath).getName();
        // 20270101-074132-sign.png → 074132-signcard.png
        int dash = name.indexOf('-');
        if (dash < 0) {
            return "";
        }
        String hm = name.substring(dash + 1);
        if (hm.length() < 6) {
            return "";
        }
        hm = hm.substring(0, 6);
        return new File(new File(shotPath).getParentFile(), hm + "-signcard.png").getAbsolutePath();
    }

    /**
     * 2.1.375：把历史上因为改名 bug 丢掉的「签到领券」局部图补回来。
     * 整屏图还在（records.tsv 里那条 shotPath），按会员中心页实测比例
     * （0.3977H~0.5394H，NX809J 1216x2688 实测 y1069~1450）重新裁一张 -card.png。
     * 只处理「签到完成/已签到」的记录，已经是卡片比例的老图不动。
     */
    public static void repairMissingCards(Context c) {
        try {
            for (Item it : readAll(c)) {
                if (it.shotPath == null || it.shotPath.trim().isEmpty()) {
                    continue;
                }
                String msg = it.msg == null ? "" : it.msg;
                if (!msg.contains("签到完成") && !msg.contains("已签到")) {
                    continue;
                }
                File full = new File(it.shotPath);
                if (!full.exists()) {
                    continue;
                }
                File card = new File(cardPathOf(it.shotPath));
                if (card.exists() && card.length() > 0) {
                    continue;
                }
                Bitmap b = null;
                Bitmap crop = null;
                try {
                    b = BitmapFactory.decodeFile(full.getAbsolutePath());
                    if (b == null) {
                        continue;
                    }
                    // 已经是「卡片比例」的存档图（高不超过宽的 0.75 倍）不用再裁
                    if (b.getHeight() <= b.getWidth() * 0.75f) {
                        continue;
                    }
                    int top = (int) (b.getHeight() * 0.3977f);
                    int bottom = (int) (b.getHeight() * 0.5394f);
                    if (bottom <= top) {
                        continue;
                    }
                    crop = Bitmap.createBitmap(b, 0, top, b.getWidth(), bottom - top);
                    ShotArchive.save(c, crop, card.getName());
                    Logger.log(c, "记录局部图补齐：" + card.getName() + "（y " + top + "~" + bottom + "）");
                } catch (Throwable ignored) {
                } finally {
                    if (crop != null) {
                        crop.recycle();
                    }
                    if (b != null) {
                        b.recycle();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 删掉一条记录对应的截图（整屏 .png、-card.png 与老版 HHmmss-signcard.png）。 */
    private static void deleteShotFiles(String shotPath) {
        if (shotPath == null || shotPath.trim().isEmpty()) {
            return;
        }
        try {
            File f = new File(shotPath);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            //noinspection ResultOfMethodCallIgnored
            new File(cardPathOf(shotPath)).delete();
            String legacy = legacyCardPathOf(shotPath);
            if (!legacy.isEmpty()) {
                //noinspection ResultOfMethodCallIgnored
                new File(legacy).delete();
            }
        } catch (Exception ignored) {
        }
    }

    /** 顺手清掉 shots 目录里没有被任何保留记录引用的截图（同样只留最近 KEEP_DAYS 天）。 */
    private static void purgeOrphanShots(Context c, List<Item> keep) {
        try {
            File dir = new File(c.getFilesDir(), "shots");
            File[] fs = dir.listFiles();
            if (fs == null || fs.length == 0) {
                return;
            }
            java.util.HashSet<String> used = new java.util.HashSet<>();
            for (Item it : keep) {
                if (it.shotPath != null && !it.shotPath.trim().isEmpty()) {
                    used.add(new File(it.shotPath).getName());
                    used.add(new File(cardPathOf(it.shotPath)).getName());
                    String legacy = legacyCardPathOf(it.shotPath);
                    if (!legacy.isEmpty()) {
                        used.add(new File(legacy).getName());
                    }
                }
            }
            // 2.1.230：没被保留记录引用的截图（上一轮遗留、测试轮遗留）一律删，
            // 只给 30 分钟宽限，避免把正在进行中的这一轮刚截的图删掉
            long cut = System.currentTimeMillis() - 30L * 60_000L;
            for (File f : fs) {
                if (used.contains(f.getName())) {
                    continue;
                }
                if (f.lastModified() < cut) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        } catch (Exception ignored) {
        }
        purgeLegacyGalleryShots(c);
    }

    /**
     * 2.1.223：老版本把截图写在 /storage/emulated/0/Pictures/didi（相册里能看见），
     * 新版本只写 data 目录。这里把相册里超过 KEEP_DAYS 天的旧截图一并删掉，
     * 非图片文件（授权存档等）不动。
     */
    private static void purgeLegacyGalleryShots(Context c) {
        long cut = System.currentTimeMillis() - KEEP_DAYS * 24L * 3600_000L;
        // 路径一：能直接读目录时（授权了所有文件访问权限 / 本应用自建目录）按 mtime 删
        try {
            File dir = new File("/storage/emulated/0/Pictures/didi");
            File[] fs = dir.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    String n = f.getName().toLowerCase(Locale.CHINA);
                    boolean img = n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg");
                    if (img && f.isFile() && f.lastModified() < cut) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // 路径二：没有目录读权限时走 MediaStore，删本应用自己写进相册的旧图
        // （Android 10+ 分区存储下，本包名下创建的照片可以无权限删除）
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        Cursor cur = null;
        try {
            ContentResolver cr = c.getContentResolver();
            Uri base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] proj = {
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DATE_ADDED};
            cur = cr.query(base, proj,
                    MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?",
                    new String[]{"Pictures/didi%"}, null);
            if (cur == null) {
                return;
            }
            while (cur.moveToNext()) {
                long id = cur.getLong(0);
                long addedMs = cur.getLong(1) * 1000L;
                if (addedMs >= cut) {
                    continue;
                }
                try {
                    cr.delete(ContentUris.withAppendedId(base, id), null, null);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) {
                cur.close();
            }
        }
    }

    private static void rewrite(Context c, List<Item> items) {
        try {
            File f = new File(c.getFilesDir(), FILE_NAME);
            FileOutputStream fos = new FileOutputStream(f, false);
            try {
                for (Item it : items) {
                    fos.write((line(it) + "\n").getBytes("UTF-8"));
                }
            } finally {
                fos.close();
            }
        } catch (Exception e) {
            Logger.log(c, "重写打卡记录失败：" + e);
        }
    }

    // ---------------------------------------------------------------- 读取

    public static synchronized List<Item> readAll(Context c) {
        List<Item> out = new ArrayList<>();
        File f = new File(c.getFilesDir(), FILE_NAME);
        if (!f.exists()) {
            return out;
        }
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String l;
                while ((l = r.readLine()) != null) {
                    Item it = parse(l);
                    if (it != null) {
                        out.add(it);
                    }
                }
            } finally {
                r.close();
            }
        } catch (Exception e) {
            Logger.log(c, "读打卡记录失败：" + e);
        }
        return out;
    }

    private static Item parse(String l) {
        if (l == null || l.trim().isEmpty()) {
            return null;
        }
        String[] p = l.split(TAB, -1);
        if (p.length < 5) {
            return null;
        }
        try {
            Item it = new Item();
            it.day = p[0];
            it.at = Long.parseLong(p[1]);
            it.status = Integer.parseInt(p[2]);
            it.source = p[3];
            it.msg = p[4];
            it.shotPath = p.length >= 6 ? p[5] : "";
            it.durMs = 0L;
            it.steps = p.length >= 8 ? p[7] : "";
            if (p.length >= 7) {
                try {
                    it.durMs = Long.parseLong(p[6].trim());
                } catch (Exception ignored) {
                }
            }
            return it;
        } catch (Exception e) {
            return null;
        }
    }

    /** 最近 N 天的记录，按时间倒序（新的在前）。 */
    public static List<Item> recent(Context c, int limit) {
        List<Item> all = readAll(c);
        List<Item> out = new ArrayList<>();
        int dayCount = 0;
        String lastDay = null;
        for (int i = all.size() - 1; i >= 0; i--) {
            Item it = all.get(i);
            if (lastDay == null || !lastDay.equals(it.day)) {
                dayCount++;
                lastDay = it.day;
                if (dayCount > limit) {
                    break;
                }
            }
            out.add(it);
        }
        return out;
    }

    /** 今天的最终状态：只要有成功就算成功，其次已签到，最后失败；没有任何记录返回 null。 */
    public static Item today(Context c) {
        String today = DAY.format(new Date());
        Item best = null;
        for (Item it : readAll(c)) {
            if (!today.equals(it.day)) {
                continue;
            }
            if (best == null) {
                best = it;
            } else if (rank(it.status) > rank(best.status)) {
                best = it;
            } else if (rank(it.status) == rank(best.status) && it.at >= best.at) {
                // 今天状态一样时取最近那一次，主页时间才是最新的
                best = it;
            }
        }
        return best;
    }

    private static int rank(int status) {
        if (status == SUCCESS) {
            return 3;
        }
        if (status == SKIP) {
            return 2;
        }
        return 1;
    }

    /** 某一天结束时，往回数连续成功了多少天（含当天）。 */
    public static int streakAt(Context c, String day) {
        List<Item> all = readAll(c);
        Calendar cal = Calendar.getInstance();
        try {
            cal.setTime(DAY.parse(day));
        } catch (Exception e) {
            return 0;
        }
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        int streak = 0;
        for (int guard = 0; guard < 365; guard++) {
            if (dayBestStatus(all, DAY.format(cal.getTime())) >= 2) {
                streak++;
                cal.add(Calendar.DAY_OF_YEAR, -1);
            } else {
                break;
            }
        }
        return streak;
    }

    public static boolean todayDone(Context c) {
        Item it = today(c);
        return it != null && rank(it.status) >= 2;
    }

    /**
     * v2.1.48：今天是否已经打过卡 —— 以打卡记录里的「已打卡截图」为准。
     * SUCCESS（成功）：签到页 OCR 已确认过，直接算数；
     * SKIP（已签到）：必须能在本地找到那张截图才算，避免旧版「谎报已签到」的记录把整天白白跳过。
     */
    public static Item todayDoneWithShot(Context c) {
        String today = DAY.format(new Date());
        Item hit = null;
        for (Item it : readAll(c)) {
            if (!today.equals(it.day) || rank(it.status) < 2) {
                continue;
            }
            boolean shotThere = false;
            if (it.shotPath != null && !it.shotPath.trim().isEmpty()) {
                try {
                    shotThere = new File(it.shotPath).exists();
                } catch (Throwable ignored) {
                    shotThere = false;
                }
            }
            if (it.status == SUCCESS || (it.status == SKIP && shotThere)) {
                if (hit == null || it.at >= hit.at) {
                    hit = it;
                }
            }
        }
        return hit;
    }

    public static boolean todayFailedOnly(Context c) {
        Item it = today(c);
        return it != null && it.status == FAIL;
    }

    /** 连续打卡天数（成功或已签到），从今天/昨天往前数。 */
    public static int streak(Context c) {
        List<Item> all = readAll(c);
        int streak = 0;
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        // 今天还没打卡时，从昨天开始算，避免刚起床就把纪录打断
        if (!todayDone(c)) {
            cal.add(Calendar.DAY_OF_YEAR, -1);
        }
        for (int guard = 0; guard < 365; guard++) {
            String day = DAY.format(cal.getTime());
            if (dayBestStatus(all, day) >= 2) {
                streak++;
                cal.add(Calendar.DAY_OF_YEAR, -1);
            } else {
                break;
            }
        }
        return streak;
    }

    private static int dayBestStatus(List<Item> all, String day) {        int best = 0;
        for (Item it : all) {
            if (day.equals(it.day)) {
                best = Math.max(best, rank(it.status));
            }
        }
        return best;
    }

    public static synchronized void clear(Context c) {
        File f = new File(c.getFilesDir(), FILE_NAME);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    // ------------------------------------------------- 2.1.409 跨卸载备份/回灌

    /** 公共备份目录（和试用记录同一层，卸载不删）。 */
    public static File publicDir(Context c) {
        try {
            File d = new File(android.os.Environment.getExternalStorageDirectory(), "Documents/didi");
            if (!d.exists()) {
                d.mkdirs();
            }
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean canPublic(Context c) {
        try {
            return License.canAllFiles(c);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean copyFile(File src, File dst) {
        java.io.FileInputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            in = new java.io.FileInputStream(src);
            out = new java.io.FileOutputStream(dst, false);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
            }
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 把 records.tsv 与最近 8 天的截图镜像到公共目录；没有「所有文件访问」时静默跳过。 */
    public static synchronized void mirror(Context c) {
        if (c == null || !canPublic(c)) {
            return;
        }
        try {
            File dir = publicDir(c);
            if (dir == null) {
                return;
            }
            File src = new File(c.getFilesDir(), FILE_NAME);
            if (src.exists() && src.length() > 0) {
                copyFile(src, new File(dir, FILE_NAME));
            }
            File shots = new File(c.getFilesDir(), "shots");
            File[] fs = shots.listFiles();
            if (fs == null || fs.length == 0) {
                return;
            }
            File pd = new File(dir, "shots");
            if (!pd.exists()) {
                pd.mkdirs();
            }
            long cut = System.currentTimeMillis() - 8L * 24L * 3600_000L;
            for (File f : fs) {
                if (!f.isFile() || f.lastModified() < cut) {
                    continue;
                }
                File dst = new File(pd, f.getName());
                if (!dst.exists() || dst.length() != f.length()) {
                    copyFile(f, dst);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 卸载重装后：内部记录/截图被系统删了，从公共目录回灌（需要「所有文件访问」）。 */
    public static synchronized void restoreFromPublic(Context c) {
        if (c == null || !canPublic(c)) {
            return;
        }
        try {
            File dir = publicDir(c);
            if (dir == null) {
                return;
            }
            File pub = new File(dir, FILE_NAME);
            File priv = new File(c.getFilesDir(), FILE_NAME);
            if (pub.exists() && pub.length() > 0 && (!priv.exists() || priv.length() == 0)) {
                if (copyFile(pub, priv)) {
                    Logger.log(c, "记录恢复：从公共目录读回 records.tsv（" + pub.length() + " 字节）");
                }
            }
            File pd = new File(dir, "shots");
            File[] ps = pd.listFiles();
            if (ps == null || ps.length == 0) {
                return;
            }
            File sd = new File(c.getFilesDir(), "shots");
            if (!sd.exists()) {
                sd.mkdirs();
            }
            int n = 0;
            for (File f : ps) {
                if (!f.isFile()) {
                    continue;
                }
                File dst = new File(sd, f.getName());
                if (!dst.exists()) {
                    if (copyFile(f, dst)) {
                        n++;
                    }
                }
            }
            if (n > 0) {
                Logger.log(c, "记录恢复：从公共目录读回签到截图 " + n + " 张");
            }
        } catch (Throwable ignored) {
        }
    }
}
