package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.DisplayMetrics;

/**
 * 2.1.71：本机「点击锚点」坐标本。
 *
 * <p>背景（用户口径）：项目里所有写死的像素坐标一律删掉，改成「首跑慢跑一轮、每页图像识别找到正确位置并记住，
 * 之后每轮直接按记住的坐标点」。这样同一份 APK 在不同分辨率、不同厂商的手机上都能自己学出合适的坐标。</p>
 *
 * <p>存储：相对坐标（0~1），按「厂商/机型/分辨率/密度」分桶，所以换手机、换分辨率都不会串坐标，
 * 也不会出现「拿 1216×2688 的像素坐标去点 1080×2400 的屏」这种偏到别的入口上的事故。</p>
 */
public final class CoordBook {

    /** 2.1.160：内容没变就不再重复写日志（原来每个锚点落盘都刷一行，一轮能刷十几行）。 */
    private static int lastMirrorCount = -1;

    private static final String SP = "coord_book_v2";

    private CoordBook() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    /**
     * 2.1.291（用户口径）：配置里只许出现「底层逻辑里真实有的那几步」的锚点。
     * 链路外的老锚点（如未使用筛选、底栏首页、车主服务）、
     * 车主服务(owner_service)、车主页「滴滴充电」(owner_charge)、会员卡「签到有礼」(mine_member_card)
     * 全是链路外的老步骤，一律拒收，并从本机配置里清掉，禁止它们以后再被写回来。
     */
    private static boolean isChainAnchor(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if ("energy_charge".equals(name) || "charge_mine".equals(name)
                || "mine_member".equals(name) || "coupon_entry".equals(name)
                || "sign_card_top".equals(name) || "sign_card_bottom".equals(name)
                || "home_fuel".equals(name) || "sign_btn".equals(name)) {
            return true;
        }
        return name.matches("sign_d[1-5]") || name.matches("sign_cell_d[1-5]");
    }

    /** 把配置里链路外的锚点彻底删掉（本机 SP 里的直接移除），返回删了几个。 */
    public static int pruneOffChain(Context c) {
        try {
            SharedPreferences p = sp(c);
            java.util.List<String> bad = new java.util.ArrayList<>();
            for (String key : p.getAll().keySet()) {
                if (key == null || !key.contains("|")) {
                    continue;
                }
                if (!isChainAnchor(key.substring(key.indexOf('|') + 1))) {
                    bad.add(key);
                }
            }
            if (bad.isEmpty()) {
                return 0;
            }
            SharedPreferences.Editor e = p.edit();
            for (String key : bad) {
                e.remove(key);
            }
            e.apply();
            Logger.log(c, "配置清理：删掉 " + bad.size() + " 个链路外锚点（如更多服务/未使用筛选/底栏首页等），"
                    + "链路内锚点保留不动");
            return bad.size();
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 本机分桶键：厂商_机型_真实宽x真实高_密度_ocr6。
     *
     * <p>2.1.306（用户口径）：分辨率一律取手机真实分辨率（Screen.w/h，getRealSize），
     * App 里不存在任何内置分辨率；真实分辨率进键，换机、改分辨率都不会串坐标。
     * 高度能进键是因为这里用的是「系统真实高度」（如 2400），它不随导航栏/状态栏抖动；
     * 2.1.174 那次把高度移出键，针对的是 metrics 的「可用高度」（2313/2360 跳变），不是这一套。</p>
     */
    public static String deviceKey(Context c) {
        return Screen.key(c) + "_ocr6";
    }

    /**
     * 2.1.267：桶键里的密度段匹配。
     * 当前桶键形如 {@code nubia_NX809J_1216x520_ocr5}（宽x密度），旧桶键形如
     * {@code nubia_NX809J_1216x2558_520_ocr5}（宽x高_密度）。原来只判 {@code "_520_ocr5"}，
     * 当前桶键里根本没有这个子串（是 {@code "x520_ocr5"}），导致「读回坐标」永远匹配 0 个。
     * 这里两种写法都认，只修匹配、不动任何坐标值。
     */
    private static boolean matchDpi(String key, int dpi) {
        if (key == null) {
            return false;
        }
        if (dpi <= 0) {
            return key.contains("_ocr5") || key.contains("_ocr6");
        }
        for (String eng : new String[]{"ocr6", "ocr5"}) {
            if (key.contains("x" + dpi + "_" + eng) || key.contains("_" + dpi + "_" + eng)) {
                return true;
            }
        }
        return false;
    }

    /** 同机型前缀（不含宽高），用于找旧版本带高度的桶。 */
    private static String familyPrefix(Context c) {
        String brand = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String model = Build.MODEL == null ? "" : Build.MODEL;
        return (brand + "_" + model + "_").replace(' ', '_').replace('|', '_');
    }

    private static int dpiNow(Context c) {
        try {
            return Screen.dpi(c);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 2.1.306：基准屏高一律取手机真实分辨率，不再用 metrics 可用高度。 */
    private static int hNow(Context c) {
        try {
            return Screen.h(c);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 从旧桶键「厂商_机型_宽x高_密度_ocr4」里取出当时的屏高。 */
    private static int heightOfKey(String key) {
        if (key == null) {
            return 0;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("_(\\d+)x(\\d+)_(\\d+)_ocr[56]$").matcher(key);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(2));
            } catch (Throwable ignore) {
                return 0;
            }
        }
        return 0;
    }

    private static String k(Context c, String name) {
        return deviceKey(c) + "|" + name;
    }

    /** 记住一个锚点（相对坐标 0~1）。 */
    public static void put(Context c, String name, float rx, float ry, String label) {
        put(c, name, rx, ry, label, hNow(c));
    }

    /**
     * 2.1.180：记住一个锚点，并显式告知「这个比例是拿多高的屏算出来的」。
     * 原来无论比例按哪个高度算，都硬把 metrics 高（不含导航栏，如 2360）记进值里，
     * 而截图/点击是整屏高（如 2480），还原时 0.9056×2360=2137，比真实 2246 高出 109px，
     * 正好点到「我的」标签上面的活动横幅上（今天 15:46 那轮就是这么误进活动页的）。
     */
    public static void put(Context c, String name, float rx, float ry, String label, int basisH) {
        if (name == null || name.isEmpty() || rx <= 0f || ry <= 0f || rx >= 1f || ry >= 1f) {
            return;
        }
        if (!isChainAnchor(name)) {
            // 2.1.291（用户口径）：链路外的锚点一律不写配置
            return;
        }
        float x = Math.round(rx * 10000f) / 10000f;
        float y = Math.round(ry * 10000f) / 10000f;
        String lab = label == null ? "" : label.replace(",", " ").replace("|", " ");
        sp(c).edit().putString(k(c, name), x + "," + y + "," + lab + ","
                + System.currentTimeMillis() + "," + (basisH > 0 ? basisH : hNow(c))).apply();
        // 2.1.154：学到就同步落一份到手机存储，重装/换机后能读回来
        mirror(c);
    }

    /**
     * 2.1.157（用户口径）：把本机已学的坐标镜像一份到 data 目录
     * （/data/system/doubao-checkin 或应用私有 config），普通用户无 root 改不了。
     * 没有存储权限时静默跳过，绝不影响签到流程。
     */
    public static boolean mirror(Context c) {
        if (!Pub.granted(c)) {
            return false;
        }
        pruneOffChain(c);
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("# 充电签到助手 坐标配置（图像识别学到的每页点击位置）\n");
            sb.append("# 键 = 厂商_机型_宽x高_密度|锚点名，值 = 相对X,相对Y,识别原文,时间戳\n");
            SharedPreferences p = sp(c);
            // 2.1.270：写盘改成「合并」而不是「覆盖」——
            // 重装后本机 SP 是空的，第一轮只学到 1~2 个锚点；如果照 SP 现状整份覆盖，
            // data 目录里原来那 20 个锚点就被这 1~2 个冲掉了（下次要读回又只剩 1~2 个）。
            // 这里先把存档里已有的行读进来，本机有的锚点用本机值覆盖，其余原样保留。
            java.util.LinkedHashMap<String, String> merged = new java.util.LinkedHashMap<>();
            try {
                String old = Pub.read(c, Pub.COORD_FILE);
                if (old != null) {
                    for (String line : old.split("\n")) {
                        if (line == null || line.startsWith("#") || line.indexOf('\t') < 0) {
                            continue;
                        }
                        int t = line.indexOf('\t');
                        String mk = line.substring(0, t).trim();
                        if (mk.indexOf('|') < 0 || !isChainAnchor(mk.substring(mk.indexOf('|') + 1))) {
                            continue;
                        }
                        merged.put(mk, line.substring(t + 1).trim());
                    }
                }
            } catch (Throwable ignore) {
                // 读不到旧存档就当没有，退化成只写本机现状
            }
            for (String key : p.getAll().keySet()) {
                if (key == null || !key.contains("|")) {
                    continue;
                }
                String v = p.getString(key, "");
                if (v == null || v.isEmpty()) {
                    continue;
                }
                merged.put(key, v);
            }
            for (java.util.Map.Entry<String, String> en : merged.entrySet()) {
                sb.append(en.getKey()).append('\t').append(en.getValue()).append('\n');
            }
            int n = count(c);
            if (n <= 0) {
                // 2.1.269：本机还没读到/还没学到任何坐标时，绝不能拿「空配置」覆盖 data 目录里的存档
                // （否则一次空跑就把存档清成只剩表头，之后谁读都读回 0 个，永远重学）
                Logger.log(c, "坐标存档跳过：本机 0 个锚点，保留 data 目录现有存档不动");
                return false;
            }
            boolean ok = Pub.write(c, Pub.COORD_FILE, sb.toString());
            // 每学到一个锚点都会落一次盘，日志按 1/6/12/18 抽样打，别把日志刷满
            if (ok && (n == 1 || (n % 6 == 0 && n != lastMirrorCount))) {
                lastMirrorCount = n;
                Logger.log(c, "坐标配置已存档到 data 目录（无 root 不可改）："
                        + Pub.where(c) + "（本机 " + n + " 个锚点）");
            }
            return ok;
        } catch (Throwable t) {
            Logger.log(c, "坐标配置存档失败：" + t);
            return false;
        }
    }

    /**
     * 2.1.154：本机还没有坐标（刚装/刚换机）时，从手机存储把同一机型桶的坐标读回来，
     * 读完不用再慢跑一轮学习。本机已有坐标就不覆盖。
     */
    public static int restoreFromPub(Context c) {
        if (!Pub.granted(c)) {
            return 0;
        }
        try {
            if (count(c) > 0) {
                return 0;
            }
            String txt = Pub.read(c, Pub.COORD_FILE);
            if (txt == null || txt.isEmpty()) {
                return 0;
            }
            String canon = deviceKey(c);
            String fam = familyPrefix(c);
            int dpi = dpiNow(c);
            int n = 0;
            int rPref = 0, rDpi = 0, rPipe = 0, rVal = 0;
            Logger.log(c, "坐标读回诊断：本机已有 " + count(c) + " 个锚点，dpi=" + dpi
                    + "，存档 " + (txt == null ? 0 : txt.length()) + " 字符，当前桶=" + canon);
            SharedPreferences.Editor e = sp(c).edit();
            for (String line : txt.split("\n")) {
                if (line == null || line.startsWith("#") || line.indexOf('\t') < 0) {
                    continue;
                }
                int t = line.indexOf('\t');
                String key = line.substring(0, t).trim();
                String val = line.substring(t + 1).trim();
                if (!key.startsWith(fam)) {
                    rPref++;
                    continue;
                }
                if (!matchDpi(key, dpi)) {
                    rDpi++;
                    continue;
                }
                if (!key.contains("|")) {
                    rPipe++;
                    continue;
                }
                if (val.isEmpty()) {
                    rVal++;
                    continue;
                }
                String nameOnly = key.substring(key.indexOf('|') + 1);
                if (!isChainAnchor(nameOnly)) {
                    rVal++;
                    continue;
                }
                // 2.1.174：存档文件里可能还是旧格式（桶键带高度），统一落到当前桶
                e.putString(canon + "|" + nameOnly, val);
                n++;
            }
            e.apply();
            Logger.log(c, "坐标读回诊断：匹配到 " + n + " 行（机型前缀 " + fam + "，dpi " + dpi
                    + "；拒收 前缀" + rPref + "/密度" + rDpi + "/无竖线" + rPipe + "/空值" + rVal + "）");
            Logger.log(c, "坐标读回诊断：写盘后回读本机 " + count(c) + " 个锚点（桶 " + canon + "）");
            if (n > 0) {
                Logger.log(c, "已从 data 目录读回本机坐标 " + n + " 个：" + Pub.where(c));
            }
            return n;
        } catch (Throwable t) {
            Logger.log(c, "从手机存储读回坐标失败：" + t);
            return 0;
        }
    }

    public static void putPx(Context c, String name, int x, int y, int w, int h, String label) {
        if (w <= 0 || h <= 0) {
            return;
        }
        put(c, name, x / (float) w, y / (float) h, label, h);
    }

    /**
     * 2.1.174：取值自带「旧桶回落」。
     * 老版本把屏高写进桶键，同一台机留下 1216x2558 / 1216x2568 / 1216x2623 好几套坐标；
     * 这里按「同机型 + 同密度 + 同引擎、高度最接近」的旧桶找回来，并顺手迁到当前桶，
     * 这样换分辨率、导航栏变高变矮都不会再触发「读回 0 个 → 重新慢学一轮 → 乱点」。
     */
    private static String getRaw(Context c, String name) {
        SharedPreferences p = sp(c);
        String v = p.getString(k(c, name), "");
        if (v != null && !v.isEmpty()) {
            return v;
        }
        try {
            String fam = familyPrefix(c);
            int dpi = dpiNow(c);
            String tail = "|" + name;
            int curH = hNow(c);
            int bestDiff = Integer.MAX_VALUE;
            String bestVal = null;
            for (String key : p.getAll().keySet()) {
                if (key == null || !key.startsWith(fam) || !matchDpi(key, dpi) || !key.endsWith(tail)) {
                    continue;
                }
                String cand = p.getString(key, "");
                if (cand == null || cand.isEmpty()) {
                    continue;
                }
                int kh = heightOfKey(key);
                int diff = kh > 0 && curH > 0 ? Math.abs(kh - curH) : 99999;
                if (diff < bestDiff) {
                    bestDiff = diff;
                    bestVal = cand;
                }
            }
            if (bestVal != null) {
                p.edit().putString(k(c, name), bestVal).apply();
            }
            return bestVal;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取相对坐标；没学过返回 null。 */
    public static float[] get(Context c, String name) {
        String v = getRaw(c, name);
        if (v == null || v.isEmpty()) {
            return null;
        }
        String[] ps = v.split(",");
        if (ps.length < 2) {
            return null;
        }
        try {
            float rx = Float.parseFloat(ps[0]);
            float ry = Float.parseFloat(ps[1]);
            if (rx <= 0f || ry <= 0f || rx >= 1f || ry >= 1f) {
                return null;
            }
            return new float[]{rx, ry};
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 取像素坐标；没学过返回 null。
     * 2.1.174：Y 按「学到时的真实屏高」还原成绝对像素，再按当前屏高收口，
     * 避免导航栏/状态栏一变化就把整行按钮顶偏几十像素。
     */
    public static int[] getPx(Context c, String name, int w, int h) {
        String v = getRaw(c, name);
        if (v == null || v.isEmpty() || w <= 0 || h <= 0) {
            return null;
        }
        String[] ps = v.split(",");
        if (ps.length < 2) {
            return null;
        }
        try {
            float rx = Float.parseFloat(ps[0]);
            float ry = Float.parseFloat(ps[1]);
            if (rx <= 0f || ry <= 0f || rx >= 1f || ry >= 1f) {
                return null;
            }
            int learnedH = 0;
            if (ps.length >= 5) {
                try {
                    learnedH = Integer.parseInt(ps[4].trim());
                } catch (Throwable ignore) {
                    learnedH = 0;
                }
            }
            int x = Math.round(rx * w);
            // 2.1.306：只有「学习时的真实屏高」与当前真实屏高基本一致时，才按学习基准还原
            // （修 2313/2400 这类基准差）；分辨率真的变了就按当前真实屏高换算，避免整页偏移。
            boolean sameBasis = learnedH > 0 && Math.abs(learnedH - h) <= Math.max(24, Math.round(h * 0.08f));
            int y = Math.round(ry * (sameBasis ? learnedH : h));
            if (y >= h) {
                y = h - 1;
            }
            if (y <= 0) {
                y = 1;
            }
            if (x <= 0 || x >= w) {
                return null;
            }
            return new int[]{x, y};
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean has(Context c, String name) {
        return get(c, name) != null;
    }

    public static void clear(Context c, String name) {
        sp(c).edit().remove(k(c, name)).apply();
        mirror(c);
    }

    /** 清空本机全部锚点（设置页「重新学习本机坐标」用）。 */
    public static void clearAll(Context c) {
        SharedPreferences p = sp(c);
        String prefix = deviceKey(c) + "|";
        SharedPreferences.Editor e = p.edit();
        for (String key : p.getAll().keySet()) {
            if (key != null && key.startsWith(prefix)) {
                e.remove(key);
            }
        }
        e.apply();
        mirror(c);
    }

    /**
     * 2.1.71：一次性迁移 —— 旧的学习逻辑把「第N天」的格子当成了当天的坐标记下来（记错的列），
     * 升级到这一版时整体清空重学，避免带着错坐标去点别人的格子。
     */
    public static void migrateVersion(Context c, int ver) {
        SharedPreferences p = sp(c);
        int cur = p.getInt("coord_version", 0);
        if (cur >= ver) {
            return;
        }
        SharedPreferences.Editor e = p.edit();
        for (String key : p.getAll().keySet()) {
            if (key != null && key.contains("|")) {
                e.remove(key);
            }
        }
        e.putInt("coord_version", ver).apply();
        mirror(c);
    }

    /** 真实分辨率档案（2.1.306 用户口径：分辨率必须读手机真实数据并写入本地配置）。 */
    public static final String PROFILE_FILE = "device_profile.txt";

    /**
     * 把「本机真实分辨率 + 机型 + 坐标系」写进本地配置，供后续每轮读取核对。
     * 分辨率发生变化（换机、开发者选项里改了分辨率/密度、外接屏）时会重写并记日志，
     * 但不清坐标：配置里存的是相对比例，按真实分辨率换算后仍然成立。
     */
    public static String syncProfile(Context c) {
        int[] s = Screen.size(c);
        int[] m = Screen.metricsSize(c);
        String key = deviceKey(c);
        String body = "# 充电签到助手 本机屏幕档案（真实分辨率读自系统，不是内置值）\n"
                + "device=" + key + "\n"
                + "brand=" + (Build.MANUFACTURER == null ? "" : Build.MANUFACTURER) + "\n"
                + "model=" + (Build.MODEL == null ? "" : Build.MODEL) + "\n"
                + "android=" + Build.VERSION.RELEASE + "(sdk" + Build.VERSION.SDK_INT + ")\n"
                + "real_w=" + s[0] + "\n"
                + "real_h=" + s[1] + "\n"
                + "dpi=" + Screen.dpi(c) + "\n"
                + "metrics_w=" + m[0] + "\n"
                + "metrics_h=" + m[1] + "\n"
                + "source=" + (Screen.isReal(c) ? "getRealSize" : "metrics_fallback") + "\n"
                + "coord_mode=relative(0~1)+basisH\n"
                + "updated=" + System.currentTimeMillis() + "\n";
        String old = Pub.read(c, PROFILE_FILE);
        boolean changed = old == null || !old.contains("device=" + key) || !old.contains("real_h=" + s[1]);
        try {
            Pub.write(c, PROFILE_FILE, body);
        } catch (Throwable ignore) {
        }
        if (changed) {
            Logger.log(c, Screen.describe(c) + "；已把分辨率写入本地配置：" + PROFILE_FILE
                    + "（配置键 " + key + "，原有坐标按真实分辨率换算，无需重学）");
        }
        return key;
    }

    /** 本机已学锚点数量（首页/设置页展示用）。 */
    public static int count(Context c) {
        SharedPreferences p = sp(c);
        String prefix = deviceKey(c) + "|";
        int n = 0;
        for (String key : p.getAll().keySet()) {
            if (key != null && key.startsWith(prefix)) {
                n++;
            }
        }
        return n;
    }

    /** 已学锚点名列表（日志/调试用）。 */
    public static String dump(Context c) {
        SharedPreferences p = sp(c);
        String prefix = deviceKey(c) + "|";
        StringBuilder sb = new StringBuilder();
        for (String key : p.getAll().keySet()) {
            if (key != null && key.startsWith(prefix)) {
                String name = key.substring(prefix.length());
                float[] r = get(c, name);
                if (r != null) {
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(name).append('@').append(Math.round(r[0] * 1000)).append('/')
                            .append(Math.round(r[1] * 1000));
                }
            }
        }
        return sb.toString();
    }

    /**
     * 2.1.74：只把「签到页第1~5天」这类锚点清掉重学（上一版按整排推算时步长算错）。
     * 其它页面锚点是逐页真点出来的，保留。
     */
    public static void clearSignDaysIfBelow(android.content.Context ctx, int ver) {
        android.content.SharedPreferences sp = sp(ctx);
        if (sp.getInt("sign_days_version", 0) >= ver) {
            return;
        }
        android.content.SharedPreferences.Editor e = sp.edit();
        for (String k : sp.getAll().keySet()) {
            // 键是「机型桶|锚点名」，不能只 startsWith 锚点名
            if (k.contains("|sign_d") || k.contains("|sign_cell")) {
                e.remove(k);
            }
        }
        e.putInt("sign_days_version", ver);
        e.apply();
        mirror(ctx);
    }
}
