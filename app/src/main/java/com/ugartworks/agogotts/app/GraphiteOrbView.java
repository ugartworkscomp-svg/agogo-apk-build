package com.ugartworks.agogotts.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

public class GraphiteOrbView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private long lastFrame;
    private final long start = System.nanoTime();
    private float amplitude;
    private boolean generating;
    private boolean paused;
    private int strokes = 86;

    public GraphiteOrbView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }
    public void setSpeakingAmplitude(float value) { amplitude = Math.max(0f, Math.min(1f, value)); invalidate(); }
    public void setGenerating(boolean value) { generating = value; invalidate(); }
    public void setPaused(boolean value) { paused = value; invalidate(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        long now = System.nanoTime();
        if (lastFrame != 0L) {
            float ms = (now - lastFrame) / 1_000_000f;
            if (ms > 26f) strokes = Math.max(30, strokes - 4);
            else if (ms < 17f && strokes < 86) strokes++;
        }
        lastFrame = now;
        float radius = Math.min(getWidth(), getHeight()) * 0.355f;
        float elapsed = (now - start) / 1_000_000_000f;
        float speed = paused ? 0.18f : generating ? 1.35f : 0.42f + amplitude * 1.9f;
        radius *= 1f + (float)Math.sin(elapsed * 1.15f) * 0.018f + amplitude * 0.24f;
        canvas.save();
        canvas.translate(getWidth() * 0.5f, getHeight() * 0.5f);
        for (int i = 0; i < strokes; i++) {
            float phase = elapsed * speed + i * 2.39996f;
            float eccentricity = 0.72f + 0.22f * (float)Math.sin(i * 1.71f);
            float r = radius * (0.72f + 0.26f * (float)Math.sin(i * 0.91f + phase * 0.24f));
            int alpha = (int)((0.32f + 0.35f * (0.5f + 0.5f * (float)Math.sin(phase + i))) * 255f);
            paint.setColor((alpha << 24) | 0x00B8B5AE);
            paint.setStrokeWidth(0.65f + (i % 4) * 0.12f);
            canvas.save();
            canvas.rotate((float)Math.toDegrees(Math.sin(phase * 0.71f + i * 0.1f) * 0.32f));
            path.reset();
            for (int j = 0; j <= 22; j++) {
                float a = (float)(Math.PI * 2.0 * j / 22.0);
                float wobble = 1f + 0.045f * (float)Math.sin(a * 3f + phase + i * 0.4f);
                float x = (float)Math.cos(a) * r * wobble;
                float y = (float)Math.sin(a) * r * eccentricity * wobble;
                if (j == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            canvas.drawPath(path, paint);
            canvas.restore();
        }
        canvas.restore();
        postInvalidateDelayed(33L);
    }
}
