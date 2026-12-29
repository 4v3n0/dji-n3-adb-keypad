// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad.wear;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Button mode for the watch: the round face is split into four wedges (Up, Right, Down, Left)
 * around a center button. Wedges send on release. Center: single tap = Select, double tap = Back.
 */
final class DPadView extends View {
    static final int CENTER = -2, NONE = -1;
    /** Center button radius as a fraction of the face radius. */
    static final float CENTER_SIZE = 0.38f;
    private static final int FILL = 0xFF263238, PRESSED = 0xFF2ECC71, CENTER_FILL = 0xFF37474F,
        LINE = 0xFF000000, TEXT = 0xFFFFFFFF;

    interface Listener { void onAction(int action); }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int doubleTapMs = ViewConfiguration.getDoubleTapTimeout();
    private final Runnable confirmSelect = this::confirmSelect;
    private Listener listener;
    private int down = NONE, lit = NONE;
    private boolean selectPending;
    private String status = "";

    DPadView(Context context) { super(context); }

    void setListener(Listener listener) { this.listener = listener; }

    /** Short status line shown in the center, e.g. "Select sent". */
    void setStatus(String text) {
        status = text == null ? "" : text;
        invalidate();
    }

    /** Which part of the face a touch hits. Pure math so it can be tested. */
    static int region(float x, float y, float width, float height) {
        float dx = x - width / 2f, dy = y - height / 2f;
        float radius = Math.min(width, height) / 2f;
        if (Math.hypot(dx, dy) < radius * CENTER_SIZE) return CENTER;
        // The diagonals split the ring into four wedges: the dominant axis wins.
        return Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? WatchActivity.RIGHT : WatchActivity.LEFT)
            : (dy > 0 ? WatchActivity.DOWN : WatchActivity.UP);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = region(e.getX(), e.getY(), getWidth(), getHeight());
                light(down);
                break;
            case MotionEvent.ACTION_UP:
                // Only counts if the finger lifts on the same part it pressed.
                if (region(e.getX(), e.getY(), getWidth(), getHeight()) == down) tap(down);
                down = NONE;
                light(NONE);
                break;
            case MotionEvent.ACTION_CANCEL:
                down = NONE;
                light(NONE);
                break;
            default:
                break;
        }
        return true;
    }

    /** Wedges fire right away; the center waits briefly to tell a single tap from a double tap. */
    void tap(int part) {
        if (part >= 0) { fire(part); return; }
        if (part != CENTER) return;
        if (selectPending) {
            selectPending = false;
            handler.removeCallbacks(confirmSelect);
            fire(WatchActivity.BACK);
        } else {
            selectPending = true;
            handler.postDelayed(confirmSelect, doubleTapMs);
        }
    }

    private void confirmSelect() {
        if (!selectPending) return;
        selectPending = false;
        fire(WatchActivity.SELECT);
    }

    private void fire(int action) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) listener.onAction(action);
    }

    private void light(int part) {
        lit = part;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f;
        oval.set(cx - r, cy - r, cx + r, cy + r);
        paint.setStyle(Paint.Style.FILL);
        // Angles: 0 = 3 o'clock, clockwise. Each wedge spans 90 degrees around its direction.
        int[] parts = {WatchActivity.RIGHT, WatchActivity.DOWN, WatchActivity.LEFT, WatchActivity.UP};
        for (int i = 0; i < 4; i++) {
            paint.setColor(lit == parts[i] ? PRESSED : FILL);
            canvas.drawArc(oval, -45 + 90 * i, 90, true, paint);
        }
        // Dividers along the diagonals.
        paint.setColor(LINE);
        paint.setStrokeWidth(r * 0.04f);
        float d = r * 0.7072f;
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, paint);
        canvas.drawLine(cx - d, cy + d, cx + d, cy - d, paint);
        // Center button.
        float inner = r * CENTER_SIZE;
        paint.setColor(lit == CENTER ? PRESSED : CENTER_FILL);
        canvas.drawCircle(cx, cy, inner, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(LINE);
        canvas.drawCircle(cx, cy, inner, paint);
        // Labels: arrows in the wedges, OK and the status line in the center.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(TEXT);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(r * 0.16f);
        float arrow = r * 0.68f, base = r * 0.055f;
        canvas.drawText("\u25B2", cx, cy - arrow + base, paint);
        canvas.drawText("\u25BC", cx, cy + arrow + base, paint);
        canvas.drawText("\u25C0", cx - arrow, cy + base, paint);
        canvas.drawText("\u25B6", cx + arrow, cy + base, paint);
        paint.setTextSize(r * 0.15f);
        canvas.drawText("OK", cx, cy - r * 0.02f, paint);
        paint.setTextSize(r * 0.075f);
        canvas.drawText(status.isEmpty() ? "2x = Back" : status, cx, cy + r * 0.15f, paint);
    }

    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(confirmSelect);
        selectPending = false;
        super.onDetachedFromWindow();
    }
}
