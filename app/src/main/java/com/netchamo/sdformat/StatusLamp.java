package com.netchamo.sdformat;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

/**
 * A round "power lamp" that glows in the connection colour: grey when idle, a breathing amber while
 * waiting, a soft steady-breathing green when a card is ready, red on error. Colour changes cross-fade.
 */
public class StatusLamp extends View {
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable logo;

    private int color = 0xFF5C6470;
    private boolean lit;
    private float pulse = 0.5f;          // 0..1, animated
    private float intensity = 0f;        // 0 = off, 1 = fully lit, animated
    private ValueAnimator pulseAnim;
    private ValueAnimator colorAnim;

    public StatusLamp(Context c) {
        this(c, null);
    }

    public StatusLamp(Context c, AttributeSet a) {
        super(c, a);
        ring.setStyle(Paint.Style.STROKE);
        face.setColor(0xFF12151B);
        logo = c.getDrawable(R.drawable.logo);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    /** Fades to a new colour. lit = glow on; breathe = slow pulse (waiting). */
    public void setState(int newColor, boolean lit, boolean fastPulse) {
        int from = color;
        float fromI = intensity;
        float toI = lit ? 1f : 0f;
        this.lit = lit;
        if (colorAnim != null) colorAnim.cancel();
        colorAnim = ValueAnimator.ofFloat(0f, 1f);
        colorAnim.setDuration(450);
        colorAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        final ArgbEvaluator ev = new ArgbEvaluator();
        colorAnim.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            color = (int) ev.evaluate(f, from, newColor);
            intensity = fromI + (toI - fromI) * f;
            invalidate();
        });
        colorAnim.start();

        if (pulseAnim != null) pulseAnim.cancel();
        pulseAnim = ValueAnimator.ofFloat(0f, 1f);
        pulseAnim.setDuration(fastPulse ? 900 : 2600);
        pulseAnim.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnim.setInterpolator(new AccelerateDecelerateInterpolator());
        pulseAnim.addUpdateListener(an -> {
            pulse = (float) an.getAnimatedValue();
            invalidate();
        });
        if (lit) pulseAnim.start();
    }

    public int getColor() {
        return color;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (pulseAnim != null) pulseAnim.cancel();
        if (colorAnim != null) colorAnim.cancel();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float r = Math.min(w, h) * 0.30f;   // the lamp itself; the rest is room for the glow

        // Halo
        float halo = Math.min(w, h) / 2f;
        int a = (int) (intensity * (110 + 70 * pulse));
        if (a > 0) {
            int c0 = Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
            int c1 = Color.argb(a / 3, Color.red(color), Color.green(color), Color.blue(color));
            glow.setShader(new RadialGradient(cx, cy, halo, new int[]{c0, c1, Color.TRANSPARENT},
                    new float[]{r / halo, (r / halo + 1f) / 2f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, halo, glow);
        }

        // Face
        canvas.drawCircle(cx, cy, r, face);

        // Ring
        float sw = r * 0.10f;
        ring.setStrokeWidth(sw);
        int ringAlpha = (int) (110 + 145 * Math.max(intensity, 0f));
        ring.setColor(Color.argb(ringAlpha, Color.red(color), Color.green(color), Color.blue(color)));
        canvas.drawCircle(cx, cy, r - sw / 2f, ring);

        // Logo, tinted to the state colour when lit, dimmed when off
        if (logo != null) {
            int s = (int) (r * 1.05f);
            logo.setBounds((int) (cx - s / 2f), (int) (cy - s / 2f), (int) (cx + s / 2f), (int) (cy + s / 2f));
            logo.setAlpha((int) (120 + 135 * intensity));
            logo.setColorFilter(intensity > 0.01f ? null
                    : new PorterDuffColorFilter(0xFF6B7380, PorterDuff.Mode.SRC_IN));
            logo.draw(canvas);
        }
    }
}
