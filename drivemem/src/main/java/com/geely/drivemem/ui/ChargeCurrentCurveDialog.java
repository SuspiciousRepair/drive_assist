package com.geely.drivemem.ui;

import android.app.Dialog;
import android.content.Context;
import android.database.Cursor;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.geely.drivemem.R;
import com.geely.drivemem.car.CarDb;
import com.geely.drivemem.state.ChargeCurveCodec;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.util.Style;
import com.github.mikephil.charting.charts.LineChart;
import com.github.mikephil.charting.components.Legend;
import com.github.mikephil.charting.components.XAxis;
import com.github.mikephil.charting.components.YAxis;
import com.github.mikephil.charting.data.Entry;
import com.github.mikephil.charting.data.LineData;
import com.github.mikephil.charting.data.LineDataSet;
import com.github.mikephil.charting.formatter.ValueFormatter;
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet;

import java.util.ArrayList;
import java.util.List;

/** Parked-only detail showing measured charging power (and outside/battery
 * temperature, where available) over one historical session. Dismiss by
 * tapping outside -- no OK button, per the 2026-09-13 style pass (a
 * full-width button here was disproportionate to what this dialog needs). */
public final class ChargeCurrentCurveDialog {
    // AC and DC have very different real ceilings (AC onboard charger: 6.6kW;
    // DC fast charge: 70kW) -- one shared 80kW axis made every AC session's
    // curve a flat sliver along the bottom. Each type gets its own fixed
    // axis instead, still comparable session-to-session within its own type.
    private static final float POWER_AXIS_MAX_KW_AC = 8f;
    private static final float POWER_AXIS_MAX_KW_DC = 80f;

    public static void show(Context c, ChargeSession.Summary session) { show(c, session, null); }

    /**
     * The charge's details: its cost (tap it to set or change it, same
     * ChargeCostDialog as before) and the power curve. {@code onCostChanged}
     * runs after a cost is saved, so the screen behind can redraw.
     */
    public static void show(Context c, ChargeSession.Summary session, Runnable onCostChanged) {
        Dialog dialog = new Dialog(c);
        dialog.setCanceledOnTouchOutside(true);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Style.dp(c, 24);
        root.setPadding(pad, pad, pad, pad);
        root.setBackground(Style.card(Style.cardFillColor(), c));
        TextView title = Style.title(c, c.getString(R.string.charge_curve_title));
        root.addView(title);

        // Cost, in its own framed block with room around it: caption and
        // value on the left, a real outlined button on the far right ("too
        // close to the elements", owner 2026-11-17). Saving closes this
        // window so the screen behind shows the new value.
        Runnable editCost = () -> ChargeCostDialog.show(c, session.id, session.kwh, session.socStart,
            session.socEnd, session.cost, () -> {
                dialog.dismiss();
                if (onCostChanged != null) onCostChanged.run();
            });
        LinearLayout costRow = new LinearLayout(c);
        costRow.setOrientation(LinearLayout.HORIZONTAL);
        costRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        costRow.setBackground(Style.card(Style.CARD, c));
        int cp = Style.dp(c, 16);
        costRow.setPadding(cp + Style.dp(c, 4), cp, cp, cp);
        LinearLayout costCol = new LinearLayout(c);
        costCol.setOrientation(LinearLayout.VERTICAL);
        TextView costCaption = new TextView(c);
        costCaption.setText(R.string.charge_cost_label);
        costCaption.setTextColor(Style.TEXT_DIM);
        costCaption.setTextSize(15);
        costCol.addView(costCaption);
        TextView costValue = new TextView(c);
        boolean hasCost = session.cost != null && session.cost >= 0;
        if (hasCost) {
            android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(session.costLabel());
            if (session.costPerKwhLabel() != null) {
                Style.appendUnit(sb, "  " + session.costPerKwhLabel(), Style.UNIT_SCALE_ROW);
            }
            costValue.setText(sb);
            costValue.setTextColor(Style.TEXT);
        } else {
            costValue.setText("—");
            costValue.setTextColor(Style.TEXT_DIM);
        }
        costValue.setTextSize(22);
        costValue.setTypeface(null, android.graphics.Typeface.BOLD);
        costCol.addView(costValue);
        costRow.addView(costCol);
        costRow.addView(new android.view.View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        int bh = Style.dp(c, 28), bv = Style.dp(c, 14);
        if (!session.dismissed && session.id > 0) {
            TextView dismissBtn = Style.button(c, c.getString(R.string.charge_cost_btn_dismiss), Style.CARD, () -> {
                ChargeSession.dismissSession(c, session.id);
                dialog.dismiss();
                if (onCostChanged != null) onCostChanged.run();
            });
            dismissBtn.setBackground(Style.tile(c));
            dismissBtn.setTextColor(Style.TEXT_DIM);
            dismissBtn.setTextSize(17);
            dismissBtn.setPadding(bh, bv, bh, bv);
            LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) dismissBtn.getLayoutParams();
            dlp.setMargins(Style.dp(c, 16), 0, 0, 0);
            costRow.addView(dismissBtn, dlp);
        }
        TextView costBtn = Style.button(c, hasCost ? c.getString(R.string.charge_cost_change)
                : "+ " + c.getString(R.string.charge_cost_label), Style.CARD, editCost);
        costBtn.setBackground(Style.outlinedCard(Style.ACCENT, c));
        costBtn.setTextColor(Style.ACCENT);
        costBtn.setTextSize(17);
        costBtn.setPadding(bh, bv, bh, bv);
        LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) costBtn.getLayoutParams();
        blp.setMargins(Style.dp(c, 16), 0, 0, 0);
        costRow.addView(costBtn, blp);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(0, Style.dp(c, 16), 0, Style.dp(c, 20));
        root.addView(costRow, rowLp);

        Curves curves = read(c, session);
        if (curves.power.isEmpty()) {
            TextView empty = Style.label(c, c.getString(R.string.charge_curve_unavailable));
            empty.setPadding(0, Style.dp(c, 36), 0, Style.dp(c, 36));
            root.addView(empty);
        } else {
            boolean hasTemp = !curves.outsideTemp.isEmpty() || !curves.batteryTemp.isEmpty();
            LineChart chart = new LineChart(c);
            chart.getDescription().setEnabled(false);
            chart.setScaleEnabled(false);
            chart.setDoubleTapToZoomEnabled(false);

            Legend legend = chart.getLegend();
            legend.setEnabled(hasTemp || !curves.soc.isEmpty()); // one series needs no legend to identify it
            legend.setTextColor(Style.TEXT_DIM);

            YAxis left = chart.getAxisLeft();
            left.setAxisMinimum(0);
            left.setAxisMaximum(session.isDcfc() ? POWER_AXIS_MAX_KW_DC : POWER_AXIS_MAX_KW_AC);
            left.setTextColor(Style.TEXT_DIM);
            left.setGridColor(Style.blend(Style.CARD, Style.TEXT_DIM, .2f));
            left.setValueFormatter(new ValueFormatter() {
                @Override public String getFormattedValue(float v) { return (int) v + " kW"; }
            });

            YAxis right = chart.getAxisRight();
            right.setEnabled(hasTemp);
            right.setTextColor(Style.TEXT_DIM);
            right.setDrawGridLines(false);
            if (hasTemp) {
                // No fixed range here, unlike power: the car's 70kW ceiling is a
                // real, universal reference to compare sessions against, but
                // outside temperature has no such fixed ceiling and this app
                // isn't Brazil-only, so a hardcoded range would be arbitrary.
                //
                // The floor is the coldest outside temperature this car's own
                // history has ever recorded, not this session's own minimum --
                // a session-relative floor stretched a narrow in-session swing
                // (often under 1 degree) to fill the whole chart height, which
                // read as far more dramatic than it was. Anchoring to a stable,
                // real, data-driven cold reference fixes that directly: a mild
                // session sits near the top of a tall axis instead of owning
                // the whole plot. The ceiling stays session-relative (this
                // session's own max + headroom) so *this* session's peak is
                // still clearly legible, not flattened by an all-time hot day.
                float tMin = Float.MAX_VALUE, tMax = -Float.MAX_VALUE;
                for (Entry e : curves.outsideTemp) {
                    tMin = Math.min(tMin, e.getY());
                    tMax = Math.max(tMax, e.getY());
                }
                for (Entry e : curves.batteryTemp) {
                    tMin = Math.min(tMin, e.getY());
                    tMax = Math.max(tMax, e.getY());
                }
                float floor = Math.min(tMin, globalMinOutsideTempC(c, tMin));
                float topPad = Math.max(1f, (tMax - tMin) * 0.10f);
                right.setAxisMinimum(floor - 1f);
                right.setAxisMaximum(tMax + topPad);
            }
            // One decimal place: outside temperature barely moves across one
            // charging session (a couple of degrees at most), and integer
            // labels on a range that narrow used to round several consecutive
            // gridlines to the same number (e.g. six ticks all reading "29°C").
            right.setLabelCount(5, false);
            right.setValueFormatter(new ValueFormatter() {
                @Override public String getFormattedValue(float v) { return String.format(java.util.Locale.US, "%.1f°C", v); }
            });

            XAxis x = chart.getXAxis();
            x.setPosition(XAxis.XAxisPosition.BOTTOM);
            x.setTextColor(Style.TEXT_DIM);
            x.setDrawGridLines(false);
            x.setValueFormatter(new ValueFormatter() {
                @Override public String getFormattedValue(float v) { return (int) v + " min"; }
            });

            LineDataSet powerSet = new LineDataSet(curves.power, c.getString(R.string.charge_curve_power_label));
            powerSet.setColor(Style.ACCENT);
            powerSet.setLineWidth(2.5f);
            powerSet.setDrawCircles(false);
            powerSet.setDrawValues(false);
            powerSet.setMode(LineDataSet.Mode.LINEAR);
            powerSet.setAxisDependency(YAxis.AxisDependency.LEFT);

            List<ILineDataSet> sets = new ArrayList<>();
            // SoC as a light line under the others (owner, 2026-11-17). A chart
            // has only two value axes (power left, temperature right), so it
            // is scaled onto the power axis, 100% at the top, and labelled
            // with its real % at its first and last point instead of an axis.
            if (!curves.soc.isEmpty()) {
                // 100% sits a little under the top edge, so a full battery's
                // flat line stays visible instead of merging with the frame.
                float top = (session.isDcfc() ? POWER_AXIS_MAX_KW_DC : POWER_AXIS_MAX_KW_AC) * 0.92f;
                List<Entry> scaled = new ArrayList<>(curves.soc.size());
                for (Entry e : curves.soc) scaled.add(new Entry(e.getX(), e.getY() / 100f * top, e.getY()));
                final Entry first = scaled.get(0), last = scaled.get(scaled.size() - 1);
                LineDataSet socSet = new LineDataSet(scaled, c.getString(R.string.charge_curve_soc_label));
                int socColor = Style.blend(Style.CARD, Style.TEXT, 0.45f);
                socSet.setColor(socColor);
                socSet.setLineWidth(1.5f);
                socSet.setDrawCircles(false);
                socSet.setMode(LineDataSet.Mode.LINEAR);
                socSet.setAxisDependency(YAxis.AxisDependency.LEFT);
                socSet.setDrawValues(true);
                socSet.setValueTextColor(Style.TEXT_DIM);
                socSet.setValueTextSize(12f);
                socSet.setValueFormatter(new ValueFormatter() {
                    @Override public String getPointLabel(Entry e) {
                        if (e != first && e != last) return "";
                        return Math.round((Float) e.getData()) + "%";
                    }
                });
                sets.add(socSet);
            }
            sets.add(powerSet);
            if (!curves.outsideTemp.isEmpty()) {
                LineDataSet tempSet = new LineDataSet(curves.outsideTemp, c.getString(R.string.charge_curve_temp_label));
                tempSet.setColor(Style.HEAT);
                tempSet.setLineWidth(2f);
                tempSet.setDrawCircles(false);
                tempSet.setDrawValues(false);
                tempSet.setMode(LineDataSet.Mode.LINEAR);
                tempSet.setAxisDependency(YAxis.AxisDependency.RIGHT);
                sets.add(tempSet);
            }
            if (!curves.batteryTemp.isEmpty()) {
                LineDataSet battTempSet = new LineDataSet(curves.batteryTemp, c.getString(R.string.charge_curve_batt_temp_label));
                battTempSet.setColor(Style.GOOD);
                battTempSet.setLineWidth(2f);
                battTempSet.setDrawCircles(false);
                battTempSet.setDrawValues(false);
                battTempSet.setMode(LineDataSet.Mode.LINEAR);
                battTempSet.setAxisDependency(YAxis.AxisDependency.RIGHT);
                sets.add(battTempSet);
            }
            chart.setData(new LineData(sets));
            // MPAndroidChart draws no value labels at all once a chart has
            // more than 100 points (a 10 h charge has ~1000), which hid the
            // SoC start/end labels. Only those two are non-empty.
            chart.setMaxVisibleValueCount(Integer.MAX_VALUE);
            root.addView(chart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(c, 330)));
            // battery_temp_c is the one genuinely OBD2-exclusive column here
            // (charge_a/charge_v, despite the name, are plain VHAL fields,
            // always available) -- say so explicitly instead of just letting
            // the curve silently not exist.
            if (curves.batteryTemp.isEmpty()) {
                TextView noBattTemp = Style.label(c, c.getString(R.string.charge_curve_no_batt_temp));
                noBattTemp.setTextSize(12.5f);
                noBattTemp.setPadding(0, Style.dp(c, 8), 0, 0);
                root.addView(noBattTemp);
            }
        }
        dialog.setContentView(root);
        android.view.Window window = dialog.getWindow();
        if (window != null) window.setLayout(Style.dp(c, 1000), ViewGroup.LayoutParams.WRAP_CONTENT);
        dialog.show();
        if (window != null) window.setLayout(Style.dp(c, 1000), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /** Coldest outside temperature ever recorded, across all history -- not
     * scoped to any one session. Falls back to the given value (the current
     * session's own minimum) if the table has nothing, which only happens if
     * this session's own points were also somehow absent. */
    private static float globalMinOutsideTempC(Context c, float fallback) {
        Cursor cursor = CarDb.get(c).db().rawQuery(
            "SELECT MIN(outside_temp_c) FROM telemetry_sample WHERE outside_temp_c IS NOT NULL", null);
        try {
            if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getFloat(0);
        } finally { cursor.close(); }
        return fallback;
    }

    private static final class Curves {
        final List<Entry> power = new ArrayList<>();
        final List<Entry> outsideTemp = new ArrayList<>();
        // Only populated for sessions recorded after the CarDb v16 migration
        // added telemetry_sample.battery_temp_c (2026-09-13) -- older
        // sessions simply have nothing here, same as any other column that
        // didn't exist yet when they were recorded. Also empty whenever the
        // OBD2 dongle wasn't connected/enabled during charging, since that's
        // the only source for this value (see TelemetrySampler).
        final List<Entry> batteryTemp = new ArrayList<>();
        // Battery %, raw 0..100. Drawn on the power axis, scaled so 100% is
        // the axis top (see show()).
        final List<Entry> soc = new ArrayList<>();
    }

    private static Curves read(Context c, ChargeSession.Summary s) {
        Curves out = new Curves();
        Cursor cursor = CarDb.get(c).db().rawQuery(
            "SELECT ts_ms, charge_a, charge_v, outside_temp_c, battery_temp_c, battery_pct FROM telemetry_sample "
          + "WHERE ts_ms BETWEEN ? AND ? ORDER BY ts_ms ASC",
            new String[]{String.valueOf(s.startWallMs), String.valueOf(s.endWallMs)});
        try {
            while (cursor.moveToNext()) {
                float minutes = (cursor.getLong(0) - s.startWallMs) / 60_000f;
                if (!cursor.isNull(1) && !cursor.isNull(2) && cursor.getFloat(1) >= 0) {
                    float kw = cursor.getFloat(1) * cursor.getFloat(2) / 1000f;
                    out.power.add(new Entry(minutes, kw));
                }
                if (!cursor.isNull(3)) {
                    out.outsideTemp.add(new Entry(minutes, cursor.getFloat(3)));
                }
                if (!cursor.isNull(4)) {
                    out.batteryTemp.add(new Entry(minutes, cursor.getFloat(4)));
                }
                if (!cursor.isNull(5)) {
                    out.soc.add(new Entry(minutes, cursor.getFloat(5)));
                }
            }
        } finally { cursor.close(); }
        if (out.power.isEmpty() && s.id > 0) {
            fillFromCurveSnapshot(c, s.id, out);
        }
        return out;
    }

    private static void fillFromCurveSnapshot(Context c, long sessionId, Curves out) {
        String json = null;
        try (Cursor sc = CarDb.get(c).db().rawQuery(
                "SELECT curve_json FROM charge_session WHERE id = ?",
                new String[]{String.valueOf(sessionId)})) {
            if (sc.moveToFirst() && !sc.isNull(0)) {
                json = sc.getString(0);
            }
        } catch (Throwable ignored) {
            return;
        }
        for (ChargeCurveCodec.SamplePoint pt : ChargeCurveCodec.decode(json)) {
            float minutes = pt.dtSeconds / 60.0f;
            if (pt.powerKw != null) {
                out.power.add(new Entry(minutes, pt.powerKw.floatValue()));
            }
            if (pt.outTempC != null) {
                out.outsideTemp.add(new Entry(minutes, pt.outTempC.floatValue()));
            }
            if (pt.battTempC != null) {
                out.batteryTemp.add(new Entry(minutes, pt.battTempC.floatValue()));
            }
            if (pt.socPct != null) {
                out.soc.add(new Entry(minutes, pt.socPct.floatValue()));
            }
        }
    }

    private ChargeCurrentCurveDialog() {}
}
