package com.ugartworks.agogotts.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Color;
import android.util.AttributeSet;
import android.view.View;
import java.util.Random;

/**
 * Native agogoTTS graphite orb.
 *
 * Procedural pencil strokes are distributed over a spherical surface. The orb
 * has no demo UI or text: its state is controlled by the TTS screen and its
 * speaking amplitude is supplied by the audio playback pipeline.
 */
public final class GraphiteOrbView extends View {
    public enum State { IDLE, LISTENING, THINKING, SPEAKING }

    private static final float TAU = (float) (Math.PI * 2.0);
    private static final int MAX_STROKES = 1400;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] groupPaths = new Path[32];
    private final boolean[] groupUsed = new boolean[32];
    private final Random random = new Random(0xA606077L);

    private final float[] x = new float[MAX_STROKES];
    private final float[] y = new float[MAX_STROKES];
    private final float[] z = new float[MAX_STROKES];
    private final float[] phase = new float[MAX_STROKES];
    private final float[] drift = new float[MAX_STROKES];
    private final float[] length = new float[MAX_STROKES];
    private final float[] opacity = new float[MAX_STROKES];
    private final float[] bend = new float[MAX_STROKES];
    private final int[] family = new int[MAX_STROKES];

    private int strokeCount;
    private int targetStrokeCount;
    private long lastFrameNanos;
    private float elapsed;
    private float fastElapsed;
    private float rotation;
    private float sweep;
    private float amplitude;
    private float smoothAmplitude;
    private float stateAlignment = 0.30f;
    private float targetAlignment = 0.30f;
    private float inwardLean;
    private float targetInwardLean;
    private float chaos = 0.15f;
    private float targetChaos = 0.15f;
    private float thinking;
    private float targetThinking;
    private float speed = 0.5f;
    private float targetSpeed = 0.5f;
    private State state = State.IDLE;
    private boolean reducedMotion;
    private boolean generating;

    public GraphiteOrbView(Context context, AttributeSet attrs) {
        super(context, attrs);
        initialize();
    }

    public GraphiteOrbView(Context context) {
        super(context);
        initialize();
    }

    private void initialize() {
        int cores = Runtime.getRuntime().availableProcessors();
        strokeCount = targetStrokeCount = cores >= 8 ? 1400 : cores >= 4 ? 600 : 420;
        for (int i = 0; i < MAX_STROKES; i++) createStroke(i);
        for (int i = 0; i < groupPaths.length; i++) groupPaths[i] = new Path();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(0.75f));
        accentPaint.setStyle(Paint.Style.STROKE);
        accentPaint.setStrokeCap(Paint.Cap.ROUND);
        accentPaint.setStrokeWidth(dp(2f));
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription("Animated graphite orb");
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }

    private void createStroke(int i) {
        // Uniform points on a sphere, with a slight radial irregularity.
        float u = random.nextFloat() * 2f - 1f;
        float theta = random.nextFloat() * TAU;
        float radial = (float) Math.sqrt(1f - u * u);
        float r = 0.90f + random.nextFloat() * 0.16f;
        x[i] = (float) Math.cos(theta) * radial * r;
        y[i] = u * r;
        z[i] = (float) Math.sin(theta) * radial * r;
        phase[i] = random.nextFloat() * TAU;
        drift[i] = 0.02f + random.nextFloat() * 0.045f;
        length[i] = 0.022f + random.nextFloat() * 0.048f;
        opacity[i] = 0.22f + random.nextFloat() * 0.62f;
        bend[i] = (random.nextFloat() * 2f - 1f) * 1.15f;
        family[i] = random.nextInt(3);
    }

    public void setState(State next) {
        if (next == null) return;
        state = next;
        switch (next) {
            case LISTENING:
                targetAlignment = 0.10f; targetInwardLean = 0.90f;
                targetChaos = 0.30f; targetThinking = 0f; targetSpeed = 0.70f;
                break;
            case THINKING:
                targetAlignment = 1f; targetInwardLean = 0f;
                targetChaos = 0.08f; targetThinking = 1f; targetSpeed = 0.90f;
                break;
            case SPEAKING:
                targetAlignment = 0.04f; targetInwardLean = 0f;
                targetChaos = 0.30f; targetThinking = 0f; targetSpeed = 1f;
                break;
            default:
                targetAlignment = 0.30f; targetInwardLean = 0f;
                targetChaos = 0.15f; targetThinking = 0f; targetSpeed = 0.50f;
                break;
        }
        invalidate();
    }

    /** True while the TTS engine is generating; maps to the thinking state. */
    public void setGenerating(boolean value) {
        generating = value;
        setState(value ? State.THINKING : State.IDLE);
    }

    /** Supply a normalized RMS/audio-envelope level in the range 0..1. */
    public void setSpeakingAmplitude(float value) {
        amplitude = Math.max(0f, Math.min(1f, value));
        if (amplitude > 0.015f && state != State.SPEAKING) setState(State.SPEAKING);
        invalidate();
    }

    public void setReducedMotion(boolean value) {
        reducedMotion = value;
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        lastFrameNanos = 0L;
        postInvalidateOnAnimation();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(null);
        lastFrameNanos = 0L;
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) return;

        long now = System.nanoTime();
        float dt = lastFrameNanos == 0L ? 0.016f :
                Math.min(0.05f, Math.max(0.001f, (now - lastFrameNanos) / 1_000_000_000f));
        lastFrameNanos = now;

        float blend = 1f - (float) Math.exp(-dt / 0.45f);
        stateAlignment += (targetAlignment - stateAlignment) * blend;
        inwardLean += (targetInwardLean - inwardLean) * blend;
        chaos += (targetChaos - chaos) * blend;
        thinking += (targetThinking - thinking) * blend;
        speed += (targetSpeed - speed) * blend;
        float attackRelease = 1f - (float) Math.exp(-dt / (amplitude > smoothAmplitude ? 0.05f : 0.35f));
        smoothAmplitude += (amplitude - smoothAmplitude) * attackRelease;
        if (smoothAmplitude < 0.00001f) smoothAmplitude = 0f;

        float motionScale = reducedMotion ? 0.25f : 1f;
        elapsed += dt * motionScale * (0.6f * speed + 1.2f * smoothAmplitude);
        fastElapsed += dt * (reducedMotion ? 0.18f : 0.5f + 1.8f *
                Math.min(1f, chaos + 0.85f * smoothAmplitude));
        rotation += dt * thinking * (reducedMotion ? 0.12f : 0.5f);
        sweep += dt * (reducedMotion ? 0.5f : 3.2f);

        adaptStrokeBudget(dt);
        if (strokeCount < targetStrokeCount) strokeCount = Math.min(targetStrokeCount, strokeCount + 8);
        else if (strokeCount > targetStrokeCount) strokeCount = Math.max(targetStrokeCount, strokeCount - 20);
        drawOrb(canvas);
        if (isAttachedToWindow()) postInvalidateOnAnimation();
    }

    private float frameAccumulator;
    private int slowFrames;
    private void adaptStrokeBudget(float dt) {
        frameAccumulator += dt;
        slowFrames++;
        if (frameAccumulator < 0.6f) return;
        // Reduce work quickly under sustained frame pressure; recover gradually.
        float fps = slowFrames / frameAccumulator;
        if (fps > 0f && fps < 27f) targetStrokeCount = Math.max(180, targetStrokeCount - 100);
        else if (fps > 52f) {
            int cores = Runtime.getRuntime().availableProcessors();
            int ceiling = cores >= 8 ? 1400 : cores >= 4 ? 600 : 420;
            targetStrokeCount = Math.min(ceiling, targetStrokeCount + 35);
        }
        slowFrames = 0;
        frameAccumulator = 0f;
    }

    private void drawOrb(Canvas canvas) {
        int textColor = getResources().getColor(R.color.text_primary);
        int accentColor = getResources().getColor(R.color.accent);
        float density = getResources().getDisplayMetrics().density;
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float baseRadius = Math.min(getWidth(), getHeight()) * 0.355f;
        float radius = baseRadius * (1f + smoothAmplitude * 0.24f);
        float ringRadius = radius * 1.14f;
        float energy = Math.min(1f, chaos + 0.85f * smoothAmplitude);

        canvas.save();
        canvas.translate(cx, cy);

        // Drafting ellipses and the outer instrument ring.
        ringPaint.setColor(withAlpha(textColor, 34));
        ringPaint.setStrokeWidth(dp(0.7f));
        canvas.drawCircle(0f, 0f, radius, ringPaint);
        canvas.save();
        canvas.rotate((float) Math.toDegrees(rotation));
        canvas.drawOval(-radius, -radius * 0.32f, radius, radius * 0.32f, ringPaint);
        canvas.restore();
        canvas.save();
        canvas.rotate((float) Math.toDegrees(rotation + Math.PI / 2.0));
        canvas.drawOval(-radius, -radius * 0.32f, radius, radius * 0.32f, ringPaint);
        canvas.restore();

        ringPaint.setColor(withAlpha(textColor, 68));
        ringPaint.setStrokeWidth(dp(0.85f));
        canvas.drawCircle(0f, 0f, ringRadius, ringPaint);
        for (int i = 0; i < 60; i++) {
            float a = i * TAU / 60f;
            float tick = i % 5 == 0 ? dp(7f) : dp(3f);
            canvas.drawLine((float) Math.cos(a) * ringRadius,
                    (float) Math.sin(a) * ringRadius,
                    (float) Math.cos(a) * (ringRadius + tick),
                    (float) Math.sin(a) * (ringRadius + tick), ringPaint);
        }
        accentPaint.setColor(withAlpha(accentColor, 220));
        float arcHalf = 0.04f + 0.9f * smoothAmplitude;
        canvas.drawArc(-ringRadius, -ringRadius, ringRadius, ringRadius,
                -90f - (float) Math.toDegrees(arcHalf),
                (float) Math.toDegrees(arcHalf * 2f), false, accentPaint);
        if (thinking > 0.02f) {
            accentPaint.setAlpha((int) (thinking * 220));
            canvas.drawArc(-ringRadius, -ringRadius, ringRadius, ringRadius,
                    (float) Math.toDegrees(sweep), 31f, false, accentPaint);
        }

        // Stroke groups are drawn from rear to front to create spherical depth.
        for (int g = 0; g < groupPaths.length; g++) { groupPaths[g].reset(); groupUsed[g] = false; }
        for (int i = 0; i < Math.min(strokeCount, targetStrokeCount); i++) {
            float p = elapsed;
            float wave = fastElapsed * (9f + 20f * ((i % 17) / 17f)) + phase[i];
            float dx = (float) Math.sin(p * (0.25f + (i % 7) * 0.07f) + phase[i]) * drift[i];
            float dy = (float) Math.cos(p * (0.25f + (i % 9) * 0.06f) + phase[i] * 1.7f) * drift[i];
            float crawl = (float) Math.sin(wave * 0.45f) * drift[i] * 1.4f * energy;
            float rr = 1f + (float) Math.sin(p * 0.2f + phase[i]) * 0.012f;
            float px = x[i] * rr + dx + crawl * 0.15f;
            float py = y[i] * rr + dy + crawl * 0.10f;
            float pz = z[i] * rr;
            float depth = Math.max(0f, Math.min(1f, (pz + 1f) * 0.5f));
            float sx = px * radius;
            float sy = py * radius;
            float angle = (float) Math.atan2(y[i], x[i]);
            float targetAngle = rotation + family[i] * (float) Math.PI / 3f;
            angle += shortestAngle(angle, targetAngle) * stateAlignment;
            if (inwardLean > 0.01f) {
                float inward = (float) Math.atan2(-sy, -sx);
                angle += shortestAngle(angle, inward) * inwardLean;
            }
            angle += (float) Math.sin(wave + phase[i]) * 0.35f * energy;
            float nx = (float) Math.cos(angle);
            float ny = (float) Math.sin(angle);
            float halfLength = length[i] * radius * 0.7f *
                    (1f + 0.3f * (float) Math.sin(wave) * energy);
            float bendAmount = bend[i] * halfLength * 0.3f +
                    halfLength * (0.1f + 0.8f * energy) * (float) Math.sin(wave);
            float mx = -ny, my = nx;
            int alpha = (int) (opacity[i] * (0.22f + 0.78f * depth) *
                    (0.82f + 0.18f * (float) Math.sin(wave * 0.3f)) * 210f);
            alpha = Math.max(0, Math.min(205, alpha));
            int group = Math.min(31, (int) (depth * 32f));
            Path g = groupPaths[group];
            groupUsed[group] = true;
            g.moveTo(sx - nx * halfLength, sy - ny * halfLength);
            g.cubicTo(sx - nx * halfLength * 0.33f + mx * bendAmount,
                    sy - ny * halfLength * 0.33f + my * bendAmount,
                    sx + nx * halfLength * 0.33f - mx * bendAmount * 0.5f,
                    sy + ny * halfLength * 0.33f - my * bendAmount * 0.5f,
                    sx + nx * halfLength, sy + ny * halfLength);
        }
        for (int group = 0; group < groupPaths.length; group++) {
            if (!groupUsed[group]) continue;
            int alpha = 28 + (int) (group / 31f * 150f);
            paint.setColor(withAlpha(textColor, alpha));
            paint.setStrokeWidth(dp(group % 5 == 0 ? 0.95f : 0.65f));
            canvas.drawPath(groupPaths[group], paint);
        }

        canvas.restore();
    }

    private static float shortestAngle(float from, float to) {
        float d = to - from;
        while (d > Math.PI) d -= TAU;
        while (d < -Math.PI) d += TAU;
        return d;
    }

    private static int withAlpha(int color, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)),
                Color.red(color), Color.green(color), Color.blue(color));
    }
}
