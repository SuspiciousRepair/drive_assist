package com.geely.drivemem.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.View;

import com.geely.drivemem.R;
import com.geely.drivemem.util.EnergyUnits;
import com.geely.drivemem.util.Style;

import java.util.Locale;

/** Where the energy came from and where it went, as a Sankey:
 *
 *   Battery ─┐
 *            ├─ Used ─┬─ Drive
 *   Regen ───┘        ├─ Climate
 *                     └─ Other
 *
 * Battery is what the battery gave (the trip's net). Regen is what the
 * motor sent back while braking, which the car used again. Both are
 * sources: Used = battery + regen. Drive is the motor's whole energy out,
 * so the two sides add up: drive + climate + other = battery + regen.
 *
 * When regen gave back more than the drive used (a downhill trip), the
 * battery ended fuller: it is no longer a source but a destination, drawn
 * on the right after Other ("To battery"), and Regen is the only source.
 * The two sides still add up: regen = drive + climate + other + to battery.
 * It was clamped to "Battery 0" before, so the right side came up short.
 *
 * Regen here is the MOTOR's number, not the battery's (the trip's
 * regen_kwh). The motor sends back more than the battery gets: part of it
 * never reaches the battery. With the battery's number, Drive would have
 * to be a made-up figure for the chart to add up (EnergySplit).
 *
 * Every band is to scale (thickness = kWh, one scale for the whole chart).
 * No minimum thickness, on purpose: a small part stays thin. Only the gaps
 * between the right-hand parts and the label positions move, so labels never
 * overlap; a label that moved gets a thin leader line to its band.
 *
 * One number per part, in one unit at a time: kWh, Wh/km (over the km the
 * trips covered) or % of Used. All in one unit, so they still add up.
 * Each label is the name (regular), the number (bold) and the unit (small,
 * dim) right after it. Beside the bars the number goes under the name, so
 * the labels take little width and never run off a narrow card. A tap goes to
 * the next unit. The choice is kept (Prefs) and is the same on the trip
 * screen and the stats page. */
final class EnergySankeyView extends View {
    private double used, battery, batteryIn, regen, km;
    /** The right-hand parts: drive, climate, other and, when the battery
     * ended fuller, what went into it. */
    private double[] parts = new double[3];
    private boolean hasData;

    static final int UNIT_KWH = 0, UNIT_WH_KM = 1, UNIT_PCT = 2;
    static final String[] UNIT_NAMES = {"kWh", EnergyUnits.WH_PER_KM, "%"};
    private static final String PREF_UNIT = "sankey_unit";
    private int unit;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bold = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint name = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final String sUsed, sBattery, sRegen, sBatteryIn;
    private final String[] partNames;
    private final String[] partNames4;
    private final float[] centresBuf = new float[4];

    // Layout, in px (dp = px on this panel, see CLAUDE.md).
    private final float chartH, top, nodeW, midGap, rightGap, labelGap;

    EnergySankeyView(Context c) {
        super(c);
        chartH = Style.dp(c, 140);
        top = Style.dp(c, 30);
        nodeW = Style.dp(c, 8);
        midGap = Style.dp(c, 32);
        rightGap = Style.dp(c, 12);
        labelGap = Style.dp(c, 46);
        bold.setTextSize(Style.dp(c, 17));
        bold.setTypeface(Typeface.DEFAULT_BOLD);
        dim.setTextSize(Style.dp(c, 14));
        name.setTextSize(Style.dp(c, 17));
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(Style.dp(c, 1));
        sUsed = c.getString(R.string.sankey_used);
        sBattery = c.getString(R.string.sankey_battery);
        sRegen = c.getString(R.string.sankey_regen);
        sBatteryIn = c.getString(R.string.sankey_battery_in);
        partNames = new String[]{c.getString(R.string.stats_part_drive),
            c.getString(R.string.stats_part_climate), c.getString(R.string.stats_part_other)};
        partNames4 = new String[]{partNames[0], partNames[1], partNames[2], sBatteryIn};
        unit = com.geely.drivemem.util.Prefs.file(c).getInt(PREF_UNIT, UNIT_KWH);
        if (unit < 0 || unit >= UNIT_NAMES.length) unit = UNIT_KWH;
        setOnClickListener(v -> {
            unit = nextUnit(unit, km);
            com.geely.drivemem.util.Prefs.file(getContext()).edit().putInt(PREF_UNIT, unit).apply();
            invalidate();
        });
    }

    /** The unit after this one. Wh/km is skipped when there is no distance. */
    static int nextUnit(int unit, double km) {
        int n = (unit + 1) % UNIT_NAMES.length;
        if (n == UNIT_WH_KM && !(km > 0)) n = UNIT_PCT;
        return n;
    }

    /** The unit drawn: Wh/km falls back to kWh when there is no distance. */
    static int shownUnit(int unit, double km) {
        return unit == UNIT_WH_KM && !(km > 0) ? UNIT_KWH : unit;
    }

    /** One part's number in a unit, with no unit after it: "0.52", "124",
     * "37". Percent is of used. */
    static String value(double kwhValue, int unit, double used, double km) {
        switch (unit) {
            case UNIT_WH_KM: {
                double wh = EnergyUnits.whPerKm(kwhValue, km);
                return Double.isNaN(wh) ? "—" : EnergyUnits.wholeWh(wh);
            }
            case UNIT_PCT: {
                if (!(used > 0)) return "—";
                double p = kwhValue / used * 100;
                return p > 0 && p < 1 ? "<1" : String.format(Locale.US, "%.0f", p);
            }
            default:
                return kwh(kwhValue, used);
        }
    }

    /** kWh for each node, and the km the trips covered (for Wh/km).
     * battery + regen must equal drive + climate + other (EnergySplit's
     * batteryKwh, motorRegenKwh and motorOutKwh do). A negative battery is
     * energy that went into it (see the class comment). */
    void setData(double battery, double regen, double drive, double climate, double other, double km) {
        this.battery = Math.max(0, battery); this.batteryIn = Math.max(0, -battery);
        this.regen = Math.max(0, regen);
        this.used = this.battery + this.regen;
        this.parts = rightParts(drive, climate, other, battery);
        this.km = km;
        hasData = used > 0;
        requestLayout();
        invalidate();
    }

    /** The right-hand parts: drive, climate, other, and a fourth, what went
     * into the battery, only when the battery ended fuller. */
    static double[] rightParts(double drive, double climate, double other, double battery) {
        return battery < 0 ? new double[]{drive, climate, other, -battery}
            : new double[]{drive, climate, other};
    }

    /** kWh with the decimals the chart's total needs: two below 10 kWh,
     * else one. The same for every label, so they add up when read. */
    static String kwh(double v, double total) {
        return String.format(Locale.US, Math.abs(total) < 10 ? "%.2f" : "%.1f", v);
    }

    /** Label centres: each at its band's centre, pushed down until it is at
     * least {@code minGap} below the one above. Never moves a band. */
    static float[] labelYs(float[] centres, float minGap) {
        return labelYs(centres, minGap, -Float.MAX_VALUE);
    }

    /** The same, and no label above {@code minFirst}. */
    static float[] labelYs(float[] centres, float minGap, float minFirst) {
        float[] out = new float[centres.length];
        float prev = minFirst - minGap;
        for (int i = 0; i < centres.length; i++) {
            out[i] = Math.max(centres[i], prev + minGap);
            prev = out[i];
        }
        return out;
    }

    private float k() { return used > 0 ? (float) (chartH / used) : 0; }

    private float yLeft() { return top; }
    private float hBattery() { return (float) (battery * k()); }
    private float hRegen() { return (float) (regen * k()); }
    /** The battery is drawn on the left unless it ended fuller. */
    private boolean batteryLeft() { return !(batteryIn > 0); }
    private float yRegen() { return batteryLeft() ? yLeft() + hBattery() + midGap : yLeft(); }

    private float[] partHeights() {
        float k = k();
        float[] h = new float[parts.length];
        for (int i = 0; i < parts.length; i++) h[i] = (float) Math.max(0, parts[i]) * k;
        return h;
    }

    private float[] partCentres() {
        float[] h = partHeights();
        float y = top;
        float[] c = new float[h.length];
        for (int i = 0; i < h.length; i++) { c[i] = y + h[i] / 2; y += h[i] + rightGap; }
        return c;
    }

    // Two-line labels (name, then number) beside battery and regen: one
    // per left node, battery first.
    private float[] leftLabelYs() {
        float cReg = yRegen() + hRegen() / 2;
        if (!batteryLeft()) return new float[]{cReg};
        float cBat = yLeft() + hBattery() / 2;
        if (!(hRegen() > 0)) return new float[]{cBat};
        return labelYs(new float[]{cBat, cReg}, labelGap);
    }

    // Two-line labels, like the left ones. The first stays clear of Used's
    // label above the chart.
    private float[] partLabelYs() { return labelYs(partCentres(), labelGap, top + Style.dp(getContext(), 16)); }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h;
        if (!hasData) {
            h = 0;
        } else {
            float[] ys = partLabelYs();
            float[] ls = leftLabelYs();
            float leftBottom = Math.max(hRegen() > 0 ? yRegen() + hRegen() : yLeft() + hBattery(),
                ls[ls.length - 1] + Style.dp(getContext(), 24));
            float rightBottom = top + chartH + (parts.length - 1) * rightGap;
            h = (int) Math.ceil(Math.max(Math.max(leftBottom, rightBottom),
                ys[ys.length - 1] + Style.dp(getContext(), 24)));
        }
        setMeasuredDimension(w, h);
    }

    // A smooth band from (x0, y0..y0+h) to (x1, y1..y1+h).
    private void band(Canvas cv, float x0, float y0, float x1, float y1, float h, int color) {
        if (h <= 0) return;
        float m = (x0 + x1) / 2;
        path.reset();
        path.moveTo(x0, y0);
        path.cubicTo(m, y0, m, y1, x1, y1);
        path.lineTo(x1, y1 + h);
        path.cubicTo(m, y1 + h, m, y0 + h, x0, y0 + h);
        path.close();
        fill.setColor((color & 0x00FFFFFF) | 0x8C000000);   // ~55 % opaque
        cv.drawPath(path, fill);
    }

    private void node(Canvas cv, float x, float y, float h, int color) {
        fill.setColor(color);
        cv.drawRect(x, y, x + nodeW, y + Math.max(h, 1f), fill);
    }

    /** "Drive 0.52 kWh": the name regular, the number bold, the unit
     * small and dim right after it. Name and number in color. */
    private void label(Canvas cv, String text, double kwhValue, float x, float y, int color) {
        int u = shownUnit(unit, km);
        name.setColor(color);
        bold.setColor(color);
        String n = text + " ";
        cv.drawText(n, x, y, name);
        x += name.measureText(n);
        String v = value(kwhValue, u, used, km);
        cv.drawText(v, x, y, bold);
        x += bold.measureText(v) + Style.dp(getContext(), 3);
        cv.drawText(UNIT_NAMES[u], x, y, dim);
    }

    private float valueWidth(double kwhValue) {
        int u = shownUnit(unit, km);
        return bold.measureText(value(kwhValue, u, used, km)) + Style.dp(getContext(), 3)
            + dim.measureText(UNIT_NAMES[u]);
    }

    private float twoLineWidth(String text, double kwhValue) {
        return Math.max(name.measureText(text), valueWidth(kwhValue));
    }

    /** A two-line label: the name, and the number under it. Ends at
     * {@code x} on the left of the chart, starts there on the right.
     * {@code y} is the block's centre. */
    private void twoLineLabel(Canvas cv, String text, double kwhValue, float x0, float y, boolean endsAtX) {
        int u = shownUnit(unit, km);
        name.setColor(Style.TEXT);
        bold.setColor(Style.TEXT);
        cv.drawText(text, endsAtX ? x0 - name.measureText(text) : x0, y - Style.dp(getContext(), 4), name);
        float x = endsAtX ? x0 - valueWidth(kwhValue) : x0;
        float yv = y + Style.dp(getContext(), 17);
        String v = value(kwhValue, u, used, km);
        cv.drawText(v, x, yv, bold);
        cv.drawText(UNIT_NAMES[u], x + bold.measureText(v) + Style.dp(getContext(), 3), yv, dim);
    }

    @Override protected void onDraw(Canvas cv) {
        if (!hasData) return;
        float w = getWidth();
        boolean hasRegen = hRegen() > 0, batLeft = batteryLeft();
        float leftW = batLeft ? twoLineWidth(sBattery, battery) : 0;
        if (hasRegen) leftW = Math.max(leftW, twoLineWidth(sRegen, regen));
        float pad = Style.dp(getContext(), 8);
        double[] v = parts;
        int n = v.length;
        String[] names = n > 3 ? partNames4 : partNames;
        float rightW = 0;
        for (int i = 0; i < n; i++) rightW = Math.max(rightW, twoLineWidth(names[i], v[i]));
        float xLeft = Math.round(leftW + pad), xRight = Math.round(w - rightW - pad - nodeW);
        float xMid = Math.round((xLeft + xRight) / 2f);
        float hBat = hBattery(), hReg = hRegen();
        float yBat = yLeft(), yReg = yRegen();
        int[] colors = {Style.ACCENT, Style.HEAT, Style.TEXT_DIM, Style.GOOD};
        bold.setColor(Style.TEXT);
        dim.setColor(Style.TEXT_DIM);
        float labelUp = Style.dp(getContext(), 10);

        // Battery and regen, into Used: battery on top, regen under it.
        // Battery is green (the app's battery colour), regen purple (as on
        // the energy balance chart), Used neutral: it is only the total.
        // A battery that ended fuller is drawn on the right instead.
        float cReg = yReg + hReg / 2;
        float[] ly = leftLabelYs();
        int li = 0;
        if (batLeft) {
            node(cv, xLeft, yBat, hBat, Style.GOOD);
            band(cv, xLeft + nodeW, yBat, xMid, top, hBat, Style.GOOD);
            twoLineLabel(cv, sBattery, battery, xLeft - pad, ly[li++], true);
        }
        if (hasRegen) {
            node(cv, xLeft, yReg, hReg, Style.PURPLE);
            band(cv, xLeft + nodeW, yReg, xMid, top + hBat, hReg, Style.PURPLE);
            if (Math.abs(ly[li] - cReg) > 1) {
                line.setColor(Style.PURPLE);
                cv.drawLine(xLeft, cReg, xLeft - pad + 3, ly[li], line);
            }
            twoLineLabel(cv, sRegen, regen, xLeft - pad, ly[li], true);
        }

        node(cv, xMid, top, chartH, Style.TEXT_DIM);
        // Gasto centred over its bar.
        float usedW = name.measureText(sUsed + " ") + valueWidth(used);
        label(cv, sUsed, used, xMid + nodeW / 2 - usedW / 2, top - labelUp, Style.TEXT);

        // Drive, climate, other (and to battery) from Used.
        float[] h = partHeights();
        float ySrc = top, yDst = top;
        float[] centres = centresBuf;
        for (int i = 0; i < n; i++) {
            band(cv, xMid + nodeW, ySrc, xRight, yDst, h[i], colors[i]);
            node(cv, xRight, yDst, h[i], colors[i]);
            centres[i] = yDst + h[i] / 2;
            ySrc += h[i];
            yDst += h[i] + rightGap;
        }
        float[] ry = partLabelYs();
        float lx = xRight + nodeW + pad;
        for (int i = 0; i < n; i++) {
            if (Math.abs(ry[i] - centres[i]) > 1) {
                line.setColor(colors[i]);
                cv.drawLine(xRight + nodeW, centres[i], lx - 3, ry[i], line);
            }
            twoLineLabel(cv, names[i], v[i], lx, ry[i], false);
        }
    }
}
