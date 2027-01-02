package com.doubao.autocheckin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 屏幕文字识别（2.1.166 起改用内嵌 PaddleOCR PP-OCRv4 mobile，见 {@link PaddleOcr}）。
 *
 * 对外接口保持不变：{@link #recognize(Bitmap, Rect, Callback)} + {@link Word} + {@link #norm(String)}，
 * 所以整套流程/坐标逻辑一行都不用动 —— 换的只是"看得准不准"。
 *
 * 识别在单独的 worker 线程里串行执行（不占主线程，不会 ANR），
 * 并且带一次性回调 + 25 秒看门狗：识别链路出任何意外都不会把调用方卡死。
 */
public final class ScreenOcr {

    /** 一块识别出来的文字（或一个带文字的控件）。 */
    public static final class Word {
        public final String text;
        public final Rect box;
        /** 该行内部的每个小词（元素级），可能为空。 */
        public final List<Word> parts;

        public Word(String text, Rect box) {
            this(text, box, null);
        }

        public Word(String text, Rect box, List<Word> parts) {
            this.text = text == null ? "" : text.trim();
            this.box = box == null ? new Rect() : box;
            this.parts = parts == null ? new ArrayList<Word>() : parts;
        }

        public int centerX() {
            return box.centerX();
        }

        public int centerY() {
            return box.centerY();
        }

        public int height() {
            return box.height();
        }

        @Override
        public String toString() {
            return "\"" + text + "\"@" + box;
        }
    }

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "paddle-ocr");
        t.setPriority(Thread.NORM_PRIORITY);
        return t;
    });

    // 2.1.281（引擎内部提速，不动流程）：同一屏内容重复识别时直接复用上次结果。
    // 只影响"多久拿到文字"，不影响"拿到哪些文字/点哪里"。
    private static final Object CACHE_LOCK = new Object();
    private static int[] cacheThumb;
    private static List<Word> cacheWords;
    private static long cacheAt;
    private static final long CACHE_TTL_MS = 8000L;
    private static final int THUMB_W = 27;
    private static final int THUMB_H = 60;

    private static int[] thumbOf(Bitmap b) {
        try {
            Bitmap t = Bitmap.createScaledBitmap(b, THUMB_W, THUMB_H, false);
            int[] px = new int[THUMB_W * THUMB_H];
            t.getPixels(px, 0, THUMB_W, 0, 0, THUMB_W, THUMB_H);
            if (t != b) {
                t.recycle();
            }
            return px;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Context appCtx;

    private ScreenOcr() {
    }

    /** 预热模型：服务连上就先把模型解出来、会话建好，避免第一页多等两三秒。 */
    public static void warmup(Context ctx) {
        if (ctx != null) {
            try {
                appCtx = ctx.getApplicationContext();
            } catch (Throwable ignored) {
            }
        }
        try {
            POOL.execute(() -> {
                Context c = appCtx;
                if (c != null) {
                    PaddleOcr.ensureInit(c);
                    // 2.1.350（开屏预加载）：建好会话后再把 det + rec 各跑一遍热态推理，
                    // 免得第一帧整屏识别还夹着一次冷启动（实测首帧 6 秒里大部分是这段）。
                    PaddleOcr.warmRec();
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public interface Callback {
        void onDone(List<Word> words, String error);
    }

    /** 保证回调只回来一次：识别链路里任何一环抛异常/丢回调，都不会把调用方卡死。 */
    private static void fire(final Callback cb, final AtomicBoolean once, final List<Word> words, final String error) {
        if (cb == null || !once.compareAndSet(false, true)) {
            return;
        }
        try {
            cb.onDone(words == null ? new ArrayList<Word>() : words, error);
        } catch (Throwable ignored) {
        }
    }

    private static void armWatchdog(final Callback cb, final AtomicBoolean once) {
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    fire(cb, once, new ArrayList<Word>(), "识别超时");
                }
            }, 25000L);
        } catch (Throwable ignored) {
        }
    }

    public static void recognize(Bitmap bitmap, final Callback cb) {
        recognize(bitmap, null, cb);
    }

    /** 识别指定区域（roi 为 null 时识别整张图）。返回的坐标已换算回整屏坐标。 */
    public static void recognize(Bitmap bitmap, Rect roi, final Callback cb) {
        if (bitmap == null) {
            if (cb != null) {
                cb.onDone(new ArrayList<Word>(), "截图为空");
            }
            return;
        }
        final AtomicBoolean once = new AtomicBoolean(false);
        armWatchdog(cb, once);
        Bitmap cropped = null;
        int ox = 0;
        int oy = 0;
        try {
            int imgW = bitmap.getWidth();
            int imgH = bitmap.getHeight();
            if (roi != null) {
                int left = Math.max(0, Math.min(roi.left, imgW - 1));
                int top = Math.max(0, Math.min(roi.top, imgH - 1));
                int right = Math.min(imgW, Math.max(roi.right, left + 1));
                int bottom = Math.min(imgH, Math.max(roi.bottom, top + 1));
                if (right - left > 8 && bottom - top > 8) {
                    cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top);
                    ox = left;
                    oy = top;
                }
            }
        } catch (Throwable t) {
            fire(cb, once, new ArrayList<Word>(), String.valueOf(t));
            return;
        }
        final boolean isCrop = cropped != null;
        final Bitmap base = cropped != null ? cropped : bitmap;
        final int fx = ox;
        final int fy = oy;
        try {
            POOL.execute(() -> {
                List<Word> out = new ArrayList<>();
                int[] thumb = null;
                try {
                    if (fx == 0 && fy == 0) {
                        thumb = thumbOf(base);
                        if (thumb != null) {
                            synchronized (CACHE_LOCK) {
                                if (cacheWords != null && cacheThumb != null
                                        && System.currentTimeMillis() - cacheAt < CACHE_TTL_MS
                                        && java.util.Arrays.equals(thumb, cacheThumb)) {
                                    fire(cb, once, cacheWords, null);
                                    return;
                                }
                            }
                        }
                    }
                    Context c = appCtx;
                    if (c == null) {
                        fire(cb, once, out, "识别引擎没初始化（缺少上下文）");
                        return;
                    }
                    if (!PaddleOcr.ensureInit(c)) {
                        fire(cb, once, out, "识别引擎未就绪：" + PaddleOcr.error());
                        return;
                    }
                    PaddleOcr.setCropMode(isCrop);
                    PaddleOcr engine = PaddleOcr.get();
                    List<Word> raw = engine == null ? new ArrayList<Word>() : engine.recognize(base);
                    if (fx != 0 || fy != 0) {
                        for (Word w : raw) {
                            Rect b = w.box;
                            out.add(new Word(w.text, new Rect(b.left + fx, b.top + fy, b.right + fx, b.bottom + fy)));
                        }
                    } else {
                        out = raw;
                        if (thumb != null) {
                            synchronized (CACHE_LOCK) {
                                cacheThumb = thumb;
                                cacheWords = out;
                                cacheAt = System.currentTimeMillis();
                            }
                        }
                    }
                    fire(cb, once, out, null);
                } catch (Throwable t) {
                    fire(cb, once, new ArrayList<Word>(), String.valueOf(t));
                } finally {
                    if (base != bitmap && !base.isRecycled()) {
                        base.recycle();
                    }
                }
            });
        } catch (Throwable t) {
            if (base != bitmap && !base.isRecycled()) {
                base.recycle();
            }
            fire(cb, once, new ArrayList<Word>(), String.valueOf(t));
        }
    }

    /** 归一：去空格/全角空格/竖线，便于整词匹配。 */
    public static String norm(String s) {
        if (s == null) {
            return "";
        }
        return s.replace(" ", "").replace("\u3000", "").replace("|", "").replace("｜", "").trim();
    }
}
