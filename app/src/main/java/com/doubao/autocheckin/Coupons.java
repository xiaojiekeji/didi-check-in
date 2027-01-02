package com.doubao.autocheckin;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 优惠券（会员专享签到券）：
 * 从滴滴「我的 → 优惠券」页截图 OCR 解析出来，落地成本地 JSON，
 * 首页只显示张数概览，记录页按张列出金额与到期日。
 */
public final class Coupons {

    public static final class Item {
        public final double yuan;
        public final String name;
        /** yyyy-MM-dd，解析失败时为空串 */
        public final String expire;

        public Item(double yuan, String name, String expire) {
            this.yuan = yuan;
            this.name = name;
            this.expire = expire;
        }
    }

    private static final String SP = "coupons_cfg";
    private static final Pattern P_YUAN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*元");
    private static final Pattern P_DATE = Pattern.compile("(20\\d{2}-\\d{2}-\\d{2})");
    private static final Pattern P_ZHANG = Pattern.compile("(\\d+)\\s*张");

    private Coupons() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static void save(Context c, int homeCount, List<Item> items, String topExpire) {
        JSONArray arr = new JSONArray();
        for (Item it : items) {
            try {
                JSONObject o = new JSONObject();
                o.put("yuan", it.yuan);
                o.put("name", it.name);
                o.put("expire", it.expire);
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        sp(c).edit()
                .putString("items", arr.toString())
                .putString("top", topExpire == null ? "" : topExpire)
                .putInt("home", homeCount)
                .putLong("updated", System.currentTimeMillis())
                .apply();
    }

    public static int homeCount(Context c) {
        return sp(c).getInt("home", -1);
    }

    public static long updatedAt(Context c) {
        return sp(c).getLong("updated", 0);
    }

    public static List<Item> items(Context c) {
        List<Item> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString("items", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                list.add(new Item(o.optDouble("yuan", 0), o.optString("name", "会员专享签到券"),
                        o.optString("expire", "")));
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    /** 券列表最上面那张（最早到期）的有效期；首页「还剩 N 天」只用这个值 */
    public static String topExpire(Context c) {
        String t = sp(c).getString("top", "");
        if (t != null && !t.isEmpty()) {
            return t;
        }
        for (Item it : items(c)) {
            if (!it.expire.isEmpty()) {
                return it.expire;
            }
        }
        return "";
    }

    /**
     * 从券列表截图里取「最上面那一列」的有效期：
     * 所有 20xx-xx-xx 里取 y 最小（页面最靠上）的那一个，不按日期大小排序——
     * 滴滴券列表是按到期时间从早到晚排的，最上面那张就是最早到期的那张。
     */
    public static String parseTopExpire(List<ScreenOcr.Word> words) {
        if (words == null) {
            return "";
        }
        String best = "";
        int bestY = Integer.MAX_VALUE;
        for (ScreenOcr.Word w : words) {
            if (w.text == null) {
                continue;
            }
            Matcher m = P_DATE.matcher(w.text);
            while (m.find()) {
                String d = m.group(1);
                if (w.centerY() < bestY) {
                    bestY = w.centerY();
                    best = d;
                }
            }
        }
        return best;
    }

    /** 最近一张券的到期日，空串表示没有 */
    public static String nearestExpire(Context c) {
        String best = "";
        for (Item it : items(c)) {
            if (it.expire.isEmpty()) {
                continue;
            }
            if (best.isEmpty() || it.expire.compareTo(best) < 0) {
                best = it.expire;
            }
        }
        return best;
    }

    public static String stamp(Context c) {
        long t = updatedAt(c);
        if (t <= 0) {
            return "还没抓取过，点右上角「刷新」";
        }
        return "更新于 " + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(t));
    }

    // ------------------------------------------------------------ 解析

    /** 首页概览：「6 张 优惠券」 */
    public static int parseHomeCount(List<ScreenOcr.Word> words) {
        List<Row> rows = rows(words);
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).text.contains("优惠券")) {
                continue;
            }
            for (int d = -2; d <= 2; d++) {
                int j = i + d;
                if (j < 0 || j >= rows.size()) {
                    continue;
                }
                Matcher m = P_ZHANG.matcher(rows.get(j).text);
                if (m.find()) {
                    try {
                        return Integer.parseInt(m.group(1));
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return -1;
    }

    /** 券列表：把「会员专享签到券」与其附近的金额/有效期配对 */
    public static List<Item> parse(List<ScreenOcr.Word> words) {
        List<Item> out = new ArrayList<>();
        List<Row> rows = rows(words);
        for (int i = 0; i < rows.size(); i++) {
            String t = rows.get(i).text;
            if (!t.contains("签到券") && !t.contains("会员专享")) {
                continue;
            }
            double yuan = -1;
            String expire = "";
            for (int d = -3; d <= 3; d++) {
                int j = i + d;
                if (j < 0 || j >= rows.size() || j == i) {
                    continue;
                }
                String r = rows.get(j).text;
                if (yuan < 0) {
                    Matcher m = P_YUAN.matcher(r);
                    if (m.find()) {
                        try {
                            yuan = Double.parseDouble(m.group(1));
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (expire.isEmpty()) {
                    Matcher m = P_DATE.matcher(r);
                    if (m.find()) {
                        expire = m.group(1);
                    }
                }
            }
            if (yuan < 0) {
                yuan = 3; // 会员专享签到券固定 3 元
            }
            String name = t.replace(" ", "");
            if (name.length() > 24) {
                name = "会员专享签到券";
            }
            out.add(new Item(yuan, name, expire));
        }
        return out;
    }

    private static final class Row {
        final String text;
        final int y;

        Row(String text, int y) {
            this.text = text;
            this.y = y;
        }
    }

    /** 按坐标把 OCR 词条合并成行（y 相差 40px 内算同一行） */
    private static List<Row> rows(List<ScreenOcr.Word> words) {
        List<Row> rows = new ArrayList<>();
        if (words == null) {
            return rows;
        }
        List<ScreenOcr.Word> sorted = new ArrayList<>(words);
        sorted.sort((a, b) -> Integer.compare(a.centerY(), b.centerY()));
        for (ScreenOcr.Word w : sorted) {
            if (w.text == null || w.text.trim().isEmpty()) {
                continue;
            }
            if (!rows.isEmpty() && Math.abs(rows.get(rows.size() - 1).y - w.centerY()) <= 40) {
                Row last = rows.remove(rows.size() - 1);
                rows.add(new Row(last.text + " " + w.text, (last.y + w.centerY()) / 2));
            } else {
                rows.add(new Row(w.text, w.centerY()));
            }
        }
        return rows;
    }
}
