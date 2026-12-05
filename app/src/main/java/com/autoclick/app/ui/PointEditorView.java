package com.autoclick.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;

import com.autoclick.app.model.ClickAction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 全屏点位编辑器：轻点空白落点，拖动圆点移动，双击圆点删除。 */
public class PointEditorView extends View {

    public interface Listener {
        void onAdd(int x, int y);

        void onMove(ClickAction action);

        void onDelete(ClickAction action);
    }

    private final List<ClickAction> actions = new ArrayList<>();
    private Listener listener;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final Path path = new Path();

    private ClickAction pressedAction;
    private ClickAction dragging;
    private float downX, downY;
    private ClickAction lastTapAction;
    private long lastTapAt;
    private float touchX = -1f, touchY = -1f;
    /** 选点模式：任何点击都当作落点，不触发选中/拖动/删除 */
    private boolean pickOnly;

    public PointEditorView(Context context) {
        this(context, null);
    }

    public PointEditorView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        float density = context.getResources().getDisplayMetrics().density;
        fillPaint.setColor(Color.parseColor("#664C8DFF"));
        fillPaint.setStyle(Paint.Style.FILL);
        ringPaint.setColor(Color.parseColor("#4C8DFF"));
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(2f * density);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(12f * density);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        crossPaint.setColor(Color.parseColor("#88FFFFFF"));
        crossPaint.setStyle(Paint.Style.STROKE);
        crossPaint.setStrokeWidth(1f * density);
        linePaint.setColor(Color.parseColor("#664C8DFF"));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(1.5f * density);
    }

    public void setActions(List<ClickAction> list) {
        actions.clear();
        if (list != null) actions.addAll(list);
        invalidate();
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setPickOnly(boolean pickOnly) {
        this.pickOnly = pickOnly;
    }

    private float radius() {
        return getResources().getDisplayMetrics().density * 24f;
    }

    private float touchSlop() {
        return getResources().getDisplayMetrics().density * 10f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float r = radius();
        for (int i = 0; i < actions.size(); i++) {
            ClickAction a = actions.get(i);
            if (a.type == ClickAction.TYPE_WAIT) continue;
            float cx = a.x;
            float cy = a.y;
            boolean active = a == pressedAction || a == dragging;
            if (a.type == ClickAction.TYPE_SWIPE) {
                path.reset();
                path.moveTo(a.x, a.y);
                path.lineTo(a.x2, a.y2);
                canvas.drawPath(path, linePaint);
                drawDot(canvas, a.x2, a.y2, r * 0.5f, false);
            }
            fillPaint.setColor(active ? Color.parseColor("#B34C8DFF") : Color.parseColor("#664C8DFF"));
            canvas.drawCircle(cx, cy, r, fillPaint);
            canvas.drawCircle(cx, cy, r, ringPaint);
            canvas.drawText(String.valueOf(i + 1), cx, cy + textPaint.getTextSize() / 3f, textPaint);
        }
        if (touchX >= 0) {
            canvas.drawLine(touchX - 20, touchY, touchX + 20, touchY, crossPaint);
            canvas.drawLine(touchX, touchY - 20, touchX, touchY + 20, crossPaint);
        }
    }

    private void drawDot(Canvas canvas, float x, float y, float r, boolean filled) {
        fillPaint.setColor(Color.parseColor("#664C8DFF"));
        canvas.drawCircle(x, y, r, fillPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                downX = event.getX();
                downY = event.getY();
                touchX = downX;
                touchY = downY;
                pressedAction = pickOnly ? null : findAction(downX, downY);
                dragging = null;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                touchX = event.getX();
                touchY = event.getY();
                if (pressedAction != null) {
                    float dx = event.getX() - downX;
                    float dy = event.getY() - downY;
                    if (dragging == null && Math.hypot(dx, dy) > touchSlop()) {
                        dragging = pressedAction;
                    }
                    if (dragging != null) {
                        dragging.x = clamp((int) event.getX(), 0, getWidth() - 1);
                        dragging.y = clamp((int) event.getY(), 0, getHeight() - 1);
                    }
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                touchX = -1;
                touchY = -1;
                if (dragging != null) {
                    if (listener != null) listener.onMove(dragging);
                    dragging = null;
                    pressedAction = null;
                    invalidate();
                    return true;
                }
                if (pressedAction != null) {
                    long now = System.currentTimeMillis();
                    if (lastTapAction == pressedAction && now - lastTapAt < 400L) {
                        if (listener != null) listener.onDelete(pressedAction);
                        lastTapAction = null;
                    } else {
                        lastTapAction = pressedAction;
                        lastTapAt = now;
                    }
                    pressedAction = null;
                    invalidate();
                    return true;
                }
                if (listener != null) {
                    listener.onAdd(clamp((int) event.getX(), 0, getWidth() - 1),
                            clamp((int) event.getY(), 0, getHeight() - 1));
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                pressedAction = null;
                dragging = null;
                touchX = -1;
                touchY = -1;
                invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    private ClickAction findAction(float x, float y) {
        float r = radius() * 1.4f;
        for (int i = actions.size() - 1; i >= 0; i--) {
            ClickAction a = actions.get(i);
            if (a.type == ClickAction.TYPE_WAIT) continue;
            if (Math.hypot(a.x - x, a.y - y) <= r) return a;
        }
        return null;
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : Math.min(v, max);
    }
}
