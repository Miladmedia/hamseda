package com.hamseda;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * نمایشگر موج صوتی مدرن ۲۰۲۶ با واکنش زنده به ریتم و سطح صدا
 */
public class VisualizerView extends View {
    private static final int BAR_COUNT = 22;
    private final float[] levels = new float[BAR_COUNT];
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float targetLevel = 0.05f;
    private boolean beatFlash = false;

    public VisualizerView(Context context) {
        super(context);
        init();
    }

    public VisualizerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        for (int i = 0; i < BAR_COUNT; i++) {
            levels[i] = 0.08f;
        }
    }

    public void updateAudio(float level, boolean isBeat) {
        this.targetLevel = Math.max(0.05f, Math.min(1.0f, level));
        if (isBeat) {
            this.beatFlash = true;
        }
        postInvalidateOnAnimation();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            barPaint.setShader(new LinearGradient(
                0, h, 0, 0,
                new int[]{0xFF7C4DFF, 0xFF00E5FF, 0xFF00E676},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP
            ));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float totalGap = w * 0.38f;
        float barW = (w - totalGap) / BAR_COUNT;
        float gap = totalGap / Math.max(1, BAR_COUNT - 1);
        float center = (BAR_COUNT - 1) / 2f;

        for (int i = 0; i < BAR_COUNT; i++) {
            float dist = Math.abs(i - center) / center;
            float envelope = 1.0f - (dist * 0.55f);
            float jitter = (float) (0.72 + Math.random() * 0.56);
            float desired = Math.min(1.0f, targetLevel * envelope * jitter + (beatFlash ? 0.25f : 0f));
            levels[i] = levels[i] * 0.65f + desired * 0.35f;

            float barH = Math.max(dp(6), levels[i] * (h - dp(8)));
            float left = i * (barW + gap);
            float top = (h - barH) / 2f;
            rect.set(left, top, left + barW, top + barH);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, barPaint);
        }

        if (beatFlash) {
            beatFlash = false;
        }
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
