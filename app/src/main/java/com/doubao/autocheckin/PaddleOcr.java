package com.doubao.autocheckin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 2.1.170：内嵌 PaddleOCR PP-OCRv4 mobile（det 检测 + rec 识别）。
 *
 * 只做「把截图变成带坐标的文字」，不涉及任何流程/坐标策略。相比 2.1.169 的引擎升级：
 *   1) 检测双阈值：先用 0.30 提框，结果偏少时用同一张概率图按 0.20 再提一遍并合并，
 *      小字/浅色字不再整块漏检（登录页、优惠券小字、锁屏提示都属于这一类）。
 *   2) 结果去重：同一文字被相邻连通域重复提框时按重叠率合并，避免同一按钮出现两个中心、
 *      流程随机点其中一个偏的位置。
 *   3) 识别前处理：每个框先按边框底色把四周留白「紧致化」，深色背景（锁屏、暗色弹窗）
 *      自动反相后再送 rec —— 白字黑底不反相时 PP-OCRv4 基本读不出来，这是锁屏键盘读不到数字的主因。
 *   4) 切分阈值收紧：只有明显大空隙（≥6% 框宽且 ≥12px）才把一个框切成两个按钮，
 *      避免把「加油/充电」这类整词切碎导致整词匹配失败。
 *   5) 行排序按行高自适应，不再用固定 36px 刻度。
 *
 * 模型与字典放在 /data/data/<包名>/files/ocr/（data 目录，无 root 改不了），
 * 首次识别时从 APK assets 解出，之后直接复用。
 */
final class PaddleOcr {

    private static final int DET_MAX_SIDE = 768;
    /** 2.1.284：det 的像素预算（面积）。整屏沿用原来的量，只识别局部区域时用更小的预算，
     *  这样裁小区域不会因为"边长上限不变"反而把像素放大、变慢。 */
    // 2.1.325（提速，只动引擎出字快慢，不动流程/坐标/识别范围）：整屏 det 像素预算 265000 → 210000。
    // 实测 det 每帧 333ms，降预算后输入从 352x768 掉到 320x672，det 约 -20%，代价是极小的字可能漏检。
    // 2.1.348（方案A 落到引擎里头，只改引擎出字快慢）：整屏 det 像素预算 210000 → 150000。
    // 说明：引擎内部本来就把整屏缩到 320×672 左右再检测，所以"截图先缩 0.6 倍"没有任何收益（2.1.347 实测
    // 反而多了缩放开销、det 更慢）。真正的杠杆是这里的预算本身。
    /** 2.1.351：det 固定走 CPU。实测 NNAPI 被选中那一轮（2.1.350）整屏出框明显变少
     *  （充电首页只剩 6 条、认不出「我的」），而且自检本身要白跑一次整屏推理（约 1.9 秒）。
     *  这里直接把 NNAPI 探针关掉：开跑少 1.9 秒，出框量与 2.1.340~2.1.349 完全一致。 */
    private static final boolean DET_NNAPI_ENABLE = false;
    private static final int DET_BUDGET_FULL = 150000;
    private static final int DET_BUDGET_CROP = 140000;
    private static volatile int detBudgetPx = DET_BUDGET_FULL;

    static void setCropMode(boolean crop) {
        detBudgetPx = crop ? DET_BUDGET_CROP : DET_BUDGET_FULL;
    }
    /** 第一遍检测阈值：兼顾漏检与误检。 */
    private static final float DET_THRESH = 0.30f;
    /** 第二遍（结果偏少时）低阈值补充检测，仍要求整块平均概率合格。 */
    private static final float DET_THRESH_LOW = 0.20f;
    private static final float BOX_THRESH = 0.45f;
    private static final float UNCLIP_RATIO = 1.6f;
    // 2.1.327（提速）：rec 输入高 48 → 40。rec 计算量与输入面积近似成正比，(40/48)^2≈0.69，
    // 单框成本约降三成；宽仍按 REC_H 等比换算，识别范围/阈值/结果顺序完全不变。
    // 2.1.348（方案A）：rec 输入高 40 → 32，(32/40)^2≈0.64，单框识别计算量再降约三成。
    private static final int REC_H = 40;
    // 2.1.325（提速）：rec 输入宽度上限 640 → 512。短文本（4~6 字）本来就到不了上限，只有长句框会缩短，
    // 单框前向时间按宽度近似线性，长句框成本降约 20%。
    private static final int REC_MAX_W = 512;
    /** 识别置信度门槛：低于它的整块文字直接丢弃，宁可没有也不给流程错误文字。 */
    private static final float REC_MIN_SCORE = 0.42f;
    /** 2.1.209：单帧最多送多少个框进 rec（按面积取前 N 个）。 */
    private static final int MAX_REC_BOXES = 120;
    /** 2.1.262：rec 是单帧最大开销（809 上平均 24ms/框、单帧 235 框要 5.6 秒）。
     *  rec 之间互相独立，改成固定线程池并行跑，识别结果与先后顺序完全不变。 */
    private static final java.util.concurrent.ExecutorService REC_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(
                    // 2.1.310：8 核机原先只有 4 个 rec 线程（cores/2），rec 是单帧第二大开销；
                    // 放到 min(6, cores-2)，识别范围/阈值/结果顺序完全不变，只是并行度提高。
                    // 2.1.325（提速）：再放到 min(7, cores-1)，把最后一个核也用来跑 rec（主线程/无障碍负载很轻）。
                    // 2.1.327（提速）：再放到 min(8, cores)，8 核机全部用来跑 rec（主线程/无障碍负载很轻）。
                    Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors())),
                    r -> {
                        Thread t = new Thread(r, "paddle-rec");
                        t.setPriority(Thread.NORM_PRIORITY);
                        return t;
                    });
    /** 低于这个条数认为「主阈值漏得太多」，再跑一遍低阈值。 */
    private static final int LOW_PASS_TRIGGER = 8;

    // 2.1.180：纯计时统计（只用于日志，不影响任何识别/流程逻辑）
    static final java.util.concurrent.atomic.AtomicLong statCalls = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong statDetMs = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong statRecMs = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong statRecBoxes = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong statTotalMs = new java.util.concurrent.atomic.AtomicLong();

    /** 2.1.310：det 实际用的执行器（NNAPI / CPU），只用于日志。 */
    static volatile String detEp = "未初始化";

    private static PaddleOcr instance;
    private static String initError = "";

    private final OrtEnvironment env;
    private final OrtSession det;
    private final OrtSession rec;
    private final List<String> keys;

    private PaddleOcr(OrtEnvironment env, OrtSession det, OrtSession rec, List<String> keys) {
        this.env = env;
        this.det = det;
        this.rec = rec;
        this.keys = keys;
    }

    static synchronized PaddleOcr get() {
        return instance;
    }

    static synchronized String error() {
        return initError;
    }

    /** 2.1.350（开屏预加载 rec，只动引擎预热，不动流程/坐标/识别范围）：
     *  ensureInit 只建了会话并跑了一次 det 自检，rec 的第一次真正推理还带着内核/内存池冷启动。
     *  这里用一张纯合成的小字图把 rec 也跑热，开跑那一帧就不用再等它。 */
    private static final java.util.concurrent.atomic.AtomicBoolean recWarmed =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean detWarmed =
            new java.util.concurrent.atomic.AtomicBoolean();

    static void warmRec() {
        PaddleOcr o = instance;
        if (o == null || !recWarmed.compareAndSet(false, true)) {
            return;
        }
        try {
            Bitmap bmp = Bitmap.createBitmap(320, 40, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.drawColor(Color.WHITE);
            Paint p = new Paint();
            p.setAntiAlias(true);
            p.setColor(Color.BLACK);
            p.setTextSize(28f);
            c.drawText("签到 会员中心 充电 我的", 6f, 30f, p);
            for (int i = 0; i < 2; i++) {
                o.recCropInner(bmp, 0, 0, 320, 40);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 2.1.350：det 也被走一次真实尺寸推理（ensureInit 的自检已经跑过，这里是补一次冷启动后热态）。 */
    static void warmDet() {
        if (instance == null || !detWarmed.compareAndSet(false, true)) {
            return;
        }
        try {
            Bitmap bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888);
            new Canvas(bmp).drawColor(Color.WHITE);
            instance.recognize(bmp);
        } catch (Throwable ignored) {
        }
        try {
            android.util.Log.i("PaddleOcr", "开屏预加载完成：det=" + detEp);
        } catch (Throwable ignored) {
        }
    }

    /** 解出模型并建好会话；失败返回 false，原因在 error()。 */
    static synchronized boolean ensureInit(Context ctx) {
        if (instance != null) {
            return true;
        }
        try {
            File dir = new File(ctx.getFilesDir(), "ocr");
            if (!dir.exists() && !dir.mkdirs()) {
                initError = "建不了模型目录";
                return false;
            }
            File detFile = new File(dir, "det.onnx");
            File recFile = new File(dir, "rec.onnx");
            File keyFile = new File(dir, "keys.txt");
            copyAsset(ctx, "ocr/det.onnx", detFile);
            copyAsset(ctx, "ocr/rec.onnx", recFile);
            copyAsset(ctx, "ocr/keys.txt", keyFile);

            List<String> keys = new ArrayList<>();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(keyFile), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                keys.add(line);
            }
            br.close();
            if (keys.size() < 6000) {
                initError = "字典不完整（" + keys.size() + " 行）";
                return false;
            }

            OrtEnvironment env = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            int ocrThreads = 4;
            try {
                // 2.1.308：4 → 6 线程（只调引擎内部并行度，不改识别范围/阈值/模型）
                try {
                    int cores = Runtime.getRuntime().availableProcessors();
                    ocrThreads = Math.max(4, Math.min(6, cores - 2));
                } catch (Throwable ignored) {
                }
                opts.setIntraOpNumThreads(ocrThreads);
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            } catch (Throwable ignored) {
            }
            // 2.1.310（只动引擎内部，不改识别范围/阈值/模型文字）：
            // 整屏 det 是单帧最大开销（实测 2371ms/帧），先试 NNAPI（GPU/DSP 加速）建 det 会话，
            // 建好后用一张和真实帧同尺寸的空图跑一次自检：异常或超过 1500ms 就立刻退回纯 CPU 会话。
            // 自检发生在开跑时的预热线程里（和滴滴冷启动重叠），不占流程时间。
            // 2.1.312：不再用「固定 1500ms 门禁」判 NNAPI，改成 CPU / NNAPI 各跑一次同尺寸自检，
            // 谁快用谁（NNAPI 至少快 15% 才换）。两次自检发生在开跑预热线程里，和滴滴冷启动重叠。
            OrtSession det = null;
            detEp = "CPU";
            long cpuCost = -1L;
            try {
                OrtSession cpuDet = env.createSession(detFile.getAbsolutePath(), opts);
                long t0 = System.currentTimeMillis();
                boolean okCpu = selfCheckDet(cpuDet);
                cpuCost = System.currentTimeMillis() - t0;
                det = cpuDet;
                detEp = okCpu ? ("CPU(" + cpuCost + "ms)") : "CPU(自检异常)";
            } catch (Throwable t) {
                detEp = "CPU(建会话失败)";
                det = null;
            }
            if (!DET_NNAPI_ENABLE) {
                detEp = detEp + "，NNAPI 已停用（2.1.351 固定 CPU）";
            } else {
            try {
                OrtSession.SessionOptions detOpts = new OrtSession.SessionOptions();
                detOpts.setIntraOpNumThreads(ocrThreads);
                detOpts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                detOpts.addNnapi();
                OrtSession detNnapi = env.createSession(detFile.getAbsolutePath(), detOpts);
                long t0 = System.currentTimeMillis();
                boolean ok = selfCheckDet(detNnapi);
                long cost = System.currentTimeMillis() - t0;
                if (ok && det != null && cpuCost > 0 && cost * 1.15f < cpuCost) {
                    OrtSession old = det;
                    det = detNnapi;
                    detEp = "NNAPI(" + cost + "ms vs CPU " + cpuCost + "ms)";
                    try {
                        old.close();
                    } catch (Throwable ignored) {
                    }
                } else {
                    try {
                        detNnapi.close();
                    } catch (Throwable ignored) {
                    }
                    detEp = detEp + "，NNAPI 未采用(" + (ok ? cost + "ms" : "自检异常") + ")";
                }
            } catch (Throwable t) {
                detEp = detEp + "，NNAPI 不可用";
            }
            }
            if (det == null) {
                det = env.createSession(detFile.getAbsolutePath(), opts);
            }
            if (det == null) {
                det = env.createSession(detFile.getAbsolutePath(), opts);
            }
            // 2.1.311：rec 会话单独建，并且把 intra-op 线程压到 1。
            // 原来 det/rec 共用 intraOp=6，而 rec 又是「每框一个任务、6 个线程并发跑」，
            // 等于 6×6 线程抢 8 个核（互相踩），实测 392ms/框；改成每框单线程、靠线程池并行，
            // 识别范围/阈值/结果顺序一律不变，只是不再自己跟自己抢核。
            OrtSession.SessionOptions recOpts = new OrtSession.SessionOptions();
            try {
                recOpts.setIntraOpNumThreads(1);
                recOpts.setInterOpNumThreads(1);
                recOpts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            } catch (Throwable ignored) {
            }
            OrtSession rec = env.createSession(recFile.getAbsolutePath(), recOpts);
            instance = new PaddleOcr(env, det, rec, keys);
            initError = "";
            return true;
        } catch (Throwable t) {
            initError = String.valueOf(t);
            return false;
        }
    }

    private static void copyAsset(Context ctx, String asset, File dst) throws Exception {
        try {
            if (dst.exists() && dst.length() > 1024) {
                return;
            }
            InputStream in = ctx.getAssets().open(asset);
            FileOutputStream out = new FileOutputStream(dst);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
            out.close();
            in.close();
        } catch (Exception e) {
            if (dst.exists()) {
                dst.delete();
            }
            throw e;
        }
    }

    /** 识别整张图，返回带原图坐标的文字块（按从上到下、从左到右排序）。 */
    List<ScreenOcr.Word> recognize(Bitmap src) {
        List<ScreenOcr.Word> out = new ArrayList<>();
        if (src == null || src.isRecycled()) {
            return out;
        }
        int ow = src.getWidth();
        int oh = src.getHeight();
        if (ow < 32 || oh < 32) {
            return out;
        }
        long statT0 = System.currentTimeMillis();
        statCalls.incrementAndGet();
        float bySide = DET_MAX_SIDE / (float) Math.max(ow, oh);
        float byArea = (float) Math.sqrt(detBudgetPx / (double) (ow * oh));
        float ratio = Math.min(1.0f, Math.min(bySide, byArea));
        int dw = Math.max(32, Math.round(ow * ratio / 32f) * 32);
        int dh = Math.max(32, Math.round(oh * ratio / 32f) * 32);

        Bitmap small;
        try {
            small = Bitmap.createScaledBitmap(src, dw, dh, true);
        } catch (Throwable t) {
            return out;
        }
        float[] prob;
        long tDet = System.currentTimeMillis();
        try {
            float[] input = toNchw(small, dw, dh, false);
            if (small != src) {
                small.recycle();
            }
            prob = runDet(input, dh, dw);
        } catch (Throwable t) {
            return out;
        } finally {
            statDetMs.addAndGet(System.currentTimeMillis() - tDet);
        }
        if (prob == null) {
            return out;
        }

        out = extractWords(src, prob, dw, dh, ow, oh, DET_THRESH);
        if (out.size() < LOW_PASS_TRIGGER) {
            List<ScreenOcr.Word> extra = extractWords(src, prob, dw, dh, ow, oh, DET_THRESH_LOW);
            for (ScreenOcr.Word w : extra) {
                if (!overlapsAny(out, w)) {
                    out.add(w);
                }
            }
        }
        dedupe(out);
        sortByRow(out);
        statTotalMs.addAndGet(System.currentTimeMillis() - statT0);
        return out;
    }

    /** 按给定阈值从概率图里抠出文字块并识别。 */
    private List<ScreenOcr.Word> extractWords(Bitmap src, float[] prob, int dw, int dh, int ow, int oh, float thresh) {
        List<ScreenOcr.Word> out = new ArrayList<>();
        boolean[] mask = new boolean[dw * dh];
        for (int i = 0; i < mask.length; i++) {
            mask[i] = prob[i] > thresh;
        }
        boolean[] dil = new boolean[dw * dh];
        for (int y = 0; y < dh - 1; y++) {
            int base = y * dw;
            for (int x = 0; x < dw - 1; x++) {
                if (mask[base + x]) {
                    dil[base + x] = true;
                    dil[base + x + 1] = true;
                    dil[base + dw + x] = true;
                    dil[base + dw + x + 1] = true;
                }
            }
        }

        boolean[] seen = new boolean[dw * dh];
        int[] queue = new int[dw * dh];
        // 2.1.209：先把所有候选框收起来，最后按面积砍到上限再送 rec（rec 是单帧最大开销）。
        java.util.ArrayList<int[]> rects = new java.util.ArrayList<>();
        float sx = ow / (float) dw;
        float sy = oh / (float) dh;

        for (int start = 0; start < dil.length; start++) {
            if (!dil[start] || seen[start]) {
                continue;
            }
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            seen[start] = true;
            int minX = dw;
            int maxX = -1;
            int minY = dh;
            int maxY = -1;
            int count = 0;
            float sum = 0f;
            while (head < tail) {
                int cur = queue[head++];
                int cy = cur / dw;
                int cx = cur - cy * dw;
                count++;
                sum += prob[cur];
                if (cx < minX) minX = cx;
                if (cx > maxX) maxX = cx;
                if (cy < minY) minY = cy;
                if (cy > maxY) maxY = cy;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = cy + dy;
                    if (ny < 0 || ny >= dh) {
                        continue;
                    }
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = cx + dx;
                        if (nx < 0 || nx >= dw) {
                            continue;
                        }
                        int ni = ny * dw + nx;
                        if (dil[ni] && !seen[ni]) {
                            seen[ni] = true;
                            queue[tail++] = ni;
                        }
                    }
                }
            }
            int bw = maxX - minX + 1;
            int bh = maxY - minY + 1;
            if (count < 9 || bw < 8 || bh < 6) {
                continue;
            }
            if (sum / count < BOX_THRESH) {
                continue;
            }

            int[] segs = splitByGap(dil, dw, minX, maxX, minY, maxY);
            for (int s = 0; s + 1 < segs.length; s += 2) {
                int x1 = minX + segs[s];
                int x2 = minX + segs[s + 1] + 1;
                int w0 = x2 - x1;
                int h0 = bh;
                if (w0 < 6) {
                    continue;
                }
                float d = (w0 * (float) h0 * UNCLIP_RATIO) / (2.0f * Math.max(1f, (float) (w0 + h0)));
                if (d > h0 * 0.55f) {
                    d = h0 * 0.55f;
                }
                int l = Math.max(0, Math.round((x1 - d) * sx));
                int t = Math.max(0, Math.round((minY - d) * sy));
                int r = Math.min(ow, Math.round((x2 + d) * sx));
                int b = Math.min(oh, Math.round((maxY + 1 + d) * sy));
                // 2.1.190：太小的框（图标、圆点、分隔线）不送 rec，既省时间也不会被当成按钮文字。
                if (r - l < 12 || b - t < 14) {
                    continue;
                }
                // 2.1.191：状态栏那一条（时间/电量/信号）里的小字不送 rec；锁屏大时钟（高>55）仍保留。
                if (b < 110 && (b - t) < 55) {
                    continue;
                }
                rects.add(new int[]{l, t, r, b});
            }
        }
        if (rects.size() > MAX_REC_BOXES) {
            java.util.Collections.sort(rects, new java.util.Comparator<int[]>() {
                @Override
                public int compare(int[] a, int[] b2) {
                    return Integer.compare((b2[2] - b2[0]) * (b2[3] - b2[1]), (a[2] - a[0]) * (a[3] - a[1]));
                }
            });
            rects = new java.util.ArrayList<>(rects.subList(0, MAX_REC_BOXES));
        }
        java.util.Collections.sort(rects, new java.util.Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b2) {
                if (a[1] != b2[1]) {
                    return Integer.compare(a[1], b2[1]);
                }
                return Integer.compare(a[0], b2[0]);
            }
        });
        // 2.1.262：并行跑 rec，结果按 rects 原顺序回填，后续过滤/排序逻辑与串行版完全一致。
        final int n = rects.size();
        final String[][] recRes = new String[n][];
        if (n == 1) {
            int[] rc = rects.get(0);
            recRes[0] = recCrop(src, rc[0], rc[1], rc[2], rc[3]);
        } else if (n > 1) {
            try {
                List<java.util.concurrent.Callable<Void>> tasks = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    final int idx = i;
                    final int[] rc = rects.get(i);
                    tasks.add(new java.util.concurrent.Callable<Void>() {
                        @Override
                        public Void call() {
                            try {
                                recRes[idx] = recCrop(src, rc[0], rc[1], rc[2], rc[3]);
                            } catch (Throwable ignored) {
                            }
                            return null;
                        }
                    });
                }
                REC_POOL.invokeAll(tasks);
            } catch (Throwable ignored) {
            }
        }
        for (int i = 0; i < n; i++) {
            int[] rc = rects.get(i);
            String[] textScore = recRes[i];
            if (textScore == null || textScore[0].isEmpty()) {
                continue;
            }
            if (isJunk(textScore[0])) {
                continue;
            }
            float score;
            try {
                score = Float.parseFloat(textScore[1]);
            } catch (Throwable th) {
                score = 0f;
            }
            if (score < REC_MIN_SCORE) {
                continue;
            }
            out.add(new ScreenOcr.Word(textScore[0], new android.graphics.Rect(rc[0], rc[1], rc[2], rc[3])));
        }
        return out;
    }

    /** 裁一块图做识别，返回 {text, score}；失败返回 null。 */
    private static boolean isJunk(String text) {
        String t = text.trim();
        if (t.isEmpty()) {
            return true;
        }
        int useful = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c) || (c >= 19968 && c <= 40959)) {
                useful++;
            }
        }
        return useful == 0;
    }

    private static boolean overlapsAny(List<ScreenOcr.Word> list, ScreenOcr.Word w) {
        for (ScreenOcr.Word o : list) {
            if (iou(o, w) > BOX_THRESH) {
                return true;
            }
        }
        return false;
    }

    private static float iou(ScreenOcr.Word a, ScreenOcr.Word b) {
        int l = Math.max(a.box.left, b.box.left);
        int t = Math.max(a.box.top, b.box.top);
        int r = Math.min(a.box.right, b.box.right);
        int bo = Math.min(a.box.bottom, b.box.bottom);
        if (r <= l || bo <= t) {
            return 0.0f;
        }
        float inter = (r - l) * (bo - t);
        float union = ((a.box.width() * a.box.height()) + (b.box.width() * b.box.height())) - inter;
        if (union <= 0.0f) {
            return 0.0f;
        }
        return inter / union;
    }

    private static void dedupe(List<ScreenOcr.Word> list) {
        for (int i = list.size() - 1; i >= 0; i--) {
            ScreenOcr.Word a = list.get(i);
            int j = i - 1;
            while (true) {
                if (j < 0) {
                    break;
                }
                {
                    ScreenOcr.Word b = list.get(j);
                    if (iou(a, b) >= 0.55f) {
                        boolean sameText = a.text.equals(b.text) || a.text.contains(b.text) || b.text.contains(a.text);
                        if (sameText) {
                            int areaA = a.box.width() * a.box.height();
                            int areaB = b.box.width() * b.box.height();
                            if (areaA >= areaB) {
                                list.remove(j);
                            } else {
                                list.remove(i);
                                break;
                            }
                        }
                    }
                    j--;
                }
            }
        }
    }

    private static int[] splitByGap(boolean[] mask, int dw, int minX, int maxX, int minY, int maxY) {
        int w = (maxX - minX) + 1;
        boolean[] col = new boolean[w];
        for (int y = minY; y <= maxY; y++) {
            int base = y * dw;
            for (int x = minX; x <= maxX; x++) {
                if (mask[base + x]) {
                    col[x - minX] = true;
                }
            }
        }
        int minGap = Math.max(12, (int) (w * 0.06f));
        List<Integer> cuts = new ArrayList<>();
        int runStart = -1;
        for (int i = 0; i < w; i++) {
            if (!col[i]) {
                if (runStart < 0) {
                    runStart = i;
                }
            } else if (runStart >= 0) {
                if (runStart > 0 && i - runStart >= minGap) {
                    cuts.add(Integer.valueOf(runStart));
                    cuts.add(Integer.valueOf(i - 1));
                }
                runStart = -1;
            }
        }
        if (cuts.isEmpty()) {
            return new int[]{0, w - 1};
        }
        List<Integer> segs = new ArrayList<>();
        int cur = 0;
        for (int i2 = 0; i2 < cuts.size(); i2 += 2) {
            int gs = cuts.get(i2).intValue();
            int ge = cuts.get(i2 + 1).intValue();
            if (gs - cur >= 6) {
                segs.add(Integer.valueOf(cur));
                segs.add(Integer.valueOf(gs - 1));
            }
            cur = ge + 1;
        }
        if ((w - 1) - cur >= 6) {
            segs.add(Integer.valueOf(cur));
            segs.add(Integer.valueOf(w - 1));
        }
        if (segs.isEmpty()) {
            return new int[]{0, w - 1};
        }
        int[] res = new int[segs.size()];
        for (int i3 = 0; i3 < res.length; i3++) {
            res[i3] = segs.get(i3).intValue();
        }
        return res;
    }

    /** 2.1.310：det 会话自检——用一张和真实帧同尺寸（1×3×768×352）的空图跑一次，
     *  只为验证 NNAPI 会话能出结果且不慢；任何异常都返回 false，由调用方退回 CPU 会话。 */
    private static boolean selfCheckDet(OrtSession s) {
        OnnxTensor tensor = null;
        try {
            int h = 768;
            int w = 352;
            float[] zeros = new float[3 * h * w];
            tensor = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(zeros), new long[]{1, 3, h, w});
            Map<String, OnnxTensor> feed = new HashMap<>();
            feed.put(s.getInputNames().iterator().next(), tensor);
            OrtSession.Result res = s.run(feed);
            try {
                return res.get(0) != null;
            } finally {
                res.close();
            }
        } catch (Throwable t) {
            return false;
        } finally {
            if (tensor != null) {
                try {
                    tensor.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private float[] runDet(float[] input, int h, int w) throws Exception {        long[] shape = {1, 3, h, w};
        OnnxTensor tensor = OnnxTensor.createTensor(this.env, FloatBuffer.wrap(input), shape);
        Map<String, OnnxTensor> feed = new HashMap<>();
        String inName = this.det.getInputNames().iterator().next();
        feed.put(inName, tensor);
        try {
            OrtSession.Result res = this.det.run(feed);
            try {
                float[][][][] out = (float[][][][]) res.get(0).getValue();
                float[][] plane = out[0][0];
                float[] flat = new float[h * w];
                for (int y = 0; y < h; y++) {
                    if (y >= plane.length) {
                        break;
                    }
                    float[] row = plane[y];
                    System.arraycopy(row, 0, flat, y * w, Math.min(w, row.length));
                }
                return flat;
            } finally {
                res.close();
            }
        } finally {
            tensor.close();
        }
    }

    private String[] recCrop(Bitmap src, int l, int t, int r, int b) {
        long statRT = System.currentTimeMillis();
        statRecBoxes.incrementAndGet();
        try {
            return recCropInner(src, l, t, r, b);
        } finally {
            statRecMs.addAndGet(System.currentTimeMillis() - statRT);
        }
    }

    private String[] recCropInner(Bitmap src, int l, int t, int r, int b) {
        Bitmap crop = null;
        Bitmap tight = null;
        Bitmap scaled = null;
        try {
            crop = Bitmap.createBitmap(src, l, t, r - l, b - t);
            Bitmap work = crop;
            int[] ink = inkBox(crop);
            if (ink != null) {
                int pad = Math.max(2, Math.round((ink[3] - ink[1]) * 0.06f));
                int x1 = Math.max(0, ink[0] - pad);
                int y1 = Math.max(0, ink[1] - pad);
                int x2 = Math.min(crop.getWidth(), ink[2] + pad);
                int y2 = Math.min(crop.getHeight(), ink[3] + pad);
                if (x2 - x1 >= 6 && y2 - y1 >= 6 && (x2 - x1 < crop.getWidth() - 2 || y2 - y1 < crop.getHeight() - 2)) {
                    tight = Bitmap.createBitmap(crop, x1, y1, x2 - x1, y2 - y1);
                    work = tight;
                }
            }
            int cw = work.getWidth();
            int ch = work.getHeight();
            if (ch < 4 || cw < 4) {
                return null;
            }
            // 深色底白字（锁屏、暗色弹窗）不反相的话 rec 基本读不出来。
            boolean invert = meanLuma(work) < 118f;
            int tw = Math.round(REC_H * cw / (float) ch);
            if (tw < 16) {
                tw = 16;
            }
            if (tw > REC_MAX_W) {
                tw = REC_MAX_W;
            }
            scaled = Bitmap.createScaledBitmap(work, tw, REC_H, true);
            float[] input = toNchw(scaled, tw, REC_H, invert);

            long[] shape = new long[]{1, 3, REC_H, tw};
            OnnxTensor tensor = OnnxTensor.createTensor(this.env, FloatBuffer.wrap(input), shape);
            Map<String, OnnxTensor> feed = new HashMap<>();
            String inName = this.rec.getInputNames().iterator().next();
            feed.put(inName, tensor);
            try {
                OrtSession.Result res = this.rec.run(feed);
                try {
                    float[][][] out = (float[][][]) res.get(0).getValue();
                    float[][] steps = out[0];
                    StringBuilder sb = new StringBuilder();
                    int prev = 0;
                    float sum = 0f;
                    int cnt = 0;
                    int classes = this.keys.size() + 2;
                    for (int i = 0; i < steps.length; i++) {
                        float[] p = steps[i];
                        int best = 0;
                        float bestP = p[0];
                        int limit = Math.min(classes, p.length);
                        for (int k = 1; k < limit; k++) {
                            if (p[k] > bestP) {
                                bestP = p[k];
                                best = k;
                            }
                        }
                        if (best != 0 && best != prev) {
                            if (best == this.keys.size() + 1) {
                                sb.append(' ');
                            } else if (best - 1 < this.keys.size()) {
                                sb.append(this.keys.get(best - 1));
                            }
                            sum += bestP;
                            cnt++;
                        }
                        prev = best;
                    }
                    if (cnt == 0) {
                        return null;
                    }
                    return new String[]{sb.toString().trim(), String.valueOf(sum / cnt)};
                } finally {
                    res.close();
                }
            } finally {
                tensor.close();
            }
        } catch (Throwable th) {
            return null;
        } finally {
            if (scaled != null && scaled != crop && scaled != tight && !scaled.isRecycled()) {
                scaled.recycle();
            }
            if (tight != null && tight != crop && !tight.isRecycled()) {
                tight.recycle();
            }
            if (crop != null && !crop.isRecycled()) {
                crop.recycle();
            }
        }
    }

    /** 四周留白紧致化：以边框像素均值为底色，找真正有墨迹的外接框。 */
    private static int[] inkBox(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        long br = 0, bg = 0, bb = 0;
        int bn = 0;
        for (int x = 0; x < w; x++) {
            br += (px[x] >> 16) & 255; bg += (px[x] >> 8) & 255; bb += px[x] & 255; bn++;
            int i = (h - 1) * w + x;
            br += (px[i] >> 16) & 255; bg += (px[i] >> 8) & 255; bb += px[i] & 255; bn++;
        }
        for (int y = 0; y < h; y++) {
            int i = y * w;
            br += (px[i] >> 16) & 255; bg += (px[i] >> 8) & 255; bb += px[i] & 255; bn++;
            i = y * w + w - 1;
            br += (px[i] >> 16) & 255; bg += (px[i] >> 8) & 255; bb += px[i] & 255; bn++;
        }
        if (bn == 0) {
            return null;
        }
        int ar = (int) (br / bn), ag = (int) (bg / bn), ab = (int) (bb / bn);
        int minX = w, maxX = -1, minY = h, maxY = -1, ink = 0;
        for (int y = 0; y < h; y++) {
            int base = y * w;
            for (int x = 0; x < w; x++) {
                int c = px[base + x];
                int d = Math.abs(((c >> 16) & 255) - ar) + Math.abs(((c >> 8) & 255) - ag) + Math.abs((c & 255) - ab);
                if (d < 90) {
                    continue;
                }
                ink++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (ink < (w * h) / 200 || maxX < 0) {
            return null;
        }
        return new int[]{minX, minY, maxX + 1, maxY + 1};
    }

    private static float meanLuma(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int step = Math.max(1, Math.min(w, h) / 48);
        long sum = 0;
        int n = 0;
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                int c = bmp.getPixel(x, y);
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                sum += (r * 299 + g * 587 + b * 114) / 1000;
                n++;
            }
        }
        return n == 0 ? 255f : sum / (float) n;
    }

    private static float[] toNchw(Bitmap bmp, int w, int h, boolean invert) {
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);
        int n = w * h;
        float[] out = new float[n * 3];
        for (int i = 0; i < n; i++) {
            int c = pixels[i];
            int r = (c >> 16) & 255;
            int g = (c >> 8) & 255;
            int b = c & 255;
            if (invert) {
                r = 255 - r;
                g = 255 - g;
                b = 255 - b;
            }
            out[i] = r / 127.5f - 1.0f;
            out[n + i] = g / 127.5f - 1.0f;
            out[2 * n + i] = b / 127.5f - 1.0f;
        }
        return out;
    }

    /** 行排序：先按 Y 分行（容差取行高的一半），行内按 X 排；不再用固定 36px 刻度。 */
    private static void sortByRow(List<ScreenOcr.Word> list) {
        Collections.sort(list, (a, b) -> a.centerY() - b.centerY());
        List<ScreenOcr.Word> rows = new ArrayList<>(list.size());
        int i = 0;
        while (i < list.size()) {
            int j = i;
            int tol = Math.max(10, Math.min(list.get(i).height(), 60) / 2);
            while (j < list.size() && list.get(j).centerY() - list.get(i).centerY() <= tol) {
                j++;
            }
            List<ScreenOcr.Word> row = new ArrayList<>(list.subList(i, j));
            Collections.sort(row, (a, b) -> a.centerX() - b.centerX());
            rows.addAll(row);
            i = j;
        }
        list.clear();
        list.addAll(rows);
    }
}
