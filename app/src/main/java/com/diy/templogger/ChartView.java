package com.diy.templogger;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * Simple line chart of temperature over time.
 * Touch and drag to read the value at any point.
 */
public class ChartView extends View {

    private static final long GAP_MS = 5 * 60 * 1000L;   // break the line at gaps > 5 min

    private long[] times = new long[0];
    private float[] values = new float[0];
    private long tStart, tEnd;
    private float touchX = -1;

    private final float dp;
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint();
    private final Paint axisText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public ChartView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;

        linePaint.setColor(Color.rgb(21, 101, 192));
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2 * dp);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        gridPaint.setColor(Color.rgb(224, 224, 224));
        gridPaint.setStrokeWidth(1 * dp);

        axisText.setColor(Color.rgb(117, 117, 117));
        axisText.setTextSize(11 * dp);

        crossPaint.setColor(Color.rgb(97, 97, 97));
        crossPaint.setStrokeWidth(1 * dp);

        dotPaint.setColor(Color.rgb(229, 57, 53));

        boxPaint.setColor(Color.argb(230, 33, 33, 33));
        boxText.setColor(Color.WHITE);
        boxText.setTextSize(13 * dp);
    }

    public void setData(long[] t, float[] v, long start, long end) {
        times = t;
        values = v;
        tStart = start;
        tEnd = Math.max(end, start + 60000);
        touchX = -1;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float left = 44 * dp, right = w - 12 * dp, top = 12 * dp, bottom = h - 26 * dp;
        float pw = right - left, ph = bottom - top;
        if (pw <= 0 || ph <= 0) return;

        int n = times.length;
        if (n == 0) {
            axisText.setTextAlign(Paint.Align.CENTER);
            c.drawText("No data yet. Connect and tap Sync.", w / 2, h / 2, axisText);
            axisText.setTextAlign(Paint.Align.LEFT);
            return;
        }

        // ---- Y scale with "nice" round ticks ----
        float vmin = Float.MAX_VALUE, vmax = -Float.MAX_VALUE;
        for (float v : values) { vmin = Math.min(vmin, v); vmax = Math.max(vmax, v); }
        if (vmax - vmin < 1f) { vmin -= 0.5f; vmax += 0.5f; }
        double step = niceStep((vmax - vmin) / 4.0);
        double lo = Math.floor(vmin / step) * step;
        double hi = Math.ceil(vmax / step) * step;
        String yFmt = step < 1 ? "%.1f" : "%.0f";

        axisText.setTextAlign(Paint.Align.RIGHT);
        for (double y = lo; y <= hi + step / 2; y += step) {
            float py = (float) (bottom - (y - lo) / (hi - lo) * ph);
            c.drawLine(left, py, right, py, gridPaint);
            c.drawText(String.format(Locale.US, yFmt, y), left - 6 * dp, py + 4 * dp, axisText);
        }

        // ---- X labels ----
        long span = tEnd - tStart;
        String xPattern = span <= 26 * 3600000L ? "HH:mm"
                        : span <= 8 * 86400000L ? "EEE HH:mm" : "MMM d";
        SimpleDateFormat xf = new SimpleDateFormat(xPattern, Locale.getDefault());
        for (int i = 0; i <= 4; i++) {
            long t = tStart + span * i / 4;
            float px = left + pw * i / 4f;
            c.drawLine(px, top, px, bottom, gridPaint);
            axisText.setTextAlign(i == 0 ? Paint.Align.LEFT
                                : i == 4 ? Paint.Align.RIGHT : Paint.Align.CENTER);
            c.drawText(xf.format(new Date(t)), px, bottom + 16 * dp, axisText);
        }
        axisText.setTextAlign(Paint.Align.LEFT);

        // ---- Line (thinned to about 2 points per pixel for speed) ----
        int step2 = Math.max(1, (int) (n / (pw * 2)));
        long gap = GAP_MS + 2L * step2 * 60000L;
        path.reset();
        long prevT = Long.MIN_VALUE;
        for (int b = 0; b < n; b += step2) {
            int end = Math.min(n, b + step2);
            int iMin = b, iMax = b;
            for (int i = b; i < end; i++) {
                if (values[i] < values[iMin]) iMin = i;
                if (values[i] > values[iMax]) iMax = i;
            }
            int first = Math.min(iMin, iMax), second = Math.max(iMin, iMax);
            for (int k = 0; k < 2; k++) {
                int i = (k == 0) ? first : second;
                if (k == 1 && second == first) break;
                float px = left + (float) (times[i] - tStart) / span * pw;
                float py = (float) (bottom - (values[i] - lo) / (hi - lo) * ph);
                if (prevT == Long.MIN_VALUE || times[i] - prevT > gap) path.moveTo(px, py);
                else path.lineTo(px, py);
                prevT = times[i];
            }
        }
        c.save();
        c.clipRect(left, top, right, bottom);
        c.drawPath(path, linePaint);
        if (n == 1) {
            float px = left + (float) (times[0] - tStart) / span * pw;
            float py = (float) (bottom - (values[0] - lo) / (hi - lo) * ph);
            c.drawCircle(px, py, 3 * dp, dotPaint);
        }
        c.restore();

        // ---- Touch readout ----
        if (touchX >= left && touchX <= right) {
            long tt = tStart + (long) ((touchX - left) / pw * span);
            int i = Arrays.binarySearch(times, tt);
            if (i < 0) {
                int ins = -i - 1;
                if (ins <= 0) i = 0;
                else if (ins >= n) i = n - 1;
                else i = (tt - times[ins - 1] < times[ins] - tt) ? ins - 1 : ins;
            }
            float px = left + (float) (times[i] - tStart) / span * pw;
            float py = (float) (bottom - (values[i] - lo) / (hi - lo) * ph);
            c.drawLine(px, top, px, bottom, crossPaint);
            c.drawCircle(px, py, 4 * dp, dotPaint);

            String label = String.format(Locale.US, "%.1f°", values[i]) + "  "
                    + new SimpleDateFormat("MMM d HH:mm", Locale.getDefault()).format(new Date(times[i]));
            float tw = boxText.measureText(label);
            float bw = tw + 16 * dp, bh = 24 * dp;
            float bx = Math.min(Math.max(px - bw / 2, left), right - bw);
            float by = top;
            c.drawRoundRect(new RectF(bx, by, bx + bw, by + bh), 6 * dp, 6 * dp, boxPaint);
            c.drawText(label, bx + 8 * dp, by + 17 * dp, boxText);
        }
    }

    private static double niceStep(double raw) {
        if (raw <= 0) return 1;
        double mag = Math.pow(10, Math.floor(Math.log10(raw)));
        double f = raw / mag;
        double nice = f <= 1 ? 1 : f <= 2 ? 2 : f <= 2.5 ? 2.5 : f <= 5 ? 5 : 10;
        return nice * mag;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                touchX = e.getX();
                getParent().requestDisallowInterceptTouchEvent(true);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                performClick();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
