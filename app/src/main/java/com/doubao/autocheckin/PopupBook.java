package com.doubao.autocheckin;

import android.content.Context;
import android.os.Build;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 2.1.273（用户口径）：弹窗关闭键库。
 *
 * <p>某类弹窗第一次出现时，把它认出来的「关闭键」——文字（× / 关闭 / 跳过 / 我知道了 / 以后再说）
 * 或者图像识别定位到的关闭图形（白 × 连通域）——连同**比值坐标**一起自动写进配置文件；
 * 后面再遇到同一类弹窗，直接按配置把关闭键点掉，再继续后面的流程。</p>
 *
 * <p>行格式（制表符分隔）：{@code deviceKey \t sig \t mode \t label \t rx \t ry \t baseH}</p>
 * <ul>
 *   <li>{@code word}：OCR 认到的关闭文字，label 即该文字；</li>
 *   <li>{@code glyph}：图像识别定位到的关闭图形，label 记图形尺寸，rx/ry 为其中心比值；</li>
 *   <li>{@code node}：无障碍树里带关闭语义的节点。</li>
 * </ul>
 *
 * <p>点之前仍要求本帧有证据：word 模式必须本帧真的识别到该文字，glyph 模式必须本帧在记录位置附近
 * 真的认到关闭图形，node 模式必须本帧真找到关闭节点。绝不按记下的坐标盲点 —— 盲点会落在活动卡
 * 的领取按钮上，把整轮带进活动页。</p>
 */
public final class PopupBook {

    public static final String FILE = "popup_buttons.txt";

    private static final String HEADER = "device\t sig\t mode\t label\t rx\t ry\t baseH\t tpl\t patchPx\t shot";

    private PopupBook() {
    }

    public static final class Entry {
        public final String sig;
        public final String mode;
        public final String label;
        public final float rx;
        public final float ry;
        public final int baseH;
        /** 2.1.274：从屏幕上裁下来的「关闭键小图」（16×16 灰度 hex，前面带均值），可能为空。 */
        public final String tpl;
        /** 裁图时的像素边长（学的时候按这个尺寸裁，后续按这个尺寸在缩略图上找）。 */
        public final int patchPx;
        /** 2.1.290（用户口径）：第一次遇到这类弹窗时截下来的整屏样本（files/popups/ 下的文件名），便于人工核对。 */
        public final String shot;

        Entry(String sig, String mode, String label, float rx, float ry, int baseH) {
            this(sig, mode, label, rx, ry, baseH, "", 0, "");
        }

        Entry(String sig, String mode, String label, float rx, float ry, int baseH,
              String tpl, int patchPx) {
            this(sig, mode, label, rx, ry, baseH, tpl, patchPx, "");
        }

        Entry(String sig, String mode, String label, float rx, float ry, int baseH,
              String tpl, int patchPx, String shot) {
            this.sig = sig;
            this.mode = mode;
            this.label = label;
            this.rx = rx;
            this.ry = ry;
            this.baseH = baseH;
            this.tpl = tpl == null ? "" : tpl;
            this.patchPx = patchPx;
            this.shot = shot == null ? "" : shot;
        }

        @Override
        public String toString() {
            return mode + "/" + label + "@" + String.format("%.4f,%.4f", rx, ry);
        }
    }

    /** 2.1.306（用户口径）：本机键带上真实分辨率，换机/换分辨率各记各的，互不污染。 */
    public static String deviceKey(Context c) {
        return Screen.key(c).toLowerCase();
    }

    /** 2.1.306：老版本（不带分辨率）的键，读库时兼容，读到就迁到新键。 */
    private static String legacyKey() {
        String man = Build.MANUFACTURER == null ? "unknown" : Build.MANUFACTURER.toLowerCase();
        String model = Build.MODEL == null ? "unknown" : Build.MODEL;
        return (man + "_" + model).toLowerCase();
    }

    public static synchronized Map<String, Entry> load(Context c) {
        Map<String, Entry> map = new LinkedHashMap<>();
        String text = Pub.read(c, FILE);
        if (text == null || text.isEmpty()) {
            return map;
        }
        String key = deviceKey(c);
        String legacy = legacyKey();
        for (String line : text.split("\n")) {
            if (line == null || line.isEmpty()) {
                continue;
            }
            String[] p = line.split("\t");
            String rowKey = p[0].trim().toLowerCase();
            if (p.length < 7 || "device".equals(rowKey)
                    || (!key.equals(rowKey) && !legacy.equals(rowKey))) {
                continue;
            }
            try {
                String sig = p[1].trim();
                String mode = p[2].trim();
                String label = p[3];
                float rx = Float.parseFloat(p[4].trim());
                float ry = Float.parseFloat(p[5].trim());
                int baseH = (int) Float.parseFloat(p[6].trim());
                if (sig.isEmpty() || mode.isEmpty()) {
                    continue;
                }
                String tpl = p.length >= 9 ? p[7].trim() : "";
                int patchPx = 0;
                if (p.length >= 9) {
                    try {
                        patchPx = (int) Float.parseFloat(p[8].trim());
                    } catch (Throwable ignored) {
                    }
                }
                String shot = p.length >= 10 ? p[9].trim() : "";
                map.put(sig, new Entry(sig, mode, label, rx, ry, baseH, tpl, patchPx, shot));
            } catch (Throwable ignored) {
            }
        }
        return map;
    }

    public static Entry lookup(Context c, String sig) {
        if (sig == null || sig.isEmpty() || isDemoted(c, sig)) {
            return null;
        }
        return load(c).get(sig);
    }

    /**
     * 2.1.320（用户口径）：特征命中、点了两次却没关掉 → 把这条特征降级。
     * 降级不是删除：记录里仍留着这条（便于复盘），但 lookup/lookupFuzzy/小图兜底都不再拿它直关，
     * 下次同一类弹窗一律改回「本帧重新找关闭图标」。
     */
    public static final String DEMOTED_FILE = "popup_demoted.txt";

    public static synchronized void demote(Context c, String sig) {
        if (c == null || sig == null || sig.isEmpty()) {
            return;
        }
        java.util.HashSet<String> set = loadDemoted(c);
        if (set.contains(sig)) {
            return;
        }
        set.add(sig);
        StringBuilder sb = new StringBuilder();
        for (String one : set) {
            sb.append(one).append('\n');
        }
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "config/" + DEMOTED_FILE);
            f.getParentFile().mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f, false)) {
                out.write(sb.toString().getBytes("UTF-8"));
            }
            Logger.log(c, "弹窗关闭库：特征「" + sig + "」已降级（files/config/" + DEMOTED_FILE + "）");
        } catch (Throwable t) {
            Logger.log(c, "弹窗关闭库：特征降级写盘失败：" + t);
        }
    }

    public static boolean isDemoted(Context c, String sig) {
        if (sig == null || sig.isEmpty()) {
            return false;
        }
        return loadDemoted(c).contains(sig);
    }

    private static java.util.HashSet<String> loadDemoted(Context c) {
        java.util.HashSet<String> set = new java.util.HashSet<>();
        if (c == null) {
            return set;
        }
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "config/" + DEMOTED_FILE);
            if (!f.exists()) {
                return set;
            }
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (!t.isEmpty()) {
                    set.add(t);
                }
            }
            r.close();
        } catch (Throwable ignored) {
        }
        return set;
    }

    /** 2.1.304：签名归一化 —— 去掉数字、标点、空白、emoji，只留文字骨架，抗 OCR 抖动。 */
    static String normSig(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetterOrDigit(ch) && !Character.isDigit(ch)) {
                sb.append(Character.toLowerCase(ch));
            }
        }
        return sb.toString();
    }

    /** 2.1.304：字符集合相似度（0~1），对「广告标题里数字/日期变了」这类抖动不敏感。 */
    static float similarity(String a, String b) {
        String x = normSig(a);
        String y = normSig(b);
        if (x.isEmpty() || y.isEmpty()) {
            return 0f;
        }
        if (x.equals(y)) {
            return 1f;
        }
        java.util.HashSet<Character> inter = new java.util.HashSet<>();
        java.util.HashSet<Character> uni = new java.util.HashSet<>();
        for (int i = 0; i < x.length(); i++) {
            char ch = x.charAt(i);
            uni.add(ch);
            if (y.indexOf(ch) >= 0) {
                inter.add(ch);
            }
        }
        for (int i = 0; i < y.length(); i++) {
            uni.add(y.charAt(i));
        }
        // 字符集合相似度 + 长度接近度，各占一半，避免「两个字碰到一个字」就算同一弹窗
        float jac = inter.size() / (float) Math.max(1, uni.size());
        float lenRatio = Math.min(x.length(), y.length()) / (float) Math.max(x.length(), y.length());
        return jac * 0.6f + lenRatio * 0.4f;
    }

    /**
     * 2.1.304（用户口径：让 App 自己认弹窗并直接读配置坐标点）：
     * 同一个广告弹窗每次的标题常带不同日期/数字/序号，精确签名经常对不上。
     * 这里按相似度找最接近的一条，≥ 0.62 才算同一类弹窗，否则宁可不认（认错就会乱点）。
     */
    public static Entry lookupFuzzy(Context c, String sig) {
        if (sig == null || sig.isEmpty()) {
            return null;
        }
        Entry best = null;
        float bestR = 0f;
        java.util.HashSet<String> demoted = loadDemoted(c);
        for (Entry e : load(c).values()) {
            if (demoted.contains(e.sig)) {
                continue;
            }
            float r = similarity(e.sig, sig);
            if (r > bestR) {
                bestR = r;
                best = e;
            }
        }
        lastFuzzyScore = bestR;
        if (bestR >= 0.62f) {
            return best;
        }
        return null;
    }

    /** 上一次 lookupFuzzy 命中的相似度，仅用于日志。 */
    public static float lastFuzzyScore;

    public static int count(Context c) {
        return load(c).size();
    }

    /**
     * 学一条：同机型、同弹窗签名已存在就不覆盖（第一条往往是最干净的那次），只记日志；
     * 不存在则追加写盘（保留其它机型的行）。
     */
    public static synchronized void learn(Context c, String sig, String mode, String label,
                                         float rx, float ry, int baseH) {
        learnFull(c, sig, mode, label, rx, ry, baseH, null, 0, null);
    }

    /**
     * 2.1.274（用户口径）：学一条时连带把「关闭键小图」存起来 —— 后续遇到同一类弹窗，先用这张小图
     * 在本帧全屏找同样的图案，找到就点，不再依赖 OCR 恰好认出「×/关闭」这几个字。
     * 同签名已有记录但没有小图时，补写小图（不覆盖已有小图，第一条往往是最干净那次）。
     */
    public static synchronized void learnFull(Context c, String sig, String mode, String label,
                                              float rx, float ry, int baseH,
                                              String tpl, int patchPx) {
        learnFull(c, sig, mode, label, rx, ry, baseH, tpl, patchPx, null);
    }

    /**
     * 2.1.290（用户口径）：第一次遇到这类弹窗时，除关闭键参数外再把整屏样本截图一起记进配置，
     * 以后同类弹窗只要特征对上，直接按记录的关闭坐标关掉。
     */
    public static synchronized void learnFull(Context c, String sig, String mode, String label,
                                              float rx, float ry, int baseH,
                                              String tpl, int patchPx, String shot) {
        if (c == null || sig == null || sig.isEmpty() || mode == null || mode.isEmpty()) {
            return;
        }
        if (tpl == null) {
            tpl = "";
        }
        if (shot == null) {
            shot = "";
        }
        String key = deviceKey(c);
        StringBuilder sb = new StringBuilder();
        String old = Pub.read(c, FILE);
        boolean dup = false;
        boolean upgraded = false;
        if (old != null && !old.isEmpty()) {
            for (String line : old.split("\n")) {
                if (line == null || line.isEmpty()) {
                    continue;
                }
                String[] p = line.split("\t");
                if (p.length >= 2 && key.equals(p[0].trim()) && sig.equals(p[1].trim())) {
                    dup = true;
                    // 老行只有 7 列（没存小图）：这次认到了小图就补上，其余照原样保留
                    if (p.length < 9 && !tpl.isEmpty() && patchPx > 0) {
                        upgraded = true;
                        sb.append(key).append('\t').append(sig).append('\t').append(p[2])
                                .append('\t').append(p[3]).append('\t').append(p[4]).append('\t')
                                .append(p[5]).append('\t').append(p[6]).append('\t')
                                .append(tpl).append('\t').append(patchPx).append('\t')
                .append(shot.replace("\t", " ").trim()).append('\n');
                        continue;
                    }
                }
                sb.append(line).append('\n');
            }
        }
        if (sb.length() == 0) {
            sb.append(HEADER).append('\n');
        }
        if (dup && !upgraded) {
            Logger.log(c, "弹窗关闭库：签名「" + sig + "」已有记录，不重复写");
            return;
        }
        if (upgraded) {
            Logger.log(c, "弹窗关闭库：签名「" + sig + "」补写关闭键小图（" + patchPx + "px）");
        }
        String safeLabel = label == null ? "" : label.replace("\t", " ").replace("\n", " ").trim();
        sb.append(key).append('\t').append(sig).append('\t').append(mode).append('\t')
                .append(safeLabel).append('\t')
                .append(String.format("%.4f", rx)).append('\t')
                .append(String.format("%.4f", ry)).append('\t')
                .append(baseH).append('\t')
                .append(tpl).append('\t').append(patchPx).append('\t')
                .append(shot.replace("\t", " ").trim()).append('\n');
        boolean ok = Pub.write(c, FILE, sb.toString());
        Logger.log(c, "弹窗关闭库：学到「" + sig + "」→ " + mode + "/" + safeLabel
                + " @" + String.format("%.4f,%.4f", rx, ry) + (ok ? "（已写入配置）" : "（写盘失败，仅本次内存生效）"));
    }

    /** 首页状态用的一句话。 */
    public static String status(Context c) {
        int n = count(c);
        return n == 0 ? "弹窗关闭库：空（遇到弹窗时自动学）" : "弹窗关闭库：已学 " + n + " 类弹窗";
    }
}
