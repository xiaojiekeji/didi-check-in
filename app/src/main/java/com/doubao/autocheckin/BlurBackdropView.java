package com.doubao.autocheckin;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;

/**
 * 底栏磨砂背景：直接套用 12123sms（com.demo.smsalarm.BlurBackdropView.kt）的原始实现。
 *
 * 要点（原注释）：把 ScrollView.draw(canvas) 画进别人的画布时，它自己的 scrollX/scrollY
 * 位移不会生效，底栏永远画的是 scroll=0 的那一屏；所以这里直接画 ScrollView 的
 * 内容子控件，并自己把 -scrollX / -scrollY 平移进去，滚到哪糊哪。
 *
 * 视觉：RenderEffect 8dp 高斯模糊 + 提亮/增饱和色彩矩阵；自己不裁圆角，
 * 胶囊形状交给外层 bottomBarHost 的 clipToOutline 在合成阶段裁。
 */
public class BlurBackdropView extends View {

    /** 内容来源（滚动视口），由 Activity 注入 */
    private View source;

    private final int[] srcLoc = new int[2];
    private final int[] selfLoc = new int[2];

    public final boolean blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;

    public BlurBackdropView(Context context) {
        this(context, null);
    }

    public BlurBackdropView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public BlurBackdropView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            float r = 8f * getResources().getDisplayMetrics().density;
            RenderEffect blur = RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(1.25f);
            float[] m = cm.getArray();
            for (int row = 0; row <= 2; row++) {
                for (int col = 0; col <= 2; col++) {
                    m[row * 5 + col] *= 1.04f;
                }
                m[row * 5 + 4] += 6f;
            }
            RenderEffect boost =
                    RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
            setRenderEffect(RenderEffect.createChainEffect(boost, blur));
        }
    }

    public void setSource(View v) {
        source = v;
        invalidate();
    }

    /** 内容滚动了 / 换页了：立刻重画 */
    public void refresh() {
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        View src = source;
        if (src == null) {
            return;
        }
        if (src.getWidth() <= 0 || src.getHeight() <= 0) {
            return;
        }

        // 画内容子控件而不是 ScrollView 本体：ScrollView 的滚动位移在外部画布上会丢
        View content = src;
        if (src instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) src;
            if (vg.getChildCount() > 0) {
                content = vg.getChildAt(0);
            }
        }

        src.getLocationInWindow(srcLoc);
        this.getLocationInWindow(selfLoc);
        float dx = (srcLoc[0] - selfLoc[0]) + content.getLeft();
        float dy = (srcLoc[1] - selfLoc[1]) + content.getTop();

        int sx = src instanceof ScrollView ? src.getScrollX() : 0;
        int sy = src instanceof ScrollView ? src.getScrollY() : 0;

        canvas.save();
        canvas.translate(dx - sx, dy - sy);
        content.draw(canvas);
        canvas.restore();
    }
}
